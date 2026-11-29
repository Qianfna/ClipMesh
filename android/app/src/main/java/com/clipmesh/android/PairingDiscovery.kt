package com.clipmesh.android

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper

internal class PairingDiscovery(context: Context, private val onFound: (String, String) -> Unit,
    private val onFinished: (Boolean) -> Unit = {}) {
    private val manager = context.getSystemService(NsdManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var listener: NsdManager.DiscoveryListener? = null
    private val wifi = context.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
    private var multicast: android.net.wifi.WifiManager.MulticastLock? = null
    private var generation = 0
    private var found = false
    private val timeout = Runnable { val result = found; stop(); onFinished(result) }
    fun start() {
        stop()
        val epoch = generation
        found = false
        multicast = runCatching { wifi.createMulticastLock("clipmesh-discovery").apply { setReferenceCounted(false); acquire() } }.getOrNull()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                if (info.serviceType == "_clipmesh-pair._tcp.") @Suppress("DEPRECATION") manager.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(service: NsdServiceInfo, error: Int) = Unit
                    override fun onServiceResolved(service: NsdServiceInfo) {
                        @Suppress("DEPRECATION") val host = service.host?.hostAddress ?: return
                        val address = if (host.contains(':')) "[$host]" else host
                        handler.post { if (epoch == generation && this@PairingDiscovery.listener != null) {
                            found = true; onFound(service.serviceName, "http://$address:${service.port}")
                        } }
                    }
                })
            }
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) { handler.post { if(epoch==generation){stop();onFinished(false)} } }
            override fun onStopDiscoveryFailed(type: String, error: Int) { this@PairingDiscovery.listener = null }
        }
        this.listener = listener
        try { manager.discoverServices("_clipmesh-pair._tcp.", NsdManager.PROTOCOL_DNS_SD, listener) }
        catch (_: Exception) { stop(); onFinished(false); return }
        handler.postDelayed(timeout, 15000)
    }
    fun stop() {
        generation++
        handler.removeCallbacks(timeout)
        multicast?.let { runCatching { if(it.isHeld)it.release() } }; multicast = null
        val old = listener; listener = null
        if (old != null) runCatching { manager.stopServiceDiscovery(old) }
    }
}
