package dev.nikonsnap.wifi

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.net.Inet4Address

/** The Wi-Fi network the phone is currently on (or null when not on Wi-Fi). */
data class CameraWifiInfo(
    val ssid: String?,
    val gateway: String?,
    val localIpv4: String? = null,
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
                // Re-snapshot: another WiFi (or none) may still be present.
                trySend(currentWifiInfo())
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

    /**
     * Snapshot of the current Wi-Fi connection, or null when not on Wi-Fi.
     *
     * NB: iterates ALL networks instead of [ConnectivityManager.activeNetwork]:
     * the camera hotspot has no internet, so the system usually keeps cellular
     * as the DEFAULT network while the hotspot is a secondary WiFi network —
     * reading only the active network would miss it entirely.
     */
    fun currentWifiInfo(): CameraWifiInfo? {
        for (network in connectivityManager.allNetworks) {
            val caps = connectivityManager.getNetworkCapabilities(network) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            val links = connectivityManager.getLinkProperties(network)
            val gateway = links?.routes
                ?.mapNotNull { r -> if (r.hasGateway()) r.gateway as? Inet4Address else null }
                ?.firstOrNull()
                ?.hostAddress
                ?: links?.routes?.firstOrNull { it.hasGateway() }?.gateway?.hostAddress
            val localIpv4 = links?.linkAddresses
                ?.mapNotNull { it.address as? Inet4Address }
                ?.firstOrNull { !it.isLoopbackAddress }
                ?.hostAddress
            val ssid = try {
                // Some ROMs (MIUI) return the literal string "<unknown ssid>"
                // instead of null when the SSID is not exposed to the app.
                wifiManager.connectionInfo?.ssid
                    ?.removeSurrounding("\"")
                    ?.takeUnless { it.isBlank() || it == UNKNOWN_SSID }
            } catch (_: Exception) {
                null
            }
            return CameraWifiInfo(ssid, gateway, localIpv4, network)
        }
        return null
    }

    companion object {
        /** Default SSID prefix of Nikon camera hotspots (user-changeable on the body). */
        const val NIKON_SSID_PREFIX = "NIKON_"

        /** Literal returned by WifiInfo.getSSID() when the SSID is unavailable. */
        private const val UNKNOWN_SSID = "<unknown ssid>"
    }
}
