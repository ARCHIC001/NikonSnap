package dev.nikonsnap.transfer

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * Pure-Kotlin ISO Base Media File Format (ISOBMFF / MIAF / HEIF) parser for Nikon
 * `.HIF` (`heix` / 10-bit HEVC `grid` or single `hvc1`) files.
 *
 * Android's native `HeifDecoderImpl` rejects many Nikon `.HIF` files (`No valid image
 * or sequence available`). Parsing the `meta` container directly enables feeding
 * each HEVC Intra tile cleanly into Android's hardware/software `video/hevc` Main10
 * [android.media.MediaCodec] decoder with zero NDK/C++ bloat.
 */
object HeifBoxParser {

    data class DataSpan(
        val inIdat: Boolean,
        val offset: Long,
        val length: Int,
    )

    data class HeifDescriptor(
        val outputWidth: Int,
        val outputHeight: Int,
        val tileWidth: Int,
        val tileHeight: Int,
        val gridRows: Int,
        val gridCols: Int,
        val irotCcwDegrees: Int,
        val colorPrimaries: Int,
        val transferCharacteristics: Int,
        val matrixCoefficients: Int,
        val fullRange: Boolean,
        val lumaBitDepth: Int,
        val csd0AnnexB: ByteArray,
        val nalLengthSize: Int,
        val idatBytes: ByteArray,
        val tileSpans: List<DataSpan>,
        val exifTiffBytes: ByteArray?,
    )

    private data class Box(val type: String, val payloadStart: Int, val end: Int)
    private data class Property(val type: String, val payloadStart: Int, val end: Int)
    private data class ImageExtents(val dims: Pair<Int, Int>?)

    /**
     * Parses ISOBMFF metadata header from [file]. Reads only up to end of `meta` box
     * (typically a few KB) plus EXIF span if present. Returns null if not an HEVC HEIF.
     */
    fun parse(file: File): HeifDescriptor? {
        if (!file.exists() || file.length() < 32L) return null
        val fileLen = file.length().toInt()
        RandomAccessFile(file, "r").use { raf ->
            // Scan top-level boxes sequentially without reading huge mdat into RAM
            var pos = 0L
            var hasHeifBrand = false
            var metaBuf: ByteArray? = null
            var metaBaseOffset = 0L

            while (pos + 8L <= file.length()) {
                raf.seek(pos)
                val hdr = ByteArray(16)
                val readHdr = raf.read(hdr, 0, 8)
                if (readHdr < 8) break
                var boxSize = readUInt32(hdr, 0).toLong() and 0xFFFFFFFFL
                val boxType = String(hdr, 4, 4, Charsets.ISO_8859_1)
                var headerSize = 8L
                if (boxSize == 1L) {
                    if (raf.read(hdr, 8, 8) < 8) break
                    boxSize = readInt64(hdr, 8)
                    headerSize = 16L
                } else if (boxSize == 0L) {
                    boxSize = file.length() - pos
                }
                if (boxSize < headerSize || pos + boxSize > file.length()) break

                if (boxType == "ftyp") {
                    val payLen = (boxSize - headerSize).toInt().coerceAtMost(256)
                    val pay = ByteArray(payLen)
                    raf.readFully(pay)
                    val major = if (payLen >= 4) String(pay, 0, 4, Charsets.ISO_8859_1) else ""
                    if (major in setOf("heic", "heix", "hevc", "hevx", "mif1", "msf1", "miaf")) {
                        hasHeifBrand = true
                    } else {
                        var off = 8
                        while (off + 4 <= payLen) {
                            val b = String(pay, off, 4, Charsets.ISO_8859_1)
                            if (b in setOf("heic", "heix", "hevc", "hevx", "mif1", "miaf")) {
                                hasHeifBrand = true
                                break
                            }
                            off += 4
                        }
                    }
                } else if (boxType == "meta") {
                    val payLen = (boxSize - headerSize).toInt()
                    if (payLen <= 4 || payLen > 8 * 1024 * 1024) break
                    metaBuf = ByteArray(payLen)
                    raf.readFully(metaBuf)
                    metaBaseOffset = pos + headerSize
                    break
                }
                pos += boxSize
            }

            if (!hasHeifBrand || metaBuf == null) return null
            val parsed = parseMetaBuffer(metaBuf, fileLen) ?: return null

            // Load EXIF bytes directly via RandomAccessFile if an Exif item span exists
            val exifTiff = parsed.exifSpan?.let { span ->
                extractExifTiffFromRaf(raf, span, parsed.desc.idatBytes)
            }
            return parsed.desc.copy(exifTiffBytes = exifTiff)
        }
    }

    private data class InternalParseResult(
        val desc: HeifDescriptor,
        val exifSpan: DataSpan?,
    )

    internal fun parseFromByteArray(allBytes: ByteArray): HeifDescriptor? {
        val topBoxes = parseBoxes(allBytes, 0, allBytes.size)
        val meta = topBoxes.firstOrNull { it.type == "meta" } ?: return null
        val metaPayload = allBytes.copyOfRange(meta.payloadStart, meta.end)
        val parsed = parseMetaBuffer(metaPayload, allBytes.size) ?: return null
        val exifTiff = parsed.exifSpan?.let { span ->
            val rawExif = if (span.inIdat) {
                val start = span.offset.toInt()
                val end = (start + span.length).coerceAtMost(parsed.desc.idatBytes.size)
                if (start in 0 until end) parsed.desc.idatBytes.copyOfRange(start, end) else null
            } else {
                val start = span.offset.toInt()
                val end = (start + span.length).coerceAtMost(allBytes.size)
                if (start in 0 until end) allBytes.copyOfRange(start, end) else null
            }
            rawExif?.let { stripExifBoxOffsetHeader(it) }
        }
        return parsed.desc.copy(exifTiffBytes = exifTiff)
    }

    private fun parseMetaBuffer(metaPayload: ByteArray, maxFileLen: Int): InternalParseResult? {
        if (metaPayload.size < 12) return null
        // FullBox header inside `meta`: version(1) + flags(3)
        val boxes = parseBoxes(metaPayload, 4, metaPayload.size)

        var primaryItemId = -1
        val itemTypes = HashMap<Int, String>()
        val dimgRefs = HashMap<Int, List<Int>>()
        val cdscRefs = HashMap<Int, List<Int>>()
        val itemLocations = HashMap<Int, DataSpan>()
        var idatBytes = ByteArray(0)
        val properties = mutableListOf<Property>()
        val itemPropIndices = HashMap<Int, List<Int>>()

        for (box in boxes) {
            when (box.type) {
                "pitm" -> {
                    if (box.payloadStart + 6 <= box.end) {
                        val ver = metaPayload[box.payloadStart].toInt() and 0xFF
                        primaryItemId = if (ver == 0) {
                            readUInt16(metaPayload, box.payloadStart + 4)
                        } else if (box.payloadStart + 8 <= box.end) {
                            readUInt32(metaPayload, box.payloadStart + 4)
                        } else {
                            -1
                        }
                    }
                }
                "iinf" -> {
                    parseIinf(metaPayload, box.payloadStart, box.end, itemTypes)
                }
                "iref" -> {
                    parseIref(metaPayload, box.payloadStart, box.end, dimgRefs, cdscRefs)
                }
                "idat" -> {
                    idatBytes = metaPayload.copyOfRange(box.payloadStart, box.end)
                }
                "iloc" -> {
                    parseIloc(metaPayload, box.payloadStart, box.end, itemLocations)
                }
                "iprp" -> {
                    for (sub in parseBoxes(metaPayload, box.payloadStart, box.end)) {
                        when (sub.type) {
                            "ipco" -> {
                                for (propBox in parseBoxes(metaPayload, sub.payloadStart, sub.end)) {
                                    properties.add(Property(propBox.type, propBox.payloadStart, propBox.end))
                                }
                            }
                            "ipma" -> {
                                parseIpma(metaPayload, sub.payloadStart, sub.end, itemPropIndices)
                            }
                        }
                    }
                }
            }
        }

        if (primaryItemId < 0) return null
        val primaryType = itemTypes[primaryItemId] ?: return null

        val tileIds: List<Int>
        var outWidth = 0
        var outHeight = 0
        var gridRows = 1
        var gridCols = 1

        if (primaryType == "grid") {
            tileIds = dimgRefs[primaryItemId].orEmpty()
            if (tileIds.isEmpty()) return null
            val gridSpan = itemLocations[primaryItemId]
            if (gridSpan != null && gridSpan.inIdat) {
                val start = gridSpan.offset.toInt()
                val end = (start + gridSpan.length).coerceAtMost(idatBytes.size)
                if (start + 8 <= end) {
                    val flags = idatBytes[start + 1].toInt() and 0xFF
                    gridRows = (idatBytes[start + 2].toInt() and 0xFF) + 1
                    gridCols = (idatBytes[start + 3].toInt() and 0xFF) + 1
                    if ((flags and 1) == 0) {
                        outWidth = readUInt16(idatBytes, start + 4)
                        outHeight = readUInt16(idatBytes, start + 6)
                    } else if (start + 12 <= end) {
                        outWidth = readUInt32(idatBytes, start + 4)
                        outHeight = readUInt32(idatBytes, start + 8)
                    }
                }
            }
        } else if (primaryType == "hvc1") {
            tileIds = listOf(primaryItemId)
        } else {
            return null
        }

        val firstTileId = tileIds.first()
        if (itemTypes[firstTileId] != "hvc1") return null

        // Collect properties from both primary item and first tile (tile wins for hvcC/ispe, primary for irot/colr)
        val primaryProps = itemPropIndices[primaryItemId].orEmpty().mapNotNull { properties.getOrNull(it - 1) }
        val tileProps = itemPropIndices[firstTileId].orEmpty().mapNotNull { properties.getOrNull(it - 1) }
        val combinedProps = primaryProps + tileProps

        val hvcCProp = (tileProps + primaryProps).firstOrNull { it.type == "hvcC" } ?: return null
        val hvcCBytes = metaPayload.copyOfRange(hvcCProp.payloadStart, hvcCProp.end)
        val hvcCInfo = parseHvcC(hvcCBytes) ?: return null

        val tileIspe = tileProps.firstOrNull { it.type == "ispe" }
            ?: primaryProps.firstOrNull { it.type == "ispe" }
            ?: return null
        val (tileW, tileH) = parseIspe(metaPayload, tileIspe.payloadStart, tileIspe.end) ?: return null

        if (outWidth <= 0 || outHeight <= 0) {
            val primaryIspe = primaryProps.firstOrNull { it.type == "ispe" }
            val primDims = primaryIspe?.let { parseIspe(metaPayload, it.payloadStart, it.end) }
            outWidth = primDims?.first ?: tileW
            outHeight = primDims?.second ?: tileH
        }

        // irot: 1 byte -> (angle & 3) * 90 counter-clockwise
        val irotProp = combinedProps.firstOrNull { it.type == "irot" }
        val irotCcw = if (irotProp != null && irotProp.payloadStart < irotProp.end) {
            (metaPayload[irotProp.payloadStart].toInt() and 0x03) * 90
        } else {
            0
        }

        // colr (nclx)
        var primaries = 2
        var transfer = 2
        var matrix = 2
        var fullRange = true
        val colrProp = combinedProps.firstOrNull { it.type == "colr" }
        if (colrProp != null && colrProp.payloadStart + 11 <= colrProp.end) {
            val ctype = String(metaPayload, colrProp.payloadStart, 4, Charsets.ISO_8859_1)
            if (ctype == "nclx") {
                primaries = readUInt16(metaPayload, colrProp.payloadStart + 4)
                transfer = readUInt16(metaPayload, colrProp.payloadStart + 6)
                matrix = readUInt16(metaPayload, colrProp.payloadStart + 8)
                fullRange = (metaPayload[colrProp.payloadStart + 10].toInt() and 0x80) != 0
            }
        }

        val tileSpans = tileIds.mapNotNull { tid ->
            itemLocations[tid]?.takeIf { !it.inIdat && it.offset >= 0 && it.offset + it.length <= maxFileLen }
        }
        if (tileSpans.size != tileIds.size) return null

        // Locate Exif item referencing primaryItemId via cdsc (or any item typed "Exif")
        val exifItemId = cdscRefs.entries.firstOrNull { (srcId, targets) ->
            itemTypes[srcId] == "Exif" && primaryItemId in targets
        }?.key ?: itemTypes.entries.firstOrNull { it.value == "Exif" }?.key
        val exifSpan = exifItemId?.let { itemLocations[it] }

        return InternalParseResult(
            desc = HeifDescriptor(
                outputWidth = outWidth,
                outputHeight = outHeight,
                tileWidth = tileW,
                tileHeight = tileH,
                gridRows = gridRows,
                gridCols = gridCols,
                irotCcwDegrees = irotCcw,
                colorPrimaries = primaries,
                transferCharacteristics = transfer,
                matrixCoefficients = matrix,
                fullRange = fullRange,
                lumaBitDepth = hvcCInfo.lumaBitDepth,
                csd0AnnexB = hvcCInfo.csd0AnnexB,
                nalLengthSize = hvcCInfo.nalLengthSize,
                idatBytes = idatBytes,
                tileSpans = tileSpans,
                exifTiffBytes = null,
            ),
            exifSpan = exifSpan,
        )
    }

    /**
     * Converts length-prefixed HEVC NALUs inside one tile from `mdat` into
     * standard Annex-B byte stream (`00 00 00 01 <NALU> ...`).
     */
    fun lengthPrefixedToAnnexB(tileData: ByteArray, nalLengthSize: Int, prefixBytes: ByteArray? = null): ByteArray {
        val out = ByteArrayOutputStream((prefixBytes?.size ?: 0) + tileData.size + 32)
        if (prefixBytes != null && prefixBytes.isNotEmpty()) {
            out.write(prefixBytes)
        }
        var pos = 0
        val lenBytes = nalLengthSize.coerceIn(1, 4)
        while (pos + lenBytes <= tileData.size) {
            var nalLen = 0
            for (b in 0 until lenBytes) {
                nalLen = (nalLen shl 8) or (tileData[pos + b].toInt() and 0xFF)
            }
            pos += lenBytes
            if (nalLen <= 0 || pos + nalLen > tileData.size) break
            out.write(0)
            out.write(0)
            out.write(0)
            out.write(1)
            out.write(tileData, pos, nalLen)
            pos += nalLen
        }
        return out.toByteArray()
    }

    internal fun stripExifBoxOffsetHeader(rawExifItem: ByteArray): ByteArray? {
        if (rawExifItem.size < 12) return null
        val tiffOffsetAfterHeader = readUInt32(rawExifItem, 0)
        val tiffStart = 4 + tiffOffsetAfterHeader
        if (tiffStart in 4 until rawExifItem.size - 8) {
            val isTiff = (rawExifItem[tiffStart] == 'I'.code.toByte() && rawExifItem[tiffStart + 1] == 'I'.code.toByte()) ||
                (rawExifItem[tiffStart] == 'M'.code.toByte() && rawExifItem[tiffStart + 1] == 'M'.code.toByte())
            if (isTiff) {
                return rawExifItem.copyOfRange(tiffStart, rawExifItem.size)
            }
        }
        // Fallback scan for TIFF signature
        for (i in 0 until (rawExifItem.size - 8).coerceAtMost(64)) {
            if ((rawExifItem[i] == 'I'.code.toByte() && rawExifItem[i + 1] == 'I'.code.toByte() && rawExifItem[i + 2] == 0x2A.toByte()) ||
                (rawExifItem[i] == 'M'.code.toByte() && rawExifItem[i + 1] == 'M'.code.toByte() && rawExifItem[i + 3] == 0x2A.toByte())
            ) {
                return rawExifItem.copyOfRange(i, rawExifItem.size)
            }
        }
        return null
    }

    private fun extractExifTiffFromRaf(raf: RandomAccessFile, span: DataSpan, idat: ByteArray): ByteArray? {
        if (span.length <= 0 || span.length > 4 * 1024 * 1024) return null
        val raw = if (span.inIdat) {
            val start = span.offset.toInt()
            val end = (start + span.length).coerceAtMost(idat.size)
            if (start in 0 until end) idat.copyOfRange(start, end) else null
        } else {
            if (span.offset < 0 || span.offset + span.length > raf.length()) return null
            ByteArray(span.length).also { buf ->
                raf.seek(span.offset)
                raf.readFully(buf)
            }
        } ?: return null
        return stripExifBoxOffsetHeader(raw)
    }

    private data class HvcCInfo(val lumaBitDepth: Int, val nalLengthSize: Int, val csd0AnnexB: ByteArray)

    fun hvcCConfigToAnnexB(hvccBytes: ByteArray): Pair<Int, ByteArray>? {
        val info = parseHvcC(hvccBytes) ?: return null
        return info.nalLengthSize to info.csd0AnnexB
    }

    private fun parseHvcC(hv: ByteArray): HvcCInfo? {
        if (hv.size < 23) return null
        val lumaBitDepth = (hv[17].toInt() and 0x07) + 8
        val nalLengthSize = (hv[21].toInt() and 0x03) + 1
        val numArrays = hv[22].toInt() and 0xFF
        var pos = 23
        val csd = ByteArrayOutputStream()
        for (a in 0 until numArrays) {
            if (pos + 3 > hv.size) break
            pos++ // array_completeness + nal_unit_type
            val numNalus = readUInt16(hv, pos)
            pos += 2
            for (n in 0 until numNalus) {
                if (pos + 2 > hv.size) break
                val nalLen = readUInt16(hv, pos)
                pos += 2
                if (pos + nalLen > hv.size) break
                csd.write(0)
                csd.write(0)
                csd.write(0)
                csd.write(1)
                csd.write(hv, pos, nalLen)
                pos += nalLen
            }
        }
        val bytes = csd.toByteArray()
        if (bytes.isEmpty()) return null
        return HvcCInfo(lumaBitDepth, nalLengthSize, bytes)
    }

    private fun parseIspe(buf: ByteArray, start: Int, end: Int): Pair<Int, Int>? {
        if (start + 12 > end) return null
        val w = readUInt32(buf, start + 4)
        val h = readUInt32(buf, start + 8)
        return if (w > 0 && h > 0) w to h else null
    }

    private fun parseIinf(buf: ByteArray, start: Int, end: Int, outTypes: MutableMap<Int, String>) {
        if (start + 6 > end) return
        val ver = buf[start].toInt() and 0xFF
        val off = if (ver == 0) start + 6 else start + 8
        for (infe in parseBoxes(buf, off, end)) {
            if (infe.type != "infe" || infe.payloadStart + 8 > infe.end) continue
            val iv = buf[infe.payloadStart].toInt() and 0xFF
            if (iv == 2 && infe.payloadStart + 12 <= infe.end) {
                val id = readUInt16(buf, infe.payloadStart + 4)
                val itemType = String(buf, infe.payloadStart + 8, 4, Charsets.ISO_8859_1)
                outTypes[id] = itemType
            } else if (iv == 3 && infe.payloadStart + 14 <= infe.end) {
                val id = readUInt32(buf, infe.payloadStart + 4)
                val itemType = String(buf, infe.payloadStart + 10, 4, Charsets.ISO_8859_1)
                outTypes[id] = itemType
            }
        }
    }

    private fun parseIref(
        buf: ByteArray,
        start: Int,
        end: Int,
        dimgRefs: MutableMap<Int, List<Int>>,
        cdscRefs: MutableMap<Int, List<Int>>,
    ) {
        if (start + 4 > end) return
        val ver = buf[start].toInt() and 0xFF
        for (ref in parseBoxes(buf, start + 4, end)) {
            val idSize = if (ver == 0) 2 else 4
            if (ref.payloadStart + idSize + 2 > ref.end) continue
            val fromId = if (ver == 0) readUInt16(buf, ref.payloadStart) else readUInt32(buf, ref.payloadStart)
            val cnt = readUInt16(buf, ref.payloadStart + idSize)
            var p = ref.payloadStart + idSize + 2
            val targets = ArrayList<Int>(cnt)
            for (i in 0 until cnt) {
                if (p + idSize > ref.end) break
                val tid = if (ver == 0) readUInt16(buf, p) else readUInt32(buf, p)
                targets.add(tid)
                p += idSize
            }
            when (ref.type) {
                "dimg" -> dimgRefs[fromId] = targets
                "cdsc" -> cdscRefs[fromId] = targets
            }
        }
    }

    private fun parseIloc(
        buf: ByteArray,
        start: Int,
        end: Int,
        outLocations: MutableMap<Int, DataSpan>,
    ) {
        if (start + 8 > end) return
        val ver = buf[start].toInt() and 0xFF
        val b4 = buf[start + 4].toInt() and 0xFF
        val b5 = buf[start + 5].toInt() and 0xFF
        val offsetSize = b4 ushr 4
        val lengthSize = b4 and 0x0F
        val baseOffsetSize = b5 ushr 4
        val indexSize = if (ver == 1 || ver == 2) b5 and 0x0F else 0
        var pos = start + 6
        val itemCount = if (ver < 2) {
            if (pos + 2 > end) return
            readUInt16(buf, pos).also { pos += 2 }
        } else {
            if (pos + 4 > end) return
            readUInt32(buf, pos).also { pos += 4 }
        }

        for (i in 0 until itemCount) {
            val itemId = if (ver < 2) {
                if (pos + 2 > end) break
                readUInt16(buf, pos).also { pos += 2 }
            } else {
                if (pos + 4 > end) break
                readUInt32(buf, pos).also { pos += 4 }
            }
            var constructionMethod = 0
            if (ver == 1 || ver == 2) {
                if (pos + 2 > end) break
                constructionMethod = readUInt16(buf, pos) and 0x0F
                pos += 2
            }
            if (pos + 2 + baseOffsetSize + 2 > end) break
            pos += 2 // data_reference_index
            val baseOffset = readVarUInt(buf, pos, baseOffsetSize)
            pos += baseOffsetSize
            val extentCount = readUInt16(buf, pos)
            pos += 2

            var chosenSpan: DataSpan? = null
            for (e in 0 until extentCount) {
                if (pos + indexSize + offsetSize + lengthSize > end) break
                pos += indexSize
                val extOffset = readVarUInt(buf, pos, offsetSize)
                pos += offsetSize
                val extLen = readVarUInt(buf, pos, lengthSize).toInt()
                pos += lengthSize
                if (chosenSpan == null && constructionMethod in 0..1) {
                    chosenSpan = DataSpan(
                        inIdat = constructionMethod == 1,
                        offset = baseOffset + extOffset,
                        length = extLen,
                    )
                }
            }
            if (chosenSpan != null) {
                outLocations[itemId] = chosenSpan
            }
        }
    }

    private fun parseIpma(
        buf: ByteArray,
        start: Int,
        end: Int,
        outProps: MutableMap<Int, List<Int>>,
    ) {
        if (start + 8 > end) return
        val ver = buf[start].toInt() and 0xFF
        val flags = readUInt24(buf, start + 1)
        val longPropIdx = (flags and 1) != 0
        var pos = start + 4
        val entryCount = readUInt32(buf, pos)
        pos += 4

        for (i in 0 until entryCount) {
            val itemId = if (ver < 1) {
                if (pos + 2 > end) break
                readUInt16(buf, pos).also { pos += 2 }
            } else {
                if (pos + 4 > end) break
                readUInt32(buf, pos).also { pos += 4 }
            }
            if (pos >= end) break
            val assocCount = buf[pos].toInt() and 0xFF
            pos++
            val list = ArrayList<Int>(assocCount)
            for (a in 0 until assocCount) {
                if (longPropIdx) {
                    if (pos + 2 > end) break
                    list.add(readUInt16(buf, pos) and 0x7FFF)
                    pos += 2
                } else {
                    if (pos >= end) break
                    list.add(buf[pos].toInt() and 0x7F)
                    pos++
                }
            }
            outProps[itemId] = list
        }
    }

    private fun parseBoxes(buf: ByteArray, start: Int, end: Int): List<Box> {
        val out = mutableListOf<Box>()
        var pos = start
        while (pos + 8 <= end) {
            val size32 = readUInt32(buf, pos).toLong() and 0xFFFFFFFFL
            val type = String(buf, pos + 4, 4, Charsets.ISO_8859_1)
            var hdr = 8
            var sz = size32
            if (sz == 1L) {
                if (pos + 16 > end) break
                sz = readInt64(buf, pos + 8)
                hdr = 16
            } else if (sz == 0L) {
                sz = (end - pos).toLong()
            }
            if (sz < hdr || pos + sz > end) break
            out.add(Box(type, pos + hdr, (pos + sz).toInt()))
            pos = (pos + sz).toInt()
        }
        return out
    }

    private fun readUInt16(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun readUInt24(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 16) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            (b[off + 2].toInt() and 0xFF)

    private fun readUInt32(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)

    private fun readInt64(b: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 0 until 8) {
            v = (v shl 8) or (b[off + i].toLong() and 0xFFL)
        }
        return v
    }

    private fun readVarUInt(b: ByteArray, off: Int, size: Int): Long {
        var v = 0L
        for (i in 0 until size) {
            v = (v shl 8) or (b[off + i].toLong() and 0xFFL)
        }
        return v
    }
}
