package com.clipmesh.android

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.json.JSONObject
import com.southernstorm.noise.protocol.HandshakeState
import com.southernstorm.noise.protocol.CipherStatePair
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

internal data class SecureClip(val id: String,val source: String,val kind: String,val mime: String,val createdAt: Long,val payload: ByteArray)
internal data class PeerPin(val key: String,val blocked: Boolean=false)
internal class PeerTrust(private val root: File) {
    companion object {
        private val instances=java.util.concurrent.ConcurrentHashMap<String,PeerTrust>()
        fun get(root: File)=instances.getOrPut(root.canonicalPath){PeerTrust(root)}
        fun fingerprint(value: String)=MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(value)).take(6).joinToString(""){"%02X".format(it.toInt() and 255)}
    }
    private val file=File(root,"trusted-peers-v2.json")
    private val pins=linkedMapOf<String,PeerPin>()
    val trustedPublicKeys=mutableSetOf<String>()
    var approveUnknown: ((String,String)->Boolean)?=null
    var pending: Pair<String,String>?=null
    init {if(ProtectedFiles.exists(file)){val json=JSONObject(ProtectedFiles.text(file));json.keys().forEach {id->val p=json.getJSONObject(id);pins[id]=PeerPin(p.getString("key"),p.optBoolean("blocked"))}}}
    @Synchronized fun accept(id: String,key: String): Boolean {
        pins[id]?.let{return !it.blocked&&it.key==key}
        if(pins.size>=16)return false
        if(key !in trustedPublicKeys&&approveUnknown?.invoke(id,fingerprint(key))!=true){pending=id to key;return false}
        pins[id]=PeerPin(key);save();return true
    }
    @Synchronized fun allow(id: String,key: String)=pins[id]?.let{!it.blocked&&it.key==key}?:false
    @Synchronized fun pin(id: String,key: String){check(pins[id]==null||pins[id]!!.key==key);pins[id]=PeerPin(key);save();pending=null}
    @Synchronized fun block(id: String){pins[id]?.let{pins[id]=it.copy(blocked=true);save()}}
    @Synchronized fun all()=pins.toMap()
    private fun save(){val json=JSONObject();pins.forEach{(id,p)->json.put(id,JSONObject().put("key",p.key).put("blocked",p.blocked))};ProtectedFiles.writeText(file,json.toString())}
}

