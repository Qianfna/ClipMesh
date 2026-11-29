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
    private val prefs = SecurePrefs.get(context)
    val identity = AndroidIdentity.keyPair(context)
    val deviceId = AndroidIdentity.deviceId(context)
    val publicKey = Base64.getEncoder().encodeToString(identity.publicKey.encoded)
    val key: ByteArray get() = MessageDigest.getInstance("SHA-256").digest("clipmesh-cloud-v1".toByteArray() + Base64.getDecoder().decode(prefs.getString("encryption_key", "")!!).also { require(it.size == 32) })
    val keyTag: String get() = hex(MessageDigest.getInstance("SHA-256").digest(key))
    val endpoint: String get() = prefs.getString("cloud_endpoint", DEFAULT_ENDPOINT)!!
    val token: String? get() = runCatching { check(LegalGate.hasLocal(context));DeviceSecurity.requireUnlocked(context); prefs.getString("cloud_token_sealed", null)?.let { sealed ->
        val bytes = Base64.getDecoder().decode(sealed); val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, tokenKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    } }.getOrNull()
    @Volatile private var apiClosed=false
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).callTimeout(20, TimeUnit.SECONDS).build()
    fun close() { apiClosed=true;http.dispatcher.cancelAll();http.connectionPool.evictAll(); http.dispatcher.executorService.shutdown() }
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
        check(!apiClosed){"账号窗口已关闭"}
        DeviceSecurity.requireUnlocked(context)
        check(path=="logout"||LegalGate.hasCloud(context,root)){"请先阅读并单独同意该云端的数据处理"}
        val request = Request.Builder().url(validate(root) + "/cloud/v1/" + path)
        if (authenticated) request.header("Authorization", "Bearer " + (token ?: error("请先登录云端")))
        val raw = body?.toString() ?: ""
        if (body != null) request.post(raw.toRequestBody("application/json".toMediaType()))
        if (authenticated) {
            val bodyHash = hex(MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()))
            val canonical = "clipmesh-cloud-request|${if (body == null) "GET" else "POST"}|/cloud/v1/$path|${token!!}|$bodyHash"
            request.header("X-ClipMesh-Proof", Base64.getEncoder().encodeToString(AndroidIdentity.sign(identity.privateKey, canonical.toByteArray())))
        }
        http.newCall(request.build()).execute().use { response -> DeviceSecurity.requireUnlocked(context);check(path=="logout"||LegalGate.hasCloud(context,root));val raw = response.body?.string() ?: "{}";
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
    fun logout() { try { call("logout", JSONObject()) } finally { prefs.edit().remove("cloud_token_sealed").apply() } }
    fun fingerprint(value: String = publicKey): String = hex(MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(value))).take(12).uppercase()
    private fun hex(value: ByteArray) = value.joinToString("") { "%02x".format(it.toInt() and 255) }
}

