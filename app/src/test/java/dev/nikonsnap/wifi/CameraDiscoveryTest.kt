package dev.nikonsnap.wifi

import dev.nikonsnap.ptpip.NIKON_DEFAULT_CAMERA_IP
import dev.nikonsnap.ptpip.PTPIP_PORT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraDiscoveryTest {

    private val discovery = CameraDiscovery()

    @Test
    fun `candidates preserves priority and deduplicates`() {
        val list = discovery.candidates(gatewayIp = "192.168.1.1", lastKnownIp = "192.168.1.50")
        assertEquals(listOf("192.168.1.1", "192.168.1.50"), list)
    }

    @Test
    fun `candidates falls back to nikon default when gateway differs`() {
        val list = discovery.candidates(gatewayIp = "192.168.50.1", lastKnownIp = null)
        assertEquals(listOf("192.168.50.1", NIKON_DEFAULT_CAMERA_IP), list)
    }

    @Test
    fun `subnetHosts excludes self and already tried addresses`() {
        val hosts = CameraDiscovery.subnetHosts(
            localIpv4 = "192.168.31.42",
            exclude = setOf("192.168.31.1", "192.168.31.2"),
        )
        assertEquals(251, hosts.size)
        assertFalse("192.168.31.42" in hosts)
        assertFalse("192.168.31.1" in hosts)
        assertFalse("192.168.31.2" in hosts)
        assertTrue("192.168.31.100" in hosts)
    }

    @Test
    fun `subnetHosts returns empty for invalid or null ip`() {
        assertTrue(CameraDiscovery.subnetHosts(null).isEmpty())
        assertTrue(CameraDiscovery.subnetHosts("not-an-ip").isEmpty())
        assertTrue(CameraDiscovery.subnetHosts("::1").isEmpty())
    }

    @Test
    fun `parseHostPort handles default and custom ports`() {
        assertEquals("192.168.1.1" to PTPIP_PORT, CameraDiscovery.parseHostPort("192.168.1.1"))
        assertEquals("10.0.2.2" to 15741, CameraDiscovery.parseHostPort(" 10.0.2.2:15741 "))
        assertNull(CameraDiscovery.parseHostPort(""))
        assertNull(CameraDiscovery.parseHostPort("192.168.1.1:99999"))
        assertNull(CameraDiscovery.parseHostPort("192.168.1.1:abc"))
    }
}
