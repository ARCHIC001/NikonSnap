package dev.nikonsnap.transfer

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure-Kotlin gainmap math kernels shared across analytical SDR->UltraHDR conversion,
 * GMNet AI guided upsampling, and ITU-R BT.2100/BT.2408 HLG decoding.
 */
object GainmapMath {

    const val GMNET_PEAK = 5.0f
    val GMNET_LOG2_PEAK: Float = (ln(GMNET_PEAK.toDouble()) / ln(2.0)).toFloat() // ~2.321928f
    private val LN2: Double = ln(2.0)

    // BT.2100 HLG OETF/EOTF constants
    private const val HLG_A = 0.17883277f
    private const val HLG_B = 1.0f - 4.0f * HLG_A
    private val HLG_C: Float = (0.5 - HLG_A * ln(4.0 * HLG_A)).toFloat()

    // Reference white 75% HLG -> 1.0 SDR white under gamma=1.0: 1 / invOetf(0.75) = 3.77416f
    private const val HLG_SDR_DIFFUSE_SCALE = 3.77416f

    // BT.2100 1000-nit OOTF gamma=1.2 with 75% HLG anchored to 1.0: 4.926f * Y_s^1.2
    private const val HLG_HDR_OOTF_SCALE = 4.926f

    private val SRGB_LUT = FloatArray(256) { i ->
        val c = i / 255.0f
        if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }

    data class GainmapResult(
        val alphaBytes: ByteArray,
        val width: Int,
        val height: Int,
        val ratioMax: Float,
    )

    /** Fast O(W*H) separable 2D box filter using Double prefix sums to prevent drift. */
    fun boxFilter(src: FloatArray, width: Int, height: Int, radius: Int): FloatArray {
        val r = radius.coerceAtLeast(1)
        val horiz = FloatArray(width * height)
        val prefix = DoubleArray(width + 1)

        // Horizontal pass with edge replication
        for (y in 0 until height) {
            val rowOff = y * width
            var acc = 0.0
            prefix[0] = 0.0
            for (x in 0 until width) {
                acc += src[rowOff + x]
                prefix[x + 1] = acc
            }
            val rowLast = src[rowOff + width - 1].toDouble()
            val rowFirst = src[rowOff].toDouble()
            for (x in 0 until width) {
                val left = x - r
                val right = x + r
                val leftPadCount = if (left < 0) -left else 0
                val rightPadCount = if (right >= width) right - (width - 1) else 0
                val cl = left.coerceAtLeast(0)
                val cr = right.coerceAtMost(width - 1)
                val sum = (prefix[cr + 1] - prefix[cl]) +
                    leftPadCount * rowFirst +
                    rightPadCount * rowLast
                horiz[rowOff + x] = (sum / (2 * r + 1)).toFloat()
            }
        }

        // Vertical pass with edge replication
        val out = FloatArray(width * height)
        val colPrefix = DoubleArray(height + 1)
        for (x in 0 until width) {
            var acc = 0.0
            colPrefix[0] = 0.0
            for (y in 0 until height) {
                acc += horiz[y * width + x]
                colPrefix[y + 1] = acc
            }
            val colFirst = horiz[x].toDouble()
            val colLast = horiz[(height - 1) * width + x].toDouble()
            for (y in 0 until height) {
                val top = y - r
                val bot = y + r
                val topPadCount = if (top < 0) -top else 0
                val botPadCount = if (bot >= height) bot - (height - 1) else 0
                val ct = top.coerceAtLeast(0)
                val cb = bot.coerceAtMost(height - 1)
                val sum = (colPrefix[cb + 1] - colPrefix[ct]) +
                    topPadCount * colFirst +
                    botPadCount * colLast
                out[y * width + x] = (sum / (2 * r + 1)).toFloat()
            }
        }
        return out
    }

