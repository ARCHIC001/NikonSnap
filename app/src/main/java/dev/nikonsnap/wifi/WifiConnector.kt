package dev.nikonsnap.wifi

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import java.net.Socket

sealed interface WifiConnectionState {
    data object Idle : WifiConnectionState
    data object Requesting : WifiConnectionState
    data object Connecting : WifiConnectionState
    data class Connected(val network: Network, val ssid: String?) : WifiConnectionState
    data class Failed(val message: String) : WifiConnectionState
    data object UserCancelled : WifiConnectionState
}

/**
 * Connects the phone to the camera's Wi-Fi hotspot via WifiNetworkSpecifier
 * (API 29+; we are minSdk 33). The camera AP has no internet, so the request
 * explicitly drops the INTERNET capability.
 */
class WifiConnector(private val context: Context) {

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    fun hasNearbyWifiPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Opens the system network-picker dialog filtered by [ssidPrefix] (or any
     * Wi-Fi network when null) and emits the connection result.
     */
    fun connectToCamera(ssidPrefix: String? = "NIKON_"): Flow<WifiConnectionState> = callbackFlow {
        val specifier = WifiNetworkSpecifier.Builder()
            .apply {
                if (ssidPrefix != null) {
                    setSsidPattern(android.os.PatternMatcher(ssidPrefix, android.os.PatternMatcher.PATTERN_PREFIX))
                }
            }
            .build()

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            .build()

        var released = false
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(WifiConnectionState.Connected(network, currentSsid()))
            }

            override fun onLost(network: Network) {
                trySend(WifiConnectionState.Failed("Wi-Fi 连接已断开"))
            }

            override fun onUnavailable() {
                trySend(WifiConnectionState.UserCancelled)
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    // no-op; keep the callback registered
                }
            }
        }

        connectivityManager.requestNetwork(request, callback)
        trySend(WifiConnectionState.Requesting)

        awaitClose {
            if (!released) {
                released = true
                try {
                    connectivityManager.unregisterNetworkCallback(callback)
                } catch (_: Exception) {}
            }
        }
    }

    private fun currentSsid(): String? = try {
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE)
            as android.net.wifi.WifiManager
        wifiManager.connectionInfo?.ssid?.removeSurrounding("\"")
    } catch (_: Exception) {
        null
    }

    /** Binds a socket to the Wi-Fi network so camera traffic never falls back
     *  to cellular even when the phone keeps a cellular default route. */
    suspend fun bindSocketToNetwork(network: Network?, socket: Socket): Boolean =
        withContext(Dispatchers.IO) {
            if (network == null) return@withContext false
            try {
                network.bindSocket(socket)
                true
            } catch (_: Exception) {
                false
            }
        }

    companion object {
        const val DEFAULT_SSID_PREFIX = "NIKON_"
    }
}
