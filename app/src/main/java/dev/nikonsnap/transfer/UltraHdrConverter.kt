package dev.nikonsnap.transfer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Gainmap
import android.graphics.ImageDecoder
import android.os.Build
import android.util.Half
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Converts Nikon `.JPG` (via analytical or GMNet AI Gainmap) and 10-bit HLG `.HIF`
 * photos into standard Android Ultra HDR JPEGs (`Gainmap` + MPF container, API 34+)
 * or filmic BT.2408 tone-mapped SDR JPEGs, while preserving camera EXIF metadata.
 */
object UltraHdrConverter {

    private const val TAG = "UltraHdrConverter"
    private const val STRIP_ROWS = 64
    private const val MAX_ANALYTICAL_DIM = 1024
    private const val MAX_GAINMAP_DIM = 1280

    fun isUltraHdrSupported(): Boolean = Build.VERSION.SDK_INT >= 34

    /**
     * Converts a source JPEG to an Ultra HDR JPEG (or resized standard JPEG on API < 34
     * or [HdrExportMode.NONE]). Caller must clean up returned temp file when `!== sourceFile`.
     */
    fun convertJpegToUltraHdr(
        sourceFile: File,
        preset: JpegExportPreset,
        hdrMode: HdrExportMode,
        gmnetEngine: GmnetGainmapEngine,
    ): File {
        if (!sourceFile.exists()) return sourceFile
        if (!isUltraHdrSupported() || !hdrMode.isUltraHdrOutput) {
            return JpegResizer.resizeJpegFile(sourceFile, preset)
        }

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(sourceFile.absolutePath, boundsOpts)
        val srcW = boundsOpts.outWidth
        val srcH = boundsOpts.outHeight
        if (srcW <= 0 || srcH <= 0) return sourceFile

        val (dstW, dstH) = JpegResizer.computeTargetDimensions(srcW, srcH, preset.targetMegapixels)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = JpegResizer.computeInSampleSize(srcW, srcH, dstW, dstH)
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
        }
        val decoded = BitmapFactory.decodeFile(sourceFile.absolutePath, decodeOpts) ?: return sourceFile
        val baseBitmap = prepareMutableArgb8888(decoded, dstW, dstH)

        val quality = if (preset == JpegExportPreset.ORIGINAL) 95 else preset.jpegQuality
        val outFile = File(sourceFile.parentFile, "${sourceFile.name}.${hdrMode.name}.tmp.jpg")

        try {
            val gainmapResult = when (hdrMode) {
                HdrExportMode.SDR_TO_HDR_GMNET -> runCatching {
                    gmnetEngine.predictGainmap(baseBitmap)
                }.getOrElse { err ->
                    Log.e(TAG, "GMNet prediction failed, falling back to analytical algorithm", err)
                    computeAnalyticalForBitmap(baseBitmap)
                }
                else -> computeAnalyticalForBitmap(baseBitmap)
            }

            if (Build.VERSION.SDK_INT >= 34) {
                writeUltraHdrBitmap(baseBitmap, gainmapResult, quality, outFile)
            } else {
                FileOutputStream(outFile).use { baseBitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }
            }
        } finally {
            baseBitmap.recycle()
        }

