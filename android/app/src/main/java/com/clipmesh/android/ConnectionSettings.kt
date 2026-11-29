package com.clipmesh.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64

internal object ConnectionSettings {
    fun valid(endpoint: String, id: String, token: String, encodedKey: String): Boolean {
        val uri = runCatching { Uri.parse(endpoint) }.getOrNull()
        val key = runCatching { Base64.decode(encodedKey, Base64.DEFAULT) }.getOrNull()
        return uri?.scheme in listOf("ws", "wss") && !uri?.host.isNullOrBlank() &&
            id.isNotBlank() && token.isNotBlank() && key?.size == 32
    }
    fun connect(context: Context): Boolean {
        val prefs = SecurePrefs.get(context)
        if (!valid(prefs.getString("endpoint", "") ?: "", AndroidIdentity.deviceId(context),
                prefs.getString("token", "") ?: "", prefs.getString(SyncService.EXTRA_ENCRYPTION_KEY, "") ?: "")) return false
        prefs.edit().putLong(BackgroundRecovery.USER_START,System.currentTimeMillis()).apply()
        context.startForegroundService(Intent(context, SyncService::class.java).setAction(SyncService.ACTION_CONNECT))
        prefs.edit().putBoolean("sync_enabled", true).putBoolean("auto_connect", true).apply()
        SyncStartup.markActive(context)
        return true
    }
    fun importPairing(context: Context, uri: Uri?): Boolean {
        val pairing = PairingPayload.parse(uri) ?: return false
        val ownId = AndroidIdentity.deviceId(context)
        if (ownId == pairing.deviceId || !valid(pairing.endpoint, ownId, pairing.token, pairing.encryptionKey)) return false
        SecurePrefs.get(context).edit()
            .putString("endpoint", pairing.endpoint).putString("token", pairing.token)
            .putString(SyncService.EXTRA_ENCRYPTION_KEY, pairing.encryptionKey)
            .putString("peer_signing_public", pairing.signingPublicKey ?: "")
            .putString("device_id", ownId).apply()
        return true
    }
}
