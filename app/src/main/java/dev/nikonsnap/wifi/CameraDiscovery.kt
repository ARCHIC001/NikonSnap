package dev.nikonsnap.wifi

import android.net.Network
import dev.nikonsnap.ptpip.NIKON_DEFAULT_CAMERA_IP
import dev.nikonsnap.ptpip.PTPIP_PORT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Camera IP discovery.
 *
 * Deliberately does NOT probe primary AP candidates with bare TCP connects:
 * Nikon firmware treats each TCP connection as a client session, and rapid
 * connect/disconnect cycles can destabilise the camera's Wi-Fi radio. Instead,
 * primary candidates (gateway → 192.168.1.1 → last known IP) are returned in
 * priority order for direct PTP/IP handshakes. When subnet scanning is enabled
 * (e.g. STA mode on a shared router), an optional /24 TCP port 15740 scan
 * discovers responders on the local subnet.
 */
class CameraDiscovery {

    /**
     * Candidate camera IPs, most likely first. In AP mode the camera is the
     * network's gateway, so that is probed first via a full handshake.
     */
    fun candidates(gatewayIp: String?, lastKnownIp: String?): List<String> {
        val list = linkedSetOf<String>()
        gatewayIp?.trim()?.takeIf { it.isNotEmpty() }?.let { list.add(it) }
        list.add(NIKON_DEFAULT_CAMERA_IP)
        lastKnownIp?.trim()?.takeIf { it.isNotEmpty() }?.let { list.add(it) }
        return list.toList()
    }

    /**
     * Scans the /24 subnet of [localIpv4] on port [PTPIP_PORT] with bounded
     * concurrency, returning responsive IPs (excluding [localIpv4] and [exclude]).
     */
    suspend fun scanSubnet(
        localIpv4: String?,
        network: Network? = null,
        exclude: Set<String> = emptySet(),
        port: Int = PTPIP_PORT,
        concurrency: Int = SCAN_CONCURRENCY,
        timeoutMs: Int = SCAN_TIMEOUT_MS,
    ): List<String> = withContext(Dispatchers.IO) {
        val hosts = subnetHosts(localIpv4, exclude)
        if (hosts.isEmpty()) return@withContext emptyList()
        val semaphore = Semaphore(concurrency)
        coroutineScope {
            hosts.map { ip ->
                async {
                    semaphore.withPermit {
                        if (probePort(ip, port, network, timeoutMs)) ip else null
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    private fun probePort(ip: String, port: Int, network: Network?, timeoutMs: Int): Boolean {
        var socket = Socket()
        return try {
            if (network != null) {
                val bound = try {
                    network.bindSocket(socket)
                    true
                } catch (_: Exception) {
                    false
                }
                if (!bound) {
                    try { socket.close() } catch (_: Exception) {}
                    socket = Socket()
                }
            }
            socket.connect(InetSocketAddress(ip, port), timeoutMs)
            true
        } catch (_: Exception) {
            false
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    companion object {
        private const val SCAN_CONCURRENCY = 64
        private const val SCAN_TIMEOUT_MS = 400

        /** Enumerates all host IPs (.1–.254) in [localIpv4]'s /24 subnet. */
        fun subnetHosts(localIpv4: String?, exclude: Set<String> = emptySet()): List<String> {
            val raw = localIpv4?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
            val addr = try {
                InetAddress.getByName(raw) as? Inet4Address
            } catch (_: Exception) {
                null
            } ?: return emptyList()
            val b = addr.address
            val prefix = "${b[0].toInt() and 0xFF}.${b[1].toInt() and 0xFF}.${b[2].toInt() and 0xFF}"
            val self = addr.hostAddress
            val out = ArrayList<String>(254)
            for (last in 1..254) {
                val ip = "$prefix.$last"
                if (ip != self && ip !in exclude) {
                    out.add(ip)
                }
            }
            return out
        }

        /** Parses `"host"` or `"host:port"` into `(host, port)`, or null if invalid. */
        fun parseHostPort(input: String, defaultPort: Int = PTPIP_PORT): Pair<String, Int>? {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return null
            val colonIdx = trimmed.lastIndexOf(':')
            if (colonIdx <= 0) return trimmed to defaultPort
            val host = trimmed.substring(0, colonIdx).trim()
            val portStr = trimmed.substring(colonIdx + 1).trim()
            val port = portStr.toIntOrNull()
            if (host.isEmpty() || port == null || port !in 1..65535) return null
            return host to port
        }
    }
}
