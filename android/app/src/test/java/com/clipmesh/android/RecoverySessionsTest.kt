package com.clipmesh.android

import org.junit.Test
import org.junit.Rule
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import java.util.UUID

class RecoverySessionsTest {
    @get:Rule val tmp=TemporaryFolder()
    @Test fun lostReceiptRetriesWithoutDuplicateDeliveryAndReconnectKeepsPending() {
        val rootA=tmp.newFolder("a");val rootB=tmp.newFolder("b")
        ProtectedFiles.install(rootA,StorageCipher(ByteArray(32){1}));ProtectedFiles.install(rootB,StorageCipher(ByteArray(32){2}))
        val trustA=PeerTrust(rootA).apply{approveUnknown={_,_->true}}
        val trustB=PeerTrust(rootB).apply{approveUnknown={_,_->true}}
        var now=1_000L;var delivered=0;var received=0
        val group=ByteArray(32){it.toByte()}
        val a=SecureSessions(rootA,"a",group,Ed25519PrivateKeyParameters(ByteArray(32){3},0),"lan",trustA,{true},receiptClock={now})
        val b=SecureSessions(rootB,"b",group,Ed25519PrivateKeyParameters(ByteArray(32){4},0),"lan",trustB,{received++;true})
        a.onDelivered={delivered++}
        fun pump(){repeat(100){var any=false;while(true){val raw=a.dequeue()?:break;assertTrue(b.receive(raw));any=true};while(true){val raw=b.dequeue()?:break;assertTrue(a.receive(raw));any=true};if(!any)return};error("did not settle")}
        try {
            a.announce();b.announce();pump();assertTrue(a.hasReadyPeers())
            val payload=("synthetic-"+UUID.randomUUID()).toByteArray()
            val item=PendingClip(UUID.randomUUID().toString(),System.currentTimeMillis(),"text","text/plain",payload.size.toLong())
            assertTrue(a.queue(item,payload));while(true){val raw=a.dequeue()?:break;assertTrue(b.receive(raw))}
            while(b.dequeue()!=null){} // Lose only the first attempt's receipt on this synthetic link.
            assertEquals(1,received);assertEquals(0,delivered);assertTrue(a.waitingReceipt())
            now+=30_001;assertTrue(a.receiptAgeMillis()>=30_000)
            assertFalse(a.queue(item,payload));pump();assertTrue(a.queue(item,payload));pump();assertEquals(1,received);assertEquals(1,delivered);assertFalse(a.waitingReceipt())
            a.reset();b.reset();assertFalse(a.queue(item,payload))
            a.announce();b.announce();pump();assertTrue(a.queue(item,payload));pump()
            assertEquals(1,received);assertEquals(2,delivered) // Persistent anti-replay still acknowledges a retained outbox item.
            val peer=trustA.all().keys.single();trustA.block(peer);assertFalse(a.hasReadyPeers());assertFalse(a.queue(item,payload))
        } finally {a.close();b.close()}
    }
}
