package com.clipmesh.android

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager

internal object DeviceSecurity {
    @Volatile var screenSuspended=false
    fun locked(context: Context): Boolean = screenSuspended || context.getSystemService(KeyguardManager::class.java).isDeviceLocked || context.getSystemService(KeyguardManager::class.java).isKeyguardLocked || !context.getSystemService(PowerManager::class.java).isInteractive
    fun requireUnlocked(context: Context){if(locked(context))throw SecurityException("设备已锁屏，ClipMesh 已暂停解密和同步")}
}
