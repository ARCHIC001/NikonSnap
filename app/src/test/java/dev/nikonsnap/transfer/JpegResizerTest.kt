package dev.nikonsnap.transfer

import dev.nikonsnap.camera.CameraObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JpegResizerTest {

    @Test
    fun `computeTargetDimensions downscales 45MP Z8 landscape and portrait to 12MP and 5MP cleanly`() {
        val (w12, h12) = JpegResizer.computeTargetDimensions(8256, 5504, 12)
        assertEquals(0, w12 % 2)
        assertEquals(0, h12 % 2)
        val mp12 = (w12.toDouble() * h12) / 1_000_000.0
        assertEquals(12.0, mp12, 0.15)
        assertEquals(1.5, w12.toDouble() / h12, 0.01)

        val (w5, h5) = JpegResizer.computeTargetDimensions(8256, 5504, 5)
        assertEquals(0, w5 % 2)
        assertEquals(0, h5 % 2)
        val mp5 = (w5.toDouble() * h5) / 1_000_000.0
        assertEquals(5.0, mp5, 0.1)
        assertEquals(1.5, w5.toDouble() / h5, 0.01)

        // Portrait orientation preserved
        val (pw12, ph12) = JpegResizer.computeTargetDimensions(5504, 8256, 12)
        assertEquals(h12, pw12)
        assertEquals(w12, ph12)
    }

    @Test
    fun `computeTargetDimensions scales 24MP Z6III and never upscales smaller photos`() {
        val (w12, h12) = JpegResizer.computeTargetDimensions(6048, 4032, 12)
        val mp12 = (w12.toDouble() * h12) / 1_000_000.0
        assertEquals(12.0, mp12, 0.15)

        // 1600x1200 is ~1.92 MP: must NOT upscale for 12MP or 5MP
        assertEquals(1600 to 1200, JpegResizer.computeTargetDimensions(1600, 1200, 12))
        assertEquals(1600 to 1200, JpegResizer.computeTargetDimensions(1600, 1200, 5))
        assertEquals(8256 to 5504, JpegResizer.computeTargetDimensions(8256, 5504, 0))
    }

    @Test
    fun `computeInSampleSize returns largest power of two above target dimensions`() {
        assertEquals(1, JpegResizer.computeInSampleSize(8256, 5504, 4242, 2828))
        assertEquals(2, JpegResizer.computeInSampleSize(8256, 5504, 2738, 1826))
        assertEquals(4, JpegResizer.computeInSampleSize(8000, 6000, 1500, 1125))
        assertEquals(8, JpegResizer.computeInSampleSize(8000, 6000, 1000, 750))
    }

    @Test
    fun `outputDisplayName and preset lookup behave as expected`() {
        assertEquals("DSC_0101.JPG", JpegResizer.outputDisplayName("DSC_0101.JPG", JpegExportPreset.ORIGINAL))
        assertEquals("DSC_0101_12MP.JPG", JpegResizer.outputDisplayName("DSC_0101.JPG", JpegExportPreset.MP_12))
        assertEquals("DSC_0101_5MP.JPG", JpegResizer.outputDisplayName("DSC_0101.JPG", JpegExportPreset.MP_5))

        assertEquals(JpegExportPreset.ORIGINAL, JpegExportPreset.fromTargetMp(0))
        assertEquals(JpegExportPreset.MP_12, JpegExportPreset.fromTargetMp(12))
        assertEquals(JpegExportPreset.MP_5, JpegExportPreset.fromTargetMp(5))
    }

    @Test
    fun `findPairedCompanion finds JPG-NEF siblings in same storage folder`() {
        val jpg = CameraObject(1L, 0x10001L, 0x3801, "DSC_0101.JPG", 5_000_000L, 8256, 5504, "")
        val nef = CameraObject(2L, 0x10001L, 0xB101, "DSC_0101.NEF", 10_000_000L, 8256, 5504, "")
        val other = CameraObject(3L, 0x10001L, 0x3801, "DSC_0102.JPG", 4_000_000L, 8256, 5504, "")
        val diffSlot = CameraObject(4L, 0x20001L, 0xB101, "DSC_0101.NEF", 10_000_000L, 8256, 5504, "")

        val folder = listOf(jpg, nef, other, diffSlot)
        assertEquals(nef, JpegResizer.findPairedCompanion(jpg, folder))
        assertEquals(jpg, JpegResizer.findPairedCompanion(nef, folder))
        assertNull(JpegResizer.findPairedCompanion(other, folder))

        val hif = CameraObject(5L, 0x10001L, 0x3812, "DSC_0205.HIF", 6_000_000L, 8256, 5504, "")
        val hifNef = CameraObject(6L, 0x10001L, 0xB101, "DSC_0205.NEF", 11_000_000L, 8256, 5504, "")
        assertEquals(hifNef, JpegResizer.findPairedCompanion(hif, listOf(hif, hifNef)))
        assertEquals(hif, JpegResizer.findPairedCompanion(hifNef, listOf(hif, hifNef)))
    }
}
