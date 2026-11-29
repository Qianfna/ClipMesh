package com.clipmesh.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/** Launched by the user's computer via app_process with shell identity, never by the app. */
object AdbClipboardMain {
    private var phase = "arguments"
    @JvmStatic fun main(args: Array<String>) {
        try { run(args) } catch (error: Throwable) {
            var cause = error
            repeat(4) { cause = cause.cause ?: cause }
            // Only fixed stage/type metadata: never exception messages, keys or clipboard data.
            System.err.println("CLIPMESH_ERROR stage=$phase type=${cause.javaClass.name}")
            kotlin.system.exitProcess(1)
        }
    }
    private fun run(args: Array<String>) {
        require(args.size == 3)
        val userId = args[0].toInt().also { require(it >= 0) }
        val port = args[1].toInt().also { require(it in 49152..65535) }
        val key = AdbBridgeAuth.secret(args[2])
        phase = "system-context"
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
        val activityThread = Class.forName("android.app.ActivityThread")
        val thread = activityThread.getMethod("systemMain").invoke(null)
        val context = activityThread.getMethod("getSystemContext").invoke(thread) as Context
        phase = "loopback-connect"
        val socket = Socket()
        socket.connect(InetSocketAddress("127.0.0.1", port), 3000)
        socket.soTimeout = 3000
        val input = DataInputStream(socket.getInputStream())
        val output = DataOutputStream(socket.getOutputStream())
        phase = "authenticate"
        AdbBridgeAuth.client(input, output, key)
        socket.soTimeout = 0
        phase = "clipboard-listener"
        val bridge = ClipboardUserService(context)
        val handler = Handler(Looper.getMainLooper()!!)
        var busy = false
        var lastFingerprint: String? = null
        fun capture() {
            if (busy) return
            busy = true
            try {
                val clip = bridge.getClip() ?: return
                if (clip.itemCount == 0 || clip.description.label?.toString() in listOf("ClipMesh", "ClipMesh image") ||
                    clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true) return
                val item = clip.getItemAt(0)
                val kind: String; val mime: String; val bytes: ByteArray
                if (item.uri != null) {
                    kind = "image"; mime = bridge.getMime(item.uri) ?: "image/png"
                    if (!mime.startsWith("image/")) return
                    val descriptor = bridge.openImage(item.uri) ?: return
                    bytes = ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { bounded(it, MobileLimits.SHARE_IMAGE_BYTES) }
                } else {
                    kind = "text"; mime = "text/plain;charset=utf-8"
                    val text = item.text?.toString() ?: return
                    if (text.length > MobileLimits.TEXT_BYTES) return
                    bytes = text.toByteArray(Charsets.UTF_8)
                    if (bytes.size > MobileLimits.TEXT_BYTES) return
                }
                if (bytes.isEmpty()) return
                val fingerprint = AutoSendGate.fingerprintBytes(kind, bytes)
                if (lastFingerprint == fingerprint) return
                AdbFrameCodec.write(output, AdbClipFrame(kind, mime, bytes))
                lastFingerprint = fingerprint
            } catch (_: PayloadTooLarge) { /* Skip oversize images without killing the authorized listener. */ }
            catch (_: java.io.IOException) { kotlin.system.exitProcess(0) }
            catch (_: Exception) { /* No clipboard contents or credentials are written to logs. */ }
            finally { busy = false }
        }
        bridge.start(object : IClipboardCallback.Stub() { override fun onChanged() { handler.post { capture() } } }, userId)
        output.writeUTF("clipmesh-clipboard-v1"); output.flush()
        System.out.println("CLIPMESH_READY")
        // Endpoint closure ends the owned helper; no polling, wake lock, or startup registration.
        Thread({ try { input.read() } catch (_: Exception) { } finally {
            runCatching { bridge.stop() }; runCatching { socket.close() }; kotlin.system.exitProcess(0)
        } }, "ClipMesh-Owner").apply { isDaemon = true; start() }
        handler.post { capture() }; Looper.loop()
    }
    private fun bounded(input: InputStream, max: Int): ByteArray {
        val result = ByteArrayOutputStream(); val buffer = ByteArray(16384)
        while (true) {
            val count = input.read(buffer); if (count < 0) break
            if (result.size() + count > max) throw PayloadTooLarge()
            result.write(buffer, 0, count)
        }
        return result.toByteArray()
    }
}
