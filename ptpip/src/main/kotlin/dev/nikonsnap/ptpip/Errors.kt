package dev.nikonsnap.ptpip

import java.io.IOException

/** Thrown when the camera answers a PTP operation with a non-OK response code. */
class PtpException(
    val opCode: Int,
    val responseCode: Int,
) : IOException("PTP op 0x%04X failed: %s".format(opCode, PtpRc.name(responseCode)))

/** Thrown when the PTP/IP handshake fails or the transport is unusable. */
open class PtpTransportException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Thrown when the camera rejects the connection with Init_Fail — almost always
 * because another PTP/IP client (SnapBridge, CameraFi…) currently holds the
 * camera's single connection slot.
 */
class PtpCameraBusyException : PtpTransportException(
    "Camera rejected the connection (another app may be connected). Close SnapBridge or other camera apps and retry."
)

fun ptpError(op: Int, code: Int): PtpException = PtpException(op, code)

fun Throwable.isPtpError(code: Int): Boolean = this is PtpException && responseCode == code

fun Throwable.isRetryablePtpError(): Boolean =
    this is PtpException &&
        (responseCode == PtpRc.DEVICE_BUSY || responseCode == PtpRc.STORE_NOT_AVAILABLE)
