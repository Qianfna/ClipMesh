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
        val prefs = context.getSharedPreferences("clipmesh", Context.MODE_PRIVATE)
        if (!valid(prefs.getString("endpoint", "") ?: "", AndroidIdentity.deviceId(context),
                prefs.getString("token", "") ?: "", prefs.getString(SyncService.EXTRA_ENCRYPTION_KEY, "") ?: "")) return false
        prefs.edit().putBoolean("sync_enabled", true).putBoolean("auto_connect", true).apply()
        SyncStartup.markActive(context)
        context.startForegroundService(Intent(context, SyncService::class.java).setAction(SyncService.ACTION_CONNECT))
        return true
    }
    fun importPairing(context: Context, uri: Uri?): Boolean {
        val pairing = PairingPayload.parse(uri) ?: return false
        val ownId = AndroidIdentity.deviceId(context)
        if (!valid(pairing.endpoint, ownId, pairing.token, pairing.encryptionKey)) return false
        context.getSharedPreferences("clipmesh", Context.MODE_PRIVATE).edit()
            .putString("endpoint", pairing.endpoint).putString("token", pairing.token)
            .putString(SyncService.EXTRA_ENCRYPTION_KEY, pairing.encryptionKey)
            .putString("peer_signing_public", pairing.signingPublicKey ?: "")
            .putString("device_id", if (ownId == pairing.deviceId) java.util.UUID.randomUUID().toString() else ownId).apply()
        return true
    }
}
