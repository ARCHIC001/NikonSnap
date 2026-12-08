package dev.nikonsnap.transfer

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Decodes Nikon 10-bit HLG `.HIF` (`heix` `grid` / `hvc1`) images using Android's
 * native `video/hevc` Main 10 [MediaCodec] (`YCBCR_P010`, zero NDK bloat) and exports
 * either physical Ultra HDR `.JPG` (API 34+) or BT.2408 filmic tone-mapped SDR `.JPG`.
 */
object HeifMediaCodecDecoder {

    private const val TAG = "HeifMediaCodec"
    private const val COLOR_FORMAT_YUV_P010 = 0x36 // MediaCodecInfo.CodecCapabilities.COLOR_FormatYUVP010
    private const val COLOR_FORMAT_YUV_FLEXIBLE = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
    private const val MAX_GAINMAP_DIM = 1280
    private const val TIMEOUT_US = 10_000L

    private data class SelectedCodec(
        val name: String,
        val supportsP010: Boolean,
    )

    fun decodeHifToJpeg(
        sourceFile: File,
        preset: JpegExportPreset,
        toUltraHdr: Boolean,
    ): File? {
        val desc = HeifBoxParser.parse(sourceFile) ?: return null
        if (desc.tileSpans.isEmpty() || desc.outputWidth <= 0 || desc.outputHeight <= 0) return null

        val wantGainmap = toUltraHdr && UltraHdrConverter.isUltraHdrSupported()
        val (dstW, dstH) = JpegResizer.computeTargetDimensions(
            desc.outputWidth,
            desc.outputHeight,
            preset.targetMegapixels,
        )

        val selected = selectHevcDecoder(preferMain10 = desc.lumaBitDepth >= 10)
        Log.i(
            TAG,
            "Decoding ${desc.outputWidth}x${desc.outputHeight} -> ${dstW}x${dstH} " +
                "(${desc.gridCols}x${desc.gridRows} tiles of ${desc.tileWidth}x${desc.tileHeight}, " +
                "${desc.lumaBitDepth}bit, matrix=${desc.matrixCoefficients}, transfer=${desc.transferCharacteristics}, " +
                "irot=${desc.irotCcwDegrees}) via ${selected?.name ?: "libde265-jni"} (p010=${selected?.supportsP010 ?: true})",
        )

        val sdrBitmap = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        val fullGainW = (dstW / 4).coerceIn(64, MAX_GAINMAP_DIM)
        val fullGainH = (dstH.toDouble() * fullGainW / dstW).roundToInt().coerceIn(64, MAX_GAINMAP_DIM)
        val gainAccum = if (wantGainmap) FloatArray(fullGainW * fullGainH) else null
        val gainCount = if (wantGainmap) IntArray(fullGainW * fullGainH) else null

        var decodedTiles = 0

        if (selected != null) {
            var codec: MediaCodec? = null
            runCatching {
                val format = MediaFormat.createVideoFormat(
                    MediaFormat.MIMETYPE_VIDEO_HEVC,
                    desc.tileWidth,
                    desc.tileHeight,
                ).apply {
                    setByteBuffer("csd-0", ByteBuffer.wrap(desc.csd0AnnexB))
                    val maxTileBytes = desc.tileSpans.maxOfOrNull { it.length } ?: (256 * 1024)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxTileBytes + desc.csd0AnnexB.size + 4096)
                    if (selected.supportsP010) {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, COLOR_FORMAT_YUV_P010)
                    } else {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, COLOR_FORMAT_YUV_FLEXIBLE)
                    }
                }

                codec = MediaCodec.createByCodecName(selected.name)
                codec!!.configure(format, null, null, 0)
                codec!!.start()

