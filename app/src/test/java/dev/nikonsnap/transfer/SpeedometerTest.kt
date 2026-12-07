package dev.nikonsnap.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpeedometerTest {

    @Test
    fun `rolling speedometer calculates bytes per second and expires old samples`() {
        var now = 1_000L
        val meter = Speedometer(windowMs = 5_000L, clockMs = { now })
        meter.reset()
        assertEquals(0.0, meter.bytesPerSecond(), 0.01)

        // 2 MB over 1 second -> 2 MB/s
        now = 2_000L
        meter.addBytes(2_000_000L)
        assertEquals(2_000_000.0, meter.bytesPerSecond(), 1.0)

        // Advance past window (at t=8000, cutoff is 3000) and add 4 MB over 2s
        now = 6_000L
        meter.addBytes(0L) // no-op
        now = 8_000L
        meter.addBytes(4_000_000L)
        // Oldest retained sample is at t=2000 (cumulative 2MB), latest at t=8000 (cumulative 6MB)
        // dt = 6000 ms, dBytes = 4_000_000 -> ~666_666.67 B/s
        assertEquals(4_000_000.0 / 6.0, meter.bytesPerSecond(), 1.0)
    }

    @Test
    fun `eta estimation rounds up seconds and returns null when unknown`() {
        assertNull(Speedometer.estimateEtaSeconds(0.0, 1024))
        assertNull(Speedometer.estimateEtaSeconds(1_000_000.0, 0))
        assertEquals(3L, Speedometer.estimateEtaSeconds(1_000_000.0, 2_500_000))
    }

    @Test
    fun `buildMediaStoreRelativePath organizes by model and YYYYMM when enabled`() {
        assertEquals(
            "Pictures/Nikonsnap",
            TransferEngine.buildMediaStoreRelativePath(false, "NIKON Z 8", "2026:08:01 10:00:00"),
        )
        assertEquals(
            "Pictures/Nikonsnap/NIKON_Z_8/202608",
            TransferEngine.buildMediaStoreRelativePath(true, "NIKON Z 8", "2026:08:01 10:00:00"),
        )
        assertEquals(
            "Pictures/Nikonsnap/Z_8/202612",
            TransferEngine.buildMediaStoreRelativePath(true, "Z 8", "20261207T140000"),
        )
        assertEquals(
            "Pictures/Nikonsnap",
            TransferEngine.buildMediaStoreRelativePath(true, "", ""),
        )
        assertEquals(
            "Movies/Nikonsnap",
            TransferEngine.buildMediaStoreRelativePath(false, "NIKON Z 8", "2026:08:01 10:00:00", isVideo = true),
        )
        assertEquals(
            "Movies/Nikonsnap/NIKON_Z_8/202608",
            TransferEngine.buildMediaStoreRelativePath(true, "NIKON Z 8", "2026:08:01 10:00:00", isVideo = true),
        )
    }

    @Test
    fun `isVideoFile, isNrawFile, and isRedRawFile handle MOV MP4 NEV and ZR R3D formats`() {
        org.junit.Assert.assertTrue(TransferEngine.isNrawFile(0x3000, "DSC_0109.NEV"))
        org.junit.Assert.assertTrue(TransferEngine.isNrawFile(0xB984, "DSC_0109.BIN"))
        org.junit.Assert.assertTrue(TransferEngine.isRedRawFile(0x3000, "A001_C001.R3D"))
        org.junit.Assert.assertTrue(TransferEngine.isRedRawFile(0xB985, "A001_C002.BIN"))
        org.junit.Assert.assertTrue(TransferEngine.isVideoFile(0x3000, "DSC_0109.NEV"))
        org.junit.Assert.assertTrue(TransferEngine.isVideoFile(0x3000, "A001_C001.R3D"))
        org.junit.Assert.assertTrue(TransferEngine.isVideoFile(0xB985, "CLIP01.BIN"))
        org.junit.Assert.assertTrue(TransferEngine.isVideoFile(0x300D, "DSC_0107.MOV"))
        org.junit.Assert.assertFalse(TransferEngine.isVideoFile(0x3812, "DSC_0105.HIF"))
        org.junit.Assert.assertFalse(TransferEngine.isVideoFile(0xB101, "DSC_0101.NEF"))
    }
}
