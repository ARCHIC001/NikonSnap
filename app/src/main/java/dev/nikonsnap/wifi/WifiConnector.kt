package dev.nikonsnap.wifi

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import java.net.Socket

/** The Wi-Fi network the phone is currently on (or null when not on Wi-Fi). */
data class CameraWifiInfo(
    val ssid: String?,
    val gateway: String?,
    val network: Network?,
)

/**
 * Watches the phone's current Wi-Fi connection. The user connects to the
 * camera hotspot themselves in the system Wi-Fi settings; the app then
 * detects it (SSID match), uses the gateway (= the camera in AP mode) for
 * discovery, and binds all camera sockets to that network.
 */
class WifiConnector(context: Context) {

    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val wifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    /**
     * Emits the current Wi-Fi info immediately, then whenever it changes
     * (connect / disconnect / capabilities). Emits null when not on Wi-Fi.
     *
     * NB: the request must NOT filter on NET_CAPABILITY_INTERNET — camera
     * hotspots are often classified as having INTERNET by the system, and
     * removing that capability would exclude them from callbacks entirely.
     */
    fun observeWifi(): Flow<CameraWifiInfo?> = callbackFlow {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(currentWifiInfo())
            }

            override fun onLost(network: Network) {
                trySend(null)
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    trySend(currentWifiInfo())
                }
            }
        }

        connectivityManager.registerNetworkCallback(request, callback)
        trySend(currentWifiInfo())

        awaitClose {
            try {
                connectivityManager.unregisterNetworkCallback(callback)
            } catch (_: Exception) {}
        }
    }

    /** Snapshot of the current Wi-Fi connection, or null when not on Wi-Fi. */
    fun currentWifiInfo(): CameraWifiInfo? {
        val active = connectivityManager.activeNetwork ?: return null
        val caps = connectivityManager.getNetworkCapabilities(active) ?: return null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
        val links = connectivityManager.getLinkProperties(active)
        val gateway = links?.routes
            ?.firstOrNull { it.hasGateway() }
            ?.gateway
            ?.hostAddress
        val ssid = try {
            wifiManager.connectionInfo?.ssid?.removeSurrounding("\"")
        } catch (_: Exception) {
            null
        }
        return CameraWifiInfo(ssid, gateway, active)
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
        /** Default SSID prefix of Nikon camera hotspots (user-changeable on the body). */
        const val NIKON_SSID_PREFIX = "NIKON_"
    }
}