        copyExifPreservingGainmap(
            srcFile = sourceFile,
            dstFile = outFile,
            dstWidth = dstW,
            dstHeight = dstH,
            forceNormalOrientation = false,
        )
        return outFile
    }

    /**
     * Decodes a Nikon 10-bit HLG `.HIF` file using our native 10-bit HEVC [MediaCodec]
     * container decoder (supporting Nikon `heix` `grid` files rejected by Android's
     * built-in `HeifDecoderImpl`), falling back to [ImageDecoder] for non-HEVC containers.
     */
    fun convertHifToJpeg(
        sourceFile: File,
        preset: JpegExportPreset,
        toUltraHdr: Boolean,
    ): File {
        if (!sourceFile.exists()) throw IllegalArgumentException("Source HIF missing: ${sourceFile.name}")

        runCatching {
            HeifMediaCodecDecoder.decodeHifToJpeg(sourceFile, preset, toUltraHdr)
        }.onFailure { err ->
            Log.w(TAG, "HeifMediaCodecDecoder failed (${err.message}), trying ImageDecoder fallback")
        }.getOrNull()?.let { decodedOut ->
            return decodedOut
        }

        var srcWidth = 0
        var srcHeight = 0
        var targetWidth = 0
        var targetHeight = 0

        val source = ImageDecoder.createSource(sourceFile)
        val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_DEFAULT
            srcWidth = info.size.width
            srcHeight = info.size.height
            val (dw, dh) = JpegResizer.computeTargetDimensions(srcWidth, srcHeight, preset.targetMegapixels)
            targetWidth = dw
            targetHeight = dh
            if (dw < srcWidth || dh < srcHeight) {
                decoder.setTargetSize(dw, dh)
            }
            if (Build.VERSION.SDK_INT >= 34) {
                runCatching {
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.BT2020_HLG))
                }
            }
        }

        val w = decoded.width
        val h = decoded.height
        val wantGainmap = toUltraHdr && isUltraHdrSupported()
        val sdrBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val quality = if (preset == JpegExportPreset.ORIGINAL) 95 else preset.jpegQuality
        val outFile = File(
            sourceFile.parentFile,
            "${sourceFile.name}.${if (wantGainmap) "hdr" else "sdr"}.tmp.jpg",
        )

        try {
            val gainmapResult = convertDecodedHifPixels(decoded, sdrBitmap, wantGainmap)
            decoded.recycle()

            if (wantGainmap && gainmapResult != null && gainmapResult.ratioMax > 1.05f && Build.VERSION.SDK_INT >= 34) {
                writeUltraHdrBitmap(sdrBitmap, gainmapResult, quality, outFile)
            } else {
                FileOutputStream(outFile).use { sdrBitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }
            }
        } finally {
            if (!decoded.isRecycled) decoded.recycle()
            sdrBitmap.recycle()
        }

        // ImageDecoder already applied any HEIF rotation metadata to decoded pixels,
        // so write ORIENTATION_NORMAL in the exported JPEG EXIF.
        copyExifPreservingGainmap(
            srcFile = sourceFile,
            dstFile = outFile,
            dstWidth = w,
            dstHeight = h,
            forceNormalOrientation = true,
        )
        return outFile
    }

    private fun prepareMutableArgb8888(decoded: Bitmap, dstW: Int, dstH: Int): Bitmap {
        val scaled = if (decoded.width != dstW || decoded.height != dstH) {
            Bitmap.createScaledBitmap(decoded, dstW, dstH, true).also {
                if (it !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }
        return if (scaled.isMutable && scaled.config == Bitmap.Config.ARGB_8888) {
            scaled
        } else {
            scaled.copy(Bitmap.Config.ARGB_8888, true).also {
                if (it !== scaled) scaled.recycle()
            }
        }
    }

    private fun computeAnalyticalForBitmap(baseBitmap: Bitmap): GainmapMath.GainmapResult {
        val w = baseBitmap.width
        val h = baseBitmap.height
        val scale = min(1.0f, MAX_ANALYTICAL_DIM.toFloat() / max(w, h).toFloat())
        val ww = (w * scale).roundToInt().coerceAtLeast(64)
        val wh = (h * scale).roundToInt().coerceAtLeast(64)
        val workBitmap = if (ww != w || wh != h) {
            Bitmap.createScaledBitmap(baseBitmap, ww, wh, true)
        } else {
            baseBitmap
        }
        return try {
            val pixels = IntArray(ww * wh)
            workBitmap.getPixels(pixels, 0, ww, 0, 0, ww, wh)
            GainmapMath.computeAnalyticalGainmap(pixels, ww, wh)
        } finally {
            if (workBitmap !== baseBitmap) workBitmap.recycle()
        }
    }

    private fun convertDecodedHifPixels(
        decoded: Bitmap,
        outSdr: Bitmap,
        computeGainmap: Boolean,
    ): GainmapMath.GainmapResult? {
        val w = decoded.width
        val h = decoded.height
        val config = decoded.config
        val cs = decoded.colorSpace
        Log.i(TAG, "Decoded HIF: ${w}x${h}, config=$config, colorSpace=${cs?.name}")

        // If ImageDecoder fell back to 8-bit ARGB_8888 (e.g. SDR HEIF), handle cleanly
        if (config == Bitmap.Config.ARGB_8888) {
            val rowPixels = IntArray(w * STRIP_ROWS.coerceAtMost(h))
            val useHlgMath = isHlgColorSpace(cs)
            val rowRgb = FloatArray(w * 3)
            val fullGainW = (w / 4).coerceIn(64, MAX_GAINMAP_DIM)
            val fullGainH = (h.toDouble() * fullGainW / w).roundToInt().coerceIn(64, MAX_GAINMAP_DIM)
            val gainAccum = if (computeGainmap) FloatArray(fullGainW * fullGainH) else null
            val gainCount = if (computeGainmap) IntArray(fullGainW * fullGainH) else null
            val rowGain = if (computeGainmap && useHlgMath) FloatArray(w) else null

            var y = 0
            while (y < h) {
                val rows = min(STRIP_ROWS, h - y)
                decoded.getPixels(rowPixels, 0, w, 0, y, w, rows)
                for (r in 0 until rows) {
                    val rowOff = r * w
                    if (useHlgMath) {
                        for (x in 0 until w) {
                            val px = rowPixels[rowOff + x]
                            rowRgb[x * 3] = ((px ushr 16) and 0xFF) / 255.0f
                            rowRgb[x * 3 + 1] = ((px ushr 8) and 0xFF) / 255.0f
                            rowRgb[x * 3 + 2] = (px and 0xFF) / 255.0f
                        }
                        GainmapMath.hlgRowToSdrAndLogGain(
                            hlgRowRgb = rowRgb,
                            width = w,
                            outArgb = rowPixels,
                            outArgOff = rowOff,
                            outLogGain = rowGain,
                            outGainOff = 0,
                        )
                        if (gainAccum != null && gainCount != null && rowGain != null) {
                            accumulateGainRow(rowGain, w, y + r, h, fullGainW, fullGainH, gainAccum, gainCount)
                        }
                    }
                }
                outSdr.setPixels(rowPixels, 0, w, 0, y, w, rows)
                y += rows
            }
            return if (computeGainmap && useHlgMath && gainAccum != null && gainCount != null) {
                finalizeAccumulatedGainmap(gainAccum, gainCount, fullGainW, fullGainH)
            } else if (computeGainmap) {
                computeAnalyticalForBitmap(outSdr)
            } else {
                null
            }
        }

        // 16-bit half-float (RGBA_F16) or 10-bit packed (RGBA_1010102)
        val useLinearExtended = isExtendedLinearSrgb(cs)
        val useNonLinearExtendedSrgb = cs != null && Build.VERSION.SDK_INT >= 26 &&
            cs == ColorSpace.get(ColorSpace.Named.EXTENDED_SRGB)

        val fullGainW = (w / 4).coerceIn(64, MAX_GAINMAP_DIM)
        val fullGainH = (h.toDouble() * fullGainW / w).roundToInt().coerceIn(64, MAX_GAINMAP_DIM)
        val gainAccum = if (computeGainmap) FloatArray(fullGainW * fullGainH) else null
        val gainCount = if (computeGainmap) IntArray(fullGainW * fullGainH) else null

        val bytesPerPixel = if (config == Bitmap.Config.RGBA_F16) 8 else 4
        val stripBuf = ByteBuffer.allocateDirect(w * STRIP_ROWS * bytesPerPixel)
            .order(ByteOrder.LITTLE_ENDIAN)
        val rowRgb = FloatArray(w * 3)
        val rowArgb = IntArray(w)
        val rowGain = if (computeGainmap) FloatArray(w) else null

        var y = 0
        while (y < h) {
            val rows = min(STRIP_ROWS, h - y)
            stripBuf.clear()
            val stripBmp = Bitmap.createBitmap(decoded, 0, y, w, rows)
            try {
                stripBmp.copyPixelsToBuffer(stripBuf)
            } finally {
                stripBmp.recycle()
            }
            stripBuf.rewind()

            for (r in 0 until rows) {
                if (config == Bitmap.Config.RGBA_F16) {
                    for (x in 0 until w) {
                        val rh = Half.toFloat(stripBuf.short)
                        val gh = Half.toFloat(stripBuf.short)
                        val bh = Half.toFloat(stripBuf.short)
                        stripBuf.short // alpha
                        if (useNonLinearExtendedSrgb) {
                            rowRgb[x * 3] = extSrgbToLinear(rh)
                            rowRgb[x * 3 + 1] = extSrgbToLinear(gh)
                            rowRgb[x * 3 + 2] = extSrgbToLinear(bh)
                        } else {
                            rowRgb[x * 3] = rh
                            rowRgb[x * 3 + 1] = gh
                            rowRgb[x * 3 + 2] = bh
                        }
                    }
                } else {
                    // RGBA_1010102: 10-bit R, G, B, 2-bit A
                    for (x in 0 until w) {
                        val word = stripBuf.int
                        rowRgb[x * 3] = (word and 0x3FF) / 1023.0f
                        rowRgb[x * 3 + 1] = ((word ushr 10) and 0x3FF) / 1023.0f
                        rowRgb[x * 3 + 2] = ((word ushr 20) and 0x3FF) / 1023.0f
                    }
                }

                if (useLinearExtended || useNonLinearExtendedSrgb) {
                    GainmapMath.linearExtendedSrgbRowToSdrAndLogGain(
                        linRowRgb = rowRgb,
                        width = w,
                        outArgb = rowArgb,
                        outArgOff = 0,
                        outLogGain = rowGain,
                        outGainOff = 0,
                    )
                } else {
                    GainmapMath.hlgRowToSdrAndLogGain(
                        hlgRowRgb = rowRgb,
                        width = w,
                        outArgb = rowArgb,
                        outArgOff = 0,
                        outLogGain = rowGain,
                        outGainOff = 0,
                    )
                }

                outSdr.setPixels(rowArgb, 0, w, 0, y + r, w, 1)
                if (gainAccum != null && gainCount != null && rowGain != null) {
                    accumulateGainRow(rowGain, w, y + r, h, fullGainW, fullGainH, gainAccum, gainCount)
                }
            }
            y += rows
        }

        return if (computeGainmap && gainAccum != null && gainCount != null) {
            finalizeAccumulatedGainmap(gainAccum, gainCount, fullGainW, fullGainH)
        } else {
            null
        }
    }

    private fun accumulateGainRow(
        rowGain: FloatArray,
        srcW: Int,
        srcY: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int,
        accum: FloatArray,
        counts: IntArray,
    ) {
        val dy = ((srcY.toLong() * dstH) / srcH).toInt().coerceIn(0, dstH - 1)
        val dstRowOff = dy * dstW
        for (x in 0 until srcW) {
            val dx = ((x.toLong() * dstW) / srcW).toInt().coerceIn(0, dstW - 1)
            accum[dstRowOff + dx] += rowGain[x]
            counts[dstRowOff + dx]++
        }
    }

    private fun finalizeAccumulatedGainmap(
        accum: FloatArray,
        counts: IntArray,
        dstW: Int,
        dstH: Int,
    ): GainmapMath.GainmapResult {
        val n = dstW * dstH
        val raw = FloatArray(n)
        var maxStops = 0f
        for (i in 0 until n) {
            val v = if (counts[i] > 0) accum[i] / counts[i] else 0f
            raw[i] = v
            if (v > maxStops) maxStops = v
        }
        // Apply light box smoothing to remove subsampling stair-stepping on sun discs
        val smoothed = GainmapMath.boxFilter(raw, dstW, dstH, radius = 2)
        var peakStops = 0f
        for (v in smoothed) {
            if (v > peakStops) peakStops = v
        }
        peakStops = peakStops.coerceIn(0f, 2.35f)
        if (peakStops < 0.08f) {
            return GainmapMath.GainmapResult(ByteArray(n), dstW, dstH, 1.0f)
        }
        val invPeak = 1.0f / peakStops
        val alpha = ByteArray(n) { i ->
            val norm = (smoothed[i] * invPeak).coerceIn(0f, 1f)
            (norm * 255.0f).roundToInt().coerceIn(0, 255).toByte()
        }
        val ratioMax = 2.0.pow(peakStops.toDouble()).toFloat()
        return GainmapMath.GainmapResult(alpha, dstW, dstH, ratioMax)
    }

    private fun isHlgColorSpace(cs: ColorSpace?): Boolean {
        if (cs == null) return true // Default for decoded .HIF
        if (Build.VERSION.SDK_INT >= 34 && cs == ColorSpace.get(ColorSpace.Named.BT2020_HLG)) {
            return true
        }
        return cs.name.contains("HLG", ignoreCase = true)
    }

    private fun isExtendedLinearSrgb(cs: ColorSpace?): Boolean =
        cs != null && Build.VERSION.SDK_INT >= 26 &&
            cs == ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB)

    private fun extSrgbToLinear(c: Float): Float {
        val sign = if (c < 0f) -1f else 1f
        val absC = kotlin.math.abs(c)
        return if (absC <= 0.04045f) c / 12.92f
        else sign * ((absC + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }

    @RequiresApi(34)
    internal fun writeUltraHdrBitmap(
        baseBitmap: Bitmap,
        gainmapResult: GainmapMath.GainmapResult,
        quality: Int,
        outFile: File,
    ) {
        val ratioMax = gainmapResult.ratioMax.coerceIn(1.0f, 5.0f)
        if (ratioMax <= 1.02f) {
            FileOutputStream(outFile).use { baseBitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }
            return
        }
        val alphaBmp = Bitmap.createBitmap(gainmapResult.width, gainmapResult.height, Bitmap.Config.ALPHA_8)
        try {
            alphaBmp.copyPixelsFromBuffer(ByteBuffer.wrap(gainmapResult.alphaBytes))
            val gainmap = Gainmap(alphaBmp).apply {
                setRatioMin(1.0f, 1.0f, 1.0f)
                setRatioMax(ratioMax, ratioMax, ratioMax)
                setGamma(1.0f, 1.0f, 1.0f)
                val eps = 1.0f / 64.0f
                setEpsilonSdr(eps, eps, eps)
                setEpsilonHdr(eps, eps, eps)
                setMinDisplayRatioForHdrTransition(1.0f)
                setDisplayRatioForFullHdr(ratioMax)
            }
            baseBitmap.setGainmap(gainmap)
            FileOutputStream(outFile).use { stream ->
                if (!baseBitmap.compress(Bitmap.CompressFormat.JPEG, quality, stream)) {
                    throw IllegalStateException("Bitmap.compress failed for Ultra HDR JPEG")
                }
            }
        } finally {
            alphaBmp.recycle()
        }
    }

    internal fun copyExifPreservingGainmap(
        srcFile: File,
        dstFile: File,
        dstWidth: Int,
        dstHeight: Int,
        forceNormalOrientation: Boolean,
        overrideExifTiffBytes: ByteArray? = null,
    ) {
        val bytes = runCatching { dstFile.readBytes() }.getOrNull() ?: return
        val split = JpegMpfPatcher.splitPrimaryAndGainmap(bytes)
        if (split == null) {
            JpegResizer.copyExifMetadata(
                srcFile,
                dstFile,
                dstWidth,
                dstHeight,
                forceNormalOrientation,
                overrideExifTiffBytes,
            )
            return
        }

        val tmpPrimary = File(dstFile.parentFile, "${dstFile.name}.primary.tmp.jpg")
        try {
            tmpPrimary.writeBytes(split.primaryJpeg)
            JpegResizer.copyExifMetadata(
                srcFile,
                tmpPrimary,
                dstWidth,
                dstHeight,
                forceNormalOrientation,
                overrideExifTiffBytes,
            )
            val updatedPrimary = tmpPrimary.readBytes()
            val combined = JpegMpfPatcher.recombineWithGainmap(updatedPrimary, split.gainmapJpeg)
            dstFile.writeBytes(combined)
        } finally {
            tmpPrimary.delete()
        }
    }
}
