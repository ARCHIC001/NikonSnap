package dev.nikonsnap.ptpip

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.ProtocolException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Low-level PTP/IP wire codec. All multi-byte fields are little-endian
 * (see [dev.nikonsnap.ptpip] package docs).
 */

/** A raw PTP/IP packet: 8-byte header (length, type) + payload. */
data class PtpIpPacket(val type: Int, val payload: ByteArray) {
    val length: Int get() = HEADER_SIZE + payload.size

    companion object {
        const val HEADER_SIZE = 8

        fun encode(type: Int, payload: ByteArray): ByteArray {
            val buf = ByteBuffer.allocate(HEADER_SIZE + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(HEADER_SIZE + payload.size)
            buf.putInt(type)
            buf.put(payload)
            return buf.array()
        }

        /** Reads exactly one packet from [input], blocking until complete. */
        fun readFrom(input: InputStream, maxPayload: Int = 16 * 1024 * 1024): PtpIpPacket {
            val header = readFully(input, HEADER_SIZE)
            val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val length = bb.int
            val type = bb.int
            if (length < HEADER_SIZE) throw ProtocolException("invalid packet length $length")
            val payloadLen = length - HEADER_SIZE
            if (payloadLen > maxPayload) {
                throw ProtocolException("packet payload too large ($payloadLen bytes)")
            }
            val payload = if (payloadLen > 0) readFully(input, payloadLen) else ByteArray(0)
            return PtpIpPacket(type, payload)
        }

        private fun readFully(input: InputStream, n: Int): ByteArray {
            val buf = ByteArray(n)
            var off = 0
            while (off < n) {
                val r = input.read(buf, off, n - off)
                if (r < 0) throw EOFException("stream ended after $off of $n bytes")
                off += r
            }
            return buf
        }
    }
}

/** Growable little-endian writer. */
class LeWriter(initial: Int = 32) {
    private val out = ByteArrayOutputStream(initial)

    fun u8(v: Int) { out.write(v and 0xFF) }
    fun u16(v: Int) {
        out.write(v and 0xFF); out.write((v ushr 8) and 0xFF)
    }
    fun u32(v: Long) {
        out.write((v and 0xFF).toInt()); out.write(((v ushr 8) and 0xFF).toInt())
        out.write(((v ushr 16) and 0xFF).toInt()); out.write(((v ushr 24) and 0xFF).toInt())
    }
    fun u64(v: Long) { u32(v); u32(v ushr 32) }
    fun bytes(b: ByteArray) { out.write(b) }

    /** PTP AUINT16 array. */
    fun u16Array(values: IntArray) {
        u32(values.size.toLong())
        for (v in values) u16(v)
    }

    /** PTP AUINT32 array. */
    fun u32Array(values: LongArray) {
        u32(values.size.toLong())
        for (v in values) u32(v)
    }

    /**
     * PTP dataset string: 8-bit length in *characters* + UTF-16LE code units.
     * (Not null-terminated — that only applies to PTP/IP handshake strings.)
     */
    fun ptpString(s: String) {
        val units = s.toCharArray().map { it.code }
        require(units.size <= 0xFF) { "string too long" }
        u8(units.size)
        for (u in units) u16(u)
    }

    /** UTF-16LE with terminating NUL (PTP/IP handshake format). */
    fun utf16LeNul(s: String) {
        for (ch in s) u16(ch.code)
        u16(0)
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

/** Little-endian reader over a byte array with an explicit position. */
class LeReader(private val data: ByteArray) {
    private var pos = 0

    val remaining: Int get() = data.size - pos
    fun position(): Int = pos

    fun u8(): Int {
        checkRemaining(1)
        return data[pos++].toInt() and 0xFF
    }
    fun u16(): Int {
        checkRemaining(2)
        val v = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)
        pos += 2
        return v
    }
    fun u32(): Long {
        checkRemaining(4)
        var v = 0L
        for (i in 0 until 4) v = v or ((data[pos + i].toLong() and 0xFF) shl (8 * i))
        pos += 4
        return v
    }
    fun u64(): Long {
        val lo = u32()
        val hi = u32()
        return lo or (hi shl 32)
    }
    fun bytes(n: Int): ByteArray {
        checkRemaining(n)
        val b = data.copyOfRange(pos, pos + n)
        pos += n
        return b
    }

    /** PTP dataset string: 8-bit char count + UTF-16LE. Some firmwares
     *  (Nikon) include the terminating NUL in the count — trim it. */
    fun ptpString(): String {
        val n = u8()
        checkRemaining(n * 2)
        val sb = StringBuilder(n)
        for (i in 0 until n) sb.append(u16().toChar())
        var s = sb.toString()
        while (s.endsWith('\u0000')) s = s.dropLast(1)
        return s
    }

    /** PTP AUINT16 array. */
    fun u16Array(): IntArray {
        val n = u32().toInt()
        return IntArray(n) { u16() }
    }

    /** PTP AUINT32 array. */
    fun u32Array(): LongArray {
        val n = u32().toInt()
        return LongArray(n) { u32() }
    }

    private fun checkRemaining(n: Int) {
        if (remaining < n) throw ProtocolException("dataset truncated: need $n, have $remaining")
    }
}

/** UTF-16LE null-terminated string at the start of [payload] (handshake). */
fun decodeUtf16LeNul(payload: ByteArray, offset: Int = 0): Pair<String, Int> {
    val sb = StringBuilder()
    var i = offset
    while (i + 1 < payload.size) {
        val u = (payload[i].toInt() and 0xFF) or ((payload[i + 1].toInt() and 0xFF) shl 8)
        i += 2
        if (u == 0) break
        sb.append(u.toChar())
    }
    return sb.toString() to i
}

/** Convenience for small payload writes. */
fun encodePacket(type: Int, block: LeWriter.() -> Unit): PtpIpPacket {
    val w = LeWriter()
    w.block()
    return PtpIpPacket(type, w.toByteArray())
}

fun writeFully(out: OutputStream, data: ByteArray) {
    out.write(data)
    out.flush()
}