    /** Edge-preserving fast guided filter (He et al.). */
    fun fastGuidedFilter(
        guide: FloatArray,
        src: FloatArray,
        width: Int,
        height: Int,
        radius: Int,
        eps: Float,
    ): FloatArray {
        val n = width * height
        val ii = FloatArray(n) { i -> guide[i] * guide[i] }
        val ip = FloatArray(n) { i -> guide[i] * src[i] }

        val meanI = boxFilter(guide, width, height, radius)
        val meanP = boxFilter(src, width, height, radius)
        val corrII = boxFilter(ii, width, height, radius)
        val corrIP = boxFilter(ip, width, height, radius)

        val a = FloatArray(n)
        val b = FloatArray(n)
        for (i in 0 until n) {
            val varI = max(corrII[i] - meanI[i] * meanI[i], 0f)
            val covIP = corrIP[i] - meanI[i] * meanP[i]
            val ai = covIP / (varI + eps)
            a[i] = ai
            b[i] = meanP[i] - ai * meanI[i]
        }

        val meanA = boxFilter(a, width, height, radius)
        val meanB = boxFilter(b, width, height, radius)
        return FloatArray(n) { i -> meanA[i] * guide[i] + meanB[i] }
    }

    fun bilinearResizeGray(
        src: FloatArray,
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int,
    ): FloatArray {
        if (srcW == dstW && srcH == dstH) return src.copyOf()
        val dst = FloatArray(dstW * dstH)
        val xRatio = if (dstW > 1) (srcW - 1).toFloat() / (dstW - 1) else 0f
        val yRatio = if (dstH > 1) (srcH - 1).toFloat() / (dstH - 1) else 0f

        for (y in 0 until dstH) {
            val sy = y * yRatio
            val y0 = sy.toInt().coerceIn(0, srcH - 1)
            val y1 = min(y0 + 1, srcH - 1)
            val wy = sy - y0
            val row0 = y0 * srcW
            val row1 = y1 * srcW
            val outRow = y * dstW
            for (x in 0 until dstW) {
                val sx = x * xRatio
                val x0 = sx.toInt().coerceIn(0, srcW - 1)
                val x1 = min(x0 + 1, srcW - 1)
                val wx = sx - x0
                val v00 = src[row0 + x0]
                val v01 = src[row0 + x1]
                val v10 = src[row1 + x0]
                val v11 = src[row1 + x1]
                val top = v00 + (v01 - v00) * wx
                val bot = v10 + (v11 - v10) * wx
                dst[outRow + x] = top + (bot - top) * wy
            }
        }
        return dst
    }

