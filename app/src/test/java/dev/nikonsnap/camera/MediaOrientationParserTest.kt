package dev.nikonsnap.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class MediaOrientationParserTest {

    @Test
    fun `parses JPEG EXIF orientations 1, 3, 6, 8 and detects missing EXIF`() {
        for (orient in listOf(1, 3, 6, 8)) {
            val jpegWithExif = buildSyntheticJpeg(orient)
            assertEquals(orient, MediaOrientationParser.parseOrientation(jpegWithExif))
            assertTrue(MediaOrientationParser.hasExplicitJpegOrientationTag(jpegWithExif))
        }

        val strippedThumbJpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xE0.toByte(), 0x00, 0x06, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(),
            0xFF.toByte(), 0xD9.toByte(),
        )
        assertFalse(MediaOrientationParser.hasExplicitJpegOrientationTag(strippedThumbJpeg))
        assertEquals(1, MediaOrientationParser.parseOrientation(strippedThumbJpeg))
    }

    @Test
    fun `parses HEIF irot box and MOV tkhd display matrices accurately`() {
        // HEIF irot angle codes: 0->1, 1(90 CCW)->8(270 CW), 2(180)->3, 3(270 CCW)->6(90 CW)
        assertEquals(1, MediaOrientationParser.parseOrientation(buildSyntheticHeifWithIrot(0)))
        assertEquals(8, MediaOrientationParser.parseOrientation(buildSyntheticHeifWithIrot(1)))
        assertEquals(3, MediaOrientationParser.parseOrientation(buildSyntheticHeifWithIrot(2)))
        assertEquals(6, MediaOrientationParser.parseOrientation(buildSyntheticHeifWithIrot(3)))

        // MOV/MP4 tkhd rotation matrices (a, b, c, d in 16.16 fixed point)
        assertEquals(1, MediaOrientationParser.parseOrientation(buildSyntheticMovWithMatrix(1, 0, 0, 1)))
        assertEquals(6, MediaOrientationParser.parseOrientation(buildSyntheticMovWithMatrix(0, 1, -1, 0)))
        assertEquals(3, MediaOrientationParser.parseOrientation(buildSyntheticMovWithMatrix(-1, 0, 0, -1)))
        assertEquals(8, MediaOrientationParser.parseOrientation(buildSyntheticMovWithMatrix(0, -1, 1, 0)))
    }

    @Test
    fun `parses real Nikon Z8 portrait and landscape headers from first 16 KiB`() {
        val dir = File("/Users/archicyan/Documents/nikon/releasetest")
        if (!dir.isDirectory) return

        val expected = listOf(
            "DSC_1528.JPG" to 1,
            "DSC_1528.NEF" to 1,
            "DSC_1548.JPG" to 8,
            "DSC_1548.NEF" to 8,
            "DSC_1681.JPG" to 8,
            "DSC_1681.NEF" to 8,
            "DSC_1691.JPG" to 1,
            "DSC_1635.MOV" to 1,
        )
        for ((name, expOrient) in expected) {
            val f = File(dir, name)
            if (!f.exists()) continue
            val head = f.inputStream().use { inp ->
                val buf = ByteArray(16_384)
                val n = inp.read(buf)
                if (n < buf.size) buf.copyOf(n.coerceAtLeast(0)) else buf
            }
            assertEquals("Wrong orientation for $name", expOrient, MediaOrientationParser.parseOrientation(head))
        }
    }

    private fun buildSyntheticJpeg(orientation: Int): ByteArray {
        val tiff = buildLittleEndianTiff(orientation)
        val segLen = 2 + 6 + tiff.size
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte()))
        out.write((segLen ushr 8) and 0xFF)
        out.write(segLen and 0xFF)
        out.write("Exif\u0000\u0000".toByteArray(Charsets.US_ASCII))
        out.write(tiff)
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    private fun buildLittleEndianTiff(orientation: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 0x2A, 0x00))
        writeU32Le(out, 8)
        writeU16Le(out, 1) // 1 IFD entry
        writeU16Le(out, 0x0112) // Orientation
        writeU16Le(out, 3) // SHORT
        writeU32Le(out, 1)
        writeU16Le(out, orientation)
        writeU16Le(out, 0)
        writeU32Le(out, 0)
        return out.toByteArray()
    }

    private fun buildSyntheticHeifWithIrot(angle: Int): ByteArray {
        val irot = box("irot", byteArrayOf(angle.toByte()))
        val ipco = box("ipco", irot)
        val iprp = box("iprp", ipco)
        val meta = fullBox("meta", 0, 0, iprp)
        val ftyp = box("ftyp", "heix\u0000\u0000\u0000\u0000mif1heix".toByteArray(Charsets.US_ASCII))
        return ftyp + meta
    }

    private fun buildSyntheticMovWithMatrix(a: Int, b: Int, c: Int, d: Int): ByteArray {
        val tkhdPayload = ByteArrayOutputStream()
        // v0 header: 4B flags=0, 4B create, 4B mod, 4B id, 4B res, 4B dur, 8B res, 2B layer, 2B alt, 2B vol, 2B res = 36 bytes after version/flags -> total 40 bytes after box payload start (version+flags included in fullBox!)
        // In fullBox, payload passed starts AFTER 4B version+flags; tkhd reads matrixOffset = payloadStart + 40 (so 36 bytes after v+flags).
        tkhdPayload.write(ByteArray(36))
        // 3x3 fixed 16.16 matrix: [a, b, 0, c, d, 0, 0, 0, 1]
        writeI32Be(tkhdPayload, a shl 16)
        writeI32Be(tkhdPayload, b shl 16)
        writeI32Be(tkhdPayload, 0)
        writeI32Be(tkhdPayload, c shl 16)
        writeI32Be(tkhdPayload, d shl 16)
        writeI32Be(tkhdPayload, 0)
        writeI32Be(tkhdPayload, 0)
        writeI32Be(tkhdPayload, 0)
        writeI32Be(tkhdPayload, 1 shl 16)
        // Visual track dimensions 1920x1080 in 16.16
        writeI32Be(tkhdPayload, 1920 shl 16)
        writeI32Be(tkhdPayload, 1080 shl 16)

        val tkhd = fullBox("tkhd", 0, 0, tkhdPayload.toByteArray())
        val trak = box("trak", tkhd)
        val moov = box("moov", trak)
        val ftyp = box("ftyp", "qt  \u0000\u0000\u0000\u0000qt  ".toByteArray(Charsets.US_ASCII))
        return ftyp + moov
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val size = 8 + payload.size
        val out = ByteArrayOutputStream(size)
        writeI32Be(out, size)
        out.write(type.toByteArray(Charsets.US_ASCII))
        out.write(payload)
        return out.toByteArray()
    }

    private fun fullBox(type: String, version: Int, flags: Int, payload: ByteArray): ByteArray {
        val body = ByteArrayOutputStream(4 + payload.size)
        body.write(version)
        body.write((flags ushr 16) and 0xFF)
        body.write((flags ushr 8) and 0xFF)
        body.write(flags and 0xFF)
        body.write(payload)
        return box(type, body.toByteArray())
    }

    private fun writeU16Le(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
    }

    private fun writeU32Le(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 24) and 0xFF)
    }

    private fun writeI32Be(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }
}