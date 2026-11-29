package com.clipmesh.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ClipDescription
import android.content.Intent
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.content.Context
import android.app.KeyguardManager
import android.os.PowerManager
import androidx.core.content.ContextCompat
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Base64
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class SyncService : Service() {
    companion object {
        const val ACTION_SHARE = "com.clipmesh.android.SHARE"
        const val ACTION_CONNECT = "com.clipmesh.android.CONNECT"
        const val ACTION_STOP = "com.clipmesh.android.STOP"
        const val ACTION_PREPARE_ADB = "com.clipmesh.android.PREPARE_ADB"
        const val ACTION_RESTORE = "com.clipmesh.android.RESTORE"
        const val EXTRA_ADB_PORT = "clipmesh_adb_port"
        const val EXTRA_ADB_NONCE = "clipmesh_adb_nonce"
        const val EXTRA_ENDPOINT = "endpoint"
        const val EXTRA_DEVICE_ID = "device_id"
        const val EXTRA_TOKEN = "token"
        const val EXTRA_ENCRYPTION_KEY = "encryption_key"
        @Volatile private var fixtureSink: ((SecureClip)->Unit)?=null
        internal fun installFixtureSink(context: Context,sink: ((SecureClip)->Unit)?){
            check(context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            fixtureSink=sink
        }
        internal fun fixtureSnapshot(context: Context): org.json.JSONObject {
            check(context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            val service=current
            return org.json.JSONObject().put("transportReady",service?.ready?:false).put("protocol",service?.secureLan?.fixtureSnapshot()?:org.json.JSONObject())
        }
        @Volatile var isRunning = false
            private set
        @Volatile private var current: SyncService? = null

        fun clearRecordsIfRunning(completed: (Result<Unit>) -> Unit): Boolean {
            val service = current ?: return false
            if (service.stopped.get()) return false
            return try {
                // Serialize with capture, receive and send so a stale queue snapshot
                // cannot be sent by this service after the clear has completed.
                service.worker.execute {
                    completed(runCatching {
                        check(!service.stopped.get())
                        service.drain?.cancel(false); service.drain = null
                        LocalInbox.clearRecords(service)
                        service.status("已清空本机历史和待发送内容")
                    })
                }
                true
            } catch (_: RejectedExecutionException) { false }
        }
    }

    private data class Connection(val endpoint: String, val deviceId: String, val token: String,
        val encodedKey: String, val key: ByteArray, val identity: AndroidIdentity.Identity)
    private val prefs by lazy { SecurePrefs.get(this) }
    private val stopped = AtomicBoolean(false)
    private val worker = ScheduledThreadPoolExecutor(1) { task -> Thread(task, "ClipMesh-IO").apply { isDaemon = true } }.apply {
        removeOnCancelPolicy = true
        setKeepAliveTime(30, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
    }
    private val clientLazy = lazy { OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build() }
    @Volatile private var socket: WebSocket? = null
    private var connection: Connection? = null
    private var queue: ClipQueue? = null
    private var cloud: CloudLink? = null
    private var secureLan: SecureSessions? = null
    private var secureTrust: PeerTrust? = null
    private val wireDrain = AtomicBoolean(false)
    private var generation = 0
    private var ready = false
    private var retrySeconds = 2L
    private var openedAt = 0L
    private var reconnect: ScheduledFuture<*>? = null
    private var drain: ScheduledFuture<*>? = null
    private val seen = LinkedHashSet<String>()
    private val autoGate = AutoSendGate()
    private val backgroundState = BackgroundSendState()
    private var background: BackgroundClipboard? = null
    private var adbLink: AdbClipboardLink? = null
    private val main = Handler(Looper.getMainLooper())
    private val clipManager by lazy { getSystemService(ClipboardManager::class.java) }
    private val clipboardChanged = ClipboardManager.OnPrimaryClipChangedListener { captureAutomatically() }
    private val permissionChanged = rikka.shizuku.Shizuku.OnRequestPermissionResultListener { _, _ ->
        main.post { restartBackground() }
    }

    private var screenEpoch=0
    private fun resumeAfterSystemUnlock(epoch: Int,attempt: Int=0){
        if(epoch!=screenEpoch||stopped.get())return
        val keyguard=getSystemService(KeyguardManager::class.java)
        if(!keyguard.isDeviceLocked&&!keyguard.isKeyguardLocked&&getSystemService(PowerManager::class.java).isInteractive){
            DeviceSecurity.screenSuspended=false
            if(prefs.getBoolean("sync_enabled",false))startService(Intent(this,SyncService::class.java).setAction(ACTION_RESTORE))
        }else if(attempt<20){main.postDelayed({resumeAfterSystemUnlock(epoch,attempt+1)},250)}
    }
    private val screenEvents=object: BroadcastReceiver(){
        override fun onReceive(context: Context,intent: Intent){
            if(intent.action==Intent.ACTION_SCREEN_OFF){
                screenEpoch++
                DeviceSecurity.screenSuspended=true
                socket?.cancel()
                cloud?.suspendImmediately()
                dispatch { pauseForLock() }
            }else if(intent.action==Intent.ACTION_USER_PRESENT || intent.action==Intent.ACTION_SCREEN_ON){
                // USER_PRESENT may race the keyguard's final state update. Confirm it with a bounded, event-triggered retry.
                resumeAfterSystemUnlock(screenEpoch)
            }
        }
    }

    private fun unlocked(): Boolean = LegalGate.hasLocal(this) && !DeviceSecurity.locked(this)
    private fun pauseForLock(){
        generation++;ready=false;socket?.cancel();socket=null
        reconnect?.cancel(false);reconnect=null;drain?.cancel(false);drain=null
        secureLan?.close();secureLan=null;cloud?.close();cloud=null
        connection?.key?.fill(0);connection=null;queue=null
        main.post {background?.close();background=null;adbLink?.close();adbLink=null}
        LocalInbox.release();SecureStorage.forget(this)
        status("设备已锁屏，已暂停解密和同步；解锁后重新建立安全会话")
    }

    override fun onCreate() {
        super.onCreate(); isRunning = true
        DeviceSecurity.screenSuspended=!getSystemService(PowerManager::class.java).isInteractive
        ContextCompat.registerReceiver(this,screenEvents,IntentFilter().apply {addAction(Intent.ACTION_SCREEN_OFF);addAction(Intent.ACTION_SCREEN_ON);addAction(Intent.ACTION_USER_PRESENT)},ContextCompat.RECEIVER_NOT_EXPORTED)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("sync", "ClipMesh 同步", NotificationManager.IMPORTANCE_LOW))
        startForeground(7, notification("正在准备同步"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if(!LegalGate.hasLocal(this)){current=this;return}
        clipManager.addPrimaryClipChangedListener(clipboardChanged)
        rikka.shizuku.Shizuku.addRequestPermissionResultListener(permissionChanged)
        if (unlocked() && prefs.getBoolean("sync_enabled", false)) restartBackground()
        publishBackgroundState(backgroundState.summary())
        current = this
    }

    private fun prepareAdb(port: Int, nonce: String) {
        if(!unlocked())return
        try {
            require(port in 49152..65535)
            AdbBridgeAuth.secret(nonce)
            adbLink?.close(); adbLink = null
            adbLink = AdbClipboardLink(port, nonce, { kind, mime, payload ->
                if (fixtureSink==null && !stopped.get() && unlocked()) runCatching { worker.submit {
                    if (!unlocked() || !prefs.getBoolean("sync_enabled", false)) return@submit
                    val fingerprint = AutoSendGate.fingerprintBytes(kind, payload)
                    if (autoGate.shouldSend(fingerprint)) {
                        val local = queue ?: LocalInbox.open(this).also { queue = it }
                        val captured = payload.inputStream().use { local.enqueue(it, kind, mime) }
                        LocalInbox.rememberSent(this, local, captured)
                        autoGate.accepted(fingerprint)
                        status("剪贴板已通过电脑授权加入发送队列")
                        if (ready) flushPending()
                    }
                }.get() }
            }, { available, value -> publishBackgroundState(backgroundState.adb(available, value)) })
            publishBackgroundState(backgroundState.adb(false, "电脑授权接收端已准备，等待认证桥接"))
            adbLink?.start()
        } catch (_: Exception) { publishBackgroundState(backgroundState.adb(false, "电脑授权桥接未能启动，请在电脑重新启用")) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if(!LegalGate.hasLocal(this)){stopSelf();return START_NOT_STICKY}
        if (intent?.action == ACTION_STOP) {
            prefs.edit().putBoolean("sync_enabled", false).putBoolean("auto_connect", false).putString("sync_status", "已停止同步").apply()
            stopSelf(); return START_NOT_STICKY
        }
        if ((intent == null || intent.action == ACTION_RESTORE) && !prefs.getBoolean("sync_enabled", false)) {
            stopSelf(); return START_NOT_STICKY
        }
        if (prefs.getBoolean("sync_enabled", false)) SyncStartup.markActive(this)
        // Reaffirm foreground status for every startForegroundService request, including
        // repeated launches delivered to an already-running service.
        startForeground(7, notification("同步服务运行中"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (!unlocked()) { status("设备已锁屏，已暂停解密和同步"); return restartMode() }
        if (intent?.action == ACTION_PREPARE_ADB) {
            val port = intent.getIntExtra(EXTRA_ADB_PORT, 0)
            val nonce = intent.getStringExtra(EXTRA_ADB_NONCE) ?: ""
            intent.removeExtra(EXTRA_ADB_NONCE)
            prepareAdb(port, nonce)
            return restartMode()
        }
        val action = intent?.action
        if (action == "com.clipmesh.android.CAPTURE") { captureAutomatically(); return restartMode() }
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)
        val uri = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") intent?.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        dispatch {
            if(!unlocked()){pauseForLock();return@dispatch}
            try {
                val local = queue ?: LocalInbox.open(this).also { queue = it }
                if (action == ACTION_SHARE) {
                    LocalInbox.append(this, local, text, uri)
                    status("已保存待发送内容（${local.pending().size} 项）")
                }
                if (action == ACTION_CONNECT) {
                    prefs.edit().putBoolean("sync_enabled", true).apply()
                    main.post { restartBackground() }
                }
                val config = readConnection()
                if (config == null) {
                    status("未配置连接；待发送内容保留在本机。请打开 ClipMesh 配置后连接")
                    stopSelf(startId)
                } else {
                    val active = connection
                    if (active == null || active.endpoint != config.endpoint || active.deviceId != config.deviceId ||
                        active.token != config.token || active.encodedKey != config.encodedKey || action == ACTION_CONNECT) {
                        connection = config; connect()
                        if (cloud == null) cloud = CloudLink(this, { clip ->
                            unlocked() && acceptSecure(clip)
                        }, { id -> dispatch { if(unlocked()){queue?.remove(id);flushPending()} } }, { dispatch {if(unlocked())flushPending()} },
                            { action -> if(!stopped.get()&&unlocked())runCatching {worker.submit{if(!stopped.get()&&unlocked())action()}.get()} }, {unlocked()&&!stopped.get()})

                    } else if (ready) flushPending()
                    else if (socket == null && reconnect == null) connect()
                }
            } catch (_: PayloadTooLarge) {
                status("内容过大：文本上限 5 MiB、分享图片上限 10 MiB；现有队列已保留")
                if (!prefs.getBoolean("sync_enabled", false)) stopSelf(startId)
            } catch (_: Exception) {
                status("无法读取或保存待发送内容，原数据已保留；请检查存储空间与分享权限")
                if (socket == null) stopSelf(startId)
            }
        }
        return restartMode()
    }

    private fun restartMode() = if (prefs.getBoolean("sync_enabled", false)) START_STICKY else START_NOT_STICKY

    private fun restartBackground() {
        if(!unlocked())return
        if (stopped.get() || !prefs.getBoolean("sync_enabled", false)) return
        // onCreate and ACTION_CONNECT both reach here on first connection. Destroying
        // a just-bound user service races Shizuku's asynchronous bind/start callbacks.
        background?.let { it.refresh(); return }
        background = BackgroundClipboard(this, { captureAutomatically() }, { available, value ->
            publishBackgroundState(backgroundState.shizuku(available, value))
        }).also { it.start() }
    }

    private fun publishBackgroundState(value: String) {
        if (stopped.get()) return
        prefs.edit().putString("auto_status", value).apply()
        runCatching { getSystemService(NotificationManager::class.java).notify(7,
            notification(prefs.getString("sync_status", "同步服务运行中") ?: "同步服务运行中")) }
    }

    private fun captureAutomatically() = dispatch {
        if(fixtureSink!=null)return@dispatch
        if (!unlocked() || !prefs.getBoolean("sync_enabled", false)) return@dispatch
        if (adbLink?.connected == true) return@dispatch
        try {
            val bridge = background?.remote
            val clip = if (bridge != null) bridge.getClip() else clipManager.primaryClip
            if (clip == null || clip.itemCount == 0) return@dispatch
            val item = clip.getItemAt(0)
            if (clip.description.label?.toString() in listOf("ClipMesh", "ClipMesh image")) {
                val value = item.uri?.toString() ?: item.text?.toString() ?: return@dispatch
                autoGate.accepted(AutoSendGate.fingerprint(if (item.uri != null) "uri" else "text", value))
                return@dispatch
            }
            if (clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true) {
                status("已跳过系统标记的敏感剪贴板"); return@dispatch
            }
            val uri = item.uri
            val value = uri?.toString() ?: item.text?.toString() ?: return@dispatch
            if (uri == null && value.isEmpty()) return@dispatch
            val fingerprint = AutoSendGate.fingerprint(if (uri != null) "uri" else "text", value)
            if (!autoGate.shouldSend(fingerprint)) return@dispatch
            val local = queue ?: LocalInbox.open(this).also { queue = it }
            if (uri != null && bridge != null) {
                val mime = bridge.getMime(uri) ?: "image/png"
                if (!mime.startsWith("image/")) return@dispatch
                val descriptor = bridge.openImage(uri) ?: return@dispatch
                val captured = ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { local.enqueue(it, "image", mime) }
                LocalInbox.rememberSent(this, local, captured)
            } else LocalInbox.append(this, local, if (uri == null) value else null, uri)
            autoGate.accepted(fingerprint)
            status("剪贴板变化已自动加入发送队列")
            if (ready) flushPending()
        } catch (_: PayloadTooLarge) {
            status("剪贴板超过发送上限，未自动发送")
        } catch (_: Exception) {
            status("未能读取剪贴板，请检查后台授权和图片访问权限")
        }
    }

    private fun readConnection(): Connection? {
        if(!unlocked())return null
        val endpoint = prefs.getString("endpoint", "") ?: ""
        val id = prefs.getString("device_id", "") ?: ""
        val token = prefs.getString("token", "") ?: ""
        val encoded = prefs.getString(EXTRA_ENCRYPTION_KEY, "") ?: ""
        val key = runCatching { Base64.decode(encoded, Base64.DEFAULT) }.getOrNull()
        val uri = runCatching { Uri.parse(endpoint) }.getOrNull()
        if (uri?.scheme !in listOf("ws", "wss") || uri?.host.isNullOrBlank() || id.isBlank() || token.isBlank() || key?.size != 32) return null
        return Connection(endpoint, id, token, encoded, key, AndroidIdentity.keyPair(this))
    }

    private fun connect() {
        if(!unlocked()){pauseForLock();return}
        val config = connection ?: return
        val trust=secureTrust?:PeerTrust.get(filesDir).also {secureTrust=it}
        prefs.getString("peer_signing_public",null)?.takeIf{it.isNotBlank()}?.let{value->
            runCatching{java.util.Base64.getEncoder().encodeToString(java.util.Base64.getDecoder().decode(value))}.getOrNull()?.let{trust.trustedPublicKeys.add(it)}
        }
        secureLan?.close()
        secureLan=SecureSessions(filesDir,config.deviceId,config.key,config.identity.privateKey,"lan",trust,{acceptSecure(it)},active={unlocked()&&!stopped.get()}).also{secure->
            secure.wireAvailable={dispatch{flushSecureLan()}}
            secure.onReady={dispatch{flushPending()}}
            secure.onDelivered={id->dispatch{if(unlocked()){queue?.remove(id);flushPending()}}}
            secure.onStatus={status(it)}
        }
        val current = ++generation
        reconnect?.cancel(false); reconnect = null
        drain?.cancel(false); drain = null
        socket?.cancel(); socket = null; ready = false
        status("正在连接中继…")
        val publicKey = Base64.encodeToString(config.identity.publicKey.encoded, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val url = Request.Builder().url(config.endpoint).build().url.newBuilder()
            .setQueryParameter("device_id", config.deviceId).setQueryParameter("token", config.token)
            .setQueryParameter("signing_public_key", publicKey).build()
        socket = clientLazy.value.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = dispatch {
                if (current != generation) { webSocket.cancel(); return@dispatch }
                ready = true; openedAt = System.nanoTime()
                status("已连接中继，正在建立安全会话");secureLan?.announce();flushPending()
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > MobileLimits.WIRE_BYTES) { webSocket.close(1009, "message too large"); return }
                // Wait for one bounded worker task instead of accumulating entire images in a queue.
                if (!stopped.get() && unlocked()) runCatching { worker.submit { if (!stopped.get() && unlocked() && current == generation) secureLan?.receive(text) }.get() }
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) { webSocket.close(1003, "text envelopes required") }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = disconnected(current)
            override fun onFailure(webSocket: WebSocket, error: Throwable, response: Response?) = disconnected(current)
        })
    }

    private fun disconnected(current: Int) = dispatch {
        if(!unlocked()){pauseForLock();return@dispatch}
        if (current != generation) return@dispatch
        socket = null; ready = false
        drain?.cancel(false); drain = null
        if (!prefs.getBoolean("sync_enabled", false)) {
            status("当前离线，内容已保留；点击连接后补发"); stopSelf(); return@dispatch
        }
        if (openedAt != 0L && System.nanoTime() - openedAt > TimeUnit.SECONDS.toNanos(30)) retrySeconds = 2
        val delay = retrySeconds; retrySeconds = minOf(30, retrySeconds * 2)
        status("中继离线，${delay} 秒后重连")
        reconnect?.cancel(false)
        reconnect = worker.schedule({ reconnect = null; if (!stopped.get()) connect() }, delay, TimeUnit.SECONDS)
    }

    private fun flushPending() {
        if (stopped.get() || !unlocked()) return
        secureLan?.announce()
        val ws = socket
        val local = queue ?: return
        drain?.cancel(false); drain = null
        if (ready && ws != null && ws.queueSize() > 0) { scheduleDrain(); return }
        val config = connection ?: return
        val peerOnline = if (ready && ws != null) hasLocalPeer(config) else false
        val item = if (peerOnline) local.pending().firstOrNull() else local.pending().firstOrNull { it.createdAt >= prefs.getLong("cloud_since", Long.MAX_VALUE) }
        if (item == null) {
            status(if (local.pending().isNotEmpty()) "待发送内容留在本机，等待局域网接收端在线" else if(secureLan?.hasReadyPeers()==true)"安全会话已建立，待发送队列为空" else "中继已连接，等待独立安全会话")
            if (!prefs.getBoolean("sync_enabled", false)) stopSelf()
            return
        }
        try {
            val payload=local.read(item)
            try {
                if(!unlocked())return
                val queued=if(peerOnline)secureLan?.queue(item,payload)==true else cloud?.send(item,payload)==true
                if(!queued)status("等待对端升级至 0.6.0 并建立安全会话")
            }finally{payload.fill(0)}
            scheduleDrain()

        } catch (_: Exception) {
            status("待发送内容无法读取，原数据已保留；请检查存储空间"); stopSelf()
        }
    }

    private fun scheduleDrain() {
        drain = worker.schedule({ drain = null; if (!stopped.get()) flushPending() }, 1000, TimeUnit.MILLISECONDS)
    }

    private fun hasLocalPeer(config: Connection): Boolean = runCatching {
        val endpoint = Request.Builder().url(config.endpoint).build().url.newBuilder().scheme(if (config.endpoint.startsWith("wss:")) "https" else "http").encodedPath("/v1/presence").query(null).build()
        clientLazy.value.newBuilder().callTimeout(2, TimeUnit.SECONDS).build().newCall(Request.Builder().url(endpoint).header("Authorization", "Bearer ${config.token}").build()).execute().use { response ->
            if (!response.isSuccessful) false else { val ids = org.json.JSONArray(response.body?.string() ?: "[]"); (0 until ids.length()).any { ids.getString(it) != config.deviceId } }
        }
    }.getOrDefault(false)

    private fun flushSecureLan(){
        if(!unlocked()||stopped.get()||!ready)return
        val ws=socket?:return
        while(unlocked()&&!stopped.get()&&ready){
            if(ws.queueSize()>1024*1024){worker.schedule({flushSecureLan()},25,TimeUnit.MILLISECONDS);return}
            val raw=secureLan?.dequeue()?:return
            if(!ws.send(raw)){ws.cancel();return}
        }
    }
    private fun acceptSecure(item: SecureClip): Boolean {
        if(!unlocked()||stopped.get())return false
        if(item.id in seen)return true
        return try {
            if(!unlocked())return false
            val clipboard=getSystemService(ClipboardManager::class.java)
            val fixture=fixtureSink
            if(fixture!=null)fixture(item)
            else if(item.kind=="text")clipboard.setPrimaryClip(ClipData.newPlainText("ClipMesh",String(item.payload,Charsets.UTF_8)))
            else {
                val file=LocalInbox.imageFile(this,item.payload,item.mime)
                if(!unlocked())return false
                val uri=FileProvider.getUriForFile(this,"$packageName.fileprovider",file)
                clipboard.setPrimaryClip(ClipData.newUri(contentResolver,"ClipMesh image",uri))
            }
            if(!unlocked())return false
            val envelope=org.json.JSONObject().put("id",item.id).put("sourceDeviceId",item.source).put("createdAt",item.createdAt).put("kind",item.kind).put("mimeType",item.mime)
            LocalInbox.appendRemote(this,envelope,item.payload,item.mime)
            seen.add(item.id);while(seen.size>1024)seen.remove(seen.first())
            status("已通过独立安全会话接收${if(item.kind=="text")"文本" else "图片"}");true
        }catch(_: Exception){status("同步内容无法写入或保存，发送端待发送项保留");false}
    }

    private fun notification(message: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, SyncService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "sync").setContentTitle("ClipMesh").setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message + "\n" + backgroundState.summary()))
            .setSmallIcon(android.R.drawable.ic_menu_share).setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止同步", stop).build()).build()
    }

    private fun status(message: String) {
        prefs.edit().putString("sync_status", message).apply()
        if (!stopped.get()) runCatching { getSystemService(NotificationManager::class.java).notify(7, notification(message)) }
    }

    private fun dispatch(action: () -> Unit) {
        if (stopped.get()) return
        try { worker.execute { if (!stopped.get()) action() } } catch (_: RejectedExecutionException) { }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        prefs.edit().putBoolean("sync_enabled", false).putString("sync_status", "系统同步时限已到；打开应用后可重新连接").apply()
        stopSelf()
    }

    override fun onDestroy() {
        if (current === this) current = null
        stopped.set(true); isRunning = false
        DeviceSecurity.screenSuspended=false
        runCatching {unregisterReceiver(screenEvents)}
        secureLan?.close();secureLan=null;SecureStorage.forget(this)
        if(LegalGate.hasLocal(this))prefs.edit().putString("auto_status", "后台自动发送已停止").apply()
        clipManager.removePrimaryClipChangedListener(clipboardChanged)
        rikka.shizuku.Shizuku.removeRequestPermissionResultListener(permissionChanged)
        background?.close(); background = null
        adbLink?.close(); adbLink = null
        socket?.cancel(); socket = null
        cloud?.close(); cloud = null
        reconnect?.cancel(false); drain?.cancel(false)
        worker.shutdownNow().forEach { (it as? Future<*>)?.cancel(false) }
        if (clientLazy.isInitialized()) {
            clientLazy.value.connectionPool.evictAll()
            clientLazy.value.dispatcher.executorService.shutdownNow()
        }
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
