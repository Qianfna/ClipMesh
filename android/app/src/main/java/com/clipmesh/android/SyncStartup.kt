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
        context.getSharedPreferences("clipmesh", Context.MODE_PRIVATE).edit().putInt(ACTIVE_BOOT, boot(context)).apply()
    }
    fun restore(context: Context, reason: RestoreReason) {
        val prefs = context.getSharedPreferences("clipmesh", Context.MODE_PRIVATE)
        val currentBoot = boot(context)
        if (!StartupPolicy.shouldRestore(reason, prefs.getBoolean("sync_enabled", false),
                !prefs.getString("endpoint", "").isNullOrBlank(), prefs.getBoolean(START_ON_BOOT, false),
                currentBoot >= 0 && prefs.getInt(ACTIVE_BOOT, -1) == currentBoot)) return
        if (SyncService.isRunning) return
        runCatching {
            ContextCompat.startForegroundService(context, Intent(context, SyncService::class.java).setAction(SyncService.ACTION_RESTORE))
        }.onFailure {
            prefs.edit().putString("sync_status", "系统暂未允许自动启动，请打开 ClipMesh 一次；已有授权保留").apply()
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
        Shizuku.addBinderReceivedListenerSticky(received)
    }
}
