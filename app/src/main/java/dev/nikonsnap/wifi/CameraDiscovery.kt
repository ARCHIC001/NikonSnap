package dev.nikonsnap.wifi

import dev.nikonsnap.ptpip.NIKON_DEFAULT_CAMERA_IP

/**
 * Camera IP discovery.
 *
 * Deliberately does NOT probe the camera port with bare TCP connects: Nikon
 * firmware treats each TCP connection as a client session, and rapid
 * connect/disconnect cycles can destabilise the camera's Wi-Fi radio (it may
 * even drop the hotspot). Instead we return the candidate IPs in priority
 * order and let the caller attempt a real PTP/IP handshake on each.
 */
class CameraDiscovery {

    /** Candidate camera IPs, most likely first. In AP mode the camera is the
     *  network's gateway, so that is probed first via a full handshake. */
    suspend fun candidates(gatewayIp: String?, lastKnownIp: String?): List<String> {
        val list = linkedSetOf<String>()
        gatewayIp?.takeIf { it.isNotEmpty() }?.let { list.add(it) }
        list.add(NIKON_DEFAULT_CAMERA_IP)
        lastKnownIp?.takeIf { it.isNotEmpty() }?.let { list.add(it) }
        return list.toList()
    }
}
