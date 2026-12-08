package dev.nikonsnap.transfer

import android.graphics.Bitmap
import android.util.Log
import java.io.Closeable
import java.io.RandomAccessFile
import kotlin.math.min
import kotlin.math.roundToInt

internal object Libde265Native {
    init {
        System.loadLibrary("nikonsnap_hevc")
    }

    external fun nativeCreateContext(threads: Int): Long
    external fun nativeDestroyContext(ctxPtr: Long)
    external fun nativeDecodeTile(
        ctxPtr: Long,
        annexB: ByteArray,
        yOut: ShortArray,
        uOut: ShortArray,
        vOut: ShortArray,
        outMeta: IntArray,
    ): Boolean

    external fun nativeVideoPushData(
        ctxPtr: Long,
        annexB: ByteArray,
        length: Int,
        ptsUs: Long,
    ): Boolean

    external fun nativeVideoFlush(ctxPtr: Long)

    external fun nativeVideoPollFrameToYuv(
        ctxPtr: Long,
        dstYuv: ByteArray,
        dstW: Int,
        dstH: Int,
        planarI420: Boolean,
        lutData: FloatArray?,
        lutSize: Int,
        defaultFullRange: Boolean,
        defaultBt2020Matrix: Boolean,
        outMetaPts: LongArray,
    ): Int
}

/**
 * Software 10-bit HEVC (`Main10`) decoder backed by `libde265` v1.0.15 JNI for
 * devices/emulators whose `MediaCodec` lacks 10-bit `HEVCProfileMain10 + P010`.
 */
class Libde265HevcDecoder(threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)) : Closeable {

    private var ctxPtr: Long = Libde265Native.nativeCreateContext(threads)

