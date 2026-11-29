package com.clipmesh.android

import android.app.ActivityManager
import android.content.Context
import android.content.Intent

/** User choices do not grant clipboard access or override Android's stopped state. */
internal object BackgroundRecovery {
    const val RECOVER = "recover_after_system_kill"
    const val HIDE_RECENTS = "hide_from_recents"
    const val USER_START = "recovery_user_start"
    fun enabled(context: Context): Boolean = SecurePrefs.get(context).getBoolean(RECOVER,false)
    fun sticky(syncEnabled: Boolean,recover: Boolean): Boolean = syncEnabled && recover
    fun keepAfterTaskRemoved(syncEnabled: Boolean,recover: Boolean): Boolean = syncEnabled && recover
    fun userStopBlocksAutomatic(userStart: Long,exitTime: Long,userRequested: Boolean): Boolean = userRequested && exitTime>0 && exitTime>userStart
    fun wasUserStopped(context: Context): Boolean = runCatching {
        val p=SecurePrefs.get(context)
        val exits=context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName,0,8)
        exits.any { it.processName==context.packageName && userStopBlocksAutomatic(p.getLong(USER_START,0),it.timestamp,it.reason==android.app.ApplicationExitInfo.REASON_USER_REQUESTED) }
    }.getOrDefault(false)

    fun applyRecents(context: Context): Boolean? = runCatching {
        val hide=LegalGate.hasLocal(context) && SecurePrefs.get(context).getBoolean(HIDE_RECENTS,false)
        val tasks=context.getSystemService(ActivityManager::class.java).appTasks
        tasks.forEach { it.setExcludeFromRecents(hide) }
        if(tasks.isEmpty()) null else tasks.all { (it.taskInfo.baseIntent.flags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS != 0)==hide }
    }.getOrNull()
}