    /**
     * Photographic Highlight-Aware SDR -> Ultra HDR gainmap computation:
     * - Zero shadow lift (pixels below ~45% sRGB stay strictly 1.0x gain)
     * - Smooth Hermite shoulder + specular highlight emphasis
     * - Regional prominence suppresses large uniform grey/white walls
     * - YCbCr skin-tone guard prevents unnatural plastic face highlights
     * - Guided filter prevents bright halo artifacts on high-contrast silhouettes
     */
    fun computeAnalyticalGainmap(argbPixels: IntArray, width: Int, height: Int): GainmapResult {
        val n = width * height
        if (n <= 0) return GainmapResult(ByteArray(1), 1, 1, 1.0f)

        val ySrgb = FloatArray(n)
        val yLin = FloatArray(n)
        val rawGain = FloatArray(n)
        val yLinHist = IntArray(1001)
        var brightCount = 0

        for (i in 0 until n) {
            val px = argbPixels[i]
            val r8 = (px ushr 16) and 0xFF
            val g8 = (px ushr 8) and 0xFF
            val b8 = px and 0xFF
            val r = r8 / 255.0f
            val g = g8 / 255.0f
            val b = b8 / 255.0f

            val ys = 0.299f * r + 0.587f * g + 0.114f * b
            ySrgb[i] = ys
            if (ys > 0.72f) brightCount++

            val yl = 0.2126f * SRGB_LUT[r8] + 0.7152f * SRGB_LUT[g8] + 0.0722f * SRGB_LUT[b8]
            yLin[i] = yl
            val bin = (yl * 1000.0f).roundToInt().coerceIn(0, 1000)
            yLinHist[bin]++
        }

        val largeR = max(12, min(width, height) / 16)
        val yRegional = boxFilter(ySrgb, width, height, largeR)

        for (i in 0 until n) {
            val px = argbPixels[i]
            val r = ((px ushr 16) and 0xFF) / 255.0f
            val g = ((px ushr 8) and 0xFF) / 255.0f
            val b = (px and 0xFF) / 255.0f
            val ys = ySrgb[i]

            val t = ((ys - 0.45f) / 0.55f).coerceIn(0f, 1f)
            val hermite = t * t * (3.0f - 2.0f * t)
            val highlightCurve = hermite.toDouble().pow(1.35).toFloat()

            val maxC = max(r, max(g, b))
            val specT = ((maxC - 0.78f) / 0.22f).coerceIn(0f, 1f)
            val specBoost = 0.25f * specT * specT

            val localProminence = ((ys - yRegional[i] + 0.18f) / 0.50f).coerceIn(0.35f, 1.15f)

            val cb = 0.5f - 0.168736f * r - 0.331264f * g + 0.5f * b
            val cr = 0.5f + 0.5f * r - 0.418688f * g - 0.081312f * b
            val dCb = (cb - 0.41f) / 0.085f
            val dCr = (cr - 0.59f) / 0.095f
            val dSkin = (dCb * dCb + dCr * dCr).coerceAtMost(10.0f)
            val skinWeight = exp((-dSkin * 1.2f).toDouble()).toFloat()
            val skinGuard = 1.0f - 0.65f * skinWeight

            rawGain[i] = ((highlightCurve * localProminence + specBoost) * skinGuard).coerceIn(0f, 1f)
        }

        val gfR = max(4, min(width, height) / 64)
        val filtered = fastGuidedFilter(ySrgb, rawGain, width, height, gfR, 0.008f)

        val alpha = ByteArray(n)
        for (i in 0 until n) {
            val clean = ((filtered[i].coerceIn(0f, 1f) - 0.015f) / 0.985f).coerceIn(0f, 1f)
            alpha[i] = (clean * 255.0f).roundToInt().coerceIn(0, 255).toByte()
        }

        // Exact 99th percentile of linear luminance via O(1) 1001-bin CDF
        val targetCount = (n * 0.99).roundToInt().coerceIn(1, n)
        var cum = 0
        var p99 = 0f
        for (bIdx in 0..1000) {
            cum += yLinHist[bIdx]
            if (cum >= targetCount) {
                p99 = bIdx / 1000.0f
                break
            }
        }
        val fracBright = brightCount.toFloat() / n.toFloat()
        val qmaxStops = (1.75f + 0.38f * min(1.0f, p99 / 0.85f) - 0.15f * max(0f, fracBright - 0.35f))
            .coerceIn(1.5f, 2.2f)
        val ratioMax = 2.0.pow(qmaxStops.toDouble()).toFloat()

        return GainmapResult(alpha, width, height, ratioMax)
    }

    /**
     * Upsamples low-resolution GMNet normalized gainmap + predicted global qmax to
     * gainmap target resolution (typically 1/4 output image), refining edges with
     * guided filter against SDR luma.
     */
    fun guidedUpsampleGainmap(
        lowResNgm: FloatArray,
        lowW: Int,
        lowH: Int,
        qmaxRaw: Float,
        guideLuma: FloatArray,
        dstW: Int,
        dstH: Int,
    ): GainmapResult {
        val lowStops = FloatArray(lowW * lowH) { i ->
            (qmaxRaw * lowResNgm[i]).coerceIn(0f, 1f) * GMNET_LOG2_PEAK
        }
        val upStops = bilinearResizeGray(lowStops, lowW, lowH, dstW, dstH)
        val gfR = max(3, min(dstW, dstH) / 96)
        val refinedStops = fastGuidedFilter(guideLuma, upStops, dstW, dstH, gfR, 0.004f)

        var maxStops = 0f
        for (v in refinedStops) {
            if (v > maxStops) maxStops = v
        }
        maxStops = maxStops.coerceIn(0.0f, GMNET_LOG2_PEAK)
        if (maxStops < 0.05f) {
            return GainmapResult(ByteArray(dstW * dstH), dstW, dstH, 1.0f)
        }

        val invMax = 1.0f / maxStops
        val alpha = ByteArray(dstW * dstH) { i ->
            val norm = (refinedStops[i].coerceAtLeast(0f) * invMax).coerceIn(0f, 1f)
            (norm * 255.0f).roundToInt().coerceIn(0, 255).toByte()
        }
        val ratioMax = 2.0.pow(maxStops.toDouble()).toFloat()
        return GainmapResult(alpha, dstW, dstH, ratioMax)
    }

