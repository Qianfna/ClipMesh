package com.clipmesh.android

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The Keystore-sealed master also authenticates the exact legacy values allowed for a one-time migration. */
internal object SecureStorage {
    val strings=setOf("token","encryption_key","signing_seed_v2","signing_private","adb_nonce","endpoint","device_id","peer_signing_public","cloud_endpoint","cloud_username")
    val longs=setOf("cloud_since")
    private val instances=java.util.WeakHashMap<Context,StorageCipher>()
    private val knownPrefs=java.util.WeakHashMap<Context,MutableSet<String>>()
    private val possiblePrefs=java.util.WeakHashMap<Context,MutableSet<String>>()
    private const val ALIAS="clipmesh-storage-master-v1"
    private val keyAad="clipmesh-master-record-v2".toByteArray()
    private val essentials=setOf("files/history-v1/index.json","files/pending-v2/index.json","files/trusted-peers-v2.json","files/received-v2.json","files/received-index.json")
    fun initialize(context: Context){val app=context.applicationContext;ProtectedFiles.install(app.dataDir){get(app)}}
    @Synchronized fun forget(context: Context){instances.remove(context.applicationContext)?.close();knownPrefs.remove(context.applicationContext);possiblePrefs.remove(context.applicationContext)}
    private fun ready(context: Context){check(LegalGate.hasLocal(context)){"请先阅读并选择隐私政策"};DeviceSecurity.requireUnlocked(context)}
    private fun masterFile(app: Context)=File(app.filesDir,"storage-key.sealed")
    private fun rawPrefs(app: Context)=app.getSharedPreferences("clipmesh",Context.MODE_PRIVATE)
    private fun canonical(value: Any): String=when(value){is String->"S:$value";is Long->"L:$value";else->throw SecurityException("受保护配置类型不正确")}
    private fun hash(bytes: ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun purpose(app: Context,file: File)="clipmesh-storage-v2|"+file.canonicalFile.relativeTo(app.dataDir.canonicalFile).path.replace('\\','/')
    private fun kek(app: Context,create: Boolean): SecretKey {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (ks.getKey(ALIAS,null) as? SecretKey)?.let{return it}
        check(create){"系统封装密钥缺失，原数据保留"}
        val spec=KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        if(Build.VERSION.SDK_INT>=35)spec.setUnlockedDeviceRequired(true)
        return KeyGenerator.getInstance("AES","AndroidKeyStore").apply{init(spec.build())}.generateKey()
    }
    private fun load(app: Context): JSONObject {
        val raw=masterFile(app).readBytes();require(raw.size in 32..(2*1024*1024)&&String(raw,0,4,Charsets.US_ASCII)=="CMK2"){"存储主记录格式不正确，原数据保留"}
        val aes=Cipher.getInstance("AES/GCM/NoPadding");aes.init(Cipher.DECRYPT_MODE,kek(app,false),GCMParameterSpec(128,raw.copyOfRange(4,16)));aes.updateAAD(keyAad)
        val plain=aes.doFinal(raw.copyOfRange(16,raw.size))
        return try{JSONObject(String(plain,Charsets.UTF_8)).also{require(it.getInt("v")==2&&Base64.getDecoder().decode(it.getString("key")).size==32)}}finally{plain.fill(0)}
    }
    private fun save(app: Context,record: JSONObject,create: Boolean=false){
        val plain=record.toString().toByteArray();val aes=Cipher.getInstance("AES/GCM/NoPadding");aes.init(Cipher.ENCRYPT_MODE,kek(app,create));aes.updateAAD(keyAad)
        val raw=try{"CMK2".toByteArray()+aes.iv+aes.doFinal(plain)}finally{plain.fill(0)}
        val file=masterFile(app);val temporary=File(file.path+".tmp");temporary.outputStream().use{it.write(raw);it.fd.sync()}
        java.nio.file.Files.move(temporary.toPath(),file.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }
    @Synchronized fun get(context: Context): StorageCipher {
        val app=context.applicationContext;ready(app);instances[app]?.let{return it}
        val file=masterFile(app)
        val record=if(file.exists())load(app)else{
            check(rawPrefs(app).all.values.none{it is String&&it.startsWith("CMPS1:")}){"加密配置存在，但存储主记录缺失"}
            check(app.filesDir.walkTopDown().filter{it.isFile}.none{f->f.inputStream().use{input->val h=ByteArray(12);input.read(h)==12&&h.contentEquals(byteArrayOf(67,77,69,83,50,0,(-1).toByte(),(-128).toByte(),0,26,13,10))}}){"加密数据存在，但存储主记录缺失"}
            val key=ByteArray(32).also{SecureRandom().nextBytes(it)};val files=JSONObject();val preferences=JSONObject();val expectedPrefs=JSONObject()
            for(existing in StorageMigration.knownFiles(app)){
                val digest=MessageDigest.getInstance("SHA-256");existing.inputStream().use{input->val buffer=ByteArray(16384);while(true){val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)}}
                files.put(purpose(app,existing),digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)})
            }
            val raw=rawPrefs(app).all
            for(name in strings+longs)raw[name]?.let{preferences.put(name,hash(canonical(it).toByteArray()));expectedPrefs.put(name,true)}
            val created=JSONObject().put("v",2).put("key",Base64.getEncoder().encodeToString(key)).put("legacyFiles",files).put("legacyPrefs",preferences).put("expectedFiles",JSONObject()).put("expectedPrefs",expectedPrefs)
            key.fill(0);save(app,created,true);created
        }
        val possible=record.getJSONObject("legacyFiles").keys().asSequence().toMutableSet()
        knownPrefs[app]=record.getJSONObject("expectedPrefs").keys().asSequence().toMutableSet()
        possiblePrefs[app]=record.getJSONObject("legacyPrefs").keys().asSequence().toMutableSet()
        val marked=record.getJSONObject("expectedFiles").keys().asSequence().toMutableSet()
        val key=Base64.getDecoder().decode(record.getString("key"))
        return try{StorageCipher(key,
            legacy={name,bytes->legacyAllowed(app,name,bytes)},
            onProtected={name->if(name in possible||name.removePrefix("clipmesh-storage-v2|") in essentials&&!marked.contains(name)){markFile(app,name);possible.remove(name);marked.add(name)}},
            required={name->fileRequired(app,name)}).also{instances[app]=it}
        }finally{key.fill(0)}
    }
    @Synchronized private fun legacyAllowed(app: Context,name: String,bytes: ByteArray): Boolean {
        ready(app);return load(app).getJSONObject("legacyFiles").optString(name,"")==hash(bytes)
    }
    @Synchronized private fun markFile(app: Context,name: String){
        ready(app);val record=load(app);val legacy=record.getJSONObject("legacyFiles");val expected=record.getJSONObject("expectedFiles");var changed=legacy.has(name);legacy.remove(name)
        if(name.removePrefix("clipmesh-storage-v2|") in essentials&&!expected.has(name)){expected.put(name,true);changed=true}
        if(changed)save(app,record)
    }
    @Synchronized private fun fileRequired(app: Context,name: String): Boolean {ready(app);val record=load(app);return record.getJSONObject("expectedFiles").has(name)||record.getJSONObject("legacyFiles").has(name)}
    @Synchronized fun readPreference(context: Context,name: String): String? {
        val app=context.applicationContext;val cipher=get(app);val prefs=rawPrefs(app);val value=prefs.all[name]
        if(value==null){if(knownPrefs[app]?.contains(name)==true)throw SecurityException("受保护身份配置缺失，不能静默重建");return null}
        val decoded=if(value is String&&value.startsWith("CMPS1:")){
            String(cipher.open(Base64.getDecoder().decode(value.substring(6)),"preference-v2|$name"),Charsets.UTF_8)
        }else{
            val plain=canonical(value)
            if(load(app).getJSONObject("legacyPrefs").optString(name,"")!=hash(plain.toByteArray()))throw SecurityException("未确认的明文配置或损坏密文头，原配置保留")
            val sealed="CMPS1:"+Base64.getEncoder().encodeToString(cipher.seal(plain.toByteArray(),"preference-v2|$name"))
            check(prefs.edit().putString(name,sealed).commit());plain
        }
        val kind=if(name in longs)"L:" else "S:";check(decoded.startsWith(kind)){"受保护配置类型不正确"}
        if(knownPrefs[app]?.contains(name)!=true||possiblePrefs[app]?.contains(name)==true)preferencesCommitted(app,mapOf(name to true));return decoded.substring(2)
    }
    @Synchronized fun preferencesCommitted(context: Context,changes: Map<String,Boolean>){
        val app=context.applicationContext;ready(app);val record=load(app);val legacy=record.getJSONObject("legacyPrefs");val expected=record.getJSONObject("expectedPrefs");var changed=false
        for((name,present) in changes){if(legacy.has(name)){legacy.remove(name);changed=true};if(present&&!expected.has(name)){expected.put(name,true);changed=true};if(!present&&expected.has(name)){expected.remove(name);changed=true}}
        if(changed)save(app,record)
        for((name,present) in changes){possiblePrefs[app]?.remove(name);if(present)knownPrefs[app]?.add(name)else knownPrefs[app]?.remove(name)}
    }
}

