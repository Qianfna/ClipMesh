package com.clipmesh.android

import org.bouncycastle.crypto.agreement.jpake.JPAKEParticipant
import org.bouncycastle.crypto.agreement.jpake.JPAKEPrimeOrderGroups
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class QuickPairingTest {
    @Test fun wireRoundTripPreservesAuthenticatedExchange() {
        val phone = JPAKEParticipant("phone-test", "246810".toCharArray(), JPAKEPrimeOrderGroups.NIST_3072)
        val desktop = JPAKEParticipant("desktop-test", "246810".toCharArray(), JPAKEPrimeOrderGroups.NIST_3072)
        val p1 = phone.createRound1PayloadToSend(); val d1 = desktop.createRound1PayloadToSend()
        phone.validateRound1PayloadReceived(QuickPairing.decodeRound1(QuickPairing.encode(d1)))
        desktop.validateRound1PayloadReceived(QuickPairing.decodeRound1(QuickPairing.encode(p1)))
        val p2 = phone.createRound2PayloadToSend(); val d2 = desktop.createRound2PayloadToSend()
        phone.validateRound2PayloadReceived(QuickPairing.decodeRound2(QuickPairing.encode(d2)))
        desktop.validateRound2PayloadReceived(QuickPairing.decodeRound2(QuickPairing.encode(p2)))
        val pk = phone.calculateKeyingMaterial(); val dk = desktop.calculateKeyingMaterial()
        val p3 = phone.createRound3PayloadToSend(pk); val d3 = desktop.createRound3PayloadToSend(dk)
        phone.validateRound3PayloadReceived(QuickPairing.decodeRound3(JSONObject().put("id", d3.participantId).put("tag", d3.macTag.toString(16))), pk)
        desktop.validateRound3PayloadReceived(QuickPairing.decodeRound3(JSONObject().put("id", p3.participantId).put("tag", p3.macTag.toString(16))), dk)
        assertEquals(pk, dk)
    }

    @Test fun wireDecoderRejectsOversizeAndInvalidProof() {
        val bad = JSONObject().put("id", "phone-test").put("x1", "a".repeat(10000)).put("x2", "1")
            .put("proof1", JSONArray(listOf("1", "2"))).put("proof2", JSONArray(listOf("1", "2")))
        try { QuickPairing.decodeRound1(bad); fail("Oversized proof accepted") } catch (_: IllegalArgumentException) { }
        bad.put("x1", "1").put("proof1", JSONArray(listOf("1")))
        try { QuickPairing.decodeRound1(bad); fail("Invalid proof shape accepted") } catch (_: IllegalArgumentException) { }
    }

    @Test fun shortCodeValidationRunsBeforeNetwork() {
        for (code in listOf("", "12345", "1234567", "abcdef")) {
            try { QuickPairing.pair("http://127.0.0.1:1", code); fail("Invalid code accepted") }
            catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun actualWindowsToKotlinPairingInteroperability() {
        val address = System.getenv("CLIPMESH_PAIR_TEST_URL")
        assumeTrue("Requires loopback Windows pairing fixture", !address.isNullOrBlank())
        val result = QuickPairing.pair(address!!, "246810")
        assertEquals("desktop-test", result.deviceId)
        assertEquals("local-test-connection-token", result.token)
        assertEquals("ws://127.0.0.1:19876/v1/connect", result.endpoint)
    }
}
