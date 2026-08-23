package dev.nikonsnap.wifi

import dev.nikonsnap.ptpip.NIKON_DEFAULT_CAMERA_IP
import dev.nikonsnap.ptpip.PTPIP_PORT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.UnknownHostException

/**
 * Finds the camera's IP address. In AP mode the camera is the network's
 * gateway, so the gateway probe is almost always the answer; the factory
 * default 192.168.1.1 and previously-known addresses back it up, and an
 * optional /24 port scan acts as a last resort.
 */
class CameraDiscovery {

    suspend fun discover(
        gatewayIp: String?,
        lastKnownIp: String?,
        includeSubnetScan: Boolean,
    ): List<String> = coroutineScope {
        val candidates = linkedSetOf<String>()
        gatewayIp?.takeIf { it.isNotEmpty() }?.let { candidates.add(it) }
        candidates.add(NIKON_DEFAULT_CAMERA_IP)
        lastKnownIp?.takeIf { it.isNotEmpty() }?.let { candidates.add(it) }

        val primary = candidates.map { ip ->
            async { if (probe(ip)) ip else null }
        }.awaitAll().filterNotNull()

        val extra = if (includeSubnetScan) withContext(Dispatchers.IO) { scanSubnets() } else emptyList()

        (primary + extra).distinct()
    }

    /** Fast TCP connect probe on the PTP/IP port. */
    suspend fun probe(ip: String, timeoutMs: Int = 1500): Boolean = withContext(Dispatchers.IO) {
        try {
            Socket().use { s ->
                s.connect(java.net.InetSocketAddress(ip, PTPIP_PORT), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    /** Scans the /24 of every local IPv4 interface on port 15740. */
    private fun scanSubnets(): List<String> {
        val bases = localSubnets()
        if (bases.isEmpty()) return emptyList()
        val found = java.util.Collections.synchronizedList(mutableListOf<String>())
        val workers = (0 until 64).map { _ ->
            Thread {
                while (true) {
                    val host = nextHost()
                    if (host == null) break
                    if (probeBlocking(host, 400)) found.add(host)
                }
            }.apply { isDaemon = true; start() }
        }
        // simple shared index
        val queue = ArrayDeque<String>()
        for (base in bases) {
            for (last in 1..254) {
                val self = base + last
                if (localAddresses.contains(self)) continue
                queue.add("${base}$last")
            }
        }
        val idx = java.util.concurrent.atomic.AtomicInteger(0)
        val hosts = queue.toList()
        fun nextHost(): String? {
            val i = idx.getAndIncrement()
            return if (i < hosts.size) hosts[i] else null
        }
        workers.forEach { it.join(5000) }
        return found.sorted()
    }

    private fun probeBlocking(ip: String, timeoutMs: Int): Boolean = try {
        Socket().use { s ->
            s.connect(java.net.InetSocketAddress(ip, PTPIP_PORT), timeoutMs)
            true
        }
    } catch (_: Exception) {
        false
    }

    private val localAddresses = mutableSetOf<String>()

    private fun localSubnets(): List<String> {
        localAddresses.clear()
        val bases = mutableListOf<String>()
        try {
            NetworkInterface.getNetworkInterfaces().toList().forEach { nif ->
                if (!nif.isUp || nif.isLoopback) return@forEach
                nif.inetAddresses.toList().forEach { addr ->
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val b = addr.address
                        localAddresses.add(addr.hostAddress)
                        bases.add("${b[0].toInt() and 0xFF}.${b[1].toInt() and 0xFF}.${b[2].toInt() and 0xFF}.")
                    }
                }
            }
        } catch (_: Exception) {}
        return bases.distinct()
    }
}
