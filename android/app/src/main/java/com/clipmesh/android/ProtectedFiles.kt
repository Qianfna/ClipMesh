package com.clipmesh.android

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal class StorageCipher(key: ByteArray,
    private val legacy: (String,ByteArray)->Boolean={_,_->false},
    private val onProtected: (String)->Unit={},
    private val required: (String)->Boolean={false}): AutoCloseable {
    private val secret=key.copyOf()
    init {require(key.size==32)}
    fun allowsLegacy(purpose: String,raw: ByteArray)=legacy(purpose,raw)
    fun committed(purpose: String)=onProtected(purpose)
    fun isRequired(purpose: String)=required(purpose)
    private val magic=byteArrayOf(67,77,69,83,50,0,(-1).toByte(),(-128).toByte(),0,26,13,10)
    fun seal(plain: ByteArray,purpose: String): ByteArray {
        val nonce=ByteArray(12).also { SecureRandom().nextBytes(it) };val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(secret,"AES"),GCMParameterSpec(128,nonce));cipher.updateAAD(purpose.toByteArray())
        return magic+nonce+cipher.doFinal(plain)
    }
    fun open(raw: ByteArray,purpose: String): ByteArray {
        require(raw.size>=40 && raw.copyOfRange(0,12).contentEquals(magic))
        val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,SecretKeySpec(secret,"AES"),GCMParameterSpec(128,raw.copyOfRange(12,24)))
        cipher.updateAAD(purpose.toByteArray());return cipher.doFinal(raw.copyOfRange(24,raw.size))
    }
    fun isSealed(raw: ByteArray)=raw.size>=12&&raw.copyOfRange(0,12).contentEquals(magic)
    override fun close(){secret.fill(0)}
}

/** Production installs a Keystore-backed provider; tests must explicitly install their own fixture key. */
internal object ProtectedFiles {
    private data class Scope(val root: File,val provider: ()->StorageCipher)
    private val scopes=ConcurrentHashMap<String,Scope>()
    fun install(root: File,cipher: StorageCipher)=install(root){cipher}
    fun install(root: File,provider: ()->StorageCipher){val canonical=root.canonicalFile;scopes[canonical.path]=Scope(canonical,provider)}
    private fun scope(file: File): Scope {val target=file.canonicalPath;return scopes.values.filter {target.startsWith(it.root.path+File.separator)}.maxByOrNull {it.root.path.length}?:throw IOException("Protected storage is not initialized")}
    private fun purpose(scope: Scope,file: File)="clipmesh-storage-v2|"+file.canonicalFile.relativeTo(scope.root).path.replace('\\','/')
    fun read(file: File,migrate: Boolean=true): ByteArray {
        val scope=scope(file);val cipher=scope.provider();if(file.length()>64L*1024*1024)throw IOException("旧文件超出迁移预算，原文件保留");val raw=file.readBytes()
        val purpose=purpose(scope,file)
        if(cipher.isSealed(raw))return cipher.open(raw,purpose).also{cipher.committed(purpose)}
        if(!cipher.allowsLegacy(purpose,raw))throw SecurityException("未确认的明文或损坏密文头，原文件保留")
        if(migrate)write(file,raw);return raw
    }
    fun exists(file: File): Boolean {
        if(file.exists())return true
        val scope=scope(file);if(scope.provider().isRequired(purpose(scope,file)))throw SecurityException("已保护的文件缺失，停止读取并保留原数据")
        return false
    }
    fun text(file: File)=read(file).toString(Charsets.UTF_8)
    fun array(file: File): org.json.JSONArray {
        val raw=read(file,false);val value=org.json.JSONArray(raw.toString(Charsets.UTF_8))
        if(!scope(file).provider().isSealed(file.readBytes()))write(file,raw)
        return value
    }
    fun write(file: File,plain: ByteArray) {
        val scope=scope(file);val raw=scope.provider().seal(plain,purpose(scope,file));val temporary=File(file.path+".sealed-tmp")
        check(file.parentFile!!.mkdirs()||file.parentFile!!.isDirectory)
        temporary.outputStream().use {out->out.write(raw);out.fd.sync()}
        Files.move(temporary.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        scope.provider().committed(purpose(scope,file))
    }
    fun writeText(file: File,plain: String)=write(file,plain.toByteArray(Charsets.UTF_8))
}

/** Best-effort erasure of incomplete plaintext chunks on lock or reconnect. */
internal class PlainBuffer(size: Int=32): java.io.ByteArrayOutputStream(size) {
    fun erase(){buf.fill(0);reset()}
}
