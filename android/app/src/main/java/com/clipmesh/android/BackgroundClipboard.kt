package com.clipmesh.android

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import rikka.shizuku.Shizuku

internal class BackgroundClipboard(private val context: Context, private val changed: () -> Unit,
    private val state: (Boolean, String) -> Unit,
    private val payloadReceived: ((String, String, ByteArray) -> Unit)? = null) : AutoCloseable {
    @Volatile var remote: IClipboardBridge? = null
        private set
    private var closed = false
    private var connection: ServiceConnection? = null
    private var binder: IBinder? = null
    private var shellLink: AdbClipboardLink? = null
    private val main = Handler(Looper.getMainLooper())
    private val backoff = BackgroundRetry()
    private val retry = Runnable { bindIfAllowed() }
    private val timeout = Runnable {
        if (!closed && connection != null && remote == null && shellLink?.connected != true) {
            disconnect()
            if (tryCompatibilityBridge()) return@Runnable
            state(false, "Shizuku 桥接启动超时，将自动重试；已有授权保留")
            scheduleRetry()
        }
    }
    private val args = Shizuku.UserServiceArgs(ComponentName(context, ClipboardUserService::class.java))
        .daemon(false).processNameSuffix("clipboard").debuggable(false).version(5)
    private val callback = object : IClipboardCallback.Stub() {
        override fun onChanged() { changed() }
    }
    private val binderDied = IBinder.DeathRecipient { main.post {
        if (!closed && binder?.isBinderAlive == false) {
            disconnect()
            state(false, "后台监听已断开，将自动恢复；无需重复授权")
            scheduleRetry()
        }
    } }
    private val received = Shizuku.OnBinderReceivedListener { main.post { refresh() } }
    private val died = Shizuku.OnBinderDeadListener { main.post {
        if (!closed) {
            disconnect()
            state(false, authorization(context).description)
            scheduleRetry()
        }
    } }

    fun start() {
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(died)
        bindIfAllowed()
    }

    fun refresh() {
        if (closed) return
        backoff.reset(); main.removeCallbacks(retry)
        bindIfAllowed()
    }

    private fun bindIfAllowed() {
        if (closed) return
        val access = authorization(context)
        if (!access.canBind) {
            disconnect()
            state(false, access.description)
            if (access == BackgroundAuthorization.WAITING || access == BackgroundAuthorization.UNAVAILABLE) scheduleRetry()
            return
        }
        if (remote?.asBinder()?.isBinderAlive == true || connection != null) return
        state(false, access.description + "；正在恢复后台监听")
        val attempt = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                main.post {
                    if (closed || connection !== this) return@post
                    main.removeCallbacks(timeout)
                    try {
                        val current = authorization(context)
                        check(current.canBind)
                        binder = service; service.linkToDeath(binderDied, 0)
                        val bridge = IClipboardBridge.Stub.asInterface(service)
                        if (Shizuku.getUid() == 0) {
                            startShellBridge(bridge, current)
                            return@post
                        }
                        bridge.start(callback, context.applicationInfo.uid / 100000)
                        remote = bridge; backoff.reset(); main.removeCallbacks(retry)
                        state(true, "后台自动发送：Shizuku 监听已注册\n" + current.description)
                        changed()
                    } catch (error: Exception) {
                        disconnect()
                        if (tryCompatibilityBridge()) return@post
                        val type = (error.cause ?: error).javaClass.simpleName
                        state(false, "后台监听注册失败（$type），将自动重试；已有授权保留")
                        scheduleRetry()
                    }
                }
            }
            override fun onServiceDisconnected(name: ComponentName) {
                main.post {
                    if (!closed && connection === this) {
                        disconnect()
                        state(false, "后台监听已断开，将自动恢复；无需重复授权")
                        scheduleRetry()
                    }
                }
            }
        }
        connection = attempt
        main.postDelayed(timeout, 5000L)
        try { Shizuku.bindUserService(args, attempt) }
        catch (_: Exception) {
            disconnect()
            if (tryCompatibilityBridge()) return
            state(false, "后台连接暂不可用，将自动重试；已有授权保留")
            scheduleRetry()
        }
    }

    private fun startShellBridge(bridge: IClipboardBridge, access: BackgroundAuthorization) {
        val sink = payloadReceived ?: error("Clipboard sink missing")
        val random = java.security.SecureRandom()
        val secret = ByteArray(32).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 255) }
        var link: AdbClipboardLink? = null; var port = 0
        for (attempt in 0 until 8) {
            port = 49152 + random.nextInt(16384)
            try {
                link = AdbClipboardLink(port, secret, sink) { available, _ -> main.post {
                    if (!closed && shellLink === link) {
                        if (available) { main.removeCallbacks(timeout); backoff.reset(); state(true, "后台自动发送：Shizuku 兼容监听已注册\n" + access.description) }
                        else if (shellLink?.connected == false) { disconnect(); scheduleRetry() }
                    }
                } }
                break
            } catch (_: java.net.BindException) { }
        }
        val ready = link ?: error("Clipboard loopback unavailable")
        shellLink = ready; ready.start()
        bridge.startShell(callback, context.applicationInfo.uid / 100000, port, secret)
        main.postDelayed(timeout, 5000)
    }

    private fun tryCompatibilityBridge(): Boolean {
        if (runCatching { Shizuku.getUid() == 0 }.getOrDefault(false)) return false
        if (closed || !authorization(context).canBind) return false
        var bridge: ShizukuClipboardBridge? = null
        return try {
            bridge = ShizukuClipboardBridge(context)
            bridge.start(callback, context.applicationInfo.uid / 100000)
            remote = bridge
            backoff.reset(); main.removeCallbacks(retry)
            state(true, "后台自动发送：Shizuku 兼容文本监听已注册\n" + authorization(context).description)
            changed()
            true
        } catch (error: Exception) {
            runCatching { bridge?.stop() }
            var cause: Throwable = error
            repeat(4) { cause = cause.cause ?: cause }
            android.util.Log.w("ClipMeshCompatibility", "text-listener type=" + cause.javaClass.name)
            false
        }
    }

    private fun scheduleRetry() {
        if (closed) return
        main.removeCallbacks(retry)
        main.postDelayed(retry, backoff.nextDelayMillis())
    }

    private fun disconnect() {
        shellLink?.close(); shellLink = null
        main.removeCallbacks(timeout)
        val oldConnection = connection; connection = null
        val oldBinder = binder; binder = null
        runCatching { oldBinder?.unlinkToDeath(binderDied, 0) }
        runCatching { remote?.stop() }; remote = null
        if (oldConnection != null) runCatching { Shizuku.unbindUserService(args, oldConnection, true) }
    }

    override fun close() {
        closed = true; main.removeCallbacks(retry)
        Shizuku.removeBinderReceivedListener(received); Shizuku.removeBinderDeadListener(died)
        disconnect()
    }

    companion object {
        private const val PERMISSION = "moe.shizuku.manager.permission.API_V23"
        fun authorization(context: Context): BackgroundAuthorization {
            val saved = context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
            val online = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
            val granted = online && runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
            return BackgroundAuthorization.resolve(online, granted, saved)
        }
        fun authorized(): Boolean = runCatching {
            Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }
}
