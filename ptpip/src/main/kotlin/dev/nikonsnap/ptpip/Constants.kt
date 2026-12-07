package dev.nikonsnap.ptpip

/**
 * PTP/IP and PTP constants (ISO 15740 + Nikon vendor extensions).
 *
 * Byte order note: everything on the wire — the PTP/IP packet header and all
 * PTP payloads — is little-endian. This matches libgphoto2 ("PTP over USB / IP
 * is specified to use little-endian byte order"), libpict, digiCamControl and
 * aero-shutter, all of which interoperate with real Nikon cameras.
 */
object PtpIpPacketType {
    const val INIT_CMD_REQUEST = 1
    const val INIT_CMD_ACK = 2
    const val INIT_EVENT_REQUEST = 3
    const val INIT_EVENT_ACK = 4
    const val INIT_FAIL = 5
    const val CMD_REQUEST = 6
    const val CMD_RESPONSE = 7
    const val EVENT = 8
    const val START_DATA = 9
    const val DATA = 10
    const val CANCEL_TRANSACTION = 11
    const val END_DATA = 12
    const val PROBE_REQUEST = 13
    const val PROBE_RESPONSE = 14
}

object PtpOp {
    const val GET_DEVICE_INFO = 0x1001
    const val OPEN_SESSION = 0x1002
    const val CLOSE_SESSION = 0x1003
    const val GET_STORAGE_IDS = 0x1004
    const val GET_STORAGE_INFO = 0x1005
    const val GET_NUM_OBJECTS = 0x1006
    const val GET_OBJECT_HANDLES = 0x1007
    const val GET_OBJECT_INFO = 0x1008
    const val GET_OBJECT = 0x1009
    const val GET_THUMB = 0x100A
    const val GET_DEVICE_PROP_DESC = 0x1014
    const val GET_DEVICE_PROP_VALUE = 0x1015
    const val SET_DEVICE_PROP_VALUE = 0x1016
    const val GET_PARTIAL_OBJECT = 0x101B

    // Nikon vendor operations
    const val NIKON_GET_LARGE_THUMB = 0x90C4
    const val NIKON_SET_TRANSFER_LIST_LOCK = 0x9407
    const val NIKON_GET_TRANSFER_LIST = 0x9408
    const val NIKON_ADVANCED_TRANSFER = 0x9010
}

object PtpRc {
    const val OK = 0x2001
    const val GENERAL_ERROR = 0x2002
    const val SESSION_NOT_OPEN = 0x2003
    const val INVALID_TRANSACTION_ID = 0x2004
    const val OPERATION_NOT_SUPPORTED = 0x2005
    const val PARAMETER_NOT_SUPPORTED = 0x2006
    const val INCOMPLETE_TRANSFER = 0x2007
    const val INVALID_STORAGE_ID = 0x2008
    const val INVALID_OBJECT_HANDLE = 0x2009
    const val DEVICE_PROP_NOT_SUPPORTED = 0x200A
    const val INVALID_OBJECT_FORMAT = 0x200B
    const val STORE_FULL = 0x200C
    const val STORE_NOT_AVAILABLE = 0x2013
    const val ACCESS_DENIED = 0x200F
    const val DEVICE_BUSY = 0x2019
    const val INVALID_PARAMETER = 0x201D
    const val SESSION_ALREADY_OPEN = 0x201E

