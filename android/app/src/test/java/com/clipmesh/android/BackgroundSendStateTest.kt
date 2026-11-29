package com.clipmesh.android

import org.junit.Assert.*
import org.junit.Test

class BackgroundSendStateTest {
    @Test fun noAuthorizationIsExplicitlyForegroundOnly() {
        assertTrue(BackgroundSendState().summary().startsWith("普通模式"))
        assertFalse(BackgroundSendState().enhancedReady())
    }
    @Test fun optionalShizukuFailureDoesNotHideWorkingComputerAuthorization() {
        val state = BackgroundSendState()
        state.adb(true, "computer ready")
        assertEquals("computer ready", state.shizuku(false, "Shizuku missing"))
    }
    @Test fun computerDisconnectFallsBackToStillWorkingShizuku() {
        val state = BackgroundSendState()
        state.shizuku(true, "Shizuku ready")
        state.adb(true, "computer ready")
        assertEquals("Shizuku ready", state.adb(false, "computer disconnected"))
    }
    @Test fun losingBothListenersClearsReadinessAndKeepsRecoveryInstruction() {
        val state = BackgroundSendState()
        state.shizuku(true, "Shizuku ready")
        state.adb(false, "reauthorize computer")
        val result = state.shizuku(false, "Shizuku stopped")
        assertTrue(result.startsWith("普通模式"))
        assertFalse(state.enhancedReady())
        assertTrue(result.contains("reauthorize computer"))
        assertFalse(result.contains("ready"))
    }
    @Test fun pendingBindIsDifferentFromRegisteredListener() {
        val state = BackgroundSendState()
        assertTrue(state.shizuku(false, "binding").startsWith("普通模式"))
        assertEquals("registered", state.shizuku(true, "registered"))
        assertTrue(state.shizuku(false, "timeout").contains("timeout"))
    }
}
