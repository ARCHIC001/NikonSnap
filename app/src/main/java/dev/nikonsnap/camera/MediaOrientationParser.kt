package dev.nikonsnap.camera

import kotlin.math.abs

/**
 * Pure byte-level orientation parser for camera media headers (first ~16-64 KiB of
 * JPEG, NEF/TIFF, Nikon 10-bit `.HIF`/HEIF, and `.MOV`/`.MP4` files).
 *
 * Returns standard EXIF orientation codes `1..8` (`1` = normal, `3` = 180°,
 * `6` = 90° CW, `8` = 270° CW / 90° CCW). Never allocates or decodes full frames.
 */
object MediaOrientationParser {

    fun parseOrientation(headerBytes: ByteArray): Int {
        if (headerBytes.size < 8) return 1

        // 1. JPEG (FF D8)
        if (u8(headerBytes, 0) == 0xFF && u8(headerBytes, 1) == 0xD8) {
            return parseJpegExifOrientation(headerBytes) ?: 1
        }

        // 2. TIFF / NEF / NRW / DNG
        if (isTiffHeader(headerBytes, 0, headerBytes.size)) {
            return parseTiffOrientation(headerBytes, 0, headerBytes.size) ?: 1
        }

        // 3. ISO BMFF (MOV / MP4 / HIF / HEIC)
        if (headerBytes.size >= 12 &&
            headerBytes[4] == 'f'.code.toByte() &&
            headerBytes[5] == 't'.code.toByte() &&
            headerBytes[6] == 'y'.code.toByte() &&
            headerBytes[7] == 'p'.code.toByte()
        ) {
            return parseIsoBmffOrientation(headerBytes) ?: 1
        }

        return 1
    }

    /**
     * Scans a tail chunk of an MP4/MOV file (`mdat`-before-`moov`) for a `moov` box
     * and returns its video track display orientation (`1..8`), or `1` if none found.
     */
    fun parseTrailingMoovOrientation(tailBytes: ByteArray): Int {
        var i = 0
        while (i + 16 <= tailBytes.size) {
            if (tailBytes[i + 4] == 'm'.code.toByte() &&
                tailBytes[i + 5] == 'o'.code.toByte() &&
                tailBytes[i + 6] == 'o'.code.toByte() &&
                tailBytes[i + 7] == 'v'.code.toByte()
            ) {
                val boxSize = u32Be(tailBytes, i)
                if (boxSize in 16..(tailBytes.size - i + 1024L)) {
                    val found = parseIsoBmffBoxes(tailBytes, i, minOf(tailBytes.size, (i + boxSize).toInt()))
                    if (found != null) return found
                }
            }
            i++
        }
        return 1
    }

    /**
     * Returns `true` when [jpegBytes] already embeds an EXIF `0x0112` Orientation tag
     * (meaning Android's `ImageDecoder` / `ExifInterface` already knows its orientation).
     */
    fun hasExplicitJpegOrientationTag(jpegBytes: ByteArray): Boolean {
        if (jpegBytes.size < 16 || u8(jpegBytes, 0) != 0xFF || u8(jpegBytes, 1) != 0xD8) {
            return false
        }
        return parseJpegExifOrientation(jpegBytes) != null
    }

    private fun parseJpegExifOrientation(bytes: ByteArray): Int? {
        var pos = 2
        while (pos + 4 <= bytes.size) {
            if (u8(bytes, pos) != 0xFF) break
            // Skip fill bytes (0xFF padding)
            while (pos + 1 < bytes.size && u8(bytes, pos + 1) == 0xFF) pos++
            if (pos + 1 >= bytes.size) break
            val marker = u8(bytes, pos + 1)
            if (marker == 0xD9 || marker == 0xDA) break // EOI / SOS
            if (marker == 0x00 || (marker in 0xD0..0xD7)) {
                pos += 2
                continue
            }
            if (pos + 4 > bytes.size) break
            val segLen = u16Be(bytes, pos + 2)
            if (segLen < 2) break
            val segEnd = minOf(bytes.size, pos + 2 + segLen)
            if (marker == 0xE1 && pos + 10 <= segEnd && matchesAscii(bytes, pos + 4, "Exif\u0000\u0000")) {
                return parseTiffOrientation(bytes, pos + 10, segEnd)
            }
            pos = pos + 2 + segLen
        }
        return null
    }