                RandomAccessFile(sourceFile, "r").use { raf ->
                    decodedTiles = runTileDecodeLoop(
                        codec = codec!!,
                        raf = raf,
                        desc = desc,
                        sdrBitmap = sdrBitmap,
                        dstW = dstW,
                        dstH = dstH,
                        gainAccum = gainAccum,
                        gainCount = gainCount,
                        gainW = fullGainW,
                        gainH = fullGainH,
                    )
                }
            }.onFailure { err ->
                Log.w(TAG, "Hardware MediaCodec ${selected.name} failed (${err.message}), falling back to libde265")
                decodedTiles = 0
                gainAccum?.fill(0f)
                gainCount?.fill(0)
            }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
        }

        if (decodedTiles < desc.tileSpans.size) {
            gainAccum?.fill(0f)
            gainCount?.fill(0)
            decodedTiles = Libde265HevcDecoder().use { softDecoder ->
                RandomAccessFile(sourceFile, "r").use { raf ->
                    softDecoder.decodeAllTilesIntoCanvas(
                        raf = raf,
                        desc = desc,
                        sdrBitmap = sdrBitmap,
                        dstW = dstW,
                        dstH = dstH,
                        gainAccum = gainAccum,
                        gainCount = gainCount,
                        gainW = fullGainW,
                        gainH = fullGainH,
                    )
                }
            }
        }

        if (decodedTiles < desc.tileSpans.size) {
            sdrBitmap.recycle()
            Log.w(TAG, "Decoded only $decodedTiles/${desc.tileSpans.size} HEVC tiles cleanly")
            return null
        }

        // Apply optional HEIF `irot` CCW rotation if non-zero
        val finalBitmap = if (desc.irotCcwDegrees != 0) {
            val matrix = Matrix().apply { postRotate((-desc.irotCcwDegrees).toFloat()) }
            Bitmap.createBitmap(sdrBitmap, 0, 0, dstW, dstH, matrix, false).also {
                if (it !== sdrBitmap) sdrBitmap.recycle()
            }
        } else {
            sdrBitmap
        }

        val gainmapResult = if (wantGainmap && gainAccum != null && gainCount != null) {
            finalizeAndOptionallyRotateGainmap(
                accum = gainAccum,
                counts = gainCount,
                w = fullGainW,
                h = fullGainH,
                irotCcwDegrees = desc.irotCcwDegrees,
            )
        } else {
            null
        }

        val quality = if (preset == JpegExportPreset.ORIGINAL) 95 else preset.jpegQuality
        val outFile = File(
            sourceFile.parentFile,
            "${sourceFile.name}.${if (wantGainmap) "hdr" else "sdr"}.tmp.jpg",
        )

        try {
            if (wantGainmap && gainmapResult != null && gainmapResult.ratioMax > 1.05f && Build.VERSION.SDK_INT >= 34) {
                UltraHdrConverter.writeUltraHdrBitmap(finalBitmap, gainmapResult, quality, outFile)
            } else {
                FileOutputStream(outFile).use { finalBitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }
            }
        } finally {
            finalBitmap.recycle()
        }

        UltraHdrConverter.copyExifPreservingGainmap(
            srcFile = sourceFile,
            dstFile = outFile,
            dstWidth = finalBitmap.width,
            dstHeight = finalBitmap.height,
            forceNormalOrientation = true,
            overrideExifTiffBytes = desc.exifTiffBytes,
        )
        return outFile
    }

    private fun selectHevcDecoder(preferMain10: Boolean): SelectedCodec? {
        val infos = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
        var hwP010: SelectedCodec? = null
        var swP010: SelectedCodec? = null
        var hwAny: SelectedCodec? = null
        var swAny: SelectedCodec? = null

        for (info in infos) {
            if (info.isEncoder) continue
            val types = info.supportedTypes
            if (types.none { it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true) }) continue

            val caps = runCatching { info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC) }.getOrNull()
                ?: continue
            val isSoftware = info.name.startsWith("c2.android.", ignoreCase = true) ||
                info.name.startsWith("OMX.google.", ignoreCase = true) ||
                (Build.VERSION.SDK_INT >= 29 && info.isSoftwareOnly)
            val hasP010 = caps.colorFormats.contains(COLOR_FORMAT_YUV_P010)
            val hasMain10 = caps.profileLevels.any {
                it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                    it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                    it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus
            }

            if (hasMain10 && hasP010) {
                if (!isSoftware && hwP010 == null) hwP010 = SelectedCodec(info.name, true)
                if (isSoftware && swP010 == null) swP010 = SelectedCodec(info.name, true)
            } else if (!preferMain10) {
                if (!isSoftware && hwAny == null) hwAny = SelectedCodec(info.name, false)
                if (isSoftware && swAny == null) swAny = SelectedCodec(info.name, false)
            }
        }
        // Only use MediaCodec for 10-bit HEVC when a Main10 + P010 decoder is available;
        // otherwise return null so Libde265HevcDecoder decodes full 10-bit planes cleanly.
        return if (preferMain10) {
            hwP010 ?: swP010
        } else {
            hwP010 ?: swP010 ?: hwAny ?: swAny
        }
    }

    private fun runTileDecodeLoop(
        codec: MediaCodec,
        raf: RandomAccessFile,
        desc: HeifBoxParser.HeifDescriptor,
        sdrBitmap: Bitmap,
        dstW: Int,
        dstH: Int,
        gainAccum: FloatArray?,
        gainCount: IntArray?,
        gainW: Int,
        gainH: Int,
    ): Int {
        val totalTiles = desc.tileSpans.size
        var nextFeedIdx = 0
        var eosSent = false
        var outputDone = false
        var nextOutTileIdx = 0
        val bufInfo = MediaCodec.BufferInfo()
        val scratchBuffers = TileRowScratch(dstW)

        while (!outputDone) {
            // 1. Feed next tile (or EOS)
            if (!eosSent) {
                val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                if (inIdx >= 0) {
                    val inBuf = codec.getInputBuffer(inIdx)
                    inBuf?.clear()
                    if (nextFeedIdx < totalTiles) {
                        val span = desc.tileSpans[nextFeedIdx]
                        val rawTile = ByteArray(span.length)
                        raf.seek(span.offset)
                        raf.readFully(rawTile)
                        val annexB = HeifBoxParser.lengthPrefixedToAnnexB(
                            tileData = rawTile,
                            nalLengthSize = desc.nalLengthSize,
                            prefixBytes = if (nextFeedIdx == 0) desc.csd0AnnexB else null,
                        )
                        inBuf?.put(annexB)
                        codec.queueInputBuffer(
                            inIdx,
                            0,
                            annexB.size,
                            nextFeedIdx * 33_333L,
                            0,
                        )
                        nextFeedIdx++
                    } else {
                        codec.queueInputBuffer(
                            inIdx,
                            0,
                            0,
                            0L,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                        )
                        eosSent = true
                    }
                }
            }

            // 2. Drain decoded tile image(s)
            val outIdx = codec.dequeueOutputBuffer(bufInfo, TIMEOUT_US)
            when {
                outIdx >= 0 -> {
                    val isEos = (bufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    if (bufInfo.size > 0 && nextOutTileIdx < totalTiles) {
                        val image = codec.getOutputImage(outIdx)
                        if (image != null) {
                            try {
                                renderTileImageIntoCanvas(
                                    image = image,
                                    tileIndex = nextOutTileIdx,
                                    desc = desc,
                                    sdrBitmap = sdrBitmap,
                                    dstW = dstW,
                                    dstH = dstH,
                                    gainAccum = gainAccum,
                                    gainCount = gainCount,
                                    gainW = gainW,
                                    gainH = gainH,
                                    scratch = scratchBuffers,
                                )
                                nextOutTileIdx++
                            } finally {
                                image.close()
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (isEos) outputDone = true
                }
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    Log.d(TAG, "Output MediaFormat: ${codec.outputFormat}")
                }
            }
        }
        return nextOutTileIdx
    }

    private class TileRowScratch(maxDstW: Int) {
        val hlgRgb = FloatArray(maxDstW * 3)
        val argbRow = IntArray(maxDstW)
        val logGainRow = FloatArray(maxDstW)
    }

    private fun renderTileImageIntoCanvas(
        image: Image,
        tileIndex: Int,
        desc: HeifBoxParser.HeifDescriptor,
        sdrBitmap: Bitmap,
        dstW: Int,
        dstH: Int,
        gainAccum: FloatArray?,
        gainCount: IntArray?,
        gainW: Int,
        gainH: Int,
        scratch: TileRowScratch,
    ) {
        val rowIdx = tileIndex / desc.gridCols
        val colIdx = tileIndex % desc.gridCols
        val tileOriginX = colIdx * desc.tileWidth
        val tileOriginY = rowIdx * desc.tileHeight

        // Find inclusive destination pixel bounds mapped into this tile via pixel-center partitioning
        val dstXStart = findFirstDstCoordInRange(dstW, desc.outputWidth, tileOriginX)
        val dstXEnd = findFirstDstCoordInRange(
            dstW,
            desc.outputWidth,
            min(desc.outputWidth, tileOriginX + desc.tileWidth),
        )
        val dstYStart = findFirstDstCoordInRange(dstH, desc.outputHeight, tileOriginY)
        val dstYEnd = findFirstDstCoordInRange(
            dstH,
            desc.outputHeight,
            min(desc.outputHeight, tileOriginY + desc.tileHeight),
        )
        val tileDstW = dstXEnd - dstXStart
        if (tileDstW <= 0 || dstYEnd <= dstYStart) return

        val crop = image.cropRect
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuf = yPlane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val uBuf = uPlane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val vBuf = vPlane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)

        val isP010 = image.format == ImageFormat.YCBCR_P010 || yPlane.pixelStride >= 2
        val maxSampleX = (crop.width() - 1).coerceAtLeast(0)
        val maxSampleY = (crop.height() - 1).coerceAtLeast(0)
        val isHlgTransfer = desc.transferCharacteristics == 18 || desc.lumaBitDepth >= 10

        val srcPerDstX = desc.outputWidth.toFloat() / dstW.toFloat()
        val srcPerDstY = desc.outputHeight.toFloat() / dstH.toFloat()

        for (dy in dstYStart until dstYEnd) {
            val syFloat = (dy + 0.5f) * srcPerDstY - 0.5f
            val localY = (syFloat.roundToInt() - tileOriginY).coerceIn(0, maxSampleY)
            val py = crop.top + localY
            val uvPy = py ushr 1

            for (i in 0 until tileDstW) {
                val dx = dstXStart + i
                val sxFloat = (dx + 0.5f) * srcPerDstX - 0.5f
                val localX = (sxFloat.roundToInt() - tileOriginX).coerceIn(0, maxSampleX)
                val px = crop.left + localX
                val uvPx = px ushr 1

                val yNorm: Float
                val cbNorm: Float
                val crNorm: Float

                if (isP010) {
                    val yRaw = (yBuf.getShort(py * yPlane.rowStride + px * yPlane.pixelStride).toInt() and 0xFFFF) ushr 6
                    val cbRaw = (uBuf.getShort(uvPy * uPlane.rowStride + uvPx * uPlane.pixelStride).toInt() and 0xFFFF) ushr 6
                    val crRaw = (vBuf.getShort(uvPy * vPlane.rowStride + uvPx * vPlane.pixelStride).toInt() and 0xFFFF) ushr 6
                    if (desc.fullRange) {
                        yNorm = yRaw / 1023.0f
                        cbNorm = (cbRaw - 512) / 1023.0f
                        crNorm = (crRaw - 512) / 1023.0f
                    } else {
                        yNorm = ((yRaw - 64) / 876.0f).coerceIn(0f, 1.09f)
                        cbNorm = (cbRaw - 512) / 896.0f
                        crNorm = (crRaw - 512) / 896.0f
                    }
                } else {
                    val yRaw = yBuf.get(py * yPlane.rowStride + px * yPlane.pixelStride).toInt() and 0xFF
                    val cbRaw = uBuf.get(uvPy * uPlane.rowStride + uvPx * uPlane.pixelStride).toInt() and 0xFF
                    val crRaw = vBuf.get(uvPy * vPlane.rowStride + uvPx * vPlane.pixelStride).toInt() and 0xFF
                    if (desc.fullRange) {
                        yNorm = yRaw / 255.0f
                        cbNorm = (cbRaw - 128) / 255.0f
                        crNorm = (crRaw - 128) / 255.0f
                    } else {
                        yNorm = ((yRaw - 16) / 219.0f).coerceIn(0f, 1.09f)
                        cbNorm = (cbRaw - 128) / 224.0f
                        crNorm = (crRaw - 128) / 224.0f
                    }
                }

                GainmapMath.ycbcrSampleToRgb(
                    yNorm = yNorm,
                    cbCentered = cbNorm,
                    crCentered = crNorm,
                    matrixCoefficients = desc.matrixCoefficients,
                    outRgb = scratch.hlgRgb,
                    outOffset = i * 3,
                )
            }

            if (isHlgTransfer) {
                GainmapMath.hlgRowToSdrAndLogGain(
                    hlgRowRgb = scratch.hlgRgb,
                    width = tileDstW,
                    outArgb = scratch.argbRow,
                    outArgOff = 0,
                    outLogGain = if (gainAccum != null) scratch.logGainRow else null,
                    outGainOff = 0,
                )
            } else {
                // Non-HLG SDR HEIF fallback
                for (i in 0 until tileDstW) {
                    val r8 = (scratch.hlgRgb[i * 3].coerceIn(0f, 1f) * 255.0f).roundToInt()
                    val g8 = (scratch.hlgRgb[i * 3 + 1].coerceIn(0f, 1f) * 255.0f).roundToInt()
                    val b8 = (scratch.hlgRgb[i * 3 + 2].coerceIn(0f, 1f) * 255.0f).roundToInt()
                    scratch.argbRow[i] = (0xFF shl 24) or (r8 shl 16) or (g8 shl 8) or b8
                    scratch.logGainRow[i] = 0f
                }
            }

            sdrBitmap.setPixels(scratch.argbRow, 0, tileDstW, dstXStart, dy, tileDstW, 1)

            if (gainAccum != null && gainCount != null) {
                val gdy = ((dy.toLong() * gainH) / dstH).toInt().coerceIn(0, gainH - 1)
                val gRowOff = gdy * gainW
                for (i in 0 until tileDstW) {
                    val dx = dstXStart + i
                    val gdx = ((dx.toLong() * gainW) / dstW).toInt().coerceIn(0, gainW - 1)
                    gainAccum[gRowOff + gdx] += scratch.logGainRow[i]
                    gainCount[gRowOff + gdx]++
                }
            }
        }
    }

    /** Binary search first `d` in `[0..dstLen]` whose source coordinate `((d + 0.5) * srcLen / dstLen).toInt() >= targetSrc`. */
    private fun findFirstDstCoordInRange(dstLen: Int, srcLen: Int, targetSrc: Int): Int {
        var lo = 0
        var hi = dstLen
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val sx = ((mid + 0.5) * srcLen / dstLen).toInt()
            if (sx < targetSrc) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun finalizeAndOptionallyRotateGainmap(
        accum: FloatArray,
        counts: IntArray,
        w: Int,
        h: Int,
        irotCcwDegrees: Int,
    ): GainmapMath.GainmapResult {
        val n = w * h
        val raw = FloatArray(n) { i ->
            if (counts[i] > 0) accum[i] / counts[i] else 0f
        }
        val smoothed = GainmapMath.boxFilter(raw, w, h, radius = 2)
        var peakStops = 0f
        for (v in smoothed) {
            if (v > peakStops) peakStops = v
        }
        peakStops = peakStops.coerceIn(0f, 2.35f)
        if (peakStops < 0.08f) {
            return GainmapMath.GainmapResult(ByteArray(n), w, h, 1.0f)
        }
        val invPeak = 1.0f / peakStops
        val alphaUnrotated = ByteArray(n) { i ->
            val norm = (smoothed[i] * invPeak).coerceIn(0f, 1f)
            (norm * 255.0f).roundToInt().coerceIn(0, 255).toByte()
        }
        val ratioMax = 2.0.pow(peakStops.toDouble()).toFloat()

        return when (irotCcwDegrees) {
            90 -> rotateAlphaBytes(alphaUnrotated, w, h, ccwDegrees = 90, ratioMax)
            180 -> rotateAlphaBytes(alphaUnrotated, w, h, ccwDegrees = 180, ratioMax)
            270 -> rotateAlphaBytes(alphaUnrotated, w, h, ccwDegrees = 270, ratioMax)
            else -> GainmapMath.GainmapResult(alphaUnrotated, w, h, ratioMax)
        }
    }

    private fun rotateAlphaBytes(
        src: ByteArray,
        w: Int,
        h: Int,
        ccwDegrees: Int,
        ratioMax: Float,
    ): GainmapMath.GainmapResult {
        return when (ccwDegrees) {
            90 -> {
                val out = ByteArray(w * h)
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        val nx = y
                        val ny = w - 1 - x
                        out[ny * h + nx] = src[y * w + x]
                    }
                }
                GainmapMath.GainmapResult(out, h, w, ratioMax)
            }
            180 -> {
                val out = ByteArray(w * h)
                for (i in 0 until w * h) {
                    out[w * h - 1 - i] = src[i]
                }
                GainmapMath.GainmapResult(out, w, h, ratioMax)
            }
            270 -> {
                val out = ByteArray(w * h)
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        val nx = h - 1 - y
                        val ny = x
                        out[ny * h + nx] = src[y * w + x]
                    }
                }
                GainmapMath.GainmapResult(out, h, w, ratioMax)
            }
            else -> GainmapMath.GainmapResult(src, w, h, ratioMax)
        }
    }
}
