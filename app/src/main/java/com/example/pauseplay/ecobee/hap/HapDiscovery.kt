package com.example.pauseplay.ecobee.hap

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

data class DiscoveredHapEndpoint(
    val serviceName: String,
    val ip: String,
    val port: Int,
    val pairingId: String,
)

/**
 * Resolves `_hap._tcp.` accessories on the local LAN via Android NsdManager,
 * matching the HAP TXT record `id=<AccessoryPairingID>`.
 */
object HapDiscovery {
    private const val TAG = "HapDiscovery"
    private const val SERVICE_TYPE = "_hap._tcp."

    suspend fun discoverByPairingId(
        context: Context,
        targetPairingId: String,
        timeoutMs: Long = 3_500L,
    ): DiscoveredHapEndpoint? = withTimeoutOrNull(timeoutMs) {
        val normalizedTarget = targetPairingId.trim().lowercase()
        val nsdManager = context.applicationContext.getSystemService(NsdManager::class.java)
            ?: return@withTimeoutOrNull null

        suspendCancellableCoroutine { cont ->
            val resolved = AtomicBoolean(false)
            val executor = Executors.newSingleThreadExecutor()
            val registeredCallbacks = CopyOnWriteArrayList<Any>()

            var discoveryListener: NsdManager.DiscoveryListener? = null

            fun cleanup() {
                discoveryListener?.let { listener ->
                    runCatching { nsdManager.stopServiceDiscovery(listener) }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    registeredCallbacks.forEach { cb ->
                        runCatching {
                            nsdManager.unregisterServiceInfoCallback(
                                cb as NsdManager.ServiceInfoCallback,
                            )
                        }
                    }
                }
                registeredCallbacks.clear()
                executor.shutdownNow()
            }

            fun checkResolvedInfo(info: NsdServiceInfo) {
                val txtIdBytes = info.attributes["id"] ?: return
                val txtId = txtIdBytes.toString(Charsets.UTF_8).trim().lowercase()
                if (txtId != normalizedTarget) return

                val address = selectPreferredAddress(info) ?: return
                val port = info.port
                if (port !in 1..65535) return

                if (resolved.compareAndSet(false, true)) {
                    Log.d(TAG, "Resolved HAP accessory $txtId -> $address:$port")
                    cleanup()
                    if (cont.isActive) {
                        cont.resume(
                            DiscoveredHapEndpoint(
                                serviceName = info.serviceName,
                                ip = address,
                                port = port,
                                pairingId = txtId,
                            ),
                        )
                    }
                }
            }

            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {
                    Log.d(TAG, "NSD discovery started for $regType")
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (resolved.get()) return
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        val callback = object : NsdManager.ServiceInfoCallback {
                            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit
                            override fun onServiceUpdated(updatedInfo: NsdServiceInfo) {
                                checkResolvedInfo(updatedInfo)
                            }
                            override fun onServiceLost() = Unit
                            override fun onServiceInfoCallbackUnregistered() = Unit
                        }
                        registeredCallbacks.add(callback)
                        runCatching {
                            nsdManager.registerServiceInfoCallback(serviceInfo, executor, callback)
                        }
                    } else {
                        @Suppress("DEPRECATION")
                        nsdManager.resolveService(
                            serviceInfo,
                            object : NsdManager.ResolveListener {
                                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                                override fun onServiceResolved(info: NsdServiceInfo) {
                                    checkResolvedInfo(info)
                                }
                            },
                        )
                    }
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
                override fun onDiscoveryStopped(serviceType: String) = Unit

                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    Log.w(TAG, "NSD start discovery failed: $errorCode")
                    if (resolved.compareAndSet(false, true)) {
                        cleanup()
                        if (cont.isActive) cont.resume(null)
                    }
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                    runCatching { nsdManager.stopServiceDiscovery(this) }
                }
            }

            discoveryListener = listener
            cont.invokeOnCancellation {
                if (resolved.compareAndSet(false, true)) {
                    cleanup()
                }
            }

            runCatching {
                nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            }.onFailure { error ->
                Log.e(TAG, "Failed to initiate NSD discovery", error)
                if (resolved.compareAndSet(false, true)) {
                    cleanup()
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private fun selectPreferredAddress(info: NsdServiceInfo): String? {
        val addresses: List<InetAddress> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            info.hostAddresses
        } else {
            @Suppress("DEPRECATION")
            listOfNotNull(info.host)
        }
        val ipv4 = addresses.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
        return (ipv4 ?: addresses.firstOrNull { !it.isLoopbackAddress })?.hostAddress
    }
}
