package dev.nikonsnap.transfer

import dev.nikonsnap.data.TransferJob
import dev.nikonsnap.ui.GalleryFilterState
import dev.nikonsnap.ui.GalleryMediaTab
import dev.nikonsnap.ui.GallerySortMode
import dev.nikonsnap.ui.transferJobTag
import org.junit.Assert.assertEquals
import org.junit.Test

class TransferProgressAndTagTest {

    @Test
    fun `computeBatchProgress tracks whole queue rather than resetting per file`() {
        // Queue of two 10MB files + one 20MB file = 40MB total.
        // While file 1 is halfway (5MB / 10MB) with 30MB queued ahead:
        val (done1, total1) = TransferEngine.computeBatchProgress(
            batchCompletedBytes = 0L,
            currentFileBytes = 5_000_000L,
            currentFileTotalBytes = 10_000_000L,
            queuedOthersBytes = 30_000_000L,
        )
        assertEquals(5_000_000L, done1)
        assertEquals(40_000_000L, total1)

        // File 1 finished (10MB), File 2 at 5MB / 10MB with 20MB queued ahead -> 15MB / 40MB (never resets to 50% or 0%)
        val (done2, total2) = TransferEngine.computeBatchProgress(
            batchCompletedBytes = 10_000_000L,
            currentFileBytes = 5_000_000L,
            currentFileTotalBytes = 10_000_000L,
            queuedOthersBytes = 20_000_000L,
        )
        assertEquals(15_000_000L, done2)
        assertEquals(40_000_000L, total2)
    }

    @Test
    fun `AI HDR transfer tag uses full AI HDR label rather than bare AI`() {
        val aiOrig = TransferJob(
            handle = 1L,
            storageId = 1L,
            filename = "DSC_1528.JPG",
            format = 0x3801,
            totalBytes = 5_000_000L,
            jpegTargetMp = 0,
            hdrMode = HdrExportMode.SDR_TO_HDR_GMNET.code,
        )
        assertEquals("AI HDR", transferJobTag(aiOrig))

        val ai12Mp = aiOrig.copy(jpegTargetMp = 12)
        assertEquals("12MP·AI HDR", transferJobTag(ai12Mp))
    }

    @Test
    fun `gallery filter defaults to time ascending to match camera load order`() {
        val def = GalleryFilterState()
        assertEquals(GalleryMediaTab.PHOTO, def.mediaTab)
        assertEquals(false, def.onlyCameraMarked)
        assertEquals(null, def.formatFilter)
        assertEquals(GallerySortMode.TIME_ASC, def.sortMode)
    }
}