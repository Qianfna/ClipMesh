package com.clipmesh.android

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException

class AdbFrameCodecTest {
    private fun data(kind: String, mime: String, count: Int, payload: ByteArray = ByteArray(0)): DataInputStream {
        val result = ByteArrayOutputStream()
        DataOutputStream(result).apply { writeUTF(kind); writeUTF(mime); writeInt(count); write(payload) }
        return DataInputStream(ByteArrayInputStream(result.toByteArray()))
    }
    @Test fun utf8FrameRoundTrip() {
        val payload = "其他应用复制后自动发送 📋".toByteArray()
        val bytes = ByteArrayOutputStream()
        AdbFrameCodec.write(DataOutputStream(bytes), AdbClipFrame("text", "text/plain;charset=utf-8", payload))
        val actual = AdbFrameCodec.read(DataInputStream(ByteArrayInputStream(bytes.toByteArray())))
        assertArrayEquals(payload, actual.payload); assertEquals("text", actual.kind)
    }
    @Test fun oversizedAndNegativePayloadAreRejectedBeforeAllocation() {
        for (count in listOf(-1, 0, MobileLimits.TEXT_BYTES + 1, Int.MAX_VALUE)) {
            try { AdbFrameCodec.read(data("text", "text/plain", count)); fail("Invalid payload accepted") }
            catch (_: IllegalArgumentException) { }
        }
    }
    @Test fun incompletePayloadFailsWithoutSendingPartialContent() {
        try { AdbFrameCodec.read(data("image", "image/png", 5, byteArrayOf(1))); fail("Partial image accepted") }
        catch (_: EOFException) { }
    }
    @Test fun unsupportedKindsAndMimeAreRejected() {
        for ((kind, mime) in listOf("file" to "text/plain", "image" to "application/octet-stream", "text" to "image/png")) {
            try { AdbFrameCodec.read(data(kind, mime, 1, byteArrayOf(1))); fail("Unsupported frame accepted") }
            catch (_: IllegalArgumentException) { }
        }
    }
}
