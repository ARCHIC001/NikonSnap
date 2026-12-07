package dev.nikonsnap.camera

import dev.nikonsnap.ptpip.ObjectInfo

/** A photo/video on the camera, as seen by the app. */
data class CameraObject(
    val handle: Long,
    val storageId: Long,
    val format: Int,
    val filename: String,
    val size: Long,
    val width: Long,
    val height: Long,
    val captureDate: String,
) {
    val extension: String
        get() = filename.substringAfterLast('.', "").uppercase()

    val isNraw: Boolean
        get() = extension == "NEV" || extension == "NRAW" || format == 0xB984

    val isRedRaw: Boolean
        get() = extension == "R3D" || format == 0xB985

    val isRawVideo: Boolean
        get() = isNraw || isRedRaw

    val isHeif: Boolean
        get() = extension == "HIF" || extension == "HEIF" || extension == "HEIC" || format == 0x3812

    val isHdrPhoto: Boolean
        get() = isHeif

    val isVideo: Boolean
        get() = isRawVideo || format == 0x300D || format == 0xB982 || extension == "MOV" || extension == "MP4"

    val isJpeg: Boolean
        get() = !isHeif && !isVideo && (format == 0x3801 || extension == "JPG" || extension == "JPEG")

    val isRaw: Boolean
        get() = !isVideo && !isHeif && !isJpeg && (
            format == 0xB101 || format == 0x3000 ||
                extension == "NEF" || extension == "NRW" || extension == "DNG"
            )

    val isImage: Boolean
        get() = !isVideo && (isJpeg || isHeif || isRaw || format == 0x380D || format == 0x3802)

    val baseStem: String
        get() = filename.substringBeforeLast('.')

    val formatBadgeLabel: String
        get() = when {
            isNraw -> "N-RAW"
            isRedRaw -> "R3D"
            isHeif -> "HIF"
            else -> extension.ifEmpty { "RAW" }
        }

    companion object {
        fun fromObjectInfo(handle: Long, info: ObjectInfo): CameraObject = CameraObject(
            handle = handle,
            storageId = info.storageId,
            format = info.objectFormat,
            filename = info.filename,
            size = info.objectCompressedSize,
            width = info.imagePixWidth,
            height = info.imagePixHeight,
            captureDate = info.captureDate,
        )
    }
}

/** A folder (association) on the camera, e.g. DCIM → 100Z8_01. */
data class CameraFolder(
    val handle: Long,
    val storageId: Long,
    val name: String,
    val parentHandle: Long,
)

/** Capabilities advertised by the connected camera in DeviceInfo. */
data class CameraCapabilities(
    val supportsLargeThumb: Boolean = false,
    val supportsTransferList: Boolean = false,
    val supportsTransferListLock: Boolean = false,
    val supportsPartialObject: Boolean = true,
)

/** Connection state machine of the camera session. */
sealed interface SessionState {
    data object Disconnected : SessionState
    data object Discovering : SessionState
    data object Connecting : SessionState
    data class Connected(
        val model: String,
        val serial: String,
        val battery: Int?,
        val capabilities: CameraCapabilities = CameraCapabilities(),
    ) : SessionState
    data class Reconnecting(val attempt: Int, val model: String?) : SessionState
    data class Error(val message: String, val retryable: Boolean) : SessionState
}

/** Optical sensor format for Nikon Z-mount cameras. */
enum class SensorFormat(
    val shortLabel: String,
    val zhLabel: String,
    val opticalScale: Float,
) {
    FX("FX", "全画幅", 1.0f),
    DX("DX", "半画幅", 0.66f),
}

data class NikonCameraProfile(
    val rawModel: String,
    val displayName: String,
    val sensorFormat: SensorFormat,
)

object NikonCameraCatalog {
    private val dxZPattern = Regex("^Z(30|50|FC).*")
    private val dxDslrPattern = Regex("^D(3\\d{3}|5\\d{3}|7\\d{3}|500).*")

    fun resolve(rawModel: String?): NikonCameraProfile {
        val trimmed = rawModel?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return NikonCameraProfile("", "NIKON Z", SensorFormat.FX)
        }
        val withoutBrand = trimmed.replace(Regex("(?i)^NIKON\\s*"), "").trim()
        val upperCompact = withoutBrand.uppercase().replace(Regex("[\\s\\-_]+"), "")

