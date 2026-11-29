package com.clipmesh.android

import android.net.Uri
import android.util.Base64
import org.json.JSONObject

data class PairingPayload(val endpoint: String, val deviceId: String, val token: String, val encryptionKey: String, val signingPublicKey: String?) {
    fun toUri(): Uri = Uri.parse("clipmesh://pair?data=" + Base64.encodeToString(JSONObject().put("endpoint", endpoint).put("deviceId", deviceId).put("token", token).put("encryptionKey", encryptionKey).put("signingPublicKey", signingPublicKey ?: "").toString().toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
    companion object {
        fun parse(uri: Uri?): PairingPayload? {
            if (uri?.scheme != "clipmesh" || uri.host != "pair") return null
            return try { val raw = Base64.decode(uri.getQueryParameter("data") ?: return null, Base64.URL_SAFE); val json = JSONObject(String(raw)); PairingPayload(json.getString("endpoint"), json.getString("deviceId"), json.getString("token"), json.getString("encryptionKey"), json.optString("signingPublicKey").ifBlank { null }) } catch (_: Exception) { null }
        }
    }
}
