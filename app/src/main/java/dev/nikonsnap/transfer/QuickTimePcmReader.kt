package dev.nikonsnap.transfer

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Lightweight QuickTime `.MOV` LPCM audio parser (`lpcm`, `sowt`, `twos`, `in24`, `in32`)
 * for cameras whose 24-bit uncompressed MOV audio tracks are ignored by Android framework `MediaExtractor`.
 */
object QuickTimePcmReader {

    data class PcmChunk(
        val fileOffset: Long,
        val byteLength: Int,
        val ptsUs: Long,
    )

    data class QuickTimePcmTrack(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerChannel: Int,
        val bigEndian: Boolean,
        val bytesPerFrame: Int,
        val totalFrames: Long,
        val chunks: List<PcmChunk>,
    )

    private data class StscEntry(
        val firstChunk: Long,
        val samplesPerChunk: Long,
        val sdi: Int,
    )

    private data class AudioSampleDesc(
        val sampleRate: Int,
        val channels: Int,
        val bitsPerChannel: Int,
        val bigEndian: Boolean,
        val bytesPerFrame: Int,
    )

    fun parse(movFile: File): QuickTimePcmTrack? {
        if (!movFile.exists() || movFile.length() < 32L) return null
        return runCatching {
            RandomAccessFile(movFile, "r").use { raf ->
                val len = raf.length()
                val moov = findBox(raf, 0L, len, "moov") ?: return null
                for (box in listChildBoxes(raf, moov.payloadStart, moov.end)) {
                    if (box.type != "trak") continue
                    parseTrakIfPcmAudio(raf, box.payloadStart, box.end)?.let { return it }
                }
                null
            }
        }.getOrNull()
    }

    /** Converts packed signed 16/24/32-bit PCM (LE or BE) into signed 16-bit LE PCM bytes. */
    fun convertToPcm16Le(
        src: ByteArray,
        len: Int,
        bitsPerChannel: Int,
        bigEndian: Boolean,
    ): Pair<ByteArray, Int> {
        return when (bitsPerChannel) {
            16 -> {
                val cleanLen = len and 1.inv()
                if (!bigEndian) {
                    src to cleanLen
                } else {
                    val out = ByteArray(cleanLen)
                    var i = 0
                    while (i < cleanLen) {
                        out[i] = src[i + 1]
                        out[i + 1] = src[i]
                        i += 2
                    }
                    out to cleanLen
                }
            }
            24 -> {
                val sampleCount = len / 3
                val out = ByteArray(sampleCount * 2)
                var si = 0
                var di = 0
                if (bigEndian) {
                    for (i in 0 until sampleCount) {
                        out[di++] = src[si + 1]
                        out[di++] = src[si]
                        si += 3
                    }
                } else {
                    for (i in 0 until sampleCount) {
                        out[di++] = src[si + 1]
                        out[di++] = src[si + 2]
                        si += 3
                    }
                }
                out to di
            }
            32 -> {
                val sampleCount = len / 4
                val out = ByteArray(sampleCount * 2)
                var si = 0
                var di = 0
                if (bigEndian) {
                    for (i in 0 until sampleCount) {
                        out[di++] = src[si + 1]
                        out[di++] = src[si]
                        si += 4
                    }
                } else {
                    for (i in 0 until sampleCount) {
                        out[di++] = src[si + 2]
                        out[di++] = src[si + 3]
                        si += 4
                    }
                }
                out to di
            }
            else -> src to (len and 1.inv())
        }
    }

    private data class BoxSpan(val type: String, val payloadStart: Long, val end: Long)

