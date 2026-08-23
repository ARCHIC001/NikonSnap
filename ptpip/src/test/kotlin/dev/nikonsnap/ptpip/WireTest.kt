package dev.nikonsnap.ptpip

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.ProtocolException

class WireTest {

    @Test
    fun `packet round trip preserves type and payload`() {
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val encoded = PtpIpPacket.encode(PtpIpPacketType.CMD_REQUEST, payload)
        assertEquals(8 + 5, encoded.size)

        val decoded = PtpIpPacket.readFrom(encoded.inputStream())
        assertEquals(PtpIpPacketType.CMD_REQUEST, decoded.type)
        assertArrayEquals(payload, decoded.payload)
    }

    @Test
    fun `header is little endian`() {
        val payload = ByteArray(0)
        val encoded = PtpIpPacket.encode(0x01020304, payload)
        // length = 8 → bytes 08 00 00 00 ; type 0x01020304 → 04 03 02 01
        assertEquals(0x08, encoded[0].toInt() and 0xFF)
        assertEquals(0x00, encoded[1].toInt() and 0xFF)
        assertEquals(0x04, encoded[4].toInt() and 0xFF)
        assertEquals(0x03, encoded[5].toInt() and 0xFF)
        assertEquals(0x02, encoded[6].toInt() and 0xFF)
        assertEquals(0x01, encoded[7].toInt() and 0xFF)
    }

    @Test
    fun `ptp string is char-count + utf16le`() {
        val w = LeWriter()
        w.ptpString("DSC_0001.JPG")
        val bytes = w.toByteArray()
        assertEquals('D'.code, bytes[1].toInt() and 0xFF)
        assertEquals(0, bytes[2].toInt()) // 'S' high byte
        val r = LeReader(bytes)
        assertEquals("DSC_0001.JPG", r.ptpString())
        assertEquals(0, r.remaining)
    }

    @Test
    fun `ptp string with non-ascii works`() {
        val w = LeWriter()
        w.ptpString("照片")
        val r = LeReader(w.toByteArray())
        assertEquals("照片", r.ptpString())
    }

    @Test
    fun `utf16LeNul decodes back`() {
        val w = LeWriter()
        w.utf16LeNul("NikonSnap")
        val bytes = w.toByteArray()
        val (s, consumed) = decodeUtf16LeNul(bytes)
        assertEquals("NikonSnap", s)
        assertEquals(bytes.size, consumed)
    }

    @Test
    fun `arrays round trip`() {
        val w = LeWriter()
        w.u32Array(longArrayOf(1L, 0xFFFFFFFFL, 42L))
        val r = LeReader(w.toByteArray())
        assertArrayEquals(longArrayOf(1L, 0xFFFFFFFFL, 42L), r.u32Array())
    }

    @Test
    fun `u64 round trip large value`() {
        val w = LeWriter()
        w.u64(0x1122334455667788L)
        val r = LeReader(w.toByteArray())
        assertEquals(0x1122334455667788L, r.u64())
    }

    @Test
    fun `truncated packet throws`() {
        assertThrows(java.io.EOFException::class.java) {
            PtpIpPacket.readFrom(byteArrayOf(0, 1, 2).inputStream())
        }
    }

    @Test
    fun `oversized packet rejected`() {
        val header = byteArrayOf(0, 0, 0, 0x40, 1, 0, 0, 0) // length 0x40000000
        assertThrows(ProtocolException::class.java) {
            PtpIpPacket.readFrom(header.inputStream(), maxPayload = 1024)
        }
    }

    @Test
    fun `event parse with params`() {
        val payload = LeWriter().apply {
            u16(PtpEventCode.OBJECT_ADDED)
            u32(7)
            u32(12345)
        }.toByteArray()
        val event = PtpEvent.parse(payload)
        assertEquals(PtpEventCode.OBJECT_ADDED, event.code)
        assertEquals(7L, event.transactionId)
        assertEquals(listOf(12345L), event.params)
    }
}
