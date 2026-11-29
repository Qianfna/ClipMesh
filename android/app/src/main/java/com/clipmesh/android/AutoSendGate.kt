package com.clipmesh.android

import java.security.MessageDigest

internal class AutoSendGate {
    private var latest: String? = null
    @Synchronized fun shouldSend(fingerprint: String): Boolean = latest != fingerprint
    @Synchronized fun accepted(fingerprint: String) { latest = fingerprint }
    companion object {
        fun fingerprintBytes(kind: String, bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(kind.toByteArray(Charsets.UTF_8)); digest.update(0.toByte())
            return digest.digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        }
        fun fingerprint(kind: String, value: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(kind.toByteArray(Charsets.UTF_8)); digest.update(0.toByte())
            return digest.digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
}