    private fun parseTrakIfPcmAudio(raf: RandomAccessFile, start: Long, end: Long): QuickTimePcmTrack? {
        val mdia = findBox(raf, start, end, "mdia") ?: return null
        val hdlr = findBox(raf, mdia.payloadStart, mdia.end, "hdlr") ?: return null
        if (hdlr.end - hdlr.payloadStart < 12L) return null
        val hdlrBytes = readBoxBytes(raf, hdlr)
        val subtype = String(hdlrBytes, 8, 4, Charsets.ISO_8859_1)
        if (subtype != "soun") return null

        val minf = findBox(raf, mdia.payloadStart, mdia.end, "minf") ?: return null
        val stbl = findBox(raf, minf.payloadStart, minf.end, "stbl") ?: return null

        var sampleDesc: AudioSampleDesc? = null
        var stscEntries: List<StscEntry> = emptyList()
        var fixedSampleSize = 0
        var totalFrames = 0L
        var chunkOffsets: LongArray? = null

        for (child in listChildBoxes(raf, stbl.payloadStart, stbl.end)) {
            when (child.type) {
                "stsd" -> sampleDesc = parseAudioStsd(readBoxBytes(raf, child))
                "stsc" -> stscEntries = parseStsc(readBoxBytes(raf, child))
                "stsz" -> {
                    val buf = readBoxBytes(raf, child)
                    if (buf.size >= 12) {
                        fixedSampleSize = readUInt32(buf, 4)
                        totalFrames = readUInt32(buf, 8).toLong() and 0xFFFFFFFFL
                    }
                }
                "stco" -> chunkOffsets = parseChunkOffsets(readBoxBytes(raf, child), is64Bit = false)
                "co64" -> chunkOffsets = parseChunkOffsets(readBoxBytes(raf, child), is64Bit = true)
            }
        }

        val desc = sampleDesc ?: return null
        val offsets = chunkOffsets ?: return null
        if (offsets.isEmpty() || totalFrames <= 0L || desc.sampleRate <= 0) return null

        val bytesPerFrame = if (fixedSampleSize > 0) fixedSampleSize else desc.bytesPerFrame
        if (bytesPerFrame <= 0) return null

        val entries = stscEntries.ifEmpty { listOf(StscEntry(1L, totalFrames, 1)) }
        val chunks = ArrayList<PcmChunk>(offsets.size)
        var framesConsumed = 0L
        var entryIdx = 0

        for (c0 in offsets.indices) {
            if (framesConsumed >= totalFrames) break
            val chunk1Based = c0 + 1L
            while (entryIdx + 1 < entries.size && entries[entryIdx + 1].firstChunk <= chunk1Based) {
                entryIdx++
            }
            val framesInChunk = min(entries[entryIdx].samplesPerChunk, totalFrames - framesConsumed)
            val byteLen = (framesInChunk * bytesPerFrame).toInt()
            if (byteLen > 0) {
                val ptsUs = (framesConsumed * 1_000_000L) / desc.sampleRate.toLong()
                chunks.add(PcmChunk(fileOffset = offsets[c0], byteLength = byteLen, ptsUs = ptsUs))
            }
            framesConsumed += framesInChunk
        }

        if (chunks.isEmpty()) return null
        return QuickTimePcmTrack(
            sampleRate = desc.sampleRate,
            channels = desc.channels,
            bitsPerChannel = desc.bitsPerChannel,
            bigEndian = desc.bigEndian,
            bytesPerFrame = bytesPerFrame,
            totalFrames = totalFrames,
            chunks = chunks,
        )
    }

