package dev.nikonsnap.mockcamera

import dev.nikonsnap.ptpip.PTPIP_PORT
import java.awt.Color
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.geom.GeneralPath
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

private data class SlotPreset(
    val description: String,
    val volumeLabel: String,
    val maxGb: Long,
    val freeGb: Long,
    val folderNames: List<String>,
)

private data class CameraBodyPreset(
    val key: String,
    val model: String,
    val serial: String,
    val photoW: Long,
    val photoH: Long,
    val slots: List<SlotPreset>,
)

private fun presetFor(rawKey: String): CameraBodyPreset {
    val norm = rawKey.lowercase().replace(Regex("[\\s\\-_]+"), "")
    val table = listOf(
        CameraBodyPreset(
            key = "z8",
            model = "NIKON Z 8",
            serial = "8004291",
            photoW = 8256,
            photoH = 5504,
            slots = listOf(
                SlotPreset("CFexpress Type B", "NIKON Z 8", 256, 148, listOf("100Z8_01", "101Z8_02")),
                SlotPreset("SDXC UHS-II", "BACKUP", 128, 82, listOf("102Z8_SD")),
            ),
        ),
        CameraBodyPreset(
            key = "z9",
            model = "NIKON Z 9",
            serial = "9001820",
            photoW = 8256,
            photoH = 5504,
            slots = listOf(
                SlotPreset("CFexpress Type B", "NIKON Z 9", 512, 310, listOf("100Z9_01")),
                SlotPreset("CFexpress Type B", "BACKUP", 256, 190, listOf("101Z9_02")),
            ),
        ),
        CameraBodyPreset(
            key = "z6iii",
            model = "NIKON Z 6_3",
            serial = "6302195",
            photoW = 6048,
            photoH = 4032,
            slots = listOf(
                SlotPreset("CFexpress Type B", "NIKON Z 6_3", 256, 184, listOf("100Z6301")),
                SlotPreset("SDXC UHS-II", "BACKUP", 128, 94, listOf("101Z63SD")),
            ),
        ),
        CameraBodyPreset(
            key = "zf",
            model = "NIKON Z f",
            serial = "7100518",
            photoW = 6048,
            photoH = 4032,
            slots = listOf(
                SlotPreset("SDXC UHS-II", "NIKON Z f", 128, 76, listOf("100ZF_01")),
                SlotPreset("microSDXC", "SLOT 2", 64, 48, listOf("101ZF_MS")),
            ),
        ),
        CameraBodyPreset(
            key = "zr",
            model = "NIKON ZR",
            serial = "7900312",
            photoW = 6048,
            photoH = 4032,
            slots = listOf(
                SlotPreset("CFexpress Type B", "NIKON ZR", 512, 340, listOf("100ZR_01")),
                SlotPreset("microSDXC", "PROXY", 128, 96, listOf("101ZR_PX")),
            ),
        ),
        CameraBodyPreset(
            key = "z5ii",
            model = "NIKON Z 5_2",
            serial = "5501128",
            photoW = 6048,
            photoH = 4032,
            slots = listOf(
                SlotPreset("SDXC UHS-II", "NIKON Z 5_2", 128, 88, listOf("100Z5_2A")),
                SlotPreset("SDXC UHS-II", "BACKUP", 128, 92, listOf("101Z5_2B")),
            ),
        ),
        CameraBodyPreset(
            key = "z50ii",
            model = "NIKON Z 50_2",
            serial = "5201944",
            photoW = 5568,
            photoH = 3712,
            slots = listOf(
                SlotPreset("SDXC UHS-II", "NIKON Z50II", 128, 96, listOf("100Z50_2")),
            ),
        ),
        CameraBodyPreset(
            key = "zfc",
            model = "NIKON Z fc",
            serial = "4108832",
            photoW = 5568,
            photoH = 3712,
            slots = listOf(
                SlotPreset("SDXC UHS-I", "NIKON Z fc", 64, 41, listOf("100ZFC01")),
            ),
        ),
        CameraBodyPreset(
            key = "z30",
            model = "NIKON Z 30",
            serial = "3007721",
            photoW = 5568,
            photoH = 3712,
            slots = listOf(
                SlotPreset("SDXC UHS-I", "NIKON Z 30", 64, 52, listOf("100Z3001")),
            ),
        ),
        CameraBodyPreset(
            key = "z6",
            model = "NIKON Z 6",
            serial = "6004410",
            photoW = 6048,
            photoH = 4032,
            slots = listOf(
                SlotPreset("XD:  ", "NIKON Z 6", 64, 38, listOf("100NCZ_6")),
            ),
        ),
    )
    return table.firstOrNull { it.key == norm }
        ?: table.first()
}

