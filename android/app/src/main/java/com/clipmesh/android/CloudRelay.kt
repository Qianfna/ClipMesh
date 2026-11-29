package com.clipmesh.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class CloudRequestException(val statusCode: Int, path: String) : IllegalStateException(when (statusCode) {
    400 -> if (path == "register") "用户名需为3～64位字母或数字等，密码至少12位。" else "请检查填写的信息后重试。"
    401 -> if (path == "login") "用户名或密码不正确。" else if (path == "revoke") "密码不正确，请重试。" else "登录已失效，请重新登录。"
    403 -> if (path == "register") "邀请码无效或已过期，请联系管理员。" else "当前账号或设备无权执行此操作。"
    409 -> if (path == "register") "该用户名已被使用。" else "请先与原设备完成配对，再重新登录。"
    429 -> "操作过于频繁，请稍后再试。"
    else -> "暂时无法连接，请稍后重试。"
})

internal class CloudApi(private val context: Context) {
    companion object { const val DEFAULT_ENDPOINT = "https://8790-agq2kpbpx72tsqb5tojyvru52e.instabox.tech" }
    private val prefs = context.getSharedPreferences("clipmesh", Context.MODE_PRIVATE)
    val identity = AndroidIdentity.keyPair(context)
    val deviceId = AndroidIdentity.deviceId(context)
    val publicKey = Base64.getEncoder().encodeToString(identity.publicKey.encoded)
    val key: ByteArray get() = MessageDigest.getInstance("SHA-256").digest("clipmesh-cloud-v1".toByteArray() + Base64.getDecoder().decode(prefs.getString("encryption_key", "")!!).also { require(it.size == 32) })
    val keyTag: String get() = hex(MessageDigest.getInstance("SHA-256").digest(key))
    val endpoint: String get() = prefs.getString("cloud_endpoint", DEFAULT_ENDPOINT)!!
    val token: String? get() = runCatching { prefs.getString("cloud_token_sealed", null)?.let { sealed ->
        val bytes = Base64.getDecoder().decode(sealed); val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, tokenKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    } }.getOrNull()
    private val http = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
    fun close() { http.connectionPool.evictAll(); http.dispatcher.executorService.shutdown() }
    private fun tokenKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("clipmesh-cloud-token-v1", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("clipmesh-cloud-token-v1", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    private fun saveToken(value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, tokenKey())
        check(prefs.edit().putString("cloud_token_sealed", Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(value.toByteArray()))).commit())
    }
    fun validate(value: String): String { val uri = URI(value); require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.query == null && uri.fragment == null && uri.path in listOf("", "/")) { "云端地址必须是 HTTPS 根地址" }; return value.trimEnd('/') }
    fun call(path: String, body: JSONObject? = null, root: String = endpoint, authenticated: Boolean = true): String {
        val request = Request.Builder().url(validate(root) + "/cloud/v1/" + path)
        if (authenticated) request.header("Authorization", "Bearer " + (token ?: error("请先登录云端")))
        val raw = body?.toString() ?: ""
        if (body != null) request.post(raw.toRequestBody("application/json".toMediaType()))
        if (authenticated) {
            val bodyHash = hex(MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()))
            val canonical = "clipmesh-cloud-request|${if (body == null) "GET" else "POST"}|/cloud/v1/$path|${token!!}|$bodyHash"
            request.header("X-ClipMesh-Proof", Base64.getEncoder().encodeToString(AndroidIdentity.sign(identity.privateKey, canonical.toByteArray())))
        }
        http.newCall(request.build()).execute().use { response -> val raw = response.body?.string() ?: "{}";
            if (authenticated && path == "devices" && response.code == 401) prefs.edit().remove("cloud_token_sealed").putString("cloud_status", "云端登录失效，请重新登录；局域网配对保留").apply()
            if (!response.isSuccessful) throw CloudRequestException(response.code, path); return raw }
    }
    fun register(root: String, username: String, password: String, invite: String) { call("register", JSONObject().put("username", username).put("password", password).put("invite", invite), root, false) }
    fun login(root: String, username: String, password: String) {
        val normalized = username.trim().lowercase(java.util.Locale.ROOT); val time = System.currentTimeMillis() / 1000
        val proof = Base64.getEncoder().encodeToString(AndroidIdentity.sign(identity.privateKey, "clipmesh-cloud-login|$normalized|$deviceId|$publicKey|$keyTag|$time".toByteArray()))
        val result = JSONObject(call("login", JSONObject().put("username", username).put("password", password).put("deviceId", deviceId)
            .put("name", android.os.Build.MODEL).put("publicKey", publicKey).put("keyTag", keyTag).put("time", time).put("proof", proof), root, false))
        val since = if (prefs.getString("cloud_username", "") == username && token != null) prefs.getLong("cloud_since", System.currentTimeMillis()) else System.currentTimeMillis()
        saveToken(result.getString("token")); check(prefs.edit().putString("cloud_endpoint", validate(root)).putString("cloud_username", username).putLong("cloud_since", since).commit())
    }
    fun devices(): JSONArray = JSONArray(call("devices"))
    fun logout() { call("logout", JSONObject()); prefs.edit().remove("cloud_token_sealed").apply() }
    fun fingerprint(value: String = publicKey): String = hex(MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(value))).take(12).uppercase()
    private fun hex(value: ByteArray) = value.joinToString("") { "%02x".format(it.toInt() and 255) }
}

