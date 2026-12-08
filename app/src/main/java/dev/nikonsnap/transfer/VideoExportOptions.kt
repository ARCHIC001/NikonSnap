package dev.nikonsnap.transfer

import kotlin.math.min
import kotlin.math.roundToInt

/** Naming and resolution scaling helpers for video transcode & 3D LUT export. */
object VideoExportOptions {
    const val TARGET_ORIGINAL = 0
    const val TARGET_1080P = 1080

    fun outputDisplayName(
        originalFilename: String,
        targetShortSide: Int,
        lutShortTag: String?,
    ): String {
        val cleanTag = sanitizeTagForFilename(lutShortTag)
        if (targetShortSide <= 0 && cleanTag.isEmpty()) {
            return originalFilename
        }
        val dotIdx = originalFilename.lastIndexOf('.')
        val stem = if (dotIdx > 0) originalFilename.substring(0, dotIdx) else originalFilename
        val resTag = if (targetShortSide > 0) "_${targetShortSide}p" else ""
        val lutSuffix = if (cleanTag.isNotEmpty()) "_$cleanTag" else ""
        return "${stem}${resTag}${lutSuffix}.mp4"
    }

    /**
     * Scales `(srcW, srcH)` so its shorter dimension becomes [targetShortSide],
     * preserving aspect ratio and rounding both dimensions to even integers.
     * Never upscales if the source short side is already <= [targetShortSide].
     */
    fun computeScaledDimensions(srcW: Int, srcH: Int, targetShortSide: Int): Pair<Int, Int> {
        if (srcW <= 0 || srcH <= 0) return srcW to srcH
        val shortSide = min(srcW, srcH)
        if (targetShortSide <= 0 || shortSide <= targetShortSide) {
            return (srcW and 1.inv()).coerceAtLeast(2) to (srcH and 1.inv()).coerceAtLeast(2)
        }
        val scale = targetShortSide.toDouble() / shortSide.toDouble()
        val dstW = (((srcW * scale) / 2.0).roundToInt() * 2).coerceAtLeast(2)
        val dstH = (((srcH * scale) / 2.0).roundToInt() * 2).coerceAtLeast(2)
        return dstW to dstH
    }

    private fun sanitizeTagForFilename(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.trim()
            .replace(Regex("[^A-Za-z0-9._\\-\\u4E00-\\u9FFF]+"), "_")
            .trim('_')
    }
}
