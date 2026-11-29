package com.clipmesh.android

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal data class OpenedClip(val envelope: JSONObject, val id: String, val kind: String,
    val mimeType: String, val payload: ByteArray)

internal object EnvelopeCodec {
    private val encoder = Base64.getEncoder()
    private val decoder = Base64.getDecoder()
    private val random = SecureRandom()

    fun seal(deviceId: String, key: ByteArray, signingKey: Ed25519PrivateKeyParameters,
        item: PendingClip, payload: ByteArray): String {
        require(payload.size == item.bytes.toInt() && payload.size <= MobileLimits.outgoingLimit(item.kind))
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("ChaCha20-Poly1305")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce))
        val nonceText = encoder.encodeToString(nonce)
        val sealedText = encoder.encodeToString(cipher.doFinal(payload))
        val order = "${item.createdAt.toString().padStart(13, '0')}-$deviceId-${item.id.replace("-", "")}"
        val canonical = "clip|${item.id}|$deviceId|${item.createdAt}|$order|${item.kind}|${item.mimeType}|$nonceText|$sealedText"
        val signer = Ed25519Signer().apply { init(true, signingKey) }
        val signed = canonical.toByteArray(Charsets.UTF_8)
        signer.update(signed, 0, signed.size)
        return JSONObject().put("type", "clip").put("id", item.id).put("sourceDeviceId", deviceId)
            .put("createdAt", item.createdAt).put("orderKey", order).put("kind", item.kind).put("mimeType", item.mimeType)
            .put("nonce", nonceText).put("ciphertext", sealedText).put("signature", encoder.encodeToString(signer.generateSignature())).toString()
    }

    fun verify(raw: String,publicKey: String): Boolean = runCatching {
        val x=JSONObject(raw);val canonical="${x.getString("type")}|${x.getString("id")}|${x.getString("sourceDeviceId")}|${x.getLong("createdAt")}|${x.getString("orderKey")}|${x.getString("kind")}|${x.getString("mimeType")}|${x.getString("nonce")}|${x.getString("ciphertext")}"
        val verifier=Ed25519Signer();verifier.init(false,org.bouncycastle.crypto.params.Ed25519PublicKeyParameters(decoder.decode(publicKey),0));val data=canonical.toByteArray();verifier.update(data,0,data.size);verifier.verifySignature(decoder.decode(x.getString("signature")))
    }.getOrDefault(false)

    fun open(raw: String, key: ByteArray, ownDeviceId: String): OpenedClip {
        require(raw.length <= MobileLimits.WIRE_BYTES && key.size == 32)
        val envelope = JSONObject(raw)
        val id = envelope.getString("id")
        require(UUID.fromString(id).toString() == id && envelope.getString("type") == "clip" &&
            envelope.getString("sourceDeviceId") != ownDeviceId && envelope.getLong("createdAt") > 0)
        val kind = envelope.getString("kind")
        val limit = when (kind) { "text" -> MobileLimits.TEXT_BYTES; "image" -> MobileLimits.RECEIVED_IMAGE_BYTES; else -> throw IllegalArgumentException("Unsupported clip type") }
        val sealedText = envelope.getString("ciphertext")
        require(sealedText.length <= ((limit + 16 + 2) / 3) * 4)
        val nonce = decoder.decode(envelope.getString("nonce"))
        require(nonce.size == 12)
        val sealed = decoder.decode(sealedText)
        require(sealed.size in 16..(limit + 16))
        val cipher = Cipher.getInstance("ChaCha20-Poly1305")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "ChaCha20"), IvParameterSpec(nonce))
        val plain = cipher.doFinal(sealed)
        return OpenedClip(envelope, id, kind, envelope.getString("mimeType"), plain)
    }
}