    fun name(code: Int): String = when (code) {
        OK -> "OK"
        GENERAL_ERROR -> "GeneralError"
        SESSION_NOT_OPEN -> "SessionNotOpen"
        INVALID_TRANSACTION_ID -> "InvalidTransactionId"
        OPERATION_NOT_SUPPORTED -> "OperationNotSupported"
        PARAMETER_NOT_SUPPORTED -> "ParameterNotSupported"
        INCOMPLETE_TRANSFER -> "IncompleteTransfer"
        INVALID_STORAGE_ID -> "InvalidStorageId"
        INVALID_OBJECT_HANDLE -> "InvalidObjectHandle"
        DEVICE_PROP_NOT_SUPPORTED -> "DevicePropNotSupported"
        INVALID_OBJECT_FORMAT -> "InvalidObjectFormat"
        STORE_FULL -> "StoreFull"
        STORE_NOT_AVAILABLE -> "StoreNotAvailable"
        ACCESS_DENIED -> "AccessDenied"
        DEVICE_BUSY -> "DeviceBusy"
        INVALID_PARAMETER -> "InvalidParameter"
        SESSION_ALREADY_OPEN -> "SessionAlreadyOpen"
        else -> "0x%04X".format(code)
    }
}

object PtpEventCode {
    const val OBJECT_ADDED = 0x4002
    const val OBJECT_REMOVED = 0x4003
    const val STORE_ADDED = 0x4004
    const val STORE_REMOVED = 0x4005
    const val DEVICE_PROP_CHANGED = 0x4006
    const val STORE_FULL = 0x400A
    const val CAPTURE_COMPLETE = 0x400D
}

object PtpObjectFormat {
    const val UNDEFINED = 0x3000
    const val ASSOCIATION = 0x3001 // folder
    const val EXIF_JPEG = 0x3801
    const val TIFF_EP = 0x3802
    const val TIFF = 0x380D
    const val HEIF = 0x3812 // Nikon 10-bit HLG HDR HEIF (.HIF)
    const val MOV = 0x300D
    const val MP4 = 0xB982
    const val NRAW = 0xB984 // Nikon N-RAW video (.NEV, also reported as 0x3000)
    const val RED_RAW = 0xB985 // RED RAW / REDCODE RAW video (.R3D, Nikon ZR)
    const val NEF = 0xB101 // Nikon raw still

    /** Human readable short name used for UI badges. */
    fun shortName(format: Int): String = when (format) {
        ASSOCIATION -> "DIR"
        UNDEFINED, NEF -> "NEF"
        EXIF_JPEG -> "JPG"
        HEIF -> "HIF"
        MOV -> "MOV"
        MP4 -> "MP4"
        NRAW -> "N-RAW"
        RED_RAW -> "R3D"
        else -> "0x%04X".format(format)
    }

    fun isImage(format: Int): Boolean =
        format == EXIF_JPEG || format == HEIF || format == NEF || format == UNDEFINED
}

object PtpDeviceProp {
    const val BATTERY_LEVEL = 0x5001
    const val WHITE_BALANCE = 0x5005
    const val F_NUMBER = 0x5007
    const val EXPOSURE_TIME = 0x500D
    const val EXPOSURE_PROGRAM_MODE = 0x500E
    const val EXPOSURE_INDEX = 0x500F
    const val EXPOSURE_BIAS = 0x5010
    const val STILL_CAPTURE_MODE = 0x5013
}

/** Wildcard selectors. */
object PtpSelect {
    /** All storages. */
    const val ALL_STORAGES = 0xFFFFFFFFL
    /** All object formats. */
    const val ALL_FORMATS = 0L
    /** Root of a store (all objects). */
    const val ROOT_PARENT = 0xFFFFFFFFL
}

/** Fixed initiator GUID identical to Nikon's Wireless Mobile Utility: the
 *  camera recognises us as the same returning host and does not re-pair. */
val WMU_INITIATOR_GUID: ByteArray = byteArrayOf(
    0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77,
    0x88.toByte(), 0x99.toByte(), 0xaa.toByte(), 0xbb.toByte(),
    0xcc.toByte(), 0xdd.toByte(), 0xee.toByte(), 0xff.toByte(),
)

/** Well-known PTP/IP TCP port. */
const val PTPIP_PORT = 15740

/** PTP/IP protocol version 1.0. */
const val PTPIP_VERSION_1_0 = 0x00010000L

/** Nikon cameras hosting their own Wi-Fi AP self-assign 192.168.1.1. */
const val NIKON_DEFAULT_CAMERA_IP = "192.168.1.1"
