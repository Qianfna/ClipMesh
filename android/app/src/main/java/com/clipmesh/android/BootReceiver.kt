package com.clipmesh.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> SyncStartup.restore(context, RestoreReason.BOOT)
            Intent.ACTION_MY_PACKAGE_REPLACED -> SyncStartup.restore(context, RestoreReason.PACKAGE_REPLACED)
        }
    }
}