    /** ITU-R BT.2100 HLG inverse OETF: maps normalized HLG signal [0,1] to scene linear [0,1]. */
    fun hlgInverseOetf(ePrime: Float): Float {
        if (ePrime <= 0f) return 0f
        if (ePrime <= 0.5f) return (ePrime * ePrime) / 3.0f
        return ((exp(((ePrime - HLG_C) / HLG_A).toDouble()) + HLG_B) / 12.0).toFloat()
    }

    /** Exact IEC 61966-2-1 sRGB OETF mapped to 8-bit [0..255]. */
    fun linearToSrgb8(lin: Float): Int {
        val c = lin.coerceIn(0f, 1f)
        val srgb = if (c <= 0.0031308f) c * 12.92f else (1.055f * c.toDouble().pow(1.0 / 2.4) - 0.055).toFloat()
        return (srgb * 255.0f).roundToInt().coerceIn(0, 255)
    }

    /**
     * Converts one row of BT.2100 HLG RGB floats in [0, 1] into:
     * - filmic tone-mapped ARGB_8888 pixels for the SDR base JPEG
     * - physical gainmap log2 stops (log2((Y_hdr_1000nit + eps) / (Y_sdr_base + eps))) per pixel
     */
    fun hlgRowToSdrAndLogGain(
        hlgRowRgb: FloatArray,
        width: Int,
        outArgb: IntArray,
        outArgOff: Int,
        outLogGain: FloatArray?,
        outGainOff: Int,
        eps: Float = 1.0f / 64.0f,
    ) {
        val ln2Inv = 1.0 / LN2
        for (x in 0 until width) {
            val idx = x * 3
            val rScene = hlgInverseOetf(hlgRowRgb[idx])
            val gScene = hlgInverseOetf(hlgRowRgb[idx + 1])
            val bScene = hlgInverseOetf(hlgRowRgb[idx + 2])

            val y2020 = (0.2627f * rScene + 0.6780f * gScene + 0.0593f * bScene).coerceAtLeast(0f)

            // SDR base uses gamma=1.0 BT.2408 diffuse mapping so shadows stay rich
            val r2020Sdr = rScene * HLG_SDR_DIFFUSE_SCALE
            val g2020Sdr = gScene * HLG_SDR_DIFFUSE_SCALE
            val b2020Sdr = bScene * HLG_SDR_DIFFUSE_SCALE

            // BT.2020 -> Rec.709/sRGB 3x3
            var rSrgb = 1.6604910f * r2020Sdr - 0.5876411f * g2020Sdr - 0.0728499f * b2020Sdr
            var gSrgb = -0.1245505f * r2020Sdr + 1.1328999f * g2020Sdr - 0.0083494f * b2020Sdr
            var bSrgb = -0.0181508f * r2020Sdr - 0.1005789f * g2020Sdr + 1.1187297f * b2020Sdr

            val yBase = (0.2126f * rSrgb + 0.7152f * gSrgb + 0.0722f * bSrgb).coerceAtLeast(0f)

            // Chroma-preserving gamut clamp for out-of-sRGB saturated BT.2020 reds/greens
            val minCh = min(rSrgb, min(gSrgb, bSrgb))
            if (minCh < 0f && yBase > 1e-5f) {
                val t = yBase / (yBase - minCh)
                rSrgb = yBase + (rSrgb - yBase) * t
                gSrgb = yBase + (gSrgb - yBase) * t
                bSrgb = yBase + (bSrgb - yBase) * t
            }
            rSrgb = rSrgb.coerceAtLeast(0f)
            gSrgb = gSrgb.coerceAtLeast(0f)
            bSrgb = bSrgb.coerceAtLeast(0f)

            // Filmic highlight roll-off above knee = 0.68 -> smoothly compresses into [0.68, 1.0]
            val yTm: Float
            val scale: Float
            if (yBase > 0.68f) {
                val over = yBase - 0.68f
                yTm = 0.68f + 0.32f * (over / (over + 0.90f))
                scale = yTm / yBase
            } else {
                yTm = yBase
                scale = 1.0f
            }

            val r8 = linearToSrgb8(rSrgb * scale)
            val g8 = linearToSrgb8(gSrgb * scale)
            val b8 = linearToSrgb8(bSrgb * scale)
            outArgb[outArgOff + x] = (0xFF shl 24) or (r8 shl 16) or (g8 shl 8) or b8

            if (outLogGain != null) {
                // BT.2100 1000-nit OOTF (gamma=1.2) HDR luminance
                val yHdr = HLG_HDR_OOTF_SCALE * y2020.toDouble().pow(1.2).toFloat()
                val ratio = ((yHdr + eps) / (yTm + eps)).coerceIn(1.0f, 5.0f)
                outLogGain[outGainOff + x] = (ln(ratio.toDouble()) * ln2Inv).toFloat()
            }
        }
    }

