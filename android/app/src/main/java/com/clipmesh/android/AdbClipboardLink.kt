package com.clipmesh.android

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/** Loopback-only endpoint, mutually authenticated with a one-launch ADB secret. */
internal class AdbClipboardLink(port: Int, secret: String,
    private val received: (String, String, ByteArray) -> Unit, private val status: (Boolean, String) -> Unit) : AutoCloseable {
    private val key = AdbBridgeAuth.secret(secret)
    private val server = ServerSocket().apply {
        require(port in 49152..65535)
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 4)
    }
    private val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "ClipMesh-AdbLink").apply { isDaemon = true } }
    @Volatile private var closed = false
    @Volatile private var peer: Socket? = null
    @Volatile private var candidate: Socket? = null
    @Volatile var connected = false
        private set

    fun start() { executor.execute {
        while (!closed) {
            try {
                val socket = server.accept(); candidate = socket
                socket.use {
                    it.soTimeout = 3000
                    val input = DataInputStream(it.getInputStream())
                    AdbBridgeAuth.server(input, DataOutputStream(it.getOutputStream()), key)
                    peer = socket; candidate = null
                    require(input.readUTF() == "clipmesh-clipboard-v1")
                    it.soTimeout = 0
                    connected = true
                    status(true, "后台自动发送：电脑授权监听已注册")
                    while (!closed) {
                        val frame = AdbFrameCodec.read(input)
                        // The receiver blocks until storage completes, so images cannot accumulate.
                        received(frame.kind, frame.mime, frame.payload)
                    }
                }
            } catch (_: Exception) {
                // Clear readiness before publishing the disconnect; foreground capture
                // must be able to resume immediately, including from a status callback.
                connected = false
                if (!closed) status(false, "电脑授权桥接已断开，请在电脑重新启用手机后台自动发送")
            } finally {
                connected = false
                runCatching { candidate?.close() }; candidate = null
                runCatching { peer?.close() }; peer = null
            }
        }
    } }
    override fun close() {
        closed = true; connected = false
        runCatching { candidate?.close() }; runCatching { peer?.close() }
        runCatching { server.close() }; executor.shutdownNow()
    }
}
