package com.clipmesh.android

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper

internal class PairingDiscovery(context: Context, private val onFound: (String, String) -> Unit) {
    private val manager = context.getSystemService(NsdManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var listener: NsdManager.DiscoveryListener? = null
    private val timeout = Runnable { stop() }
    fun start() {
        stop()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                if (info.serviceType == "_clipmesh-pair._tcp.") @Suppress("DEPRECATION") manager.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(service: NsdServiceInfo, error: Int) = Unit
                    override fun onServiceResolved(service: NsdServiceInfo) {
                        @Suppress("DEPRECATION") val host = service.host?.hostAddress ?: return
                        val address = if (host.contains(':')) "[$host]" else host
                        handler.post { onFound(service.serviceName, "http://$address:${service.port}") }
                    }
                })
            }
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) { stop() }
            override fun onStopDiscoveryFailed(type: String, error: Int) { this@PairingDiscovery.listener = null }
        }
        this.listener = listener
        manager.discoverServices("_clipmesh-pair._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
        handler.postDelayed(timeout, 15000)
    }
    fun stop() {
        handler.removeCallbacks(timeout)
        val old = listener; listener = null
        if (old != null) runCatching { manager.stopServiceDiscovery(old) }
    }
}
