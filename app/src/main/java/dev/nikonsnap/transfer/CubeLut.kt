package dev.nikonsnap.transfer

import android.graphics.Bitmap
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Immutable 3D Color Lookup Table stored in `.cube` axis order:
 * R varies fastest, then G, then B: `index = ((b * size + g) * size + r) * 3`.
 */
class CubeLut(
    val size: Int,
    val data: FloatArray,
    val title: String = "",
) {
    init {
        require(size in 2..128) { "LUT 网格尺寸超出有效范围: $size" }
        val expected = size * size * size * 3
        require(data.size == expected) { "LUT 数据长度不匹配: ${data.size} != $expected" }
    }

    /** Trilinear interpolation for normalized RGB in `[0f, 1f]`, writing into [outRgb]. */
    fun sampleTrilinear(r: Float, g: Float, b: Float, outRgb: FloatArray) {
        sampleTrilinearRaw(data, size, r, g, b, outRgb)
    }

    /**
     * Converts `.cube` order (`[b][g][r]`) into Media3 `SingleColorLut.createFromCube`
     * order (`[r][g][b]`, ARGB ints).
     */
    fun toMedia3Cube(): Array<Array<IntArray>> {
        val n = size
        val nn = n * n
        return Array(n) { r ->
            Array(n) { g ->
                IntArray(n) { b ->
                    val idx = ((b * nn) + (g * n) + r) * 3
                    val rr = (data[idx].coerceIn(0f, 1f) * 255.0f).roundToInt().coerceIn(0, 255)
                    val gg = (data[idx + 1].coerceIn(0f, 1f) * 255.0f).roundToInt().coerceIn(0, 255)
                    val bb = (data[idx + 2].coerceIn(0f, 1f) * 255.0f).roundToInt().coerceIn(0, 255)
                    (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                }
            }
        }
    }

    /**
     * Fast CPU trilinear LUT preview pass on a camera preview [Bitmap] (ARGB_8888),
     * allocating zero per-pixel temporary objects. Typically < 20 ms for 1280×720.
     */
    fun applyToBitmap(source: Bitmap): Bitmap {
        val work = if (source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            source.copy(Bitmap.Config.ARGB_8888, false)
        }
        val w = work.width
        val h = work.height
        val pixels = IntArray(w * h)
        work.getPixels(pixels, 0, w, 0, 0, w, h)
        applyToArgbPixels(pixels, pixels)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        if (work !== source) {
            work.recycle()
        }
        return out
    }

    /** Applies 3D LUT trilinearly over packed ARGB_8888 integers in place or out-of-place. */
    fun applyToArgbPixels(src: IntArray, dst: IntArray) {
        val n = size
        val maxIdx = n - 1
        val scale = maxIdx / 255.0f
        val rowStride = n * 3
        val sliceStride = n * rowStride
        val table = data
        val count = min(src.size, dst.size)

        for (i in 0 until count) {
            val px = src[i]
            val a = px and 0xFF000000.toInt()
            val rf = ((px ushr 16) and 0xFF) * scale
            val gf = ((px ushr 8) and 0xFF) * scale
            val bf = (px and 0xFF) * scale

            val r0 = rf.toInt().coerceIn(0, maxIdx)
            val g0 = gf.toInt().coerceIn(0, maxIdx)
            val b0 = bf.toInt().coerceIn(0, maxIdx)
            val r1 = if (r0 < maxIdx) r0 + 1 else maxIdx
            val g1 = if (g0 < maxIdx) g0 + 1 else maxIdx
            val b1 = if (b0 < maxIdx) b0 + 1 else maxIdx

            val dr = rf - r0
            val dg = gf - g0
            val db = bf - b0

            val r0Off = r0 * 3
            val r1Off = r1 * 3
            val g0Off = g0 * rowStride
            val g1Off = g1 * rowStride
            val b0Off = b0 * sliceStride
            val b1Off = b1 * sliceStride

            val i000 = b0Off + g0Off + r0Off
            val i100 = b0Off + g0Off + r1Off
            val i010 = b0Off + g1Off + r0Off
            val i110 = b0Off + g1Off + r1Off
            val i001 = b1Off + g0Off + r0Off
            val i101 = b1Off + g0Off + r1Off
            val i011 = b1Off + g1Off + r0Off
            val i111 = b1Off + g1Off + r1Off

            val c00R = table[i000] + (table[i100] - table[i000]) * dr
            val c10R = table[i010] + (table[i110] - table[i010]) * dr
            val c01R = table[i001] + (table[i101] - table[i001]) * dr
            val c11R = table[i011] + (table[i111] - table[i011]) * dr
            val c0R = c00R + (c10R - c00R) * dg
            val c1R = c01R + (c11R - c01R) * dg
            val outR = ((c0R + (c1R - c0R) * db).coerceIn(0f, 1f) * 255.0f).roundToInt()

            val c00G = table[i000 + 1] + (table[i100 + 1] - table[i000 + 1]) * dr
            val c10G = table[i010 + 1] + (table[i110 + 1] - table[i010 + 1]) * dr
            val c01G = table[i001 + 1] + (table[i101 + 1] - table[i001 + 1]) * dr
            val c11G = table[i011 + 1] + (table[i111 + 1] - table[i011 + 1]) * dr
            val c0G = c00G + (c10G - c00G) * dg
            val c1G = c01G + (c11G - c01G) * dg
            val outG = ((c0G + (c1G - c0G) * db).coerceIn(0f, 1f) * 255.0f).roundToInt()

            val c00B = table[i000 + 2] + (table[i100 + 2] - table[i000 + 2]) * dr
            val c10B = table[i010 + 2] + (table[i110 + 2] - table[i010 + 2]) * dr
            val c01B = table[i001 + 2] + (table[i101 + 2] - table[i001 + 2]) * dr
            val c11B = table[i011 + 2] + (table[i111 + 2] - table[i011 + 2]) * dr
            val c0B = c00B + (c10B - c00B) * dg
            val c1B = c01B + (c11B - c01B) * dg
            val outB = ((c0B + (c1B - c0B) * db).coerceIn(0f, 1f) * 255.0f).roundToInt()

            dst[i] = a or ((outR and 0xFF) shl 16) or ((outG and 0xFF) shl 8) or (outB and 0xFF)
        }
    }

    fun writeBinary(output: OutputStream) {
        val dos = DataOutputStream(output)
        dos.writeByte('N'.code)
        dos.writeByte('L'.code)
        dos.writeByte('U'.code)
        dos.writeByte('T'.code)
        dos.writeByte(FORMAT_VERSION)
        dos.writeByte(size)
        for (v in data) {
            val u16 = (v.coerceIn(0f, 1f) * 65535.0f).roundToInt().coerceIn(0, 65535)
            dos.writeShort(u16)
        }
        dos.flush()
    }

    companion object {
        const val STANDARD_SIZE = 33
        private const val FORMAT_VERSION = 1

        fun readBinary(input: InputStream, title: String = ""): CubeLut {
            val dis = DataInputStream(BufferedInputStream(input, 32 * 1024))
            val b0 = dis.readByte().toInt().toChar()
            val b1 = dis.readByte().toInt().toChar()
            val b2 = dis.readByte().toInt().toChar()
            val b3 = dis.readByte().toInt().toChar()
            require(b0 == 'N' && b1 == 'L' && b2 == 'U' && b3 == 'T') {
                "无效的 NLUT 文件头"
            }
            val version = dis.readUnsignedByte()
            require(version == FORMAT_VERSION) { "不支持的 NLUT 版本: $version" }
            val size = dis.readUnsignedByte()
            require(size in 2..128) { "无效的 NLUT 网格尺寸: $size" }
            val count = size * size * size * 3
            val data = FloatArray(count)
            val inv65535 = 1.0f / 65535.0f
            for (i in 0 until count) {
                data[i] = dis.readUnsignedShort() * inv65535
            }
            return CubeLut(size = size, data = data, title = title)
        }

        fun parseCube(
            input: InputStream,
            fallbackTitle: String = "",
            targetSize: Int = STANDARD_SIZE,
        ): CubeLut {
            val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8), 32 * 1024)
            var title = fallbackTitle
            var declaredSize = -1
            var has1d = false
            val domainMin = floatArrayOf(0f, 0f, 0f)
            val domainMax = floatArrayOf(1f, 1f, 1f)
            var rawData: FloatArray? = null
            var writeIdx = 0

            while (true) {
                val rawLine = reader.readLine() ?: break
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue

                val noInlineComment = if (trimmed.startsWith("TITLE", ignoreCase = true)) {
                    trimmed
                } else {
                    trimmed.substringBefore('#').trim()
                }
                if (noInlineComment.isEmpty()) continue

                val firstChar = noInlineComment[0]
                if ((firstChar !in '0'..'9') && firstChar != '-' && firstChar != '+' && firstChar != '.') {
                    val tokens = noInlineComment.split(WS_REGEX)
                    when (tokens[0].uppercase()) {
                        "TITLE" -> {
                            val rawTitle = noInlineComment.substring(tokens[0].length).trim()
                            val unquoted = rawTitle.removeSurrounding("\"").trim()
                            if (unquoted.isNotEmpty() && !unquoted.equals("Generated by Resolve", ignoreCase = true)) {
                                title = unquoted
                            }
                        }
                        "LUT_1D_SIZE", "LUT_1D_INPUT_RANGE" -> {
                            has1d = true
                        }
                        "LUT_3D_SIZE" -> {
                            val n = tokens.getOrNull(1)?.toIntOrNull()
                                ?: throw IllegalArgumentException("LUT_3D_SIZE 参数无效")
                            require(n in 2..128) { "LUT_3D_SIZE 超出支持范围 (2..128): $n" }
                            declaredSize = n
                            rawData = FloatArray(n * n * n * 3)
                        }
                        "DOMAIN_MIN" -> {
                            if (tokens.size >= 4) {
                                domainMin[0] = tokens[1].toFloat()
                                domainMin[1] = tokens[2].toFloat()
                                domainMin[2] = tokens[3].toFloat()
                            }
                        }
                        "DOMAIN_MAX" -> {
                            if (tokens.size >= 4) {
                                domainMax[0] = tokens[1].toFloat()
                                domainMax[1] = tokens[2].toFloat()
                                domainMax[2] = tokens[3].toFloat()
                            }
                        }
                        "LUT_3D_INPUT_RANGE" -> {
                            if (tokens.size >= 3) {
                                val lo = tokens[1].toFloat()
                                val hi = tokens[2].toFloat()
                                domainMin.fill(lo)
                                domainMax.fill(hi)
                            }
                        }
                    }
                    continue
                }

                val dst = rawData ?: throw IllegalArgumentException(".cube 文件缺少 LUT_3D_SIZE 声明")
                val parts = noInlineComment.split(WS_REGEX)
                if (parts.size < 3) {
                    throw IllegalArgumentException(".cube 数据行格式错误: $noInlineComment")
                }
                if (writeIdx + 3 > dst.size) {
                    throw IllegalArgumentException(".cube 数据行数超过 ${declaredSize}^3")
                }
                dst[writeIdx++] = parts[0].toFloat().coerceIn(0f, 1f)
                dst[writeIdx++] = parts[1].toFloat().coerceIn(0f, 1f)
                dst[writeIdx++] = parts[2].toFloat().coerceIn(0f, 1f)
            }

            if (declaredSize <= 0) {
                if (has1d) {
                    throw IllegalArgumentException("仅支持 3D LUT (.cube)，不支持 1D LUT")
                }
                throw IllegalArgumentException("未找到有效的 LUT_3D_SIZE 3D LUT 定义")
            }

            val parsed = rawData!!
            if (writeIdx != parsed.size) {
                throw IllegalArgumentException(
                    ".cube 数据不完整：需要 ${parsed.size / 3} 组 RGB，实际仅 ${writeIdx / 3} 组"
                )
            }

            val unitDomain = domainMin[0] == 0f && domainMin[1] == 0f && domainMin[2] == 0f &&
                domainMax[0] == 1f && domainMax[1] == 1f && domainMax[2] == 1f
            val finalSize = min(declaredSize, targetSize.coerceIn(2, 65))
            if (unitDomain && declaredSize == finalSize) {
                return CubeLut(size = declaredSize, data = parsed, title = title)
            }

            val resampled = FloatArray(finalSize * finalSize * finalSize * 3)
            val tmp = FloatArray(3)
            val denom = (finalSize - 1).toFloat()
            val spanR = (domainMax[0] - domainMin[0]).let { if (it > 1e-5f) it else 1f }
            val spanG = (domainMax[1] - domainMin[1]).let { if (it > 1e-5f) it else 1f }
            val spanB = (domainMax[2] - domainMin[2]).let { if (it > 1e-5f) it else 1f }

            var outOff = 0
            for (b in 0 until finalSize) {
                val bf = (((b / denom) - domainMin[2]) / spanB).coerceIn(0f, 1f)
                for (g in 0 until finalSize) {
                    val gf = (((g / denom) - domainMin[1]) / spanG).coerceIn(0f, 1f)
                    for (r in 0 until finalSize) {
                        val rf = (((r / denom) - domainMin[0]) / spanR).coerceIn(0f, 1f)
                        sampleTrilinearRaw(parsed, declaredSize, rf, gf, bf, tmp)
                        resampled[outOff++] = tmp[0]
                        resampled[outOff++] = tmp[1]
                        resampled[outOff++] = tmp[2]
                    }
                }
            }
            return CubeLut(size = finalSize, data = resampled, title = title)
        }

        private fun sampleTrilinearRaw(
            table: FloatArray,
            n: Int,
            r: Float,
            g: Float,
            b: Float,
            outRgb: FloatArray,
        ) {
            val maxIdx = n - 1
            val rf = r.coerceIn(0f, 1f) * maxIdx
            val gf = g.coerceIn(0f, 1f) * maxIdx
            val bf = b.coerceIn(0f, 1f) * maxIdx

            val r0 = floor(rf).toInt().coerceIn(0, maxIdx)
            val g0 = floor(gf).toInt().coerceIn(0, maxIdx)
            val b0 = floor(bf).toInt().coerceIn(0, maxIdx)
            val r1 = min(r0 + 1, maxIdx)
            val g1 = min(g0 + 1, maxIdx)
            val b1 = min(b0 + 1, maxIdx)

            val dr = rf - r0
            val dg = gf - g0
            val db = bf - b0

            val rowStride = n * 3
            val sliceStride = n * rowStride
            val r0Off = r0 * 3
            val r1Off = r1 * 3
            val g0Off = g0 * rowStride
            val g1Off = g1 * rowStride
            val b0Off = b0 * sliceStride
            val b1Off = b1 * sliceStride

            val i000 = b0Off + g0Off + r0Off
            val i100 = b0Off + g0Off + r1Off
            val i010 = b0Off + g1Off + r0Off
            val i110 = b0Off + g1Off + r1Off
            val i001 = b1Off + g0Off + r0Off
            val i101 = b1Off + g0Off + r1Off
            val i011 = b1Off + g1Off + r0Off
            val i111 = b1Off + g1Off + r1Off

            for (ch in 0 until 3) {
                val c00 = table[i000 + ch] + (table[i100 + ch] - table[i000 + ch]) * dr
                val c10 = table[i010 + ch] + (table[i110 + ch] - table[i010 + ch]) * dr
                val c01 = table[i001 + ch] + (table[i101 + ch] - table[i001 + ch]) * dr
                val c11 = table[i011 + ch] + (table[i111 + ch] - table[i011 + ch]) * dr
                val c0 = c00 + (c10 - c00) * dg
                val c1 = c01 + (c11 - c01) * dg
                outRgb[ch] = (c0 + (c1 - c0) * db).coerceIn(0f, 1f)
            }
        }

        private val WS_REGEX = Regex("\\s+")
    }
}
