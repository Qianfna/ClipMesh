package com.clipmesh.android

import org.junit.Test
import org.junit.Rule
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64
import java.util.UUID

class SecureSessionsTest {
    @get:Rule val temporary=TemporaryFolder()
    private fun setup(){ProtectedFiles.install(temporary.root,StorageCipher(ByteArray(32){it.toByte()}))}
    @Test fun protectedFilesRejectTamperAndPurposeChange(){
        setup();val first=File(temporary.root,"history.bin");val second=File(temporary.root,"queue.bin");val value="synthetic-private-text".toByteArray()
        ProtectedFiles.write(first,value);assertFalse(String(first.readBytes()).contains("synthetic-private-text"));assertArrayEquals(value,ProtectedFiles.read(first))
        first.copyTo(second);try{ProtectedFiles.read(second);fail("Accepted ciphertext for another purpose")}catch(_: java.security.GeneralSecurityException){}
        val bytes=first.readBytes();bytes[bytes.lastIndex]=(bytes.last().toInt() xor 1).toByte();first.writeBytes(bytes)
        try{ProtectedFiles.read(first);fail("Accepted modified local ciphertext")}catch(_: java.security.GeneralSecurityException){}
    }
    @Test fun plaintextOrDamagedHeadersCannotBypassLocalAuthentication(){
        setup();val file=File(temporary.root,"protected.bin");val value="synthetic old text".toByteArray();ProtectedFiles.write(file,value)
        val saved=file.readBytes();val bad=saved.copyOf();bad[0]=(bad[0].toInt() xor 1).toByte();file.writeBytes(bad)
        try{ProtectedFiles.read(file);fail("Header tampering became a legacy fallback")}catch(_: SecurityException){}
        file.writeText("chosen plaintext")
        try{ProtectedFiles.read(file);fail("Plaintext replaced a protected file")}catch(_: SecurityException){}
    }
    @Test fun invalidLowOrderX25519PeerIsRejected(){
        val hs=com.southernstorm.noise.protocol.HandshakeState("Noise_XX_25519_ChaChaPoly_SHA256",2)
        try{hs.localKeyPair.generateKeyPair();hs.start();val point=ByteArray(32);point[0]=1
            hs.readMessage(point,0,point.size,ByteArray(1024),0)
            try{hs.writeMessage(ByteArray(1024),0,ByteArray(0),0,0);fail("Accepted low-order X25519 peer")}
            catch(_: IllegalArgumentException){}
        }finally{hs.destroy()}
    }
    @Test fun noiseJavaMatchesPublishedXxVector(){
        val root=File(System.getProperty("clipmesh.projectRoot"));val json=JSONObject(File(root,"tests/security/vectors/cacophony.json").readText());val rows=json.getJSONArray("vectors")
        val vector=(0 until rows.length()).map{rows.getJSONObject(it)}.first{it.getString("protocol_name")=="Noise_XX_25519_ChaChaPoly_SHA256"}
        fun bytes(name: String)=vector.optString(name,"").chunked(2).map{it.toInt(16).toByte()}.toByteArray()
        fun state(init: Boolean): com.southernstorm.noise.protocol.HandshakeState {
            val prefix=if(init)"init" else "resp";val hs=com.southernstorm.noise.protocol.HandshakeState(vector.getString("protocol_name"),if(init)1 else 2)
            val static=bytes(prefix+"_static");hs.localKeyPair.setPrivateKey(static,0)
            val ephemeral=bytes(prefix+"_ephemeral");hs.fixedEphemeralKey.setPrivateKey(ephemeral,0)
            val prologue=bytes(prefix+"_prologue");hs.setPrologue(prologue,0,prologue.size);hs.start();return hs
        }
        var a=state(true);var b=state(false);var at: com.southernstorm.noise.protocol.CipherStatePair?=null;var bt: com.southernstorm.noise.protocol.CipherStatePair?=null
        val messages=vector.getJSONArray("messages");val output=ByteArray(65535);val plain=ByteArray(65535)
        try{for(i in 0 until messages.length()){
            val item=messages.getJSONObject(i);val input=item.getString("payload").chunked(2).map{it.toInt(16).toByte()}.toByteArray();val expected=item.getString("ciphertext").chunked(2).map{it.toInt(16).toByte()}.toByteArray()
            val size: Int;val read: Int
            if(at==null){size=a.writeMessage(output,0,input,0,input.size);read=b.readMessage(output,0,size,plain,0);if(a.action==4){at=a.split();bt=b.split()}}
            else{size=at.sender.encryptWithAd(null,input,0,output,0,input.size);read=bt!!.receiver.decryptWithAd(null,output,0,plain,0,size)}
            assertArrayEquals(expected,output.copyOf(size));assertArrayEquals(input,plain.copyOf(read));val old=a;a=b;b=old;val oldT=at;at=bt;bt=oldT
        }}finally{a.destroy();b.destroy();at?.destroy();bt?.destroy()}
    }
    @Test fun csharpAndAndroidExchangeAuthenticatedTextAndImageThenPauseOnLock(){
        setup();val root=File(System.getProperty("clipmesh.projectRoot"));val dll=File(root,"tests/security/bin/Release/net8.0/ClipMesh.SecurityChecks.dll")
        org.junit.Assume.assumeTrue("Cross-runtime fixture needs the explicitly built Windows .NET test bridge",System.getProperty("os.name").startsWith("Windows")&&dll.isFile)
        val process=ProcessBuilder(System.getProperty("clipmesh.dotnet"),dll.absolutePath,"--interop-server").directory(root).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val input=process.outputStream.bufferedWriter();val output=process.inputStream.bufferedReader()
        fun command(x: JSONObject): JSONObject {input.write(x.toString());input.newLine();input.flush();return JSONObject(output.readLine()?:error("C# bridge exited"))}
        val trust=PeerTrust(temporary.root).apply{approveUnknown={_,_->true}};val received=mutableListOf<ByteArray>();var unlocked=true
        val bob=SecureSessions(temporary.root,"bob",ByteArray(32){it.toByte()},Ed25519PrivateKeyParameters(ByteArray(32){(it+64).toByte()},0),"lan",trust,{received.add(it.payload.copyOf());true},active={unlocked})
        val incoming=java.util.ArrayDeque<String>();var latest=JSONObject()
        fun take(reply: JSONObject){latest=reply;assertTrue(reply.getBoolean("ok"));val packets=reply.getJSONArray("outgoing");for(i in 0 until packets.length())incoming.add(packets.getString(i))}
        fun pump(){for(round in 0 until 2000){var activity=false;while(incoming.isNotEmpty()){assertTrue(bob.receive(incoming.removeFirst()));activity=true};while(true){val packet=bob.dequeue()?:break;take(command(JSONObject().put("op","receive").put("envelope",packet)));activity=true};if(!activity)return};error("Protocol did not quiesce")}
        try{
            take(command(JSONObject().put("op","start")));bob.announce();pump()
            val remote="C# 向 Android 的完整安全文本".toByteArray();take(command(JSONObject().put("op","send").put("payload",Base64.getEncoder().encodeToString(remote))));pump();assertArrayEquals(remote,received.single())
            val image=ByteArray(1024*1024+19){(it*7).toByte()};val item=PendingClip(UUID.randomUUID().toString(),System.currentTimeMillis(),"image","image/png",image.size.toLong());bob.announce();assertTrue(bob.queue(item,image));pump()
            assertArrayEquals(image,Base64.getDecoder().decode(latest.getJSONArray("received").getString(0)))
            unlocked=false;bob.reset();val count=received.size;assertFalse(bob.receive("{}"));assertFalse(bob.queue(item,image));assertNull(bob.dequeue());assertEquals(count,received.size)
        }finally{bob.close();input.write(JSONObject().put("op","stop").toString());input.newLine();input.flush();input.close();assertTrue(process.waitFor(10,java.util.concurrent.TimeUnit.SECONDS));process.destroy()}
    }
}
