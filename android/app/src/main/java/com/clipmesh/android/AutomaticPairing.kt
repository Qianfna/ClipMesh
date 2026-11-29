package com.clipmesh.android

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal object AutomaticPairing {
    fun pair(address: String, name: String, verify: (String) -> Unit): QuickPairingData {
        val privateKey = X25519PrivateKeyParameters(SecureRandom())
        val ownPublic = privateKey.generatePublicKey().encoded
        val started = QuickPairing.post(address, "/auto/start", JSONObject().put("publicKey", Base64.getEncoder().encodeToString(ownPublic)).put("name", name))
        val session = started.getString("session")
        require(session.matches(Regex("[a-f0-9]{32}")))
        val serverPublic = Base64.getDecoder().decode(started.getString("publicKey"))
        require(serverPublic.size == 32)
        val shared = ByteArray(32)
        privateKey.generateSecret(X25519PublicKeyParameters(serverPublic, 0), shared, 0)
        val info = "clipmesh-auto-v1|$session".toByteArray(Charsets.UTF_8) + ownPublic + serverPublic
        val salt = MessageDigest.getInstance("SHA-256").digest(info)
        val key = ByteArray(32)
        HKDFBytesGenerator(SHA256Digest()).apply { init(HKDFParameters(shared, salt, info)); generateBytes(key, 0, key.size) }
        shared.fill(0)
        try {
            val check = MessageDigest.getInstance("SHA-256").digest(key + info)
            val number = ((check[0].toLong() and 255) shl 24) or ((check[1].toLong() and 255) shl 16) or
                ((check[2].toLong() and 255) shl 8) or (check[3].toLong() and 255)
            // Derive independently. Never display a verification number merely supplied by a peer.
            verify((number % 1000000).toString().padStart(6, '0'))
            val sealed = QuickPairing.post(address, "/auto/finish/$session", JSONObject(), readTimeout = 85000)
            val nonce = Base64.getDecoder().decode(sealed.getString("nonce"))
            val tag = Base64.getDecoder().decode(sealed.getString("tag"))
            val cipherText = Base64.getDecoder().decode(sealed.getString("ciphertext"))
            require(nonce.size == 12 && tag.size == 16 && cipherText.size <= 8192)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(session.toByteArray(Charsets.UTF_8))
            val plain = cipher.doFinal(cipherText + tag)
            try {
                val data = JSONObject(String(plain, Charsets.UTF_8))
                return QuickPairingData(data.getString("endpoint"), data.getString("deviceId"), data.getString("token"),
                    data.getString("encryptionKey"), data.optString("signingPublicKey"))
            } finally { plain.fill(0) }
        } finally { key.fill(0) }
    }
}
