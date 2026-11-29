package com.clipmesh.android

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import java.util.UUID
import javax.crypto.AEADBadTagException

class EnvelopeCodecTest {
    @Test fun cloudDomainKeyKeepsRetriesEncryptedAndDistinctFromLan() {
        val cloudKey = java.security.MessageDigest.getInstance("SHA-256").digest("clipmesh-cloud-v1".toByteArray() + key)
        assertFalse(cloudKey.contentEquals(key))
        val (item, payload) = text("云端加密重试")
        val raw = EnvelopeCodec.seal("phone", cloudKey, signing, item, payload)
        assertArrayEquals(payload, EnvelopeCodec.open(raw, cloudKey, "desktop").payload)
        assertEquals(item.id, JSONObject(raw).getString("id"))
        try { EnvelopeCodec.open(raw, key, "desktop"); fail("LAN key decrypted cloud payload") } catch (_: AEADBadTagException) { }
    }
    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val key = ByteArray(32) { it.toByte() }
    private val signing = Ed25519PrivateKeyParameters(ByteArray(32) { (it + 32).toByte() }, 0)
    private fun text(value: String) = value.toByteArray(Charsets.UTF_8).let {
        PendingClip(UUID.randomUUID().toString(), 1700000000000, "text", "text/plain;charset=utf-8", it.size.toLong()) to it
    }

    @Test fun rfc8032EmptyMessageSignatureVector() {
        val seed = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
        val privateKey = Ed25519PrivateKeyParameters(seed, 0)
        assertArrayEquals(hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"), privateKey.generatePublicKey().encoded)
        val expected = hex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b")
        assertArrayEquals(expected, AndroidIdentity.sign(privateKey, ByteArray(0)))
    }

    @Test fun utf8PayloadAndCanonicalSignatureRoundTrip() {
        val (item, payload) = text("电脑与手机同步 📋")
        val raw = EnvelopeCodec.seal("phone", key, signing, item, payload)
        val opened = EnvelopeCodec.open(raw, key, "desktop")
        assertArrayEquals(payload, opened.payload)
        assertEquals(item.id, opened.id)
        val row = JSONObject(raw)
        val canonical = "clip|${item.id}|phone|${item.createdAt}|${row.getString("orderKey")}|text|${item.mimeType}|${row.getString("nonce")}|${row.getString("ciphertext")}"
        val bytes = canonical.toByteArray(Charsets.UTF_8)
        val verify = Ed25519Signer().apply { init(false, signing.generatePublicKey()); update(bytes, 0, bytes.size) }
        assertTrue(verify.verifySignature(Base64.getDecoder().decode(row.getString("signature"))))
    }

    @Test fun tamperedPayloadFailsAuthentication() {
        val (item, payload) = text("tamper check")
        val row = JSONObject(EnvelopeCodec.seal("phone", key, signing, item, payload))
        val sealed = Base64.getDecoder().decode(row.getString("ciphertext")); sealed[0] = (sealed[0].toInt() xor 1).toByte()
        row.put("ciphertext", Base64.getEncoder().encodeToString(sealed))
        try { EnvelopeCodec.open(row.toString(), key, "desktop"); fail("Tampered ciphertext accepted") }
        catch (_: AEADBadTagException) { }
    }

    @Test fun ownSourceAndUnsupportedKindAreRejected() {
        val (item, payload) = text("boundaries")
        val raw = EnvelopeCodec.seal("phone", key, signing, item, payload)
        try { EnvelopeCodec.open(raw, key, "phone"); fail("Own source accepted") } catch (_: IllegalArgumentException) { }
        val row = JSONObject(raw).put("kind", "file")
        try { EnvelopeCodec.open(row.toString(), key, "desktop"); fail("Unsupported kind accepted") } catch (_: IllegalArgumentException) { }
    }

    @Test fun stablePendingIdAndTimestampSurviveRetry() {
        val (item, payload) = text("retry")
        val first = JSONObject(EnvelopeCodec.seal("phone", key, signing, item, payload))
        val second = JSONObject(EnvelopeCodec.seal("phone", key, signing, item, payload))
        assertEquals(first.getString("id"), second.getString("id"))
        assertEquals(first.getString("orderKey"), second.getString("orderKey"))
        assertNotEquals(first.getString("nonce"), second.getString("nonce"))
    }
}