    /**
     * Converts normalized YCbCr (`y` in `[0,1]`, `cb`/`cr` centered around `0.0` in `[-0.5, 0.5]`)
     * to HLG/gamma-encoded RGB `[0,1]` using BT.2020 NCL (matrix=9) or BT.709 (matrix=1).
     */
    fun ycbcrSampleToRgb(
        yNorm: Float,
        cbCentered: Float,
        crCentered: Float,
        matrixCoefficients: Int,
        outRgb: FloatArray,
        outOffset: Int,
    ) {
        val kr: Float
        val kb: Float
        val cbScaleG: Float
        val crScaleG: Float
        val crScaleR: Float
        val cbScaleB: Float
        if (matrixCoefficients == 1) {
            // BT.709 / sRGB
            kr = 0.2126f
            kb = 0.0722f
            crScaleR = 1.5748f
            cbScaleG = -0.1873243f
            crScaleG = -0.4681243f
            cbScaleB = 1.8556f
        } else {
            // ITU-R BT.2020 NCL (matrix=9, default for Nikon HLG .HIF)
            kr = 0.2627f
            kb = 0.0593f
            crScaleR = 1.4746f
            cbScaleG = -0.1645531f
            crScaleG = -0.5713531f
            cbScaleB = 1.8814f
        }
        outRgb[outOffset] = (yNorm + crScaleR * crCentered).coerceIn(0f, 1.05f)
        outRgb[outOffset + 1] = (yNorm + cbScaleG * cbCentered + crScaleG * crCentered).coerceIn(0f, 1.05f)
        outRgb[outOffset + 2] = (yNorm + cbScaleB * cbCentered).coerceIn(0f, 1.05f)
    }

    /**
     * Variant when Android ImageDecoder already decoded HLG into linear extended sRGB
     * (1.0 = SDR diffuse white, >1.0 = HDR highlight light).
     */
    fun linearExtendedSrgbRowToSdrAndLogGain(
        linRowRgb: FloatArray,
        width: Int,
        outArgb: IntArray,
        outArgOff: Int,
        outLogGain: FloatArray?,
        outGainOff: Int,
        eps: Float = 1.0f / 64.0f,
    ) {
        val ln2Inv = 1.0 / LN2
        for (x in 0 until width) {
            val idx = x * 3
            val rRaw = linRowRgb[idx]
            val gRaw = linRowRgb[idx + 1]
            val bRaw = linRowRgb[idx + 2]

            val yHdr = (0.2126f * rRaw + 0.7152f * gRaw + 0.0722f * bRaw).coerceAtLeast(0f)
            var rS = rRaw
            var gS = gRaw
            var bS = bRaw
            val minCh = min(rS, min(gS, bS))
            if (minCh < 0f && yHdr > 1e-5f) {
                val t = yHdr / (yHdr - minCh)
                rS = yHdr + (rS - yHdr) * t
                gS = yHdr + (gS - yHdr) * t
                bS = yHdr + (bS - yHdr) * t
            }
            rS = rS.coerceAtLeast(0f)
            gS = gS.coerceAtLeast(0f)
            bS = bS.coerceAtLeast(0f)

            val yTm: Float
            val scale: Float
            if (yHdr > 0.68f) {
                val over = yHdr - 0.68f
                yTm = 0.68f + 0.32f * (over / (over + 0.90f))
                scale = yTm / yHdr
            } else {
                yTm = yHdr
                scale = 1.0f
            }

            val r8 = linearToSrgb8(rS * scale)
            val g8 = linearToSrgb8(gS * scale)
            val b8 = linearToSrgb8(bS * scale)
            outArgb[outArgOff + x] = (0xFF shl 24) or (r8 shl 16) or (g8 shl 8) or b8

            if (outLogGain != null) {
                val ratio = ((yHdr + eps) / (yTm + eps)).coerceIn(1.0f, 5.0f)
                outLogGain[outGainOff + x] = (ln(ratio.toDouble()) * ln2Inv).toFloat()
            }
        }
    }
}
