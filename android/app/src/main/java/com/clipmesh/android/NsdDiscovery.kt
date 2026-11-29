package com.clipmesh.android

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper

class NsdDiscovery(private val context: Context, private val onFound: (String) -> Unit) {
    private val manager = context.getSystemService(NsdManager::class.java)
    private var listener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { stop() }
    fun start() {
        stop()
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onServiceFound(info: NsdServiceInfo) { if (info.serviceType == "_clipmesh._tcp.") manager.resolveService(info, resolver) }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { stop() }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) { stop() }
        }
        listener = discovery
        manager.discoverServices("_clipmesh._tcp.", NsdManager.PROTOCOL_DNS_SD, discovery)
        handler.postDelayed(timeout, 10000)
    }
    fun stop() { handler.removeCallbacks(timeout); listener?.let { runCatching { manager.stopServiceDiscovery(it) } }; listener = null; multicastLock?.let { runCatching { if (it.isHeld) it.release() } }; multicastLock = null }
    private val resolver = object : NsdManager.ResolveListener {
        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
            val host = serviceInfo.host?.hostAddress ?: return
            val address = if (host.contains(':')) "[$host]" else host
            handler.post { onFound("ws://$address:${serviceInfo.port}/v1/connect"); stop() }
        }
    }
}
