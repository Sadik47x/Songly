package com.songly.music.social

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

data class DiscoveredLanDevice(
    val serviceName: String,
    val displayName: String,
    val hostAddress: String,
    val port: Int
)

/**
 * Zero-cloud Wi-Fi device discovery via Android [NsdManager] advertising `_songly._tcp.`
 * with defensive [WifiManager.MulticastLock] management for router & hotspot links.
 */
@Singleton
class LanDiscoveryManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private val _devices = MutableStateFlow<List<DiscoveredLanDevice>>(emptyList())
    val devices: StateFlow<List<DiscoveredLanDevice>> = _devices.asStateFlow()

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private var regListener: NsdManager.RegistrationListener? = null
    private var discListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private fun acquireMulticastLock() {
        runCatching {
            val lock = multicastLock ?: wifiManager?.createMulticastLock("songly_lan_mdns")?.apply {
                setReferenceCounted(false)
            }?.also { multicastLock = it }
            if (lock != null && !lock.isHeld) {
                lock.acquire()
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true && regListener == null && discListener == null) {
                multicastLock?.release()
            }
        }
    }

    fun registerHost(serviceName: String, port: Int) {
        unregisterHost()
        val mgr = nsdManager ?: return
        acquireMulticastLock()
        val info = NsdServiceInfo().apply {
            this.serviceName = serviceName
            this.serviceType = SERVICE_TYPE
            this.port = port
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                Timber.d("SONGLY LAN host registered: ${serviceInfo.serviceName}:$port")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Timber.w("SONGLY LAN register failed: $errorCode")
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        regListener = listener
        runCatching { mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    fun unregisterHost() {
        val mgr = nsdManager ?: return
        val listener = regListener ?: return
        regListener = null
        runCatching { mgr.unregisterService(listener) }
        releaseMulticastLock()
    }

    fun startDiscovery() {
        stopDiscovery()
        val mgr = nsdManager ?: return
        acquireMulticastLock()
        _devices.value = emptyList()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                _isDiscovering.value = true
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.contains("songly", ignoreCase = true)) return
                resolveLegacy(mgr, serviceInfo)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                _devices.value = _devices.value.filterNot { it.serviceName == serviceInfo.serviceName }
            }

            override fun onDiscoveryStopped(serviceType: String) {
                _isDiscovering.value = false
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                _isDiscovering.value = false
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                _isDiscovering.value = false
            }
        }
        discListener = listener
        runCatching { mgr.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    @Suppress("DEPRECATION")
    private fun resolveLegacy(mgr: NsdManager, serviceInfo: NsdServiceInfo) {
        runCatching {
            mgr.resolveService(
                serviceInfo,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        val ip = resolved.host?.hostAddress ?: return
                        val entry = DiscoveredLanDevice(
                            serviceName = resolved.serviceName,
                            displayName = resolved.serviceName.removePrefix("SONGLY_").ifBlank { resolved.serviceName },
                            hostAddress = ip,
                            port = resolved.port
                        )
                        val existing = _devices.value.filterNot { it.serviceName == entry.serviceName }
                        _devices.value = existing + entry
                    }
                }
            )
        }
    }

    fun stopDiscovery() {
        val mgr = nsdManager ?: return
        val listener = discListener
        discListener = null
        _isDiscovering.value = false
        if (listener != null) {
            runCatching { mgr.stopServiceDiscovery(listener) }
        }
        releaseMulticastLock()
    }

    private companion object {
        const val SERVICE_TYPE = "_songly._tcp."
    }
}
