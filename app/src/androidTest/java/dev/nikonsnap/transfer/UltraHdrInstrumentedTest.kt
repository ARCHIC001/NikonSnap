package dev.nikonsnap.transfer

import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class UltraHdrInstrumentedTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val filesDir get() = requireNotNull(context.getExternalFilesDir(null))

    @Test
    fun z8Hif_convertsToPhysicalUltraHdrAndPreservesExif() {
        assumeTrue("Requires Android 14+ Ultra HDR support", Build.VERSION.SDK_INT >= 34)
        val src = File(filesDir, "DSC_0054.HIF")
        assertTrue("Missing pushed test file: ${src.absolutePath}", src.exists())

        val workSrc = File(context.cacheDir, "test_DSC_0054.HIF").apply {
            src.copyTo(this, overwrite = true)
        }
        val t0 = System.currentTimeMillis()
        val out = UltraHdrConverter.convertHifToJpeg(workSrc, JpegExportPreset.ORIGINAL, toUltraHdr = true)
        val elapsedMs = System.currentTimeMillis() - t0
        Log.i(TAG, "HIF->UltraHDR ORIGINAL elapsed=${elapsedMs}ms, size=${out.length()}")

        assertTrue("Converted file should exist", out.exists() && out.length() > 50_000)

        val decoded = BitmapFactory.decodeFile(out.absolutePath)
        assertNotNull("Decoded Ultra HDR JPEG should not be null", decoded)
        assertTrue("Output JPEG must contain Ultra HDR Gainmap", decoded!!.hasGainmap())
        val gm = decoded.gainmap!!
        Log.i(
            TAG,
            "Z8 HIF UltraHDR: base=${decoded.width}x${decoded.height}, " +
                "gainmap=${gm.gainmapContents.width}x${gm.gainmapContents.height}, ratioMax=${gm.ratioMax.joinToString()}",
        )
        assertTrue("Physical HLG peak ratioMax should exceed 1.5x, got ${gm.ratioMax[0]}", gm.ratioMax[0] > 1.5f)
        decoded.recycle()

        val exif = ExifInterface(out.absolutePath)
        val model = exif.getAttribute(ExifInterface.TAG_MODEL) ?: ""
        Log.i(TAG, "Z8 HIF UltraHDR EXIF model=$model")
        assertTrue("Expected Z 8 camera model in EXIF, got '$model'", model.contains("Z 8", ignoreCase = true))

        out.copyTo(File(filesDir, "out_z8_hdr.jpg"), overwrite = true)
        workSrc.delete()
        if (out !== workSrc) out.delete()
    }

    @Test
    fun z8Hif_convertsTo5MpToneMappedSdrJpeg() {
        val src = File(filesDir, "DSC_0054.HIF")
        assertTrue("Missing pushed test file: ${src.absolutePath}", src.exists())

        val workSrc = File(context.cacheDir, "test_DSC_0054_5mp.HIF").apply {
            src.copyTo(this, overwrite = true)
        }
        val t0 = System.currentTimeMillis()
        val out = UltraHdrConverter.convertHifToJpeg(workSrc, JpegExportPreset.MP_5, toUltraHdr = false)
        val elapsedMs = System.currentTimeMillis() - t0
        Log.i(TAG, "HIF->SDR 5MP elapsed=${elapsedMs}ms, size=${out.length()}")

        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(out.absolutePath, opts)
        val mp = (opts.outWidth.toDouble() * opts.outHeight.toDouble()) / 1_000_000.0
        Log.i(TAG, "Z8 HIF 5MP SDR dims=${opts.outWidth}x${opts.outHeight} (${String.format("%.2f", mp)} MP)")
        assertTrue("Expected ~5 MP output, got ${opts.outWidth}x${opts.outHeight}", mp in 4.6..5.4)

        val exif = ExifInterface(out.absolutePath)
        val model = exif.getAttribute(ExifInterface.TAG_MODEL) ?: ""
        assertTrue("Expected Z 8 camera model in EXIF, got '$model'", model.contains("Z 8", ignoreCase = true))

        out.copyTo(File(filesDir, "out_z8_5mp_sdr.jpg"), overwrite = true)
        workSrc.delete()
        if (out !== workSrc) out.delete()
    }

    @Test
    fun sdrJpeg_convertsWithBothAnalyticalAndGmnetEnginesOnDevice() {
        assumeTrue("Requires Android 14+ Ultra HDR support", Build.VERSION.SDK_INT >= 34)
        val src = File(filesDir, "hdr_sdr.jpg")
        assertTrue("Missing pushed SDR JPEG: ${src.absolutePath}", src.exists())

        val engine = GmnetGainmapEngine(context)

        // Direct GMNet inference check (no silent fallback allowed)
        val directBmp = BitmapFactory.decodeFile(src.absolutePath)
        assertNotNull(directBmp)
        val tWarm0 = System.currentTimeMillis()
        val directRes = engine.predictGainmap(directBmp!!)
        val coldMs = System.currentTimeMillis() - tWarm0
        val warmRes = engine.predictGainmap(directBmp)
        val warmMs = engine.lastInferenceMs
        Log.i(
            TAG,
            "GMNet direct on-device: cold=${coldMs}ms, warm=${warmMs}ms, " +
                "gainmap=${warmRes.width}x${warmRes.height}, ratioMax=${warmRes.ratioMax}x",
        )
        assertTrue("GMNet ratioMax expected > 1.3x, got ${warmRes.ratioMax}", warmRes.ratioMax > 1.3f)
        directBmp.recycle()

        // Full UltraHdrConverter analytical pipeline
        val workAlgo = File(context.cacheDir, "test_hdr_sdr_algo.jpg").apply { src.copyTo(this, overwrite = true) }
        val tA0 = System.currentTimeMillis()
        val outAlgo = UltraHdrConverter.convertJpegToUltraHdr(
            workAlgo,
            JpegExportPreset.ORIGINAL,
            HdrExportMode.SDR_TO_HDR_ALGO,
            engine,
        )
        val algoMs = System.currentTimeMillis() - tA0
        val bmpAlgo = BitmapFactory.decodeFile(outAlgo.absolutePath)!!
        assertTrue("Analytical output must contain Gainmap", bmpAlgo.hasGainmap())
        val algoRatio = bmpAlgo.gainmap!!.ratioMax[0]
        bmpAlgo.recycle()
        Log.i(TAG, "UltraHdrConverter ALGO elapsed=${algoMs}ms, ratioMax=$algoRatio")

        // Full UltraHdrConverter GMNet AI pipeline
        val workAi = File(context.cacheDir, "test_hdr_sdr_ai.jpg").apply { src.copyTo(this, overwrite = true) }
        val tG0 = System.currentTimeMillis()
        val outAi = UltraHdrConverter.convertJpegToUltraHdr(
            workAi,
            JpegExportPreset.ORIGINAL,
            HdrExportMode.SDR_TO_HDR_GMNET,
            engine,
        )
        val gmnetTotalMs = System.currentTimeMillis() - tG0
        val bmpAi = BitmapFactory.decodeFile(outAi.absolutePath)!!
        assertTrue("GMNet output must contain Gainmap", bmpAi.hasGainmap())
        val aiRatio = bmpAi.gainmap!!.ratioMax[0]
        bmpAi.recycle()
        Log.i(TAG, "UltraHdrConverter GMNET elapsed=${gmnetTotalMs}ms, ratioMax=$aiRatio")

        assertTrue(aiRatio > 1.3f && algoRatio > 1.3f)
        // Verify source EXIF tag Make preserved on both outputs if source had Make
        val srcMake = ExifInterface(src.absolutePath).getAttribute(ExifInterface.TAG_MAKE)
        if (!srcMake.isNullOrBlank()) {
            assertEquals(srcMake, ExifInterface(outAlgo.absolutePath).getAttribute(ExifInterface.TAG_MAKE))
            assertEquals(srcMake, ExifInterface(outAi.absolutePath).getAttribute(ExifInterface.TAG_MAKE))
        }

        outAlgo.copyTo(File(filesDir, "out_sdr_algo.jpg"), overwrite = true)
        outAi.copyTo(File(filesDir, "out_sdr_gmnet.jpg"), overwrite = true)
        workAlgo.delete()
        workAi.delete()
        if (outAlgo !== workAlgo) outAlgo.delete()
        if (outAi !== workAi) outAi.delete()
    }

    companion object {
        private const val TAG = "UltraHdrTest"
    }
}
