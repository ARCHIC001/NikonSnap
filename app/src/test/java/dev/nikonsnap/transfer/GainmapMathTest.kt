package dev.nikonsnap.transfer

import dev.nikonsnap.camera.CameraObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GainmapMathTest {

    @Test
    fun hlgInverseOetf_anchors75PercentToDiffuseWhite() {
        val scene75 = GainmapMath.hlgInverseOetf(0.75f)
        // 1 / 0.26496 ~= 3.77416 -> under gamma=1.0, diffuse 75% HLG maps to 1.0 SDR white
        assertTrue(abs(scene75 * 3.77416f - 1.0f) < 0.01f)
        assertEquals(0f, GainmapMath.hlgInverseOetf(0f), 1e-6f)
        assertTrue(GainmapMath.hlgInverseOetf(1.0f) > 0.99f)
    }

    @Test
    fun hlgRowToSdrAndLogGain_preservesShadowsAndExtendsHighlights() {
        // Test dark shadow (0.1), midtone (0.4), diffuse white (0.75), bright sun (0.98)
        val hlgRow = floatArrayOf(
            0.10f, 0.10f, 0.10f,
            0.40f, 0.40f, 0.40f,
            0.75f, 0.75f, 0.75f,
            0.98f, 0.98f, 0.98f,
        )
        val argb = IntArray(4)
        val logGain = FloatArray(4)
        GainmapMath.hlgRowToSdrAndLogGain(hlgRow, 4, argb, 0, logGain, 0)

        val luma = { idx: Int -> (argb[idx] ushr 16) and 0xFF }
        assertTrue("Monotonic sRGB brightness", luma(0) < luma(1) && luma(1) < luma(2) && luma(2) < luma(3))
        assertTrue("Diffuse white 75% maps below 255 for smooth shoulder", luma(2) in 200..248)
        assertEquals("Shadow should have ~0 EV extra HDR boost", 0f, logGain[0], 0.05f)
        assertTrue("Specular sun peak (>0.98) should carry positive HDR gain (>1.5 stops)", logGain[3] > 1.5f)
    }

    @Test
    fun analyticalGainmap_protectsShadowsAndSkinWhileLiftingSpecular() {
        val w = 64
        val h = 64
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                pixels[y * w + x] = when {
                    x < 24 -> (0xFF shl 24) or (30 shl 16) or (30 shl 8) or 30 // Dark shadow
                    x < 44 -> (0xFF shl 24) or (228 shl 16) or (175 shl 8) or 145 // Bright warm skin tone
                    else -> (0xFF shl 24) or (252 shl 16) or (252 shl 8) or 252 // Specular highlight
                }
            }
        }
        val res = GainmapMath.computeAnalyticalGainmap(pixels, w, h)
        assertEquals(w, res.width)
        assertEquals(h, res.height)
        assertTrue("Expected dynamic ratioMax in [2.8, 5.0], got ${res.ratioMax}", res.ratioMax in 2.8f..5.0f)

        val alpha = { x: Int, y: Int -> res.alphaBytes[y * w + x].toInt() and 0xFF }
        val shadowGain = alpha(10, 32)
        val skinGain = alpha(34, 32)
        val highlightGain = alpha(54, 32)
        assertTrue("Shadow lift should be zero ($shadowGain)", shadowGain <= 4)
        assertTrue("Highlight ($highlightGain) must exceed skin ($skinGain)", highlightGain > skinGain + 35)
    }

    @Test
    fun guidedUpsampleGainmap_scalesDimensionsAndProducesSmoothEdges() {
        val lowW = 16
        val lowH = 12
        val dstW = 48
        val dstH = 36
        val lowNgm = FloatArray(lowW * lowH) { idx ->
            val x = idx % lowW
            if (x >= lowW / 2) 0.90f else 0.0f
        }
        val guideLuma = FloatArray(dstW * dstH) { idx ->
            val x = idx % dstW
            if (x >= dstW / 2) 0.95f else 0.15f
        }
        val res = GainmapMath.guidedUpsampleGainmap(lowNgm, lowW, lowH, 0.85f, guideLuma, dstW, dstH)
        assertEquals(dstW, res.width)
        assertEquals(dstH, res.height)
        assertTrue(res.ratioMax in 2.5f..5.0f)
        val left = res.alphaBytes[18 * dstW + 6].toInt() and 0xFF
        val right = res.alphaBytes[18 * dstW + 40].toInt() and 0xFF
        assertTrue("Bright side ($right) >> dark side ($left)", right > left + 150)
    }

    @Test
    fun outputDisplayName_formatsAllCombinationsWithoutCollisions() {
        assertEquals(
            "DSC_0001.JPG",
            HdrExportOptions.outputDisplayName("DSC_0001.JPG", JpegExportPreset.ORIGINAL, HdrExportMode.NONE),
        )
        assertEquals(
            "DSC_0001_12MP_HDR_Algo.JPG",
            HdrExportOptions.outputDisplayName("DSC_0001.JPG", JpegExportPreset.MP_12, HdrExportMode.SDR_TO_HDR_ALGO),
        )
        assertEquals(
            "DSC_0001_HDR_AI.JPG",
            HdrExportOptions.outputDisplayName("DSC_0001.JPG", JpegExportPreset.ORIGINAL, HdrExportMode.SDR_TO_HDR_GMNET),
        )
        assertEquals(
            "DSC_0054_HDR.JPG",
            HdrExportOptions.outputDisplayName("DSC_0054.HIF", JpegExportPreset.ORIGINAL, HdrExportMode.HIF_TO_ULTRA_HDR),
        )
        assertEquals(
            "DSC_0054_5MP_HDR.JPG",
            HdrExportOptions.outputDisplayName("DSC_0054.HIF", JpegExportPreset.MP_5, HdrExportMode.HIF_TO_ULTRA_HDR),
        )
        assertEquals(
            "DSC_0054_12MP_SDR.JPG",
            HdrExportOptions.outputDisplayName("DSC_0054.HIF", JpegExportPreset.MP_12, HdrExportMode.HIF_TO_SDR_JPG),
        )
        assertEquals(
            "DSC_0054.heic",
            HdrExportOptions.outputDisplayName("DSC_0054.HIF", JpegExportPreset.ORIGINAL, HdrExportMode.HIF_ARCHIVE_HEIC),
        )
        assertEquals(
            "DSC_0054.HIF",
            HdrExportOptions.outputDisplayName("DSC_0054.HIF", JpegExportPreset.ORIGINAL, HdrExportMode.HIF_ARCHIVE_HIF),
        )
        assertEquals(HdrExportMode.SDR_TO_HDR_GMNET, HdrExportMode.sanitizeForJpgEngine(HdrExportMode.NONE.code))
        assertEquals(HdrExportMode.SDR_TO_HDR_GMNET, HdrExportMode.sanitizeForJpgEngine(HdrExportMode.SDR_TO_HDR_GMNET.code))
        assertEquals(HdrExportMode.SDR_TO_HDR_ALGO, HdrExportMode.sanitizeForJpgEngine(HdrExportMode.SDR_TO_HDR_ALGO.code))
    }

    @Test
    fun jpegMpfPatcher_preservesAndPatchesOffsetAcrossPrimaryResize() {
        val gainmap = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDB.toByte(), 0x11, 0x22, 0xFF.toByte(), 0xD9.toByte(),
        )
        // Build minimal Primary JPEG: SOI + APP2(MPF big-endian TIFF) + SOS + EOI
        val tiff = ByteArray(8 + 2 + 12 + 32)
        // "MM", 0x002A, offset=8
        tiff[0] = 'M'.code.toByte(); tiff[1] = 'M'.code.toByte()
        tiff[3] = 0x2A; tiff[7] = 0x08
        // IFD: 1 tag (0xB002) at tiff[10..21]: tag(2)+type(2)+count(4)+valueOffset(4)
        tiff[9] = 0x01
        tiff[10] = 0xB0.toByte(); tiff[11] = 0x02
        tiff[17] = 0x20 // big-endian uint32 byteCount = 32
        tiff[21] = 22   // big-endian uint32 valueOffset = 8 + 2 + 12 = 22
        val tiffStartInPrimary = 2 + 4 + 4 // SOI(2) + FFE2+len(4) + "MPF\0"(4)
        val primaryPrefix = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xE2.toByte(),
            (((4 + tiff.size + 2) ushr 8) and 0xFF).toByte(),
            ((4 + tiff.size + 2) and 0xFF).toByte(),
            'M'.code.toByte(), 'P'.code.toByte(), 'F'.code.toByte(), 0,
        )
        val primarySuffix = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x01, 0x02, 0xFF.toByte(), 0xD9.toByte())
        val origPrimarySize = primaryPrefix.size + tiff.size + primarySuffix.size
        val origOffset = origPrimarySize - tiffStartInPrimary
        // Entry 1 at tiff[22 + 16 = 38]: size at +4=42, offset at +8=46
        tiff[45] = gainmap.size.toByte()
        tiff[49] = origOffset.toByte()

        val combinedOrig = primaryPrefix + tiff + primarySuffix + gainmap
        val split = JpegMpfPatcher.splitPrimaryAndGainmap(combinedOrig)!!
        assertEquals(origPrimarySize, split.primaryJpeg.size)
        assertEquals(gainmap.size, split.gainmapJpeg.size)

        // Simulate ExifInterface inserting a 12-byte APP1 segment after SOI
        val fakeApp1 = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0x00, 0x0A, 1, 2, 3, 4, 5, 6, 7, 8)
        val modifiedPrimary = split.primaryJpeg.copyOfRange(0, 2) + fakeApp1 +
            split.primaryJpeg.copyOfRange(2, split.primaryJpeg.size)
        val recombined = JpegMpfPatcher.recombineWithGainmap(modifiedPrimary, split.gainmapJpeg)

        val split2 = JpegMpfPatcher.splitPrimaryAndGainmap(recombined)!!
        assertEquals(modifiedPrimary.size, split2.primaryJpeg.size)
        assertTrue(gainmap.contentEquals(split2.gainmapJpeg))
    }

    @Test
    fun heifBoxParser_extractsExifTiffAndLengthPrefixedAnnexB() {
        // Exif item payload format: uint32(6) + "Exif\0\0" + "II*\0..."
        val tiffSample = byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 0x2A, 0x00, 0x08, 0x00, 0x00, 0x00, 0x01, 0x02)
        val rawExifItem = byteArrayOf(0, 0, 0, 6, 'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0) + tiffSample
        val stripped = HeifBoxParser.stripExifBoxOffsetHeader(rawExifItem)!!
        assertTrue(tiffSample.contentEquals(stripped))

        // Tile 4-byte length-prefixed NALU -> Annex-B
        val prefix = byteArrayOf(0, 0, 0, 1, 0x40, 0x01)
        val tile = byteArrayOf(0, 0, 0, 3, 0x26, 0x01, 0xAA.toByte(), 0, 0, 0, 2, 0x02, 0x03)
        val annexB = HeifBoxParser.lengthPrefixedToAnnexB(tile, nalLengthSize = 4, prefixBytes = prefix)
        val expected = byteArrayOf(
            0, 0, 0, 1, 0x40, 0x01,
            0, 0, 0, 1, 0x26, 0x01, 0xAA.toByte(),
            0, 0, 0, 1, 0x02, 0x03,
        )
        assertTrue(expected.contentEquals(annexB))
    }

    @Test
    fun ycbcrSampleToRgb_recoversBt2020PureWhiteAndPrimaryRed() {
        val rgb = FloatArray(3)
        // Pure neutral diffuse white (Y=0.75, Cb=0, Cr=0)
        GainmapMath.ycbcrSampleToRgb(0.75f, 0f, 0f, matrixCoefficients = 9, outRgb = rgb, outOffset = 0)
        assertEquals(0.75f, rgb[0], 1e-4f)
        assertEquals(0.75f, rgb[1], 1e-4f)
        assertEquals(0.75f, rgb[2], 1e-4f)

        // Saturated BT.2020 red: Y=0.2627, Cb=-0.2627/1.8814=-0.1396, Cr=(1-0.2627)/1.4746=+0.5
        GainmapMath.ycbcrSampleToRgb(0.2627f, -0.13963f, 0.5f, matrixCoefficients = 9, outRgb = rgb, outOffset = 0)
        assertEquals(1.0f, rgb[0], 1e-3f)
        assertEquals(0.0f, rgb[1], 1e-3f)
        assertEquals(0.0f, rgb[2], 1e-3f)
    }
}
