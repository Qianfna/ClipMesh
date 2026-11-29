package com.clipmesh.android

import org.junit.Assert.*
import org.junit.Test

class BackgroundRecoveryTest {
    @Test fun automaticRecoveryRequiresBothUserChoiceAndActiveSync() {
        for(active in listOf(false,true))for(choice in listOf(false,true)) {
            assertEquals(active&&choice,BackgroundRecovery.sticky(active,choice))
            assertEquals(active&&choice,BackgroundRecovery.keepAfterTaskRemoved(active,choice))
        }
    }
    @Test fun bootAndProcessRecoveryAreIndependent() {
        assertTrue(StartupPolicy.shouldRestore(RestoreReason.BOOT,true,true,true,false,false))
        assertFalse(StartupPolicy.shouldRestore(RestoreReason.BOOT,true,true,false,true,true))
        assertFalse(StartupPolicy.shouldRestore(RestoreReason.SHIZUKU,true,true,true,true,false))
        assertTrue(StartupPolicy.shouldRestore(RestoreReason.SHIZUKU,true,true,false,true,true))
        assertFalse(StartupPolicy.shouldRestore(RestoreReason.PACKAGE_REPLACED,true,true,false,true,false))
    }
    @Test fun stopUnpairAndMissingBootConsentNeverRestore() {
        for(reason in RestoreReason.entries)for(recover in listOf(false,true))for(boot in listOf(false,true)) {
            assertFalse(StartupPolicy.shouldRestore(reason,false,true,boot,true,recover))
            assertFalse(StartupPolicy.shouldRestore(reason,true,false,boot,true,recover))
        }
        assertFalse(StartupPolicy.shouldRestore(RestoreReason.SHIZUKU,true,true,false,false,true))
    }
    @Test fun onlyNewUserStopsBlockAutomaticRecovery() {
        assertTrue(BackgroundRecovery.userStopBlocksAutomatic(100,101,true))
        assertFalse(BackgroundRecovery.userStopBlocksAutomatic(101,100,true))
        assertFalse(BackgroundRecovery.userStopBlocksAutomatic(100,101,false))
        assertFalse(BackgroundRecovery.userStopBlocksAutomatic(0,0,true))
    }
}
