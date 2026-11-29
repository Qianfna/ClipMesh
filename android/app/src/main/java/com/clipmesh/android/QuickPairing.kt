package com.clipmesh.android

import org.bouncycastle.crypto.agreement.jpake.JPAKEParticipant
import org.bouncycastle.crypto.agreement.jpake.JPAKEPrimeOrderGroups
import org.bouncycastle.crypto.agreement.jpake.JPAKERound1Payload
import org.bouncycastle.crypto.agreement.jpake.JPAKERound2Payload
import org.bouncycastle.crypto.agreement.jpake.JPAKERound3Payload
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal data class QuickPairingData(val endpoint: String, val deviceId: String, val token: String,
    val encryptionKey: String, val signingPublicKey: String?)

internal class PairingResponseException(val code: Int) : IOException("Pairing request rejected")
internal object PairingFeedback {
    fun failure(error: Exception): String = when(error) {
        is java.net.SocketTimeoutException -> "配对等待超时。请在电脑查看批准窗口，再点“查找电脑”重试。"
        is java.net.ConnectException, is java.net.NoRouteToHostException, is java.net.UnknownHostException ->
            "无法连接电脑。两端接入同一局域网；访客 Wi-Fi、热点隔离或电脑防火墙可能阻断。可重新查找，或改用已配置的云端。"
        is PairingResponseException -> when(error.code) {
            429 -> "配对尝试过多。请稍后在电脑重新开启“连接手机”。"
            403, 404, 409, 410 -> "配对码已失效、输入不一致或电脑未批准。请在电脑重新开启“连接手机”后重试。"
            else -> "电脑未完成配对。请在电脑重新开启“连接手机”，核对代码后批准。"
        }
        else -> "配对校验未完成。请在电脑重新开启“连接手机”，核对代码后重试。"
    } + " 原配对、账号和待发送内容均保留。"
}

internal object QuickPairing {
    fun pair(address: String, code: String): QuickPairingData {
        require(code.length == 6 && code.all { it in '0'..'9' }) { "请输入电脑显示的 6 位配对码" }
        val participant = JPAKEParticipant("phone-" + UUID.randomUUID().toString(), code.toCharArray(), JPAKEPrimeOrderGroups.NIST_3072)
        val round1 = participant.createRound1PayloadToSend()
        val started = post(address, "/pair/start", encode(round1))
        val session = started.getString("session")
        require(session.matches(Regex("[a-f0-9]{32}")))
        participant.validateRound1PayloadReceived(decodeRound1(started.getJSONObject("round")))
        val round2 = participant.createRound2PayloadToSend()
        val middle = post(address, "/pair/round2/$session", encode(round2))
        participant.validateRound2PayloadReceived(decodeRound2(middle.getJSONObject("round")))
        val material = participant.calculateKeyingMaterial()
        val confirmation = participant.createRound3PayloadToSend(material)
        participant.validateRound3PayloadReceived(decodeRound3(middle.getJSONObject("confirmation")), material)
        val sealed = post(address, "/pair/finish/$session", JSONObject().put("id", confirmation.participantId).put("tag", confirmation.macTag.toString(16)))
        return open(sealed, material, session)
    }

    fun open(sealed: JSONObject, material: BigInteger, session: String): QuickPairingData {
        val decoder = Base64.getDecoder()
        val salt = decoder.decode(sealed.getString("salt")); val nonce = decoder.decode(sealed.getString("nonce"))
        val tag = decoder.decode(sealed.getString("tag")); val ciphertext = decoder.decode(sealed.getString("ciphertext"))
        require(salt.size == 32 && nonce.size == 12 && tag.size == 16 && ciphertext.size <= 8192)
        val signedMaterial = material.toByteArray()
        val unsignedMaterial = if (signedMaterial.size > 1 && signedMaterial[0] == 0.toByte()) signedMaterial.copyOfRange(1, signedMaterial.size) else signedMaterial
        val key = ByteArray(32)
        HKDFBytesGenerator(SHA256Digest()).apply {
            init(HKDFParameters(unsignedMaterial, salt, "clipmesh-pair-v1|$session".toByteArray(Charsets.UTF_8)))
            generateBytes(key, 0, key.size)
        }
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            cipher.updateAAD(session.toByteArray(Charsets.UTF_8))
            val plain = cipher.doFinal(ciphertext + tag)
            try {
                val payload = JSONObject(String(plain, Charsets.UTF_8))
                return QuickPairingData(payload.getString("endpoint"), payload.getString("deviceId"), payload.getString("token"),
                    payload.getString("encryptionKey"), payload.optString("signingPublicKey"))
            } finally { plain.fill(0) }
        } finally { key.fill(0); unsignedMaterial.fill(0) }
    }

    internal fun post(address: String, path: String, body: JSONObject, readTimeout: Int = 8000): JSONObject {
        val base = URL(address)
        require(base.protocol == "http" && base.userInfo == null && base.query == null && base.ref == null)
        val connection = URL(address.trimEnd('/') + path).openConnection() as HttpURLConnection
        connection.connectTimeout = 5000; connection.readTimeout = readTimeout
        connection.instanceFollowRedirects = false
        connection.requestMethod = "POST"; connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        connection.setFixedLengthStreamingMode(bytes.size)
        try {
            connection.outputStream.use { it.write(bytes) }
            if (connection.responseCode != 200) throw PairingResponseException(connection.responseCode)
            val response = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream(); val buffer = ByteArray(2048)
                while (output.size() <= 16384) {
                    val count = input.read(buffer, 0, minOf(buffer.size, 16385 - output.size()))
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            if (response.size > 16384) throw IOException("配对响应超过容量限制")
            return JSONObject(String(response, Charsets.UTF_8))
        } finally { connection.disconnect() }
    }

    fun encode(p: JPAKERound1Payload): JSONObject = JSONObject().put("id", p.participantId)
        .put("x1", p.gx1.toString(16)).put("x2", p.gx2.toString(16))
        .put("proof1", JSONArray(p.knowledgeProofForX1.map { it.toString(16) }))
        .put("proof2", JSONArray(p.knowledgeProofForX2.map { it.toString(16) }))
    fun encode(p: JPAKERound2Payload): JSONObject = JSONObject().put("id", p.participantId).put("value", p.a.toString(16))
        .put("proof", JSONArray(p.knowledgeProofForX2s.map { it.toString(16) }))
    private fun id(p: JSONObject): String = p.getString("id").also { require(it.matches(Regex("[A-Za-z0-9-]{1,96}"))) }
    private fun number(value: String, signed: Boolean = false): BigInteger {
        require(value.length in 1..780)
        require((if (signed) value.removePrefix("-") else value).matches(Regex("[a-fA-F0-9]+")))
        return BigInteger(value, 16)
    }
    private fun proof(array: JSONArray): Array<BigInteger> {
        require(array.length() == 2)
        return Array(2) { number(array.getString(it)) }
    }
    fun decodeRound1(p: JSONObject) = JPAKERound1Payload(id(p), number(p.getString("x1")), number(p.getString("x2")), proof(p.getJSONArray("proof1")), proof(p.getJSONArray("proof2")))
    fun decodeRound2(p: JSONObject) = JPAKERound2Payload(id(p), number(p.getString("value")), proof(p.getJSONArray("proof")))
    fun decodeRound3(p: JSONObject) = JPAKERound3Payload(id(p), number(p.getString("tag"), signed = true))
}