// Owns one cloud socket. All payload retry storage belongs to ClipQueue on the
// sending phone. There is at most one in-flight item per connection.
internal class CloudLink(context: Context,private val receive: (SecureClip)->Boolean,
    private val sent: (String)->Unit,private val tick: ()->Unit,private val onWorker: ((()->Unit)->Unit),
    private val allowed: ()->Boolean={ !DeviceSecurity.locked(context) }): AutoCloseable {
    private val app=context.applicationContext
    private val api=CloudApi(context)
    private val prefs=SecurePrefs.get(context)
    private val executor=Executors.newSingleThreadScheduledExecutor {r->Thread(r,"ClipMesh-Cloud").apply{isDaemon=true}}
    private val http=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).pingInterval(20,TimeUnit.SECONDS).readTimeout(0,TimeUnit.MILLISECONDS).build()
    @Volatile private var peers: Map<String,String> = emptyMap()
    @Volatile private var lastDisconnect = "none"
    @Volatile private var framesReceived = 0
    @Volatile private var framesSent = 0
    private val trust=PeerTrust.get(context.filesDir)
    private val secure=SecureSessions(context.filesDir,api.deviceId,api.key,api.identity.privateKey,"cloud",trust,
        {clip->allowed()&&receive(clip)},{id,key->peers[id]==key},allowed)
    @Volatile private var socket: WebSocket?=null
    @Volatile var connected=false;private set
    @Volatile private var stopped=false
    private var activeToken: String?=null
    private var connecting=false
    @Volatile private var generation=0
    init {
        secure.wireAvailable={runCatching{executor.execute{flushWire()}}}
        secure.onDelivered={id->if(allowed())sent(id)}
        secure.onReady={status("云端安全会话已建立");tick()};secure.onStatus={status(it)}
        executor.scheduleWithFixedDelay({if(!stopped&&allowed())runCatching{connectIfNeeded();if(connected)secure.announce();tick()}.onFailure{status("云端离线或安全会话未就绪；内容留在本机")}},0,5,TimeUnit.SECONDS)
    }
    private fun status(value: String){prefs.edit().putString("cloud_status",value).apply()}
    private fun refreshPeers(): Boolean {
        if(!allowed())return false
        val rows=api.devices();var ownApproved=false;val next=linkedMapOf<String,String>()
        for(i in 0 until rows.length()){val d=rows.getJSONObject(i);if(d.getString("deviceId")==api.deviceId)ownApproved=d.getBoolean("approved")
            if(d.getBoolean("approved")&&d.getString("keyTag")==api.keyTag)next[d.getString("deviceId")]=d.getString("publicKey")}
        peers=next.toMap();return ownApproved
    }
    private fun connectIfNeeded(){
        if(stopped||!allowed())return
        if(!LegalGate.hasCloud(app,api.endpoint)){socket?.cancel();socket=null;connected=false;connecting=false;secure.reset();status("云端尚未启用，局域网可正常使用");return}
        val token=api.token
        if(token!=activeToken){socket?.cancel();socket=null;connected=false;connecting=false;activeToken=token;secure.reset()}
        if(token==null){status("云端未登录，局域网配对可继续使用");return}
        if(!refreshPeers()){socket?.cancel();connected=false;status("等待原设备批准连接");return}
        if(connected||connecting)return
        val url=api.validate(api.endpoint).replaceFirst("https://","wss://")+"/cloud/v1/connect"
        val proof=Base64.getEncoder().encodeToString(AndroidIdentity.sign(api.identity.privateKey,("clipmesh-cloud-connect|"+token).toByteArray()))
        connecting=true;val current=++generation
        socket=http.newWebSocket(Request.Builder().url(url).header("Authorization","Bearer $token").header("X-ClipMesh-Proof",proof).build(),object: WebSocketListener(){
            override fun onOpen(ws: WebSocket,response: Response){if(stopped||!allowed()||activeToken!=token||current!=generation){ws.cancel();return};connected=true;connecting=false;secure.reset();secure.announce();status("云端已连接，正在建立独立安全会话");tick()}
            override fun onMessage(ws: WebSocket,raw: String){
                if(stopped||!allowed()||!LegalGate.hasCloud(app,api.endpoint)||activeToken!=token||current!=generation)return
                if(raw.length>400*1024){ws.close(1009,"too large");return}
                onWorker {
                    if(stopped||!allowed()||current!=generation)return@onWorker
                    runCatching{
                        val item=JSONObject(raw);if(item.getString("type")!="clip")return@runCatching
                        framesReceived++
                        val id=item.getString("sourceDeviceId");val key=peers[id]?:return@runCatching
                        if(!EnvelopeCodec.verify(raw,key))return@runCatching
                        secure.receive(raw)
                        // Receipt means this signed transport frame arrived, not that clipboard content was accepted.
                        if(!allowed())return@runCatching
                        val receipt="clipmesh-cloud-received|${item.getString("id")}|$id|${api.deviceId}"
                        ws.send(JSONObject().put("type","received").put("id",item.getString("id")).put("sourceDeviceId",id)
                            .put("signature",Base64.getEncoder().encodeToString(AndroidIdentity.sign(api.identity.privateKey,receipt.toByteArray()))).toString())
                    }
                }
            }
            override fun onClosing(ws: WebSocket,code: Int,reason: String){ws.close(code,null)}
            override fun onClosed(ws: WebSocket,code: Int,reason: String){if(current==generation){lastDisconnect="closed-$code";disconnected()}}
            override fun onFailure(ws: WebSocket,t: Throwable,response: Response?){if(current==generation){lastDisconnect="failure-"+t.javaClass.simpleName+"-"+(response?.code?:0);disconnected()}}
        })
    }
    private fun disconnected(){connected=false;connecting=false;socket=null;secure.reset();status("云端离线；待发送内容留在本机")}
    private fun flushWire(){
        if(stopped||!allowed()||!LegalGate.hasCloud(app,api.endpoint)||!connected)return
        val ws=socket?:return
        while(!stopped&&allowed()&&connected){
            if(ws.queueSize()>1024*1024){runCatching{executor.schedule({flushWire()},25,TimeUnit.MILLISECONDS)};return}
            val raw=secure.dequeue()?:return
            if(!ws.send(raw)){ws.cancel();return};framesSent++
        }
    }
    fun send(item: PendingClip,payload: ByteArray): Boolean {
        if(stopped||!allowed()||!LegalGate.hasCloud(app,api.endpoint)||!connected||item.createdAt<prefs.getLong("cloud_since",Long.MAX_VALUE))return false
        return secure.queue(item,payload)
    }
    fun hasReadyPeers(): Boolean = connected && secure.hasReadyPeers()
    fun waitingReceipt(): Boolean = connected && secure.waitingReceipt()
    fun receiptAgeMillis(): Long = if(connected)secure.receiptAgeMillis() else 0
    fun networkChanged() { runCatching { executor.execute {
        if(stopped)return@execute
        generation++; socket?.cancel();socket=null;connected=false;connecting=false;secure.reset()
        if(allowed())runCatching{connectIfNeeded()}
    } } }
    fun diagnosticSnapshot(): JSONObject = secure.fixtureSnapshot().put("connected",connected).put("approvedPeers",peers.size).put("lastDisconnect",lastDisconnect).put("framesReceived",framesReceived).put("framesSent",framesSent)
    fun suspendImmediately(){stopped=true;connected=false;socket?.cancel()}
    override fun close(){stopped=true;connected=false;generation++;socket?.cancel();executor.shutdownNow();secure.close();api.close();http.connectionPool.evictAll();http.dispatcher.executorService.shutdown()}
}
