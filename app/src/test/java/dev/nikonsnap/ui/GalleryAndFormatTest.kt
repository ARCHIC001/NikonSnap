package dev.nikonsnap.ui

import dev.nikonsnap.camera.CameraObject
import dev.nikonsnap.camera.CameraStorage
import dev.nikonsnap.camera.NikonCameraCatalog
import dev.nikonsnap.camera.SensorFormat
import dev.nikonsnap.ui.theme.splitMixedFontRuns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryAndFormatTest {

    @Test
    fun `isCameraSsid matches nikon prefix case-insensitively and remembered ssid`() {
        assertTrue(isCameraSsid("NIKON_Z8_1234", null))
        assertTrue(isCameraSsid("Nikon_Zfc_8832", null))
        assertTrue(isCameraSsid("MyCustomHotspot", "MyCustomHotspot"))
        assertFalse(isCameraSsid("HomeWifi", "MyCustomHotspot"))
        assertFalse(isCameraSsid(null, "NIKON_Z8_1234"))
    }

    @Test
    fun `camera catalog resolves all full-frame FX Z-series models`() {
        val fxCases = listOf(
            "NIKON Z 9" to "NIKON Z 9",
            "Z9" to "NIKON Z 9",
            "NIKON Z 8" to "NIKON Z 8",
            "NIKON Z 7" to "NIKON Z 7",
            "NIKON Z 7_2" to "NIKON Z 7II",
            "Z 7II" to "NIKON Z 7II",
            "NIKON Z 6" to "NIKON Z 6",
            "NIKON Z 6_2" to "NIKON Z 6II",
            "Z 6II" to "NIKON Z 6II",
            "NIKON Z 6_3" to "NIKON Z 6III",
            "Z 6III" to "NIKON Z 6III",
            "NIKON Z 5" to "NIKON Z 5",
            "NIKON Z 5_2" to "NIKON Z 5II",
            "Z 5II" to "NIKON Z 5II",
            "NIKON Z f" to "NIKON Z f",
            "Zf" to "NIKON Z f",
            "NIKON ZR" to "NIKON ZR",
            "Z 9_2" to "NIKON Z 9II",
            "NIKON Z 10" to "NIKON Z 10",
        )
        for ((raw, expectedName) in fxCases) {
            val profile = NikonCameraCatalog.resolve(raw)
            assertEquals("Expected FX for $raw", SensorFormat.FX, profile.sensorFormat)
            assertEquals("Expected name for $raw", expectedName, profile.displayName)
        }
    }

    @Test
    fun `camera catalog resolves all half-frame DX Z-series models without FX collision`() {
        val dxCases = listOf(
            "NIKON Z 50" to "NIKON Z 50",
            "Z50" to "NIKON Z 50",
            "NIKON Z 50_2" to "NIKON Z 50II",
            "Z 50II" to "NIKON Z 50II",
            "NIKON Z fc" to "NIKON Z fc",
            "Zfc" to "NIKON Z fc",
            "NIKON Z 30" to "NIKON Z 30",
            "Z30" to "NIKON Z 30",
            "Z 30_2" to "NIKON Z 30II",
            "Z fc_2" to "NIKON Z fcII",
        )
        for ((raw, expectedName) in dxCases) {
            val profile = NikonCameraCatalog.resolve(raw)
            assertEquals("Expected DX for $raw", SensorFormat.DX, profile.sensorFormat)
            assertEquals("Expected name for $raw", expectedName, profile.displayName)
        }
        // Guard prefix ambiguity: Z fc != Z f and Z 50 != Z 5
        assertEquals(SensorFormat.FX, NikonCameraCatalog.resolve("NIKON Z f").sensorFormat)
        assertEquals(SensorFormat.DX, NikonCameraCatalog.resolve("NIKON Z fc").sensorFormat)
        assertEquals(SensorFormat.FX, NikonCameraCatalog.resolve("NIKON Z 5").sensorFormat)
        assertEquals(SensorFormat.DX, NikonCameraCatalog.resolve("NIKON Z 50").sensorFormat)
    }

    @Test
    fun `storage displayDescription normalizes raw Nikon slot labels`() {
        assertEquals(
            "CFexpress / XQD",
            CameraStorage(1L, "XD:  ", "NIKON Z 6", 64L, 32L).displayDescription(),
        )
        assertEquals(
            "SDXC",
            CameraStorage(2L, "SD:  ", "BACKUP", 64L, 32L).displayDescription(),
        )
        assertEquals(
            "CFexpress Type B",
            CameraStorage(1L, "CFexpress Type B", "NIKON Z 8", 256L, 128L).displayDescription(),
        )
        assertEquals(
            "存储卡",
            CameraStorage(1L, "   ", "", 0L, 0L).displayDescription(),
        )
    }

    @Test
    fun `date group and capture date formatting handles colon and compact PTP timestamps`() {
        assertEquals("2026-08-01", extractDateGroupKey("2026:08:01 10:00:00"))
        assertEquals("2026-08-01", extractDateGroupKey("20260801T100000"))
        assertEquals("未知日期", extractDateGroupKey(""))

        assertEquals("2026-08-01 10:00:00", formatCaptureDate("2026:08:01 10:00:00"))
        assertEquals("2026-08-01 10:00:00", formatCaptureDate("20260801T100000"))
    }

    @Test
    fun `byte speed and eta formatters produce readable output`() {
        assertEquals("512 B", formatBytes(512))
        assertEquals("2 KB", formatBytes(2048))
        assertEquals("1.5 MB", formatBytes(1_572_864))
        assertEquals("10.0 MB/s", formatSpeed(10.0 * 1024 * 1024))
        assertEquals("00:05", formatEta(5))
        assertEquals("02:05", formatEta(125))
        assertEquals("1:01:05", formatEta(3665))
    }

    @Test
    fun `mixed font splitter assigns Latin and numeral runs separately from CJK`() {
        assertEquals(
            listOf("已连接 " to false, "NIKON Z 8" to true),
            splitMixedFontRuns("已连接 NIKON Z 8"),
        )
        assertEquals(
            listOf("14.2 MB/s · 00:18" to true),
            splitMixedFontRuns("14.2 MB/s · 00:18"),
        )
        assertEquals(
            listOf("连接相机" to false),
            splitMixedFontRuns("连接相机"),
        )
    }

    @Test
    fun `CameraObject classifies HIF HDR photos and NEV N-RAW video accurately`() {
        val hif = CameraObject(1L, 0x10001L, 0x3812, "DSC_0105.HIF", 6_000_000L, 8256, 5504, "")
        assertTrue(hif.isHeif)
        assertTrue(hif.isHdrPhoto)
        assertTrue(hif.isImage)
        assertFalse(hif.isJpeg)
        assertFalse(hif.isRaw)
        assertFalse(hif.isVideo)
        assertEquals("HIF", hif.formatBadgeLabel)

        val nraw = CameraObject(2L, 0x10001L, 0x3000, "DSC_0109.NEV", 16_000_000L, 8256, 4644, "")
        assertTrue(nraw.isNraw)
        assertTrue(nraw.isVideo)
        assertFalse(nraw.isImage)
        assertFalse(nraw.isRaw)
        assertFalse(nraw.isJpeg)
        assertEquals("N-RAW", nraw.formatBadgeLabel)

        val jpg = CameraObject(3L, 0x10001L, 0x3801, "DSC_0101.JPG", 5_000_000L, 8256, 5504, "")
        assertTrue(jpg.isJpeg)
        assertTrue(jpg.isImage)
        assertFalse(jpg.isHeif)
        assertEquals("JPG", jpg.formatBadgeLabel)

        val r3d = CameraObject(4L, 0x10001L, 0x3000, "A001_C001.R3D", 18_000_000L, 6048, 3402, "")
        assertTrue(r3d.isRedRaw)
        assertTrue(r3d.isRawVideo)
        assertTrue(r3d.isVideo)
        assertFalse(r3d.isImage)
        assertFalse(r3d.isRaw)
        assertEquals("R3D", r3d.formatBadgeLabel)

        val r3dTyped = CameraObject(5L, 0x10001L, 0xB985, "A001_C002.R3D", 18_000_000L, 6048, 3402, "")
        assertTrue(r3dTyped.isRedRaw)
        assertTrue(r3dTyped.isVideo)
    }
}