internal class SecureSessions(root: File,private val own: String,group: ByteArray,private val signing: Ed25519PrivateKeyParameters,
    private val route: String,private val trust: PeerTrust,private val deliver: (SecureClip)->Boolean,
    private val authorize: ((String,String)->Boolean)?=null,private val active: ()->Boolean={true},
    private val receiptClock: ()->Long={System.currentTimeMillis()}): AutoCloseable {
    companion object {const val MIME="application/x-clipmesh-v2";const val CHUNK=24*1024}
    val publicKey: String=Base64.getEncoder().encodeToString(signing.generatePublicKey().encoded)
    private val wireKey=MessageDigest.getInstance("SHA-256").digest("clipmesh-wire-v2|".toByteArray()+group)
    private val replayFile=File(root,"received-v2.json")
    private val received=linkedSetOf<String>()
    private val sessions=linkedMapOf<String,Session>()
    private val outbound=java.util.ArrayDeque<Pair<String,Boolean>>()
    private var dataPending=0
    private val targets=mutableMapOf<String,MutableSet<String>>()
    private val delivered=mutableMapOf<String,MutableSet<String>>()
    var wireAvailable: (()->Unit)?=null
    var onReady: (()->Unit)?=null
    var onDelivered: ((String)->Unit)?=null
    var onStatus: ((String)->Unit)?=null
    private var closed=false
    private val epochs=mutableMapOf<String,Pair<String,Long>>()
    private var instance=UUID.randomUUID().toString().replace("-","")
    private class Session(val peer: String,val key: String,val sid: String,val initiator: Boolean): AutoCloseable {
        var handshake: HandshakeState?=null;var transport: CipherStatePair?=null;var stage=0;var ready=false
        val created=System.currentTimeMillis();var tx=0L;var rx=0L;var incoming: String?=null;var buffer: PlainBuffer?=null
        var next=0;var chunks=0;var kind="";var mime="";var at=0L;var total=0L;var inFlight: String?=null;var sentAt=0L
        override fun close(){handshake?.destroy();handshake=null;transport?.destroy();transport=null;buffer?.erase();buffer=null}
    }
    init {if(ProtectedFiles.exists(replayFile)){val rows=org.json.JSONArray(ProtectedFiles.text(replayFile));for(i in 0 until rows.length())received.add(rows.getString(i))}}
    @Synchronized fun hasReadyPeers()=sessions.values.any{it.ready&&trust.allow(it.peer,it.key)&&(authorize==null||authorize.invoke(it.peer,it.key))}
    @Synchronized fun receiptAgeMillis(): Long = sessions.values.filter{it.inFlight!=null}.maxOfOrNull{(receiptClock()-it.sentAt).coerceAtLeast(0)} ?: 0
    @Synchronized fun waitingReceipt(): Boolean = sessions.values.any{it.inFlight!=null}
    @Synchronized fun fixtureSnapshot(): JSONObject = JSONObject().put("queued",outbound.size).put("sessions",org.json.JSONArray(sessions.values.map {JSONObject().put("peer",it.peer).put("stage",it.stage).put("ready",it.ready).put("tx",it.tx).put("rx",it.rx).put("inFlight",it.inFlight!=null).put("inFlightAgeMs",if(it.inFlight==null)0 else System.currentTimeMillis()-it.sentAt)}))
    @Synchronized fun dequeue(): String?=if(outbound.isEmpty())null else outbound.removeFirst().let{if(it.second)dataPending--;it.first}
    @Synchronized fun reset(){sessions.values.forEach{it.close()};sessions.clear();outbound.clear();dataPending=0;targets.clear();delivered.clear();epochs.clear();instance=UUID.randomUUID().toString().replace("-","")}
    @Synchronized fun block(peer: String){trust.block(peer);drop(peer);outbound.clear();dataPending=0}
    private fun drop(peer: String){sessions.remove(peer)?.close()}
    private fun expire(){val now=System.currentTimeMillis();sessions.values.toList().forEach{if(!it.ready&&now-it.created>20_000)drop(it.peer)}}
    @Synchronized fun announce(){if(closed)return;expire();emit(frame("hello","*",instance,0,""));wireAvailable?.invoke()}
    private fun frame(type: String,to: String,sid: String,step: Int,body: String)=JSONObject().put("v",2).put("type",type).put("from",own).put("to",to).put("sid",sid).put("step",step).put("body",body).put("publicKey",publicKey)
    private fun emit(frame: JSONObject,data: Boolean=false){val bytes=frame.toString().toByteArray();require(bytes.size<=256*1024);val item=PendingClip(UUID.randomUUID().toString(),System.currentTimeMillis(),"text",MIME,bytes.size.toLong());outbound.add(EnvelopeCodec.seal(own,wireKey,signing,item,bytes) to data);if(data)dataPending++}
    private fun emitHandshake(s: Session,bytes: ByteArray,step: Int)=emit(frame("hs",s.peer,s.sid,step,Base64.getEncoder().encodeToString(bytes)))
    private fun create(peer: String,key: String,sid: String,initiator: Boolean): Session {
        drop(peer);val s=Session(peer,key,sid,initiator);val low=minOf(own,peer);val high=maxOf(own,peer)
        val lowKey=if(low==own)publicKey else key;val highKey=if(high==own)publicKey else key
        val prologue="clipmesh-noise-v2|$route|$low|$high|$sid|$lowKey|$highKey".toByteArray()
        val hs=HandshakeState("Noise_XX_25519_ChaChaPoly_SHA256",if(initiator)HandshakeState.INITIATOR else HandshakeState.RESPONDER)
        hs.localKeyPair.generateKeyPair();hs.setPrologue(prologue,0,prologue.size);hs.start();s.handshake=hs;sessions[peer]=s;return s
    }
    private fun start(peer: String,key: String){if(own>=peer)return;val s=create(peer,key,UUID.randomUUID().toString().replace("-",""),true);val output=ByteArray(1024);val count=s.handshake!!.writeMessage(output,0,ByteArray(0),0,0);s.stage=1;emitHandshake(s,output.copyOf(count),1)}
    @Synchronized fun receive(raw: String): Boolean {
        if(closed||!active()||raw.length>400*1024)return false
        var peer="";var wake=false
        try {
            expire();val outer=JSONObject(raw);peer=outer.getString("sourceDeviceId")
            if(peer==own||outer.getString("mimeType")!=MIME)return false
            val opened=EnvelopeCodec.open(raw,wireKey,own);val x=JSONObject(String(opened.payload,Charsets.UTF_8));val to=x.getString("to")
            require(x.getInt("v")==2&&x.getString("from")==peer&&peer.matches(Regex("[A-Za-z0-9_.:-]{1,96}"))&&(to==own||to=="*"))
            val key=x.getString("publicKey");if(Base64.getDecoder().decode(key).size!=32||!EnvelopeCodec.verify(raw,key))return false
            if(authorize!=null&&!authorize.invoke(peer,key)){drop(peer);return false}
            if(!trust.accept(peer,key)){onStatus?.invoke("请在设置的设备安全中核对新设备校验码");return false}
            val sid=x.getString("sid")
            when(x.getString("type")) {
                "hello"->{if(!sid.matches(Regex("[a-f0-9]{32}"))||kotlin.math.abs(System.currentTimeMillis()-outer.getLong("createdAt"))>600_000)return false
                    val at=outer.getLong("createdAt");val epoch=epochs[peer]
                    if(epoch==null && sessions[peer]?.ready==true)drop(peer)
                    epoch?.let{(old,time)->if(at<time||(at==time&&sid!=old))return false;if(sid!=old)drop(peer)}
                    epochs[peer]=sid to at
                    if(peer !in sessions){if(own<peer)start(peer,key)else emit(frame("hello",peer,instance,0,""))}}
                "hs"->{if(to!=own||!sid.matches(Regex("[a-f0-9]{32}"))||kotlin.math.abs(System.currentTimeMillis()-outer.getLong("createdAt"))>600_000)return false
                    val step=x.getInt("step");val bytes=Base64.getDecoder().decode(x.getString("body"));require(bytes.size<=1024)
                    if(step==1){if(peer>=own)return false;if(sessions[peer]?.sid==sid)return true
                        val s=create(peer,key,sid,false);s.handshake!!.readMessage(bytes,0,bytes.size,ByteArray(1024),0);val output=ByteArray(1024);val count=s.handshake!!.writeMessage(output,0,ByteArray(0),0,0);s.stage=2;emitHandshake(s,output.copyOf(count),2)
                    }else{val s=sessions[peer]?:return false;if(s.sid!=sid||s.key!=key||s.handshake==null)return false
                        if(step==2&&s.initiator&&s.stage==1){s.handshake!!.readMessage(bytes,0,bytes.size,ByteArray(1024),0);val output=ByteArray(1024);val count=s.handshake!!.writeMessage(output,0,ByteArray(0),0,0);s.transport=s.handshake!!.split();s.handshake!!.destroy();s.handshake=null;s.stage=3;emitHandshake(s,output.copyOf(count),3)}
                        else if(step==3&&!s.initiator&&s.stage==2){s.handshake!!.readMessage(bytes,0,bytes.size,ByteArray(1024),0);s.transport=s.handshake!!.split();s.handshake!!.destroy();s.handshake=null;s.ready=true;sendInner(s,"ready");wake=true}
                        else return false
                    }}
                "transport"->{val s=sessions[peer]?:return false;if(to!=own||s.sid!=sid||s.transport==null)return false
                    val sealed=Base64.getDecoder().decode(x.getString("body"));require(sealed.size<=65535);val output=ByteArray(sealed.size)
                    if(!active())return false
                    val size=s.transport!!.receiver.decryptWithAd(null,sealed,0,output,0,sealed.size);s.transport!!.receiver.rekey()
                    val inner=JSONObject(String(output,0,size,Charsets.UTF_8));output.fill(0)
                    require(inner.getString("from")==peer&&inner.getString("to")==own&&inner.getString("sid")==sid&&inner.getLong("seq")==s.rx);s.rx++
                    when(inner.getString("type")){
                        "ready"->{s.ready=true;wake=true}
                        "receipt"->{val id=inner.getString("id");if(s.inFlight==id){s.inFlight=null;val done=delivered.getOrPut(id){linkedSetOf()};done.add(peer);if(targets[id]?.all{it in done}==true){targets.remove(id);delivered.remove(id);onDelivered?.invoke(id)}}}
                        "chunk"->{require(s.ready);acceptChunk(s,inner)}
                        else->error("Unexpected session message")
                    }}
                else->return false
            }
        }catch(_: Exception){drop(peer);onStatus?.invoke("安全会话校验未通过，待发送内容保留，等待重新握手");return false}
        wireAvailable?.invoke();if(wake)onReady?.invoke();return true
    }
    private fun sendInner(s: Session,type: String,id: String="",kind: String="",mime: String="",at: Long=0,total: Long=0,index: Int=0,count: Int=0,data: ByteArray?=null){
        val body=JSONObject().put("type",type).put("from",own).put("to",s.peer).put("sid",s.sid).put("seq",s.tx++)
            .put("id",id).put("kind",kind).put("mime",mime).put("at",at).put("total",total).put("index",index).put("count",count).put("data",if(data==null)"" else Base64.getEncoder().encodeToString(data)).toString().toByteArray()
        val output=ByteArray(body.size+16);s.transport!!.sender.encryptWithAd(null,body,0,output,0,body.size);s.transport!!.sender.rekey();body.fill(0)
        emit(frame("transport",s.peer,s.sid,0,Base64.getEncoder().encodeToString(output)),type=="chunk")
    }
    private fun acceptChunk(s: Session,x: JSONObject){
        val id=x.getString("id");require(UUID.fromString(id).toString()==id);val replay=s.peer+"|"+id
        if(x.getInt("index")==0&&replayFile.exists()){val old=org.json.JSONArray(ProtectedFiles.text(replayFile));for(i in 0 until old.length())received.add(old.getString(i))}
        if(replay in received){val index=x.getInt("index");if(index==0||index==x.getInt("count")-1)sendInner(s,"receipt",id);return}
        val index=x.getInt("index");val count=x.getInt("count");val total=x.getLong("total");val kind=x.getString("kind");val mime=x.getString("mime");val at=x.getLong("at")
        val limit=when(kind){"text"->MobileLimits.TEXT_BYTES;"image"->MobileLimits.RECEIVED_IMAGE_BYTES;else->0}
        require(total in 1..limit.toLong()&&count.toLong()==(total+CHUNK-1)/CHUNK&&index in 0 until count&&mime.length<=128&&at>0)
        val data=Base64.getDecoder().decode(x.getString("data"));require(data.size.toLong()==if(index==count-1)total-index.toLong()*CHUNK else CHUNK.toLong())
        if(index==0){require(sessions.values.filter{it!==s&&it.buffer!=null}.sumOf{it.total}+total<=64L*1024*1024);s.buffer?.erase();s.buffer=PlainBuffer(total.toInt());s.incoming=id;s.next=0;s.chunks=count;s.kind=kind;s.mime=mime;s.at=at;s.total=total}
        require(s.incoming==id&&s.next==index&&s.chunks==count&&s.kind==kind&&s.mime==mime&&s.at==at&&s.total==total&&s.buffer!=null)
        s.buffer!!.write(data);data.fill(0);s.next++
        if(s.next==count){val payload=s.buffer!!.toByteArray();s.buffer!!.erase();s.buffer=null;s.incoming=null
            try{if(!deliver(SecureClip(id,s.peer,kind,mime,at,payload)))return;if(replayFile.exists()){val old=org.json.JSONArray(ProtectedFiles.text(replayFile));for(i in 0 until old.length())received.add(old.getString(i))};received.add(replay);while(received.size>1024)received.remove(received.first());ProtectedFiles.writeText(replayFile,org.json.JSONArray(received.toList()).toString());sendInner(s,"receipt",id)}finally{payload.fill(0)}}
    }
    @Synchronized fun queue(item: PendingClip,payload: ByteArray): Boolean {
        if(closed||!active()||payload.size.toLong()!=item.bytes)return false;expire()
        if(dataPending==0 && sessions.values.any{it.inFlight!=null && receiptClock()-it.sentAt>=30_000}) {
            // A lost encrypted receipt also loses a receive ratchet step. Reusing
            // that session cannot authenticate the next receipt. Start fresh;
            // the persistent receive ledger acknowledges without reapplying.
            reset();announce();onStatus?.invoke("接收方回执超时，正在重新握手并重试；原待发送内容保留")
            return false
        }
        targets.toMap().forEach { (id,expected)->
            expected.removeAll {peer->trust.all()[peer]?.let {it.blocked||(authorize!=null&&!authorize.invoke(peer,it.key))}?:false}
            if(expected.isEmpty()){targets.remove(id);delivered.remove(id)}
        }
        val ready=sessions.values.filter{it.ready&&trust.allow(it.peer,it.key)&&(authorize==null||authorize.invoke(it.peer,it.key))}
        if(ready.isEmpty())return false
        val expected=targets.getOrPut(item.id){ready.map{it.peer}.toMutableSet()};val done=delivered.getOrPut(item.id){linkedSetOf()}
        if(dataPending>0)return true
        for(peer in expected.filter{it !in done}){val s=ready.firstOrNull{it.peer==peer}?:continue
            if(s.inFlight==item.id&&receiptClock()-s.sentAt<30_000)continue
            if(s.inFlight!=null&&s.inFlight!=item.id)return false
            if(s.inFlight==item.id)onStatus?.invoke("接收方回执超时，正在重试；原待发送内容保留")
            s.inFlight=item.id;s.sentAt=receiptClock();val chunks=(payload.size+CHUNK-1)/CHUNK
            for(index in 0 until chunks){if(!active()){reset();return false};val part=payload.copyOfRange(index*CHUNK,minOf(payload.size,(index+1)*CHUNK));try{sendInner(s,"chunk",item.id,item.kind,item.mimeType,item.createdAt,payload.size.toLong(),index,chunks,part)}finally{part.fill(0)}}
            break
        }
        wireAvailable?.invoke();return true
    }
    @Synchronized override fun close(){if(closed)return;reset();closed=true;wireKey.fill(0)}
}
