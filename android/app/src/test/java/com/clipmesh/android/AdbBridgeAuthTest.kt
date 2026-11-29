package com.clipmesh.android

import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AdbBridgeAuthTest {
    private val key = AdbBridgeAuth.secret("01".repeat(32))
    private fun exchange(clientKey: ByteArray, serverKey: ByteArray): Pair<Boolean, Boolean> {
        val executor = Executors.newSingleThreadExecutor()
        return ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val future = executor.submit<Boolean> {
                server.accept().use { socket ->
                    socket.soTimeout = 1500
                    runCatching {
                        AdbBridgeAuth.server(DataInputStream(socket.getInputStream()), DataOutputStream(socket.getOutputStream()), serverKey)
                    }.isSuccess
                }
            }
            try {
                val clientSuccess = Socket("127.0.0.1", server.localPort).use { socket ->
                    socket.soTimeout = 1500
                    runCatching {
                        AdbBridgeAuth.client(DataInputStream(socket.getInputStream()), DataOutputStream(socket.getOutputStream()), clientKey)
                    }.isSuccess
                }
                clientSuccess to future.get(3, TimeUnit.SECONDS)
            } finally { executor.shutdownNow() }
        }
    }
    @Test fun matchingSecretAuthenticatesBothPeers() {
        assertEquals(true to true, exchange(key, key))
    }
    @Test fun unrelatedAppCannotAuthenticateOrImpersonateReceiver() {
        assertEquals(false to false, exchange(AdbBridgeAuth.secret("02".repeat(32)), key))
    }
    @Test fun secretFromPreviousLaunchIsRejected() {
        assertEquals(false to false, exchange(key, AdbBridgeAuth.secret("03".repeat(32))))
    }
    @Test fun invalidSecretsAreRejected() {
        for (value in listOf("", "01".repeat(31), "01".repeat(33), "gg".repeat(32), "AB".repeat(32))) {
            try { AdbBridgeAuth.secret(value); fail("Invalid secret accepted") } catch (_: IllegalArgumentException) { }
        }
    }
    @Test fun protocolRejectsWrongVersionBeforeFrames() {
        val input = java.io.ByteArrayOutputStream().apply { DataOutputStream(this).writeUTF("other-protocol") }
        try {
            AdbBridgeAuth.server(DataInputStream(input.toByteArray().inputStream()), DataOutputStream(java.io.ByteArrayOutputStream()), key)
            fail("Wrong protocol accepted")
        } catch (_: IllegalArgumentException) { }
    }
}
