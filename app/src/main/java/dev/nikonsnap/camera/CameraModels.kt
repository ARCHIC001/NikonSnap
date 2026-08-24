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
    val isImage: Boolean
        get() = format == 0x3801 || format == 0xB101 || format == 0x3000

    val extension: String
        get() = filename.substringAfterLast('.', "").uppercase()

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

/** Connection state machine of the camera session. */
sealed interface SessionState {
    data object Disconnected : SessionState
    data object Discovering : SessionState
    data object Connecting : SessionState
    data class Connected(
        val model: String,
        val serial: String,
        val battery: Int?,
    ) : SessionState
    data class Reconnecting(val attempt: Int, val model: String?) : SessionState
    data class Error(val message: String, val retryable: Boolean) : SessionState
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
}