/**
 * Standalone multi-model Nikon Z-series PTP/IP simulator for local UI/emulator testing.
 * Supports `--port=<port>` / `--model=<preset>` or positional `[port] [preset]`.
 */
fun main(args: Array<String>) {
    var port = PTPIP_PORT
    var modelKey = "z8"
    val positional = mutableListOf<String>()
    for (arg in args) {
        when {
            arg.startsWith("--port=") -> arg.substringAfter('=').toIntOrNull()?.let { port = it }
            arg.startsWith("--model=") -> modelKey = arg.substringAfter('=')
            else -> positional += arg
        }
    }
    if (positional.isNotEmpty()) {
        val firstAsPort = positional[0].toIntOrNull()
        if (firstAsPort != null) {
            port = firstAsPort
            if (positional.size >= 2) modelKey = positional[1]
        } else {
            modelKey = positional[0]
            if (positional.size >= 2) positional[1].toIntOrNull()?.let { port = it }
        }
    }

    val preset = presetFor(modelKey)
    val server = MockCameraServer(
        model = preset.model,
        manufacturer = "NIKON CORPORATION",
        serial = preset.serial,
        bindHost = "0.0.0.0",
        listenPort = port,
        populateDefaults = false,
        hierarchicalMode = true,
    ).apply {
        chunkSize = 128 * 1024
        chunkDelayMs = 15 // ~6–8 MB/s realistic Wi-Fi speed for visible progress/ETA
    }

    data class Spec(
        val format: Int,
        val name: String,
        val date: String,
        val scene: Int,
        val payloadMb: Int,
        val markQueue: Boolean = false,
        val width: Long = preset.photoW,
        val height: Long = preset.photoH,
    )

    val primaryFolderItems = listOf(
        Spec(MockCameraServer.PtpObjectFormatJpeg, "DSC_0101.JPG", "2026:08:01 06:42:18", 0, 5, markQueue = true),
        Spec(MockCameraServer.PtpObjectFormatNef, "DSC_0101.NEF", "2026:08:01 06:42:18", 0, 10),
        Spec(MockCameraServer.PtpObjectFormatJpeg, "DSC_0102.JPG", "2026:08:01 07:15:04", 1, 4, markQueue = true),
        Spec(MockCameraServer.PtpObjectFormatJpeg, "DSC_0103.JPG", "2026:08:01 18:54:33", 2, 6),
        Spec(MockCameraServer.PtpObjectFormatNef, "DSC_0104.NEF", "2026:08:01 19:21:10", 3, 12, markQueue = true),
        Spec(MockCameraServer.PtpObjectFormatHeif, "DSC_0105.HIF", "2026:08:02 09:12:45", 4, 6, markQueue = true),
        Spec(MockCameraServer.PtpObjectFormatJpeg, "DSC_0106.JPG", "2026:08:02 14:30:11", 5, 4),
        Spec(MockCameraServer.PtpObjectFormatMov, "DSC_0107.MOV", "2026:08:02 17:08:52", 6, 14, width = 3840, height = 2160),
        Spec(MockCameraServer.PtpObjectFormatJpeg, "DSC_0108.JPG", "2026:08:02 21:40:09", 7, 5, markQueue = true),
        Spec(MockCameraServer.PtpObjectFormatUndefined, "DSC_0109.NEV", "2026:08:02 22:15:30", 8, 16, width = 8256, height = 4644),
    )
    val secondaryFolderItems = listOf(
        Spec(MockCameraServer.PtpObjectFormatJpeg, "DSC_0201.JPG", "2026:08:03 08:05:19", 8, 5),
        Spec(MockCameraServer.PtpObjectFormatNef, "DSC_0201.NEF", "2026:08:03 08:05:19", 8, 9),
        Spec(MockCameraServer.PtpObjectFormatJpeg, "DSC_0202.JPG", "2026:08:03 11:22:47", 9, 6),
        Spec(MockCameraServer.PtpObjectFormatUndefined, "A001_C001.R3D", "2026:08:03 14:20:00", 6, 18, width = 6048, height = 3402),
    )
    val slot2Items = listOf(
        Spec(MockCameraServer.PtpObjectFormatJpeg, "DSC_0901.JPG", "2026:08:03 16:40:00", 2, 4),
        Spec(MockCameraServer.PtpObjectFormatNef, "DSC_0902.NEF", "2026:08:03 16:45:12", 5, 8),
        Spec(MockCameraServer.PtpObjectFormatJpeg, "DSC_0903.JPG", "2026:08:03 20:10:05", 7, 5),
    )

    fun populate(storageId: Long, parent: Long, specs: List<Spec>) {
        for (s in specs) {
            val thumb = renderSceneJpeg(320, 240, s.scene, quality = 0.84f)
            val large = renderSceneJpeg(960, 640, s.scene, quality = 0.90f)
            val full = buildFullPayload(s.format, s.scene, targetBytes = s.payloadMb * 1024 * 1024)
            val handle = server.addObject(
                format = s.format,
                filename = s.name,
                data = full,
                captureDate = s.date,
                width = s.width,
                height = s.height,
                storageId = storageId,
                parentHandle = parent,
                thumbData = thumb,
                largeThumbData = large,
            )
            if (s.markQueue) server.markForTransfer(handle)
        }
    }

    preset.slots.forEachIndexed { slotIdx, slot ->
        val storageId = ((slotIdx + 1).toLong() shl 16) or 1L
        val gib = 1024L * 1024 * 1024
        server.addStorage(
            MockCameraServer.MockStorage(
                id = storageId,
                description = slot.description,
                volumeLabel = slot.volumeLabel,
                maxBytes = slot.maxGb * gib,
                freeBytes = slot.freeGb * gib,
            )
        )
        val dcim = server.addFolder(storageId, "DCIM")
        slot.folderNames.forEachIndexed { folderIdx, folderName ->
            val folderHandle = server.addFolder(storageId, folderName, dcim)
            val items = when {
                slotIdx == 0 && folderIdx == 0 -> primaryFolderItems
                slotIdx == 0 -> secondaryFolderItems
                else -> slot2Items
            }
            populate(storageId, folderHandle, items)
        }
    }

    server.start()
    println("Mock ${preset.model} listening on 0.0.0.0:${server.port} (Emulator host IP: 10.0.2.2:${server.port})")
    Thread.currentThread().join()
}

