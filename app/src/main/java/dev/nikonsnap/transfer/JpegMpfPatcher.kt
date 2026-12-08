package dev.nikonsnap.transfer

/**
 * Pure-Kotlin helper to split/recombine Multi-Picture Format (MPF) Ultra HDR JPEGs
 * and update Entry-1 `DataOffset` after modifying the primary image's EXIF `APP1` segment,
 * ensuring `ExifInterface.saveAttributes()` never strips or corrupts the trailing Gainmap.
 */
object JpegMpfPatcher {

    data class SplitResult(
        val primaryJpeg: ByteArray,
        val gainmapJpeg: ByteArray,
    )

    private const val TAG_MP_ENTRY = 0xB002

    /**
     * Locates the `APP2 "MPF\0"` marker in [jpegBytes] and splits into
     * `(primaryJpeg, gainmapJpeg)` if a secondary Gainmap image is present.
     */
    fun splitPrimaryAndGainmap(jpegBytes: ByteArray): SplitResult? {
        if (jpegBytes.size < 16 || jpegBytes[0] != 0xFF.toByte() || jpegBytes[1] != 0xD8.toByte()) {
            return null
        }
        val mpfInfo = findMpfEntryInfo(jpegBytes) ?: return null
        val gainmapStart = mpfInfo.tiffHeaderStart + mpfInfo.entry1Offset
        if (gainmapStart <= 2 || gainmapStart >= jpegBytes.size - 4) return null
        if (jpegBytes[gainmapStart] != 0xFF.toByte() || jpegBytes[gainmapStart + 1] != 0xD8.toByte()) {
            return null
        }
        val gainmapEnd = (gainmapStart + mpfInfo.entry1Size).coerceAtMost(jpegBytes.size)
        if (gainmapEnd <= gainmapStart + 2) return null
        val primary = jpegBytes.copyOfRange(0, gainmapStart)
        val gainmap = jpegBytes.copyOfRange(gainmapStart, gainmapEnd)
        return SplitResult(primary, gainmap)
    }

    /**
     * Patches the MPF Entry-1 `DataOffset` inside [updatedPrimary] so it points to
     * `updatedPrimary.size` (immediately where [gainmapJpeg] begins), then concatenates both.
     */
    fun recombineWithGainmap(updatedPrimary: ByteArray, gainmapJpeg: ByteArray): ByteArray {
        val patchedPrimary = updatedPrimary.copyOf()
        val mpfInfo = findMpfEntryInfo(patchedPrimary)
        if (mpfInfo != null) {
            val newOffset = patchedPrimary.size - mpfInfo.tiffHeaderStart
            writeUInt32(patchedPrimary, mpfInfo.entry1OffsetFieldPos, newOffset, mpfInfo.bigEndian)
            writeUInt32(patchedPrimary, mpfInfo.entry1SizeFieldPos, gainmapJpeg.size, mpfInfo.bigEndian)
        }
        val combined = ByteArray(patchedPrimary.size + gainmapJpeg.size)
        System.arraycopy(patchedPrimary, 0, combined, 0, patchedPrimary.size)
        System.arraycopy(gainmapJpeg, 0, combined, patchedPrimary.size, gainmapJpeg.size)
        return combined
    }

    private data class MpfInfo(
        val tiffHeaderStart: Int,
        val bigEndian: Boolean,
        val entry1SizeFieldPos: Int,
        val entry1OffsetFieldPos: Int,
        val entry1Size: Int,
        val entry1Offset: Int,
    )

    private fun findMpfEntryInfo(bytes: ByteArray): MpfInfo? {
        var pos = 2
        val limit = bytes.size
        while (pos + 4 <= limit) {
            if (bytes[pos] != 0xFF.toByte()) break
            while (pos < limit && bytes[pos] == 0xFF.toByte()) pos++
            if (pos >= limit) break
            val marker = bytes[pos].toInt() and 0xFF
            pos++
            if (marker == 0xD9 || marker == 0xDA) break // EOI or SOS (entropy stream follows)
            if (marker in 0xD0..0xD8 || marker == 0x01 || marker == 0x00) continue
            if (pos + 2 > limit) break
            val segLen = ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
            val payloadStart = pos + 2
            val payloadEnd = (pos + segLen).coerceAtMost(limit)
            if (segLen < 2 || payloadEnd > limit) break

            if (marker == 0xE2 && payloadEnd - payloadStart >= 16) {
                if (bytes[payloadStart] == 'M'.code.toByte() &&
                    bytes[payloadStart + 1] == 'P'.code.toByte() &&
                    bytes[payloadStart + 2] == 'F'.code.toByte() &&
                    bytes[payloadStart + 3] == 0.toByte()
                ) {
                    val tiffStart = payloadStart + 4
                    val parsed = parseMpfTiff(bytes, tiffStart, payloadEnd)
                    if (parsed != null) return parsed
                }
            }
            pos = payloadEnd
        }
        return null
    }

