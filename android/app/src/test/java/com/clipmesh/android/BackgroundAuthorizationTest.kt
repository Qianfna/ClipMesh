package com.clipmesh.android

import org.junit.Assert.*
import org.junit.Test

class BackgroundAuthorizationTest {
    @Test fun savedGrantSurvivesOfflineServerButCannotReadUntilItReturns() {
        val waiting = BackgroundAuthorization.resolve(false, false, true)
        assertEquals(BackgroundAuthorization.WAITING, waiting)
        assertFalse(waiting.canBind)
        assertTrue(waiting.description.contains("无需再次授权"))
        assertEquals(BackgroundAuthorization.SAVED, BackgroundAuthorization.resolve(true, true, true))
    }
    @Test fun staleSavedGrantNeverOverridesRevokedLivePermission() {
        assertEquals(BackgroundAuthorization.REQUIRED, BackgroundAuthorization.resolve(true, false, true))
        assertFalse(BackgroundAuthorization.resolve(true, false, true).canBind)
    }
    @Test fun oneTimeGrantIsNotPresentedAsPermanent() {
        val access = BackgroundAuthorization.resolve(true, true, false)
        assertEquals(BackgroundAuthorization.SESSION, access)
        assertTrue(access.canBind)
        assertTrue(access.description.contains("本次授权"))
        assertEquals(BackgroundAuthorization.UNAVAILABLE, BackgroundAuthorization.resolve(false, false, false))
    }
    @Test fun recoveryKeepsTryingWithBoundedRateBeyondThreeFailures() {
        val retry = BackgroundRetry()
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 16000L, 32000L, 60000L), (1..7).map { retry.nextDelayMillis() })
        repeat(10000) { assertEquals(60000L, retry.nextDelayMillis()) }
        retry.reset(); assertEquals(1000L, retry.nextDelayMillis())
    }
    @Test fun bootSwitchIsRespectedForEveryRestoreSource() {
        for (reason in RestoreReason.entries) {
            assertFalse(StartupPolicy.shouldRestore(reason, true, true, false, false))
            assertTrue(StartupPolicy.shouldRestore(reason, true, true, true, false))
        }
    }
    @Test fun explicitStopAndUnpairedDeviceCannotBeRestartedByAnyEvent() {
        for (reason in RestoreReason.entries) for (boot in listOf(false, true)) for (sameBoot in listOf(false, true)) {
            assertFalse(StartupPolicy.shouldRestore(reason, false, true, boot, sameBoot))
            assertFalse(StartupPolicy.shouldRestore(reason, true, false, boot, sameBoot))
        }
    }
    @Test fun disablingNextBootDoesNotPreventCurrentSessionRecoveryOrUpdate() {
        assertTrue(StartupPolicy.shouldRestore(RestoreReason.SHIZUKU, true, true, false, true))
        assertTrue(StartupPolicy.shouldRestore(RestoreReason.PACKAGE_REPLACED, true, true, false, true))
        assertFalse(StartupPolicy.shouldRestore(RestoreReason.BOOT, true, true, false, true))
    }
}
