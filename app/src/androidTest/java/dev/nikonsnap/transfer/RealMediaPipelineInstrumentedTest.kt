package dev.nikonsnap.transfer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.nikonsnap.data.LutRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class RealMediaPipelineInstrumentedTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val filesDir get() = requireNotNull(context.getExternalFilesDir(null))
    private val realDir get() = File(filesDir, "realtest")
    private val verifyOut get() = File(filesDir, "verify_out").apply { mkdirs() }

    @Test
    fun realZ8Photos_convertToUltraHdrWithGmnetAndAlgo() {
        assumeTrue("Requires Android 14+ Ultra HDR support", Build.VERSION.SDK_INT >= 34)
        val landscape = File(realDir, "DSC_1528.JPG")
        val portrait = File(realDir, "DSC_1548.JPG")
        assertTrue("Missing real test photo: ${landscape.absolutePath}", landscape.exists())
        assertTrue("Missing real portrait test photo: ${portrait.absolutePath}", portrait.exists())

        val engine = GmnetGainmapEngine(context)

        // 1. Landscape 6192x4128 with GMNet AI ORIGINAL & 12 MP + Algo ORIGINAL
        val workAiOrig = File(context.cacheDir, "real_1528_ai_orig.jpg").apply { landscape.copyTo(this, true) }
        val t0 = System.currentTimeMillis()
        val outAiOrig = UltraHdrConverter.convertJpegToUltraHdr(
            workAiOrig,
            JpegExportPreset.ORIGINAL,
            HdrExportMode.SDR_TO_HDR_GMNET,
            engine,
        )
        val aiOrigMs = System.currentTimeMillis() - t0
        val bmpAiOrig = BitmapFactory.decodeFile(outAiOrig.absolutePath)!!
        assertTrue("DSC_1528 AI ORIGINAL must contain Gainmap", bmpAiOrig.hasGainmap())
        val aiRatio = bmpAiOrig.gainmap!!.ratioMax[0]
        assertTrue("DSC_1528 AI ratioMax expected > 1.3x, got $aiRatio", aiRatio > 1.3f)
        assertEquals(6192, bmpAiOrig.width)
        assertEquals(4128, bmpAiOrig.height)
        bmpAiOrig.recycle()
        assertTrue(
            ExifInterface(outAiOrig.absolutePath).getAttribute(ExifInterface.TAG_MODEL).orEmpty()
                .contains("Z 8", ignoreCase = true)
        )

        val workAi12 = File(context.cacheDir, "real_1528_ai_12mp.jpg").apply { landscape.copyTo(this, true) }
        val outAi12 = UltraHdrConverter.convertJpegToUltraHdr(
            workAi12,
            JpegExportPreset.MP_12,
            HdrExportMode.SDR_TO_HDR_GMNET,
            engine,
        )
        val bmpAi12 = BitmapFactory.decodeFile(outAi12.absolutePath)!!
        assertTrue("DSC_1528 AI 12MP must contain Gainmap", bmpAi12.hasGainmap())
        val mp12 = (bmpAi12.width.toDouble() * bmpAi12.height.toDouble()) / 1_000_000.0
        assertTrue("Expected ~12 MP, got ${bmpAi12.width}x${bmpAi12.height}", mp12 in 10.5..13.5)
        bmpAi12.recycle()

        val workAlgoOrig = File(context.cacheDir, "real_1528_algo_orig.jpg").apply { landscape.copyTo(this, true) }
        val t1 = System.currentTimeMillis()
        val outAlgoOrig = UltraHdrConverter.convertJpegToUltraHdr(
            workAlgoOrig,
            JpegExportPreset.ORIGINAL,
            HdrExportMode.SDR_TO_HDR_ALGO,
            engine,
        )
        val algoOrigMs = System.currentTimeMillis() - t1
        val bmpAlgoOrig = BitmapFactory.decodeFile(outAlgoOrig.absolutePath)!!
        assertTrue("DSC_1528 Algo ORIGINAL must contain Gainmap", bmpAlgoOrig.hasGainmap())
        val algoRatio = bmpAlgoOrig.gainmap!!.ratioMax[0]
        assertTrue("DSC_1528 Algo ratioMax expected > 1.3x, got $algoRatio", algoRatio > 1.3f)
        bmpAlgoOrig.recycle()

        // 2. Portrait photo (lower-left orientation) preserves EXIF orientation, upright ImageDecoder dims, & Gainmap
        val srcPortraitOrient = ExifInterface(portrait.absolutePath)
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        val workPortrait = File(context.cacheDir, "real_1548_ai.jpg").apply { portrait.copyTo(this, true) }
        val outPortrait = UltraHdrConverter.convertJpegToUltraHdr(
            workPortrait,
            JpegExportPreset.ORIGINAL,
            HdrExportMode.SDR_TO_HDR_GMNET,
            engine,
        )
        val outPortraitOrient = ExifInterface(outPortrait.absolutePath)
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        assertEquals(srcPortraitOrient, outPortraitOrient)
        val bmpPortraitCoded = BitmapFactory.decodeFile(outPortrait.absolutePath)!!
        assertTrue("DSC_1548 portrait must contain Gainmap", bmpPortraitCoded.hasGainmap())
        bmpPortraitCoded.recycle()
        val uprightPortrait = ImageDecoder.decodeBitmap(ImageDecoder.createSource(outPortrait))
        assertTrue(
            "Expected upright portrait height > width after EXIF orientation, got ${uprightPortrait.width}x${uprightPortrait.height}",
            uprightPortrait.height > uprightPortrait.width,
        )
        uprightPortrait.recycle()

        Log.i(
            TAG,
            "Real photos OK: 1528 AI=${aiOrigMs}ms (ratio=$aiRatio), 1528 Algo=${algoOrigMs}ms (ratio=$algoRatio), portrait OK",
        )

        outAiOrig.copyTo(File(verifyOut, "real_1528_ai_hdr.jpg"), overwrite = true)
        outAlgoOrig.copyTo(File(verifyOut, "real_1528_algo_hdr.jpg"), overwrite = true)

        listOf(workAiOrig, outAiOrig, workAi12, outAi12, workAlgoOrig, outAlgoOrig, workPortrait, outPortrait)
            .forEach { it.delete() }
    }

    @Test
    fun builtinAndCustom33xPhantomLuts_loadImportPersistAndDelete() = runBlocking {
        val repo = LutRepository(context)
        val builtIns = LutRepository.BUILTIN_PRESETS
        assertEquals(10, builtIns.size)
        assertEquals("709", builtIns.first().shortTag)
        for (preset in builtIns) {
            val t0 = System.currentTimeMillis()
            val lut = repo.loadCubeLut(preset.id)
            val dt = System.currentTimeMillis() - t0
            assertNotNull("Failed loading built-in LUT ${preset.id}", lut)
            assertEquals(33, lut!!.size)
            Log.i(TAG, "Loaded built-in ${preset.id} (${lut.size}^3) in ${dt}ms")
        }

        val lutDir = File(realDir, "luts_33x")
        val cubeFiles = listOf("Neutral.cube", "IceBlue.cube", "Utopia.cube", "Tungsten.cube", "Jamaica.cube")
        val importedIds = mutableListOf<String>()
        for (name in cubeFiles) {
            val f = File(lutDir, name)
            assertTrue("Missing pushed 33x LUT: ${f.absolutePath}", f.exists())
            val res = f.inputStream().use { repo.importCubeStream(name, it) }
            assertTrue("Import failed for $name: ${res.exceptionOrNull()}", res.isSuccess)
            val imported = res.getOrThrow()
            importedIds.add(imported.id)
            assertFalse(imported.isBuiltIn)
            assertEquals(33, imported.gridSize)
            assertNotNull(repo.loadCubeLut(imported.id))
        }

        // Verify persistence across repository re-instantiation
        val repoReloaded = LutRepository(context)
        for (id in importedIds) {
            assertNotNull("Custom LUT $id did not persist across restart", repoReloaded.findById(id))
            assertNotNull("Custom LUT $id binary failed loading", repoReloaded.loadCubeLut(id))
        }

        // Clean up custom test LUTs
        for (id in importedIds) {
            repoReloaded.deleteCustomLut(id)
            assertEquals(null, repoReloaded.findById(id))
        }
    }

    @Test
    fun realZ8VideoFrame_liveLutPreviewRendering() = runBlocking {
        val rawFrameFile = File(realDir, "dsc_1635_frame_raw.jpg")
        assertTrue("Missing extracted raw Log frame: ${rawFrameFile.absolutePath}", rawFrameFile.exists())
        val rawBmp = BitmapFactory.decodeFile(rawFrameFile.absolutePath)
        assertNotNull(rawBmp)

        saveJpeg(rawBmp!!, File(verifyOut, "preview_raw_log.jpg"))

        val repo = LutRepository(context)
        val builtInTargets = listOf(
            LutRepository.BUILTIN_NIKON_NLOG to "preview_nikon_709.jpg",
            "builtin_red_filmbias" to "preview_red_filmbias.jpg",
            "builtin_red_achromic" to "preview_red_achromic.jpg",
            "builtin_ns_neutral" to "preview_ns_neutral.jpg",
            "builtin_ns_admiralty" to "preview_ns_admiralty.jpg",
            "builtin_ns_causeway" to "preview_ns_causeway.jpg",
            "builtin_ns_diamond" to "preview_ns_diamond.jpg",
            "builtin_ns_monkok" to "preview_ns_monkok.jpg",
        )
        for ((lutId, outName) in builtInTargets) {
            val lut = repo.loadCubeLut(lutId)!!
            val t0 = System.currentTimeMillis()
            val graded = lut.applyToBitmap(rawBmp)
            val dt = System.currentTimeMillis() - t0
            Log.i(TAG, "Live frame LUT render $lutId (${rawBmp.width}x${rawBmp.height}) in ${dt}ms")
            assertEquals(rawBmp.width, graded.width)
            assertEquals(rawBmp.height, graded.height)
            saveJpeg(graded, File(verifyOut, outName))
            graded.recycle()
        }

        val phantomLutDir = File(realDir, "luts_33x")
        val phantomTargets = listOf(
            "Neutral.cube" to "preview_phantom_neutral.jpg",
            "IceBlue.cube" to "preview_phantom_iceblue.jpg",
        )
        val importedIds = mutableListOf<String>()
        try {
            for ((cubeName, outName) in phantomTargets) {
                val cubeFile = File(phantomLutDir, cubeName)
                val imported = cubeFile.inputStream().use { repo.importCubeStream(cubeName, it) }.getOrThrow()
                importedIds.add(imported.id)
                val lut = repo.loadCubeLut(imported.id)!!
                val t0 = System.currentTimeMillis()
                val graded = lut.applyToBitmap(rawBmp)
                val dt = System.currentTimeMillis() - t0
                Log.i(TAG, "Live frame custom LUT render $cubeName in ${dt}ms")
                saveJpeg(graded, File(verifyOut, outName))
                graded.recycle()
            }
        } finally {
            importedIds.forEach { repo.deleteCustomLut(it) }
            rawBmp.recycle()
        }
    }

    @Test
    fun realZ84k10BitNlogMov_transcodesTo1080pOriginalFpsWithBuiltinAndCustomLut() = runBlocking {
        val movFile = File(realDir, "DSC_1635.MOV")
        assertTrue("Missing real Z 8 MOV: ${movFile.absolutePath}", movFile.exists())

        val repo = LutRepository(context)
        val nlogLut = repo.loadCubeLut(LutRepository.BUILTIN_NIKON_NLOG)!!
        val phantomNeutral = File(realDir, "luts_33x/Neutral.cube").inputStream()
            .use { repo.importCubeStream("Neutral.cube", it) }
            .getOrThrow()

        try {
            val outNlog = File(verifyOut, "dsc_1635_1080p_nlog.mp4")
            val t0 = System.currentTimeMillis()
            val resNlog = VideoTranscoder.transcode(
                context = context,
                inputFile = movFile,
                outputFile = outNlog,
                targetShortSide = VideoExportOptions.TARGET_1080P,
                lut = nlogLut,
            )
            val dtNlog = System.currentTimeMillis() - t0
            Log.i(TAG, "DSC_1635.MOV -> 1080p N-Log done in ${dtNlog}ms, fallback=${resNlog.usedSoftwareFallback}, size=${outNlog.length()}")
            verifyTranscodedMp4(outNlog, expectedW = 1920, expectedH = 1080, expectedMinDurMs = 12_000, expectedMaxDurMs = 14_500, expectedFps = 25.0)
            extractFrameAt(outNlog, 2_000_000L, File(verifyOut, "transcoded_tier2_nlog_t2s.jpg"))

            val neutralLut = repo.loadCubeLut(phantomNeutral.id)!!
            val outNeutral = File(verifyOut, "dsc_1635_1080p_phantom_neutral.mp4")
            val t1 = System.currentTimeMillis()
            val resNeutral = VideoTranscoder.transcode(
                context = context,
                inputFile = movFile,
                outputFile = outNeutral,
                targetShortSide = VideoExportOptions.TARGET_1080P,
                lut = neutralLut,
            )
            val dtNeutral = System.currentTimeMillis() - t1
            Log.i(TAG, "DSC_1635.MOV -> 1080p Phantom Neutral done in ${dtNeutral}ms, size=${outNeutral.length()}")
            verifyTranscodedMp4(outNeutral, expectedW = 1920, expectedH = 1080, expectedMinDurMs = 12_000, expectedMaxDurMs = 14_500, expectedFps = 25.0)
            extractFrameAt(outNeutral, 2_000_000L, File(verifyOut, "transcoded_tier2_phantom_neutral_t2s.jpg"))
        } finally {
            repo.deleteCustomLut(phantomNeutral.id)
        }
    }

    @Test
    fun media3GpuTier1_transcodesWithSingleColorLutAnd1080p() = runBlocking {
        val clipFile = File(realDir, "dsc_1635_8bit_4s.mp4")
        assertTrue("Missing 8-bit N-Log test clip: ${clipFile.absolutePath}", clipFile.exists())

        val repo = LutRepository(context)
        val nlogLut = repo.loadCubeLut(LutRepository.BUILTIN_NIKON_NLOG)!!
        val outGpu = File(verifyOut, "dsc_1635_tier1_media3_nlog.mp4")

        val t0 = System.currentTimeMillis()
        val res = VideoTranscoder.transcode(
            context = context,
            inputFile = clipFile,
            outputFile = outGpu,
            targetShortSide = VideoExportOptions.TARGET_1080P,
            lut = nlogLut,
            forceTier = VideoTranscoder.Tier.HARDWARE_MEDIA3,
        )
        val dt = System.currentTimeMillis() - t0
        Log.i(TAG, "Media3 Tier1 GPU SingleColorLut done in ${dt}ms, size=${outGpu.length()}, dims=${res.width}x${res.height}")
        assertFalse("Tier 1 test must not fall back to software", res.usedSoftwareFallback)
        verifyTranscodedMp4(outGpu, expectedW = 1920, expectedH = 1080, expectedMinDurMs = 3_200, expectedMaxDurMs = 4_800, expectedFps = 25.0)
        extractFrameAt(outGpu, 1_000_000L, File(verifyOut, "transcoded_tier1_media3_nlog_t2s.jpg"))
    }

    private fun verifyTranscodedMp4(
        mp4: File,
        expectedW: Int,
        expectedH: Int,
        expectedMinDurMs: Long,
        expectedMaxDurMs: Long,
        expectedFps: Double,
    ) {
        assertTrue("Transcoded file missing: ${mp4.absolutePath}", mp4.exists() && mp4.length() > 100_000)
        val ex = MediaExtractor()
        ex.setDataSource(mp4.absolutePath)
        try {
            var vIdx = -1
            var aIdx = -1
            var vFmt: MediaFormat? = null
            var aFmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val fmt = ex.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && vIdx < 0) {
                    vIdx = i
                    vFmt = fmt
                } else if (mime.startsWith("audio/") && aIdx < 0) {
                    aIdx = i
                    aFmt = fmt
                }
            }
            assertTrue("Missing video track in ${mp4.name}", vIdx >= 0 && vFmt != null)
            assertTrue("Missing AAC audio track in ${mp4.name}", aIdx >= 0 && aFmt != null)

            assertEquals(expectedW, vFmt!!.getInteger(MediaFormat.KEY_WIDTH))
            assertEquals(expectedH, vFmt.getInteger(MediaFormat.KEY_HEIGHT))
            val durMs = vFmt.getLong(MediaFormat.KEY_DURATION) / 1000L
            assertTrue("Duration $durMs ms outside $expectedMinDurMs..$expectedMaxDurMs", durMs in expectedMinDurMs..expectedMaxDurMs)

            val audioMime = aFmt!!.getString(MediaFormat.KEY_MIME).orEmpty()
            assertTrue("Expected AAC audio, got $audioMime", audioMime.contains("mp4a"))
            assertEquals(48_000, aFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE))
            assertEquals(2, aFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT))

            ex.selectTrack(vIdx)
            val timestamps = mutableListOf<Long>()
            while (timestamps.size < 60) {
                val t = ex.sampleTime
                if (t < 0) break
                timestamps.add(t)
                if (!ex.advance()) break
            }
            val sorted = timestamps.distinct().sorted()
            assertTrue("Expected >= 25 video frames, got ${sorted.size}", sorted.size >= 25)
            val measuredFps = (sorted.size - 1) * 1_000_000.0 / (sorted.last() - sorted.first()).coerceAtLeast(1L)
            Log.i(TAG, "${mp4.name}: ${expectedW}x${expectedH}, measuredFps=${String.format("%.2f", measuredFps)}, dur=${durMs}ms, audio=$audioMime")
            assertTrue(
                "Measured fps $measuredFps differed from expected $expectedFps",
                measuredFps in (expectedFps - 1.5)..(expectedFps + 1.5),
            )
        } finally {
            ex.release()
        }
    }

    private fun extractFrameAt(mp4: File, timeUs: Long, outJpeg: File) {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(mp4.absolutePath)
            val bmp = mmr.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
            assertNotNull("Failed extracting frame from ${mp4.name}", bmp)
            saveJpeg(bmp!!, outJpeg)
            bmp.recycle()
        } finally {
            mmr.release()
        }
    }

    private fun saveJpeg(bmp: Bitmap, outFile: File) {
        outFile.outputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
    }

    companion object {
        private const val TAG = "RealMediaTest"
    }
}