    private fun parseMpfTiff(bytes: ByteArray, tiffStart: Int, limit: Int): MpfInfo? {
        if (tiffStart + 8 > limit) return null
        val bigEndian = when {
            bytes[tiffStart] == 'M'.code.toByte() && bytes[tiffStart + 1] == 'M'.code.toByte() -> true
            bytes[tiffStart] == 'I'.code.toByte() && bytes[tiffStart + 1] == 'I'.code.toByte() -> false
            else -> return null
        }
        val firstIfdOffset = readInt32(bytes, tiffStart + 4, bigEndian)
        val ifdPos = tiffStart + firstIfdOffset
        if (ifdPos < tiffStart || ifdPos + 2 > limit) return null
        val tagCount = readUInt16(bytes, ifdPos, bigEndian)
        var cursor = ifdPos + 2
        for (i in 0 until tagCount) {
            if (cursor + 12 > limit) break
            val tag = readUInt16(bytes, cursor, bigEndian)
            if (tag == TAG_MP_ENTRY) {
                val byteCount = readInt32(bytes, cursor + 4, bigEndian)
                val valueOffset = readInt32(bytes, cursor + 8, bigEndian)
                val entriesStart = tiffStart + valueOffset
                // Entry 0 (16B) + Entry 1 (16B) = 32 bytes required
                if (byteCount >= 32 && entriesStart >= tiffStart && entriesStart + 32 <= limit) {
                    val entry1Start = entriesStart + 16
                    val sizePos = entry1Start + 4
                    val offPos = entry1Start + 8
                    val entry1Size = readInt32(bytes, sizePos, bigEndian)
                    val entry1Offset = readInt32(bytes, offPos, bigEndian)
                    if (entry1Size > 0 && entry1Offset > 0) {
                        return MpfInfo(
                            tiffHeaderStart = tiffStart,
                            bigEndian = bigEndian,
                            entry1SizeFieldPos = sizePos,
                            entry1OffsetFieldPos = offPos,
                            entry1Size = entry1Size,
                            entry1Offset = entry1Offset,
                        )
                    }
                }
            }
            cursor += 12
        }
        return null
    }

    private fun readUInt16(b: ByteArray, off: Int, bigEndian: Boolean): Int =
        if (bigEndian) {
            ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
        } else {
            ((b[off + 1].toInt() and 0xFF) shl 8) or (b[off].toInt() and 0xFF)
        }

    private fun readInt32(b: ByteArray, off: Int, bigEndian: Boolean): Int =
        if (bigEndian) {
            ((b[off].toInt() and 0xFF) shl 24) or
                ((b[off + 1].toInt() and 0xFF) shl 16) or
                ((b[off + 2].toInt() and 0xFF) shl 8) or
                (b[off + 3].toInt() and 0xFF)
        } else {
            ((b[off + 3].toInt() and 0xFF) shl 24) or
                ((b[off + 2].toInt() and 0xFF) shl 16) or
                ((b[off + 1].toInt() and 0xFF) shl 8) or
                (b[off].toInt() and 0xFF)
        }

    private fun writeUInt32(b: ByteArray, off: Int, value: Int, bigEndian: Boolean) {
        if (bigEndian) {
            b[off] = ((value ushr 24) and 0xFF).toByte()
            b[off + 1] = ((value ushr 16) and 0xFF).toByte()
            b[off + 2] = ((value ushr 8) and 0xFF).toByte()
            b[off + 3] = (value and 0xFF).toByte()
        } else {
            b[off] = (value and 0xFF).toByte()
            b[off + 1] = ((value ushr 8) and 0xFF).toByte()
            b[off + 2] = ((value ushr 16) and 0xFF).toByte()
            b[off + 3] = ((value ushr 24) and 0xFF).toByte()
        }
    }
}