internal object SecurePrefs {
    fun get(context: Context): SharedPreferences {
        val app=context.applicationContext;val raw=app.getSharedPreferences("clipmesh",Context.MODE_PRIVATE)
        return object: SharedPreferences by raw {
            override fun getString(key: String?,defValue: String?): String? = if(key in SecureStorage.strings)SecureStorage.readPreference(app,key!!)?:defValue else raw.getString(key,defValue)
            override fun getLong(key: String?,defValue: Long): Long = if(key in SecureStorage.longs)SecureStorage.readPreference(app,key!!)?.toLong()?:defValue else raw.getLong(key,defValue)
            override fun edit(): SharedPreferences.Editor {
                val editor=raw.edit();val changes=linkedMapOf<String,Boolean>()
                return object: SharedPreferences.Editor by editor {
                    override fun putString(key: String?,value: String?): SharedPreferences.Editor {
                        if(key in SecureStorage.strings){
                            val stored=value?.let{"CMPS1:"+Base64.getEncoder().encodeToString(SecureStorage.get(app).seal(("S:"+it).toByteArray(),"preference-v2|$key"))}
                            editor.putString(key,stored);changes[key!!]=value!=null
                        }else editor.putString(key,value)
                        return this
                    }
                    override fun putLong(key: String?,value: Long): SharedPreferences.Editor {
                        if(key in SecureStorage.longs){val stored="CMPS1:"+Base64.getEncoder().encodeToString(SecureStorage.get(app).seal(("L:"+value).toByteArray(),"preference-v2|$key"));editor.putString(key,stored);changes[key!!]=true}
                        else editor.putLong(key,value);return this
                    }
                    override fun putBoolean(key: String?,value: Boolean): SharedPreferences.Editor {editor.putBoolean(key,value);return this}
                    override fun putInt(key: String?,value: Int): SharedPreferences.Editor {editor.putInt(key,value);return this}
                    override fun putFloat(key: String?,value: Float): SharedPreferences.Editor {editor.putFloat(key,value);return this}
                    override fun putStringSet(key: String?,value: MutableSet<String>?): SharedPreferences.Editor {check(key !in SecureStorage.strings&&key !in SecureStorage.longs);editor.putStringSet(key,value);return this}
                    override fun remove(key: String?): SharedPreferences.Editor {editor.remove(key);if(key in SecureStorage.strings||key in SecureStorage.longs)changes[key!!]=false;return this}
                    override fun clear(): SharedPreferences.Editor {editor.clear();for(key in SecureStorage.strings+SecureStorage.longs)changes[key]=false;return this}
                    override fun commit(): Boolean {val ok=editor.commit();if(ok&&changes.isNotEmpty())SecureStorage.preferencesCommitted(app,changes);return ok}
                    override fun apply(){if(changes.isEmpty())editor.apply()else check(commit()){"无法持久保存受保护配置"}}
                }
            }
        }
    }
}
