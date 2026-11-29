package com.clipmesh.android

import org.junit.Assert.*
import org.junit.Test

class AutoSendGateTest {
    @Test fun repeatedCallbacksDoNotResendAcceptedContent() {
        val gate = AutoSendGate(); val fingerprint = AutoSendGate.fingerprint("text", "example")
        assertTrue(gate.shouldSend(fingerprint)); gate.accepted(fingerprint)
        assertFalse(gate.shouldSend(fingerprint))
    }
    @Test fun failedQueueingCanBeRetried() {
        val gate = AutoSendGate(); val fingerprint = AutoSendGate.fingerprint("text", "retry")
        assertTrue(gate.shouldSend(fingerprint)); assertTrue(gate.shouldSend(fingerprint))
    }
    @Test fun foregroundAndAdbTextUseSameContentFingerprint() {
        val text = "跨应用自动发送"
        assertEquals(AutoSendGate.fingerprint("text", text), AutoSendGate.fingerprintBytes("text", text.toByteArray(Charsets.UTF_8)))
    }
    @Test fun remoteAndLocalMarksUseSameFingerprintAndDifferentKindsStayDistinct() {
        val gate = AutoSendGate(); val remote = AutoSendGate.fingerprint("text", "remote")
        gate.accepted(remote)
        assertFalse(gate.shouldSend(AutoSendGate.fingerprint("text", "remote")))
        assertTrue(gate.shouldSend(AutoSendGate.fingerprint("uri", "remote")))
        assertTrue(gate.shouldSend(AutoSendGate.fingerprint("text", "new")))
    }
}