// Owns one cloud socket. All payload retry storage belongs to ClipQueue on the
// sending phone. There is at most one in-flight item per connection.
internal class CloudLink(context: Context, private val receive: (String, ByteArray) -> Boolean,
    private val sent: (String) -> Unit, private val tick: () -> Unit) : AutoCloseable {
    private val api = CloudApi(context)
    private val prefs = context.getSharedPreferences("clipmesh", Context.MODE_PRIVATE)
    private val executor = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "ClipMesh-Cloud").apply { isDaemon = true } }
    private val http = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).build()
    @Volatile private var socket: WebSocket? = null
    @Volatile var connected = false; private set
    @Volatile private var stopped = false
    private var activeToken: String? = null
    private var connecting = false
    @Volatile private var generation = 0
    private var inFlight: String? = null
    private var sentAt = 0L
    init { executor.scheduleWithFixedDelay({ runCatching { connectIfNeeded(); tick() }.onFailure { status("云端离线或登录失效；内容留在本机") } }, 0, 5, TimeUnit.SECONDS) }
    private fun status(value: String) { prefs.edit().putString("cloud_status", value).apply() }
    private fun connectIfNeeded() {
        if (stopped) return
        val token = api.token
        if (token != activeToken) { socket?.cancel(); socket = null; connected = false; connecting = false; activeToken = token; synchronized(this) { inFlight = null } }
        if (token == null) { status("云端未登录，局域网配对可继续使用"); return }
        if (connected || connecting) return
        val devices = api.devices(); var approved = false
        for (i in 0 until devices.length()) devices.getJSONObject(i).let { if (it.getString("deviceId") == api.deviceId) approved = it.getBoolean("approved") }
        if (!approved) { status("等待原设备批准连接"); return }
        val url = api.validate(api.endpoint).replaceFirst("https://", "wss://") + "/cloud/v1/connect"
        val proof = Base64.getEncoder().encodeToString(AndroidIdentity.sign(api.identity.privateKey, ("clipmesh-cloud-connect|" + token).toByteArray()))
        connecting = true
        val current = ++generation
        socket = http.newWebSocket(Request.Builder().url(url).header("Authorization", "Bearer $token").header("X-ClipMesh-Proof", proof).build(), object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) { if (stopped || activeToken != token || current != generation) { ws.cancel(); return }; connected = true; connecting = false; status("云端已连接（端到端加密）"); tick() }
            override fun onMessage(ws: WebSocket, raw: String) {
                if (stopped || activeToken != token || current != generation) return
                if (raw.length > MobileLimits.WIRE_BYTES) { ws.close(1009, "too large"); return }
                runCatching {
                    val item = JSONObject(raw)
                    if (item.getString("type") == "delivery") {
                        val id = item.getString("id")
                        val matched = synchronized(this@CloudLink) { val same = inFlight == id; if (same) inFlight = null; same }
                        if (matched && item.getInt("targets") > 0 && item.getInt("targets") == item.getInt("delivered")) sent(id)
                    } else if (item.getString("type") == "clip") {
                        val devices = api.devices(); var publicKey: String? = null
                        for (i in 0 until devices.length()) devices.getJSONObject(i).let { if (it.getString("deviceId") == item.getString("sourceDeviceId") && it.getBoolean("approved") && it.getString("keyTag") == api.keyTag) publicKey = it.getString("publicKey") }
                        val canonical = "clip|${item.getString("id")}|${item.getString("sourceDeviceId")}|${item.getLong("createdAt")}|${item.getString("orderKey")}|${item.getString("kind")}|${item.getString("mimeType")}|${item.getString("nonce")}|${item.getString("ciphertext")}"
                        val signer = Ed25519Signer(); signer.init(false, Ed25519PublicKeyParameters(Base64.getDecoder().decode(publicKey ?: return), 0))
                        val signed = canonical.toByteArray(); signer.update(signed, 0, signed.size)
                        if (signer.verifySignature(Base64.getDecoder().decode(item.getString("signature"))) && receive(raw, api.key)) {
                            val canonicalReceipt = "clipmesh-cloud-received|${item.getString("id")}|${item.getString("sourceDeviceId")}|${api.deviceId}"
                            ws.send(JSONObject().put("type", "received").put("id", item.getString("id")).put("sourceDeviceId", item.getString("sourceDeviceId"))
                                .put("signature", Base64.getEncoder().encodeToString(AndroidIdentity.sign(api.identity.privateKey, canonicalReceipt.toByteArray()))).toString())
                        }
                    }
                }
            }
            override fun onClosed(ws: WebSocket, code: Int, reason: String) { if (current == generation) disconnected(token) }
            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) { if (current == generation) disconnected(token) }
        })
    }
    private fun disconnected(token: String) { if (activeToken != token) return; connected = false; connecting = false; socket = null; synchronized(this) { inFlight = null }; status("云端离线或登录失效；内容留在本机") }
    @Synchronized fun send(item: PendingClip, payload: ByteArray): Boolean {
        if (!connected || stopped || item.createdAt < prefs.getLong("cloud_since", Long.MAX_VALUE)) return false
        if (inFlight != null && System.nanoTime() - sentAt < TimeUnit.SECONDS.toNanos(15)) return true
        inFlight = item.id; sentAt = System.nanoTime()
        val raw = EnvelopeCodec.seal(api.deviceId, api.key, api.identity.privateKey, item, payload)
        if (socket?.send(raw) != true) { inFlight = null; return false }; return true
    }
    override fun close() { stopped = true; connected = false; socket?.cancel(); executor.shutdownNow(); api.close(); http.connectionPool.evictAll(); http.dispatcher.executorService.shutdown() }
}