        // Explicit Z-series lookup (check ZFC before ZF and Z50 before Z5!)
        return when {
            upperCompact == "Z502" || upperCompact == "Z50II" ->
                NikonCameraProfile(trimmed, "NIKON Z 50II", SensorFormat.DX)
            upperCompact == "Z50" ->
                NikonCameraProfile(trimmed, "NIKON Z 50", SensorFormat.DX)
            upperCompact == "ZFC2" || upperCompact == "ZFCII" ->
                NikonCameraProfile(trimmed, "NIKON Z fcII", SensorFormat.DX)
            upperCompact == "ZFC" ->
                NikonCameraProfile(trimmed, "NIKON Z fc", SensorFormat.DX)
            upperCompact == "Z302" || upperCompact == "Z30II" ->
                NikonCameraProfile(trimmed, "NIKON Z 30II", SensorFormat.DX)
            upperCompact == "Z30" ->
                NikonCameraProfile(trimmed, "NIKON Z 30", SensorFormat.DX)
            upperCompact == "Z92" || upperCompact == "Z9II" ->
                NikonCameraProfile(trimmed, "NIKON Z 9II", SensorFormat.FX)
            upperCompact == "Z9" ->
                NikonCameraProfile(trimmed, "NIKON Z 9", SensorFormat.FX)
            upperCompact == "Z82" || upperCompact == "Z8II" ->
                NikonCameraProfile(trimmed, "NIKON Z 8II", SensorFormat.FX)
            upperCompact == "Z8" ->
                NikonCameraProfile(trimmed, "NIKON Z 8", SensorFormat.FX)
            upperCompact == "Z72" || upperCompact == "Z7II" ->
                NikonCameraProfile(trimmed, "NIKON Z 7II", SensorFormat.FX)
            upperCompact == "Z7" ->
                NikonCameraProfile(trimmed, "NIKON Z 7", SensorFormat.FX)
            upperCompact == "Z63" || upperCompact == "Z6III" ->
                NikonCameraProfile(trimmed, "NIKON Z 6III", SensorFormat.FX)
            upperCompact == "Z62" || upperCompact == "Z6II" ->
                NikonCameraProfile(trimmed, "NIKON Z 6II", SensorFormat.FX)
            upperCompact == "Z6" ->
                NikonCameraProfile(trimmed, "NIKON Z 6", SensorFormat.FX)
            upperCompact == "Z52" || upperCompact == "Z5II" ->
                NikonCameraProfile(trimmed, "NIKON Z 5II", SensorFormat.FX)
            upperCompact == "Z5" ->
                NikonCameraProfile(trimmed, "NIKON Z 5", SensorFormat.FX)
            upperCompact == "ZF2" || upperCompact == "ZFII" ->
                NikonCameraProfile(trimmed, "NIKON Z fII", SensorFormat.FX)
            upperCompact == "ZF" ->
                NikonCameraProfile(trimmed, "NIKON Z f", SensorFormat.FX)
            upperCompact == "ZR" ->
                NikonCameraProfile(trimmed, "NIKON ZR", SensorFormat.FX)
            else -> {
                val format = if (dxZPattern.matches(upperCompact) || dxDslrPattern.matches(upperCompact)) {
                    SensorFormat.DX
                } else {
                    SensorFormat.FX
                }
                val prettySuffix = withoutBrand
                    .replace(Regex("_4\\b"), "IV")
                    .replace(Regex("_3\\b"), "III")
                    .replace(Regex("_2\\b"), "II")
                val display = if (trimmed.startsWith("NIKON", ignoreCase = true) || upperCompact.startsWith("Z")) {
                    "NIKON $prettySuffix".trim()
                } else {
                    prettySuffix.ifBlank { trimmed }
                }
                NikonCameraProfile(trimmed, display, format)
            }
        }
    }
}

/** A storage card (slot) reported by the camera: CFexpress / SD. */
data class CameraStorage(
    val id: Long,
    val description: String,
    val volumeLabel: String,
    val maxBytes: Long,
    val freeBytes: Long,
) {
    val maxGb: String
        get() = "%.0f GB".format(maxBytes / 1_000_000_000.0)

    fun displayDescription(): String {
        val clean = description.trim()
        val upper = clean.removeSuffix(":").trim().uppercase()
        return when {
            clean.isEmpty() -> "存储卡"
            upper == "XD" -> "CFexpress / XQD"
            upper == "SD" -> "SDXC"
            else -> clean
        }
    }
}