    private fun parseAudioStsd(buf: ByteArray): AudioSampleDesc? {
        if (buf.size < 24) return null
        val entryCount = readUInt32(buf, 4)
        if (entryCount < 1) return null
        val entrySize = readUInt32(buf, 8)
        if (entrySize < 24 || 8 + entrySize > buf.size) return null
        val entry = buf.copyOfRange(8, 8 + entrySize)
        val fourcc = String(entry, 4, 4, Charsets.ISO_8859_1)
        if (fourcc !in setOf("lpcm", "sowt", "twos", "in24", "in32", "raw ")) return null

        val version = readUInt16(entry, 16)
        return if (version == 2 && entry.size >= 72) {
            val srDouble = Double.fromBits(readInt64(entry, 40))
            val channels = readUInt32(entry, 48).coerceIn(1, 8)
            val bitsPerChannel = readUInt32(entry, 56)
            val flags = readUInt32(entry, 60)
            val isFloat = (flags and 0x01) != 0
            val isBigEndian = (flags and 0x02) != 0
            if (isFloat || bitsPerChannel !in listOf(16, 24, 32)) return null
            val bytesPerPacket = readUInt32(entry, 64).let {
                if (it > 0) it else channels * (bitsPerChannel / 8)
            }
            AudioSampleDesc(
                sampleRate = srDouble.roundToInt(),
                channels = channels,
                bitsPerChannel = bitsPerChannel,
                bigEndian = isBigEndian,
                bytesPerFrame = bytesPerPacket,
            )
        } else if (entry.size >= 36) {
            val channels = readUInt16(entry, 24).coerceIn(1, 8)
            val sampleSizeBits = readUInt16(entry, 26)
            val sr = ((readUInt32(entry, 32).toLong() and 0xFFFFFFFFL) ushr 16).toInt()
            val (bits, bigEndian) = when (fourcc) {
                "sowt" -> (if (sampleSizeBits in listOf(16, 24, 32)) sampleSizeBits else 16) to false
                "twos" -> (if (sampleSizeBits in listOf(16, 24, 32)) sampleSizeBits else 16) to true
                "in24" -> 24 to true
                "in32" -> 32 to true
                else -> return null
            }
            AudioSampleDesc(
                sampleRate = sr,
                channels = channels,
                bitsPerChannel = bits,
                bigEndian = bigEndian,
                bytesPerFrame = channels * (bits / 8),
            )
        } else {
            null
        }
    }

    private fun parseStsc(buf: ByteArray): List<StscEntry> {
        if (buf.size < 8) return emptyList()
        val count = readUInt32(buf, 4)
        val out = ArrayList<StscEntry>(count.coerceAtMost(1024))
        var pos = 8
        for (i in 0 until count) {
            if (pos + 12 > buf.size) break
            val fc = readUInt32(buf, pos).toLong() and 0xFFFFFFFFL
            val spc = readUInt32(buf, pos + 4).toLong() and 0xFFFFFFFFL
            val sdi = readUInt32(buf, pos + 8)
            out.add(StscEntry(fc, spc, sdi))
            pos += 12
        }
        return out
    }

    private fun parseChunkOffsets(buf: ByteArray, is64Bit: Boolean): LongArray? {
        if (buf.size < 8) return null
        val count = readUInt32(buf, 4)
        val elemSize = if (is64Bit) 8 else 4
        if (count <= 0 || 8L + count.toLong() * elemSize > buf.size) return null
        return LongArray(count) { i ->
            val off = 8 + i * elemSize
            if (is64Bit) readInt64(buf, off) else (readUInt32(buf, off).toLong() and 0xFFFFFFFFL)
        }
    }

    private fun findBox(raf: RandomAccessFile, start: Long, end: Long, targetType: String): BoxSpan? {
        for (box in listChildBoxes(raf, start, end)) {
            if (box.type == targetType) return box
        }
        return null
    }

    private fun listChildBoxes(raf: RandomAccessFile, start: Long, end: Long): List<BoxSpan> {
        val out = mutableListOf<BoxSpan>()
        var pos = start
        val hdr = ByteArray(16)
        while (pos + 8L <= end) {
            raf.seek(pos)
            raf.readFully(hdr, 0, 8)
            val size32 = readUInt32(hdr, 0).toLong() and 0xFFFFFFFFL
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            var hdrLen = 8L
            var boxSize = size32
            if (boxSize == 1L) {
                if (pos + 16L > end) break
                raf.readFully(hdr, 8, 8)
                boxSize = readInt64(hdr, 8)
                hdrLen = 16L
            } else if (boxSize == 0L) {
                boxSize = end - pos
            }
            if (boxSize < hdrLen || pos + boxSize > end) break
            out.add(BoxSpan(type, pos + hdrLen, pos + boxSize))
            pos += boxSize
        }
        return out
    }

    private fun readBoxBytes(raf: RandomAccessFile, box: BoxSpan): ByteArray {
        val len = (box.end - box.payloadStart).toInt().coerceIn(0, 8 * 1024 * 1024)
        val buf = ByteArray(len)
        raf.seek(box.payloadStart)
        raf.readFully(buf)
        return buf
    }

    private fun readUInt16(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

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
}
