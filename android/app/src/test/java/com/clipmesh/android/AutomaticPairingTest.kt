package com.clipmesh.android

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class AutomaticPairingTest {
    @Test fun windowsToKotlinAutomaticApprovalInteroperability() {
        val address = System.getenv("CLIPMESH_AUTO_PAIR_TEST_URL")
        assumeTrue("Requires loopback Windows automatic pairing fixture", !address.isNullOrBlank())
        var verification: String? = null
        val payload = AutomaticPairing.pair(address!!, "Android test") { verification = it }
        assertTrue(verification?.matches(Regex("[0-9]{6}")) == true)
        assertEquals("desktop-test", payload.deviceId)
        assertEquals("local-test-connection-token", payload.token)
        assertEquals("ws://127.0.0.1:19876/v1/connect", payload.endpoint)
    }
}