    private fun isTiffHeader(bytes: ByteArray, start: Int, limit: Int): Boolean {
        if (start + 8 > limit) return false
        val b0 = bytes[start]
        val b1 = bytes[start + 1]
        return (b0 == 'I'.code.toByte() && b1 == 'I'.code.toByte() && u16Le(bytes, start + 2) == 0x002A) ||
            (b0 == 'M'.code.toByte() && b1 == 'M'.code.toByte() && u16Be(bytes, start + 2) == 0x002A)
    }

    private fun parseTiffOrientation(bytes: ByteArray, tiffStart: Int, limit: Int): Int? {
        if (!isTiffHeader(bytes, tiffStart, limit)) return null
        val littleEndian = bytes[tiffStart] == 'I'.code.toByte()
        val ifd0Rel = u32(bytes, tiffStart + 4, littleEndian)
        if (ifd0Rel < 0 || ifd0Rel > limit - tiffStart - 2) return null
        val ifd0 = tiffStart + ifd0Rel.toInt()
        if (ifd0 + 2 > limit) return null
        val count = u16(bytes, ifd0, littleEndian)
        val safeCount = minOf(count, (limit - ifd0 - 2) / 12)
        for (i in 0 until safeCount) {
            val entry = ifd0 + 2 + i * 12
            val tag = u16(bytes, entry, littleEndian)
            if (tag == TAG_ORIENTATION) {
                val type = u16(bytes, entry + 2, littleEndian)
                val valCount = u32(bytes, entry + 4, littleEndian)
                if (type == TYPE_SHORT && valCount == 1L) {
                    val value = u16(bytes, entry + 8, littleEndian)
                    return if (value in 1..8) value else null
                }
            }
        }
        return null
    }

    private fun parseIsoBmffOrientation(bytes: ByteArray): Int? {
        val (boxOrientation, mdatOffset) = walkIsoBmffBoxes(bytes, 0, bytes.size)
        if (boxOrientation != null) return boxOrientation

        // Fallback for HEIF/HIF files carrying an embedded EXIF item outside ipco before mdat
        val searchLimit = minOf(mdatOffset, bytes.size)
        var idx = 0
        while (idx + 14 <= searchLimit) {
            if (matchesAscii(bytes, idx, "Exif\u0000\u0000")) {
                parseTiffOrientation(bytes, idx + 6, searchLimit)?.let { return it }
            }
            idx++
        }
        return null
    }

    private fun parseIsoBmffBoxes(bytes: ByteArray, start: Int, end: Int): Int? =
        walkIsoBmffBoxes(bytes, start, end).first

    private fun walkIsoBmffBoxes(bytes: ByteArray, start: Int, end: Int): Pair<Int?, Int> {
        var boxOrientation: Int? = null
        var mdatOffset = end

        fun walk(s: Int, e: Int) {
            var pos = s
            while (pos + 8 <= e && boxOrientation == null) {
                val rawSize = u32Be(bytes, pos)
                val type = ascii4(bytes, pos + 4)
                val (boxSize, headerLen) = when (rawSize) {
                    0L -> (e - pos).toLong() to 8
                    1L -> {
                        if (pos + 16 > e) return
                        u64Be(bytes, pos + 8) to 16
                    }
                    else -> rawSize to 8
                }
                if (boxSize < headerLen) return
                val childStart = pos + headerLen
                val childEnd = minOf(e.toLong(), pos.toLong() + boxSize).toInt()

                when (type) {
                    "mdat" -> {
                        mdatOffset = minOf(mdatOffset, pos)
                    }
                    "moov", "trak", "mdia", "iprp", "ipco", "udta" -> {
                        walk(childStart, childEnd)
                    }
                    "meta" -> {
                        if (childStart + 4 <= childEnd) {
                            walk(childStart + 4, childEnd)
                        }
                    }
                    "irot" -> {
                        if (childStart < childEnd) {
                            val angle = u8(bytes, childStart) and 0x03
                            val exif = when (angle) {
                                1 -> 8 // 90 deg CCW == 270 deg CW
                                2 -> 3 // 180 deg
                                3 -> 6 // 270 deg CCW == 90 deg CW
                                else -> 1
                            }
                            if (exif != 1) boxOrientation = exif
                        }
                    }
                    "tkhd" -> {
                        parseTkhdOrientation(bytes, childStart, childEnd)?.let { orient ->
                            if (orient != 1) boxOrientation = orient
                        }
                    }
                }
                val next = pos.toLong() + boxSize
                if (next >= e.toLong()) break
                pos = next.toInt()
            }
        }

        walk(start, end)
        return boxOrientation to mdatOffset
    }

