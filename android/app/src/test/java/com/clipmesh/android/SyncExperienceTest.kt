package com.clipmesh.android

import org.junit.Assert.*
import org.junit.Test

class SyncExperienceTest {
    private val connected=SyncFacts(running=true,enabled=true,lan=true)
    @Test fun firstInstallHasAnActualPairingNextStep() {
        val text=SyncExperience.summary(SyncFacts(paired=false))
        assertTrue(text.contains("尚未配对"));assertTrue(text.contains("连接手机"));assertFalse(text.contains("配对保留"))
    }
    @Test fun routePrefersLanAndFallsBackOnlyWhenCloudIsReadyAndEligible() {
        assertEquals(SyncExperience.Route.LAN,SyncExperience.route(true,true,true,0))
        assertEquals(SyncExperience.Route.CLOUD,SyncExperience.route(true,true,true,30_001))
        assertEquals(SyncExperience.Route.LAN,SyncExperience.route(true,true,false,30_001))
        assertEquals(SyncExperience.Route.CLOUD,SyncExperience.route(false,true,true,0))
        assertEquals(SyncExperience.Route.WAIT,SyncExperience.route(false,true,false,90_000))
        assertEquals(SyncExperience.Route.WAIT,SyncExperience.route(false,false,true,90_000))
    }
    @Test fun relayDoesNotMeanSecureOrDelivered() {
        val message=SyncExperience.summary(connected)
        assertTrue(message.contains("安全会话尚未就绪"));assertFalse(message.contains("已送达"))
    }
    @Test fun offlineAndLockTakePriorityOverStaleSessions() {
        assertTrue(SyncExperience.summary(connected.copy(network=false,secureLan=true,pending=3)).contains("网络不可用"))
        assertTrue(SyncExperience.summary(connected.copy(unlocked=false,network=false,secureLan=true)).contains("锁屏"))
    }
    @Test fun serviceStoppedNeverUsesStaleReadyFlags() {
        assertTrue(SyncExperience.summary(connected.copy(running=false,secureLan=true)).contains("中断"))
    }
    @Test fun approvalAndCloudAreSeparate() {
        assertTrue(SyncExperience.summary(connected.copy(approval=true)).contains("批准"))
        assertTrue(SyncExperience.summary(connected.copy(secureCloud=true)).contains("云端 安全会话就绪"))
    }
    @Test fun deliveryRequiresReceiptAndExpires() {
        assertFalse(SyncExperience.summary(connected.copy(secureLan=true)).contains("已送达"))
        assertTrue(SyncExperience.summary(connected.copy(secureLan=true,deliveredAt=100),200).contains("已送达"))
        assertFalse(SyncExperience.summary(connected.copy(secureLan=true,deliveredAt=100),70_000).contains("已送达"))
    }
    @Test fun queueReceiptAndTimeoutHaveDifferentFeedback() {
        assertTrue(SyncExperience.summary(connected.copy(secureLan=true,pending=2)).contains("待发送 2"))
        assertTrue(SyncExperience.summary(connected.copy(secureLan=true,pending=2,inFlight=true)).contains("等待接收方安全回执"))
        assertTrue(SyncExperience.summary(connected.copy(secureLan=true,pending=2,inFlight=true,receiptAgeMs=30_000)).contains("超时"))
    }
    @Test fun diagnosticsRejectFreeFormErrorText() {
        val secret="private-address?token=synthetic-secret"
        val d=SyncExperience.diagnostic(connected.copy(error=secret,pending=999),35,true,false,false)
        assertFalse(d.contains(secret));assertTrue(d.contains("pending=128"));assertTrue(d.contains("error=none"))
    }
    @Test fun pairingErrorsExplainRecoveryWithoutEchoingException() {
        val secret="token=synthetic-secret"
        for(error in listOf(java.net.ConnectException(secret),java.net.SocketTimeoutException(secret),PairingResponseException(410),IllegalArgumentException(secret))) {
            val text=PairingFeedback.failure(error);assertFalse(text.contains(secret));assertTrue(text.contains("保留"))
        }
    }
}
