package com.clipmesh.android

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.content.ContextCompat
import rikka.shizuku.Shizuku

internal object SyncStartup {
    const val START_ON_BOOT = "start_on_boot"
    private const val ACTIVE_BOOT = "sync_active_boot"

    private fun boot(context: Context): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    fun markActive(context: Context) {
        SecurePrefs.get(context).edit().putInt(ACTIVE_BOOT, boot(context)).apply()
    }
    fun restore(context: Context, reason: RestoreReason) {
        if(!LegalGate.hasLocal(context))return
        val prefs = SecurePrefs.get(context)
        val currentBoot = boot(context)
        if (!StartupPolicy.shouldRestore(reason, prefs.getBoolean("sync_enabled", false),
                prefs.contains("endpoint"), prefs.getBoolean(START_ON_BOOT, false),
                currentBoot >= 0 && prefs.getInt(ACTIVE_BOOT, -1) == currentBoot,
                BackgroundRecovery.enabled(context))) return
        if (SyncService.isRunning) return
        if(BackgroundRecovery.wasUserStopped(context)) {
            prefs.edit().putBoolean("recovery_start_blocked",true).putString("recovery_last_request","USER_STOP_RESPECTED").apply()
            return
        }
        runCatching {
            ContextCompat.startForegroundService(context, Intent(context, SyncService::class.java).setAction(SyncService.ACTION_RESTORE))
            prefs.edit().putString("recovery_last_request",reason.name).putBoolean("recovery_start_blocked",false).apply()
        }.onFailure {
            prefs.edit().putString("sync_status", "系统暂未允许自动启动，请打开 ClipMesh 一次；配对和待发送内容保留")
                .putBoolean("recovery_start_blocked",true).apply()
        }
    }
}

class ClipMeshApplication : Application() {
    private val main = Handler(Looper.getMainLooper())
    private val received = Shizuku.OnBinderReceivedListener { main.post {
        if (BackgroundClipboard.authorized()) SyncStartup.restore(this, RestoreReason.SHIZUKU)
    } }
    override fun onCreate() {
        super.onCreate()
        SecureStorage.initialize(this)
        Shizuku.addBinderReceivedListenerSticky(received)
    }
}