    fun decodeAllTilesIntoCanvas(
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
        check(ctxPtr != 0L) { "libde265 context failed to initialize" }

        // Allocate reusable planar buffers sized for tile dimensions (+ padding)
        val yBuf = ShortArray(desc.tileWidth * desc.tileHeight + 4096)
        val cwMax = (desc.tileWidth + 1) / 2
        val chMax = (desc.tileHeight + 1) / 2
        val uBuf = ShortArray(cwMax * chMax + 2048)
        val vBuf = ShortArray(cwMax * chMax + 2048)
        val meta = IntArray(5)

        val hlgRgb = FloatArray(dstW * 3)
        val argbRow = IntArray(dstW)
        val logGainRow = FloatArray(dstW)

        var decodedTiles = 0
        val isHlgTransfer = desc.transferCharacteristics == 18 || desc.lumaBitDepth >= 10
        val srcPerDstX = desc.outputWidth.toFloat() / dstW.toFloat()
        val srcPerDstY = desc.outputHeight.toFloat() / dstH.toFloat()

        for (tileIndex in desc.tileSpans.indices) {
            val span = desc.tileSpans[tileIndex]
            val rawTile = ByteArray(span.length)
            raf.seek(span.offset)
            raf.readFully(rawTile)

            // Include VPS/SPS/PPS before every tile since nativeDecodeTile resets context cleanly
            val annexB = HeifBoxParser.lengthPrefixedToAnnexB(
                tileData = rawTile,
                nalLengthSize = desc.nalLengthSize,
                prefixBytes = desc.csd0AnnexB,
            )

            if (!Libde265Native.nativeDecodeTile(ctxPtr, annexB, yBuf, uBuf, vBuf, meta)) {
                Log.w(TAG, "libde265 failed decoding tile $tileIndex")
                return decodedTiles
            }

            val tileW = meta[0]
            val tileH = meta[1]
            val bpp = meta[2].coerceIn(8, 12)
            val cw = meta[3]
            val ch = meta[4]
            val maxSampleVal = ((1 shl bpp) - 1).toFloat()
            val midSampleVal = (1 shl (bpp - 1)).toFloat()

            val rowIdx = tileIndex / desc.gridCols
            val colIdx = tileIndex % desc.gridCols
            val tileOriginX = colIdx * desc.tileWidth
            val tileOriginY = rowIdx * desc.tileHeight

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
            if (tileDstW > 0 && dstYEnd > dstYStart) {
                for (dy in dstYStart until dstYEnd) {
                    val syFloat = (dy + 0.5f) * srcPerDstY - 0.5f
                    val py = (syFloat.roundToInt() - tileOriginY).coerceIn(0, tileH - 1)
                    val uvPy = (py ushr 1).coerceIn(0, ch - 1)
                    val yRowOff = py * tileW
                    val uvRowOff = uvPy * cw

                    for (i in 0 until tileDstW) {
                        val dx = dstXStart + i
                        val sxFloat = (dx + 0.5f) * srcPerDstX - 0.5f
                        val px = (sxFloat.roundToInt() - tileOriginX).coerceIn(0, tileW - 1)
                        val uvPx = (px ushr 1).coerceIn(0, cw - 1)

                        val yRaw = yBuf[yRowOff + px].toInt() and 0xFFFF
                        val uRaw = uBuf[uvRowOff + uvPx].toInt() and 0xFFFF
                        val vRaw = vBuf[uvRowOff + uvPx].toInt() and 0xFFFF

                        val yNorm: Float
                        val cbNorm: Float
                        val crNorm: Float
                        if (desc.fullRange) {
                            yNorm = yRaw / maxSampleVal
                            cbNorm = (uRaw - midSampleVal) / maxSampleVal
                            crNorm = (vRaw - midSampleVal) / maxSampleVal
                        } else if (bpp >= 10) {
                            yNorm = ((yRaw - 64.0f) / 876.0f).coerceIn(0f, 1.09f)
                            cbNorm = (uRaw - 512.0f) / 896.0f
                            crNorm = (vRaw - 512.0f) / 896.0f
                        } else {
                            yNorm = ((yRaw - 16.0f) / 219.0f).coerceIn(0f, 1.09f)
                            cbNorm = (uRaw - 128.0f) / 224.0f
                            crNorm = (vRaw - 128.0f) / 224.0f
                        }

                        GainmapMath.ycbcrSampleToRgb(
                            yNorm = yNorm,
                            cbCentered = cbNorm,
                            crCentered = crNorm,
                            matrixCoefficients = desc.matrixCoefficients,
                            outRgb = hlgRgb,
                            outOffset = i * 3,
                        )
                    }

                    if (isHlgTransfer) {
                        GainmapMath.hlgRowToSdrAndLogGain(
                            hlgRowRgb = hlgRgb,
                            width = tileDstW,
                            outArgb = argbRow,
                            outArgOff = 0,
                            outLogGain = if (gainAccum != null) logGainRow else null,
                            outGainOff = 0,
                        )
                    } else {
                        for (i in 0 until tileDstW) {
                            val r8 = (hlgRgb[i * 3].coerceIn(0f, 1f) * 255.0f).roundToInt()
                            val g8 = (hlgRgb[i * 3 + 1].coerceIn(0f, 1f) * 255.0f).roundToInt()
                            val b8 = (hlgRgb[i * 3 + 2].coerceIn(0f, 1f) * 255.0f).roundToInt()
                            argbRow[i] = (0xFF shl 24) or (r8 shl 16) or (g8 shl 8) or b8
                            logGainRow[i] = 0f
                        }
                    }

                    sdrBitmap.setPixels(argbRow, 0, tileDstW, dstXStart, dy, tileDstW, 1)

                    if (gainAccum != null && gainCount != null) {
                        val gdy = ((dy.toLong() * gainH) / dstH).toInt().coerceIn(0, gainH - 1)
                        val gRowOff = gdy * gainW
                        for (i in 0 until tileDstW) {
                            val dx = dstXStart + i
                            val gdx = ((dx.toLong() * gainW) / dstW).toInt().coerceIn(0, gainW - 1)
                            gainAccum[gRowOff + gdx] += logGainRow[i]
                            gainCount[gRowOff + gdx]++
                        }
                    }
                }
            }
            decodedTiles++
        }
        return decodedTiles
    }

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

    override fun close() {
        val ptr = ctxPtr
        if (ptr != 0L) {
            ctxPtr = 0L
            Libde265Native.nativeDestroyContext(ptr)
        }
    }

    companion object {
        private const val TAG = "Libde265Decoder"
    }
}
