package dev.nikonsnap.transfer

import dev.nikonsnap.data.LutCategory
import dev.nikonsnap.data.LutRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs

class CubeLutTest {

    @Test
    fun `parses synthetic 33x CRLF cube with domain scaling and rejects 1D LUT`() {
        val n = 4
        val sb = StringBuilder()
        sb.append("TITLE \"Test Asymmetric\"\r\n")
        sb.append("# comment line\r\n")
        sb.append("LUT_3D_SIZE $n\r\n")
        sb.append("DOMAIN_MIN 0.0 0.0 0.0\r\n")
        sb.append("DOMAIN_MAX 1.0 1.0 1.0\r\n")
        for (b in 0 until n) {
            for (g in 0 until n) {
                for (r in 0 until n) {
                    // Swap R and B in output to make axis order unambiguously testable
                    val rf = b.toFloat() / (n - 1)
                    val gf = g.toFloat() / (n - 1)
                    val bf = r.toFloat() / (n - 1)
                    sb.append("$rf $gf $bf\r\n")
                }
            }
        }

        val lut = CubeLut.parseCube(ByteArrayInputStream(sb.toString().toByteArray()), fallbackTitle = "Fallback")
        assertEquals(4, lut.size)
        assertEquals("Test Asymmetric", lut.title)

        // Input pure Red (1,0,0) -> output Blue (0,0,1)
        val outRgb = FloatArray(3)
        lut.sampleTrilinear(1f, 0f, 0f, outRgb)
        assertEquals(0f, outRgb[0], 1e-4f)
        assertEquals(0f, outRgb[1], 1e-4f)
        assertEquals(1f, outRgb[2], 1e-4f)

        // Verify Media3 [r][g][b] axis orientation matches sampleTrilinear
        val m3 = lut.toMedia3Cube()
        val px = m3[n - 1][0][0]
        assertEquals(0, (px ushr 16) and 0xFF)
        assertEquals(0, (px ushr 8) and 0xFF)
        assertEquals(255, px and 0xFF)

        val lut1d = "LUT_1D_SIZE 4\n0 0 0\n0.3 0.3 0.3\n0.6 0.6 0.6\n1 1 1\n"
        var threw = false
        try {
            CubeLut.parseCube(ByteArrayInputStream(lut1d.toByteArray()))
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected 1D LUT to be rejected", threw)
    }

    @Test
    fun `resamples 65x cube to 33x and preserves binary round-trip accuracy`() {
        val n = 65
        val sb = StringBuilder("LUT_3D_SIZE $n\n")
        for (b in 0 until n) {
            for (g in 0 until n) {
                for (r in 0 until n) {
                    val rf = (r.toFloat() / (n - 1)) * 0.8f + 0.1f
                    val gf = g.toFloat() / (n - 1)
                    val bf = 1f - (b.toFloat() / (n - 1)) * 0.5f
                    sb.append("$rf $gf $bf\n")
                }
            }
        }
        val parsed = CubeLut.parseCube(ByteArrayInputStream(sb.toString().toByteArray()), targetSize = 33)
        assertEquals(33, parsed.size)

        val baos = ByteArrayOutputStream()
        parsed.writeBinary(baos)
        val reloaded = CubeLut.readBinary(ByteArrayInputStream(baos.toByteArray()), title = parsed.title)
        assertEquals(parsed.size, reloaded.size)
        var maxErr = 0f
        for (i in parsed.data.indices) {
            val err = abs(parsed.data[i] - reloaded.data[i])
            if (err > maxErr) maxErr = err
        }
        assertTrue("Binary quantization error $maxErr exceeded 1e-4", maxErr < 1e-4f)
    }

    @Test
    fun `bundled official and NikonSnap self-developed nlut assets load cleanly`() {
        val assetsRoot = listOf(
            File("src/main/assets"),
            File("app/src/main/assets"),
        ).firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src/main/assets")

        val builtIns = LutRepository.BUILTIN_PRESETS
        assertEquals(10, builtIns.size)
        assertEquals("709", builtIns.first().shortTag)
        assertEquals(5, builtIns.count { it.category == LutCategory.OFFICIAL })
        assertEquals(5, builtIns.count { it.category == LutCategory.ORIGINAL })

        for (preset in builtIns) {
            val f = File(assetsRoot, preset.assetPath)
            assertTrue("Missing asset ${f.absolutePath}", f.exists())
            val lut = f.inputStream().use { CubeLut.readBinary(it, title = preset.name) }
            assertEquals(33, lut.size)
            val mid = FloatArray(3)
            lut.sampleTrilinear(0.4f, 0.4f, 0.4f, mid)
            assertTrue(mid.all { it in 0f..1f })
            if (preset.id == "builtin_red_achromic") {
                lut.sampleTrilinear(0.75f, 0.25f, 0.1f, mid)
                assertEquals(mid[0], mid[1], 0.005f)
                assertEquals(mid[1], mid[2], 0.005f)
            }
        }
    }

    @Test
    fun `parses local host official, self-developed, and 33x Phantom cube LUTs when present`() {
        val dirs = listOf(
            File("/Users/archicyan/Documents/nikon/NIKONLUT"),
            File("/Users/archicyan/Documents/nikon/自研 lut"),
            File("/Users/archicyan/Downloads/Nikon Z8 Z9 Phantom Arri LUTs G1/Nikon Z8 Z9 Phantom Arri LUTs G1 33x"),
        )
        for (dir in dirs) {
            if (!dir.isDirectory) continue
            val cubes = dir.listFiles { _, name -> name.endsWith(".cube", ignoreCase = true) } ?: emptyArray()
            assertTrue("Expected .cube files in $dir", cubes.isNotEmpty())
            for (cube in cubes) {
                val parsed = cube.inputStream().use {
                    CubeLut.parseCube(it, fallbackTitle = cube.nameWithoutExtension)
                }
                assertEquals("Unexpected grid size for ${cube.name}", 33, parsed.size)
                val out = FloatArray(3)
                parsed.sampleTrilinear(0.35f, 0.40f, 0.30f, out)
                assertTrue("Invalid output range for ${cube.name}", out.all { it in 0f..1f })
            }
        }
    }

    @Test
    fun `video export naming and dimension scaling behave accurately`() {
        assertEquals(
            "DSC_1635.MOV",
            VideoExportOptions.outputDisplayName("DSC_1635.MOV", 0, null),
        )
        assertEquals(
            "DSC_1635_1080p_709.mp4",
            VideoExportOptions.outputDisplayName("DSC_1635.MOV", 1080, "709"),
        )
        assertEquals(
            "DSC_1635_1080p.mp4",
            VideoExportOptions.outputDisplayName("DSC_1635.MOV", 1080, ""),
        )
        assertEquals(1920 to 1080, VideoExportOptions.computeScaledDimensions(3840, 2160, 1080))
        assertEquals(1080 to 1920, VideoExportOptions.computeScaledDimensions(2160, 3840, 1080))
        assertEquals(1920 to 1080, VideoExportOptions.computeScaledDimensions(1920, 1080, 1080))
        assertEquals(1280 to 720, VideoExportOptions.computeScaledDimensions(1280, 720, 1080))
    }

    @Test
    fun `QuickTimePcmReader parses real Nikon Z8 MOV 24-bit lpcm audio track`() {
        val mov = File("/Users/archicyan/Documents/nikon/releasetest/DSC_1635.MOV")
        if (!mov.exists()) return
        val track = QuickTimePcmReader.parse(mov)
        require(track != null) { "Expected QuickTime PCM track in ${mov.name}" }
        assertEquals(48_000, track.sampleRate)
        assertEquals(2, track.channels)
        assertEquals(24, track.bitsPerChannel)
        assertEquals(false, track.bigEndian)
        assertEquals(6, track.bytesPerFrame)
        assertEquals(645_120L, track.totalFrames)
        assertEquals(28, track.chunks.size)
    }
}