private fun buildFullPayload(format: Int, scene: Int, targetBytes: Int): ByteArray {
    if (format != MockCameraServer.PtpObjectFormatJpeg) {
        return ByteArray(targetBytes) { ((it + scene * 31) % 251).toByte() }
    }
    val baseJpeg = renderSceneJpeg(4400, 2934, scene, quality = 0.94f)
    if (baseJpeg.size >= targetBytes) return baseJpeg
    // Pad inside a valid JPEG COM (0xFFFE) segment right before EOI (0xFFD9) so
    // the file remains a valid high-resolution JPEG viewable in MediaStore.
    val extra = targetBytes - baseJpeg.size
    val out = ByteArrayOutputStream(targetBytes + 128)
    out.write(baseJpeg, 0, baseJpeg.size - 2)
    var left = extra
    val block = ByteArray(60_000) { 'N'.code.toByte() }
    while (left > 0) {
        val len = minOf(left, block.size)
        val segLen = len + 2
        out.write(0xFF)
        out.write(0xFE)
        out.write((segLen ushr 8) and 0xFF)
        out.write(segLen and 0xFF)
        out.write(block, 0, len)
        left -= len
    }
    out.write(0xFF)
    out.write(0xD9)
    return out.toByteArray()
}

private fun renderSceneJpeg(w: Int, h: Int, scene: Int, quality: Float): ByteArray {
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    val g = img.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)

    val palettes = listOf(
        Triple(Color(0x16, 0x22, 0x38), Color(0xD9, 0x6B, 0x27), Color(0xF6, 0xC6, 0x67)), // Dusk ridge
        Triple(Color(0x0E, 0x2F, 0x3F), Color(0x45, 0x7B, 0x9D), Color(0xE8, 0xDC, 0xC4)), // Coastal mist
        Triple(Color(0x0B, 0x0C, 0x14), Color(0x28, 0x22, 0x42), Color(0xFF, 0xB7, 0x4D)), // City bokeh night
        Triple(Color(0x1E, 0x2D, 0x24), Color(0x4A, 0x6B, 0x56), Color(0xD8, 0xD2, 0xC0)), // Cedar fog
        Triple(Color(0x1A, 0x1A, 0x1C), Color(0x4E, 0x4E, 0x52), Color(0xE5, 0xE5, 0xE0)), // Monochrome brutalism
        Triple(Color(0x3D, 0x1E, 0x10), Color(0xC8, 0x6D, 0x2D), Color(0xF5, 0xCF, 0x8A)), // Amber desert dunes
        Triple(Color(0x13, 0x29, 0x3D), Color(0x24, 0x7B, 0xA0), Color(0xE8, 0xF1, 0xF2)), // Alpine lake
        Triple(Color(0x1F, 0x11, 0x26), Color(0x8E, 0x3B, 0x46), Color(0xFF, 0x9F, 0x68)), // Sunset twilight
        Triple(Color(0x2B, 0x25, 0x20), Color(0x7A, 0x68, 0x55), Color(0xEE, 0xDF, 0xC6)), // Warm stone studio
        Triple(Color(0x0B, 0x1D, 0x26), Color(0x1B, 0x4D, 0x5C), Color(0x88, 0xD4, 0xAB)), // Nordic aurora
    )
    val (skyTop, skyBot, accent) = palettes[scene % palettes.size]
    g.paint = GradientPaint(0f, 0f, skyTop, 0f, h * 0.72f, skyBot)
    g.fillRect(0, 0, w, h)

    val rng = Random(scene * 997 + 42)
    // Sun / moon / bokeh glow
    val cx = w * (0.25f + rng.nextFloat() * 0.5f)
    val cy = h * (0.24f + rng.nextFloat() * 0.25f)
    val r = h * 0.14f
    for (ring in 5 downTo 1) {
        val rr = r * (0.4f + ring * 0.35f)
        g.color = Color(accent.red, accent.green, accent.blue, (26 * (6 - ring)).coerceAtMost(220))
        g.fill(Ellipse2D.Float(cx - rr, cy - rr, rr * 2, rr * 2))
    }

    if (scene % 5 == 2 || scene % 5 == 4) {
        // Bokeh / architectural geometry
        for (i in 0 until 18) {
            val bx = rng.nextFloat() * w
            val by = rng.nextFloat() * h * 0.85f
            val br = h * (0.02f + rng.nextFloat() * 0.08f)
            g.color = Color(accent.red, accent.green, accent.blue, 25 + rng.nextInt(90))
            g.fill(Ellipse2D.Float(bx - br, by - br, br * 2, br * 2))
        }
    }

    // Layered horizon ridges / foreground silhouettes
    val layers = 3
    for (layer in 0 until layers) {
        val baseY = h * (0.50f + layer * 0.14f)
        val path = GeneralPath()
        path.moveTo(0f, h.toFloat())
        path.lineTo(0f, baseY)
        val steps = 16
        for (s in 1..steps) {
            val x = w * (s.toFloat() / steps)
            val wave = sin(s * 0.65 + scene + layer * 1.4) * h * 0.06 +
                cos(s * 1.2 - layer) * h * 0.03
            path.lineTo(x, (baseY + wave).toFloat())
        }
        path.lineTo(w.toFloat(), h.toFloat())
        path.closePath()
        val shade = 0.25f + (layers - 1 - layer) * 0.22f
        g.color = Color(
            (skyTop.red * shade).toInt().coerceIn(8, 255),
            (skyTop.green * shade).toInt().coerceIn(8, 255),
            (skyTop.blue * shade).toInt().coerceIn(10, 255),
        )
        g.fill(path)
    }

    g.dispose()

    val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
    val param = writer.defaultWriteParam.apply {
        compressionMode = ImageWriteParam.MODE_EXPLICIT
        compressionQuality = quality
    }
    val baos = ByteArrayOutputStream()
    ImageIO.createImageOutputStream(baos).use { ios ->
        writer.output = ios
        writer.write(null, IIOImage(img, null, null), param)
    }
    writer.dispose()
    return baos.toByteArray()
}
