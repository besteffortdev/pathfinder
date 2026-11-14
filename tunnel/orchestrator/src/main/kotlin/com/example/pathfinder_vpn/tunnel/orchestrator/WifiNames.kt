package com.example.pathfinder_vpn.tunnel.orchestrator

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.example.pathfinder_vpn.core.model.normalizeSsid
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Why Wi-Fi names may be hidden: Android shows them only with location access and location on. */
data class WifiNameAccess(val precise: Boolean, val allTheTime: Boolean, val locationOn: Boolean) {
    /** Names readable even when the app is in the background, as rules need. */
    val complete: Boolean get() = precise && allTheTime && locationOn
}

fun Context.wifiNameAccess(): WifiNameAccess {
    fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    return WifiNameAccess(
        precise = granted(Manifest.permission.ACCESS_FINE_LOCATION),
        allTheTime = granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
        locationOn = getSystemService(LocationManager::class.java)?.isLocationEnabled == true,
    )
}

/**
 * A network callback whose [NetworkCapabilities] keep the Wi-Fi name: Android 12+ needs
 * FLAG_INCLUDE_LOCATION_INFO, a constructor Android 11 does not have.
 */
fun wifiNetworkCallback(
    onCapabilities: (Network, NetworkCapabilities) -> Unit,
    onLost: (Network) -> Unit = {},
): ConnectivityManager.NetworkCallback {
    val changed = onCapabilities
    val lost = onLost
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = changed(network, caps)
            override fun onLost(network: Network) = lost(network)
        }
    } else {
        object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = changed(network, caps)
            override fun onLost(network: Network) = lost(network)
        }
    }
}

/** The SSID of a Wi-Fi network, or null when Android hides it. */
fun Context.ssidOf(caps: NetworkCapabilities): String? {
    if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        caps.transportInfo as? WifiInfo
    } else {
        @Suppress("DEPRECATION")
        getSystemService(WifiManager::class.java)?.connectionInfo
    }
    return normalizeSsid(info?.ssid)
}

/** The name of the Wi-Fi network the device is on now, for "Add this network"; null if none or hidden. */
@SuppressLint("MissingPermission") // ACCESS_NETWORK_STATE is declared by tunnel/service
suspend fun Context.currentWifiSsid(): String? {
    val connectivity = getSystemService(ConnectivityManager::class.java) ?: return null
    val request = NetworkRequest.Builder()
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .build()
    var callback: ConnectivityManager.NetworkCallback? = null
    return try {
        withTimeoutOrNull(2_000) {
            suspendCancellableCoroutine { continuation ->
                // Called at once for a Wi-Fi network that is already up.
                val registered = wifiNetworkCallback({ _, caps ->
                    if (continuation.isActive) continuation.resume(ssidOf(caps))
                })
                callback = registered
                connectivity.registerNetworkCallback(request, registered)
            }
        }
    } finally {
        callback?.let(connectivity::unregisterNetworkCallback)
    }
}

/**
 * Names of the Wi-Fi networks in range, strongest first, from the last scan (precise location
 * needed). Android 10+ no longer lets apps read the device's saved networks, so this is the
 * nearest thing to "the phone's known Wi-Fi". Hidden networks are left out.
 */
@SuppressLint("MissingPermission") // callers ask for location first; without it the list is empty
fun Context.nearbyWifiSsids(): List<String> {
    val wifi = getSystemService(WifiManager::class.java) ?: return emptyList()
    val results = try {
        wifi.scanResults.orEmpty()
    } catch (_: SecurityException) {
        return emptyList()
    }
    return results.sortedByDescending { it.level }
        .mapNotNull { result ->
            val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                result.wifiSsid?.toString()
            } else {
                @Suppress("DEPRECATION") result.SSID
            }
            normalizeSsid(name)
        }
        .distinct()
}

/** Asks for a new scan; Android allows four every two minutes and may refuse. */
fun Context.requestWifiScan(): Boolean = try {
    @Suppress("DEPRECATION") // still the only way to ask; throttled by the system
    getSystemService(WifiManager::class.java)?.startScan() == true
} catch (_: SecurityException) {
    false
}
