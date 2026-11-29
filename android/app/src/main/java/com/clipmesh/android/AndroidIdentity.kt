package com.clipmesh.android

import android.content.Context
import android.util.Base64
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import java.security.SecureRandom
import java.util.UUID

// Android's platform Ed25519 Signature starts at API 33. Use the small R8-retained
// BouncyCastle primitive path on every supported version, including Android 12.
internal object AndroidIdentity {
    data class Identity(val privateKey: Ed25519PrivateKeyParameters, val publicKey: Ed25519PublicKeyParameters)

    fun deviceId(context: Context): String {
        val prefs = context.getSharedPreferences("clipmesh", Context.MODE_PRIVATE)
        val existing = prefs.getString("device_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        prefs.edit().putString("device_id", created).apply()
        return created
    }

    fun keyPair(context: Context): Identity {
        val prefs = context.getSharedPreferences("clipmesh", Context.MODE_PRIVATE)
        val seed = prefs.getString("signing_seed_v2", null)
        val legacyPrivate = prefs.getString("signing_private", null)
        val privateKey = when {
            seed != null -> Ed25519PrivateKeyParameters(Base64.decode(seed, Base64.DEFAULT), 0)
            legacyPrivate != null -> {
                val info = PrivateKeyInfo.getInstance(Base64.decode(legacyPrivate, Base64.DEFAULT))
                require(info.privateKeyAlgorithm.algorithm.id == "1.3.101.112")
                Ed25519PrivateKeyParameters(ASN1OctetString.getInstance(info.parsePrivateKey()).octets, 0)
            }
            else -> Ed25519PrivateKeyParameters(SecureRandom())
        }
        if (seed == null) prefs.edit().putString("signing_seed_v2", Base64.encodeToString(privateKey.encoded, Base64.NO_WRAP)).apply()
        return Identity(privateKey, privateKey.generatePublicKey())
    }

    fun publicKeyValue(context: Context): String = Base64.encodeToString(keyPair(context).publicKey.encoded,
        Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    fun sign(privateKey: Ed25519PrivateKeyParameters, message: ByteArray): ByteArray = Ed25519Signer().run {
        init(true, privateKey); update(message, 0, message.size); generateSignature()
    }
}
