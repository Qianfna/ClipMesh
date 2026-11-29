package com.clipmesh.android

import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** One-launch secret, provided by the user's ADB client and retained only in memory. */
internal object AdbBridgeAuth {
    private const val VERSION = "clipmesh-loopback-v1"
    fun secret(value: String): ByteArray {
        require(value.matches(Regex("[a-f0-9]{64}"))) { "Invalid bridge authorization" }
        return ByteArray(32) { value.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
    private fun proof(key: ByteArray, role: String, client: ByteArray, server: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            update((VERSION + ":" + role).toByteArray(Charsets.US_ASCII))
            update(client); doFinal(server)
        }
    private fun challenge() = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private fun read(input: DataInputStream) = ByteArray(32).also { input.readFully(it) }
    fun client(input: DataInputStream, output: DataOutputStream, key: ByteArray) {
        val client = challenge()
        output.writeUTF(VERSION); output.write(client); output.flush()
        val server = read(input)
        require(MessageDigest.isEqual(read(input), proof(key, "server", client, server))) { "Bridge authentication failed" }
        output.write(proof(key, "client", client, server)); output.flush()
        require(input.readUTF() == "authenticated") { "Bridge authentication failed" }
    }
    fun server(input: DataInputStream, output: DataOutputStream, key: ByteArray) {
        require(input.readUTF() == VERSION) { "Unsupported bridge protocol" }
        val client = read(input); val server = challenge()
        output.write(server); output.write(proof(key, "server", client, server)); output.flush()
        require(MessageDigest.isEqual(read(input), proof(key, "client", client, server))) { "Bridge authentication failed" }
        output.writeUTF("authenticated"); output.flush()
    }
}