    private fun parseTkhdOrientation(bytes: ByteArray, payloadStart: Int, payloadEnd: Int): Int? {
        if (payloadStart + 84 > payloadEnd) return null
        val version = u8(bytes, payloadStart)
        val matrixOffset = payloadStart + if (version == 1) 52 else 40
        if (matrixOffset + 44 > payloadEnd) return null

        val width = u32Be(bytes, matrixOffset + 36) ushr 16
        val height = u32Be(bytes, matrixOffset + 40) ushr 16
        // Ignore non-visual tracks (audio / timecode have 0×0 dimensions)
        if (width == 0L && height == 0L) return null

        val a = i32Be(bytes, matrixOffset).toDouble() / 65536.0
        val b = i32Be(bytes, matrixOffset + 4).toDouble() / 65536.0
        val c = i32Be(bytes, matrixOffset + 12).toDouble() / 65536.0
        val d = i32Be(bytes, matrixOffset + 16).toDouble() / 65536.0

        return when {
            near(a, 0.0) && near(b, 1.0) && near(c, -1.0) && near(d, 0.0) -> 6 // 90 deg CW
            near(a, -1.0) && near(b, 0.0) && near(c, 0.0) && near(d, -1.0) -> 3 // 180 deg
            near(a, 0.0) && near(b, -1.0) && near(c, 1.0) && near(d, 0.0) -> 8 // 270 deg CW
            else -> 1
        }
    }

    private fun near(v: Double, target: Double): Boolean = abs(v - target) < 0.05

    private fun matchesAscii(bytes: ByteArray, offset: Int, ascii: String): Boolean {
        if (offset < 0 || offset + ascii.length > bytes.size) return false
        for (i in ascii.indices) {
            if (bytes[offset + i] != ascii[i].code.toByte()) return false
        }
        return true
    }

    private fun ascii4(bytes: ByteArray, offset: Int): String {
        if (offset + 4 > bytes.size) return ""
        return charArrayOf(
            (u8(bytes, offset)).toChar(),
            (u8(bytes, offset + 1)).toChar(),
            (u8(bytes, offset + 2)).toChar(),
            (u8(bytes, offset + 3)).toChar(),
        ).concatToString()
    }

    private fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
    private fun u16Le(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun u16Be(b: ByteArray, i: Int): Int = (u8(b, i) shl 8) or u8(b, i + 1)
    private fun u16(b: ByteArray, i: Int, le: Boolean): Int = if (le) u16Le(b, i) else u16Be(b, i)

    private fun u32Le(b: ByteArray, i: Int): Long =
        u8(b, i).toLong() or
            (u8(b, i + 1).toLong() shl 8) or
            (u8(b, i + 2).toLong() shl 16) or
            (u8(b, i + 3).toLong() shl 24)

    private fun u32Be(b: ByteArray, i: Int): Long =
        (u8(b, i).toLong() shl 24) or
            (u8(b, i + 1).toLong() shl 16) or
            (u8(b, i + 2).toLong() shl 8) or
            u8(b, i + 3).toLong()

    private fun u32(b: ByteArray, i: Int, le: Boolean): Long = if (le) u32Le(b, i) else u32Be(b, i)

    private fun i32Be(b: ByteArray, i: Int): Int =
        (u8(b, i) shl 24) or (u8(b, i + 1) shl 16) or (u8(b, i + 2) shl 8) or u8(b, i + 3)

    private fun u64Be(b: ByteArray, i: Int): Long =
        (u32Be(b, i) shl 32) or (u32Be(b, i + 4) and 0xFFFFFFFFL)

    private const val TAG_ORIENTATION = 0x0112
    private const val TYPE_SHORT = 3
}