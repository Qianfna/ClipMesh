package com.clipmesh.android

import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager

internal object DeviceEnvironment {
    @Suppress("DEPRECATION")
    fun foregroundService(context: Context): Boolean? = runCatching {
        context.getSystemService(android.app.ActivityManager::class.java).getRunningServices(16)
            .firstOrNull { it.service.className==SyncService::class.java.name }?.foreground
    }.getOrNull()
    fun network(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        cm.activeNetwork != null
    }.getOrDefault(false)
    fun wifi(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.let {
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        } == true
    }.getOrDefault(false)
    fun notifications(context: Context): Boolean {
        val nm = context.getSystemService(NotificationManager::class.java)
        return nm.areNotificationsEnabled() && (nm.getNotificationChannel("sync")?.importance ?: 1) != NotificationManager.IMPORTANCE_NONE
    }
    fun batteryExempt(context: Context): Boolean = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    fun facts(context: Context): SyncFacts {
        val p = SecurePrefs.get(context)
        return SyncFacts(SyncService.isRunning, p.getBoolean("sync_enabled",false), !DeviceSecurity.locked(context),
            network(context), p.getBoolean("state_lan",false), p.getBoolean("state_cloud",false),
            p.getBoolean("state_secure_lan",false), p.getBoolean("state_secure_cloud",false),
            p.getBoolean("state_approval",false), p.getInt("state_pending",0), p.getBoolean("state_receipt",false),
            p.getLong("state_receipt_age",0), p.getLong("state_delivered",0), p.getString("state_error", "") ?: "",
            paired=runCatching{!p.getString("endpoint", "").isNullOrBlank()}.getOrDefault(false))
    }
    fun diagnostic(context: Context): String {
        val p=SecurePrefs.get(context)
        return SyncExperience.diagnostic(facts(context),android.os.Build.VERSION.SDK_INT,
            notifications(context),batteryExempt(context),p.getBoolean("capture_enhanced",false) && SyncService.isRunning)+
            "\nforegroundService=${foregroundService(context)?.toString() ?: "unknown"}"+
            "\nbackgroundRestricted=${context.getSystemService(android.app.ActivityManager::class.java).isBackgroundRestricted}"+
            "\nbootRequested=${p.getBoolean(SyncStartup.START_ON_BOOT,false)}\nrecoveryRequested=${p.getBoolean(BackgroundRecovery.RECOVER,false)}"+
            "\nrecentsHiddenRequested=${p.getBoolean(BackgroundRecovery.HIDE_RECENTS,false)}"
    }
    fun captureHelp(context: Context): String = if (SyncService.isRunning && SecurePrefs.get(context).getBoolean("capture_enhanced",false))
        "增强捕获已连接；实际发送仍需网络、安全会话及回执。锁屏时暂停，授权撤销或服务退出后会受限。"
        else "普通模式：在来源应用点“分享”并选择 ClipMesh，或回到此首页点“发送当前剪贴板”。后台无法自动读取其他应用的复制内容；通知和电池设置不会增加剪贴板权限。"
}
