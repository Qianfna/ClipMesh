package com.clipmesh.android

import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.net.ServerSocket
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class AdbClipboardLinkTest {
    private val secret = "12".repeat(32)
    private fun availablePort(): Int = (49152..65535).first { port ->
        runCatching { ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).use { } }.isSuccess
    }

    @Test fun actualSocketDeliversContentAndPublishesDisconnectAfterClearingReadiness() {
        val ready = CountDownLatch(1)
        val delivered = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        val payload = AtomicReference<String>()
        val staleReadiness = AtomicBoolean(false)
        val port = availablePort()
        lateinit var link: AdbClipboardLink
        link = AdbClipboardLink(port, secret, { kind, mime, bytes ->
            assertEquals("text", kind); assertEquals("text/plain", mime)
            payload.set(String(bytes, Charsets.UTF_8)); delivered.countDown()
        }, { available, _ ->
            if (available) ready.countDown() else {
                staleReadiness.set(link.connected); disconnected.countDown()
            }
        })
        link.use {
            it.start()
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 3000
                val input = DataInputStream(socket.getInputStream())
                val output = DataOutputStream(socket.getOutputStream())
                AdbBridgeAuth.client(input, output, AdbBridgeAuth.secret(secret))
                output.writeUTF("clipmesh-clipboard-v1"); output.flush()
                assertTrue(ready.await(3, TimeUnit.SECONDS)); assertTrue(link.connected)
                AdbFrameCodec.write(output, AdbClipFrame("text", "text/plain", "synthetic clip".toByteArray()))
                assertTrue(delivered.await(3, TimeUnit.SECONDS)); assertEquals("synthetic clip", payload.get())
            }
            assertTrue(disconnected.await(3, TimeUnit.SECONDS))
            assertFalse(staleReadiness.get()); assertFalse(link.connected)
        }
    }

    @Test fun authenticatedSocketWithoutValidListenerRegistrationNeverReportsReady() {
        val announcedReady = AtomicBoolean(false)
        val rejected = CountDownLatch(1)
        val port = availablePort()
        AdbClipboardLink(port, secret, { _, _, _ -> fail("Unexpected clipboard frame") }, { available, _ ->
            if (available) announcedReady.set(true) else rejected.countDown()
        }).use { link ->
            link.start()
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 3000
                val output = DataOutputStream(socket.getOutputStream())
                AdbBridgeAuth.client(DataInputStream(socket.getInputStream()), output, AdbBridgeAuth.secret(secret))
                assertFalse(link.connected)
                output.writeUTF("not-a-registered-listener"); output.flush()
                assertTrue(rejected.await(3, TimeUnit.SECONDS))
                assertFalse(announcedReady.get()); assertFalse(link.connected)
            }
        }
    }
}
