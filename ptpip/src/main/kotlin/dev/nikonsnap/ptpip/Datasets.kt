package dev.nikonsnap.ptpip

/**
 * PTP dataset models and parsers (device, storage, object).
 * All datasets are little-endian per the PTP standard.
 */

data class DeviceInfo(
    val standardVersion: Int,
    val vendorExtensionId: Long,
    val vendorExtensionVersion: Int,
    val vendorExtensionDesc: String,
    val functionalMode: Int,
    val operationsSupported: IntArray,
    val eventsSupported: IntArray,
    val devicePropertiesSupported: IntArray,
    val captureFormats: IntArray,
    val imageFormats: IntArray,
    val manufacturer: String,
    val model: String,
    val deviceVersion: String,
    val serialNumber: String,
) {
    fun supports(op: Int): Boolean = operationsSupported.contains(op)

    /** "NIKON Z 8" → "Z 8" style display name. */
    val displayName: String
        get() = model.trim().ifEmpty { manufacturer.trim() }
}

object DeviceInfoParser {
    fun parse(payload: ByteArray): DeviceInfo {
        val r = LeReader(payload)
        val standardVersion = r.u16()
        val vendorExtensionId = r.u32()
        val vendorExtensionVersion = r.u16()
        val vendorExtensionDesc = r.ptpString()
        val functionalMode = r.u16()
        val operationsSupported = r.u16Array()
        val eventsSupported = r.u16Array()
        val devicePropertiesSupported = r.u16Array()
        val captureFormats = r.u16Array()
        val imageFormats = r.u16Array()
        val manufacturer = r.ptpString()
        val model = r.ptpString()
        val deviceVersion = r.ptpString()
        val serialNumber = r.ptpString()
        return DeviceInfo(
            standardVersion, vendorExtensionId, vendorExtensionVersion, vendorExtensionDesc,
            functionalMode, operationsSupported, eventsSupported, devicePropertiesSupported,
            captureFormats, imageFormats, manufacturer, model, deviceVersion, serialNumber,
        )
    }
}

data class StorageInfo(
    val storageType: Int,
    val filesystemType: Int,
    val accessCapability: Int,
    val maxCapability: Long,
    val freeSpaceInBytes: Long,
    val freeSpaceInImages: Long,
    val storageDescription: String,
    val volumeLabel: String,
)

object StorageInfoParser {
    fun parse(payload: ByteArray): StorageInfo {
        val r = LeReader(payload)
        return StorageInfo(
            storageType = r.u16(),
            filesystemType = r.u16(),
            accessCapability = r.u16(),
            maxCapability = r.u64(),
            freeSpaceInBytes = r.u64(),
            freeSpaceInImages = r.u32(),
            storageDescription = r.ptpString(),
            volumeLabel = r.ptpString(),
        )
    }
}

data class ObjectInfo(
    val storageId: Long,
    val objectFormat: Int,
    val protectionStatus: Int,
    val objectCompressedSize: Long,
    val thumbFormat: Int,
    val thumbCompressedSize: Long,
    val thumbPixWidth: Long,
    val thumbPixHeight: Long,
    val imagePixWidth: Long,
    val imagePixHeight: Long,
    val imageBitDepth: Long,
    val parentObject: Long,
    val associationType: Int,
    val associationDesc: Long,
    val sequenceNumber: Long,
    val filename: String,
    val captureDate: String,
    val modificationDate: String,
    val keywords: String,
) {
    val isAssociation: Boolean get() = objectFormat == PtpObjectFormat.ASSOCIATION
}

object ObjectInfoParser {
    fun parse(payload: ByteArray): ObjectInfo {
        val r = LeReader(payload)
        return ObjectInfo(
            storageId = r.u32(),
            objectFormat = r.u16(),
            protectionStatus = r.u16(),
            objectCompressedSize = r.u32(),
            thumbFormat = r.u16(),
            thumbCompressedSize = r.u32(),
            thumbPixWidth = r.u32(),
            thumbPixHeight = r.u32(),
            imagePixWidth = r.u32(),
            imagePixHeight = r.u32(),
            imageBitDepth = r.u32(),
            parentObject = r.u32(),
            associationType = r.u16(),
            associationDesc = r.u32(),
            sequenceNumber = r.u32(),
            filename = r.ptpString(),
            captureDate = r.ptpString(),
            modificationDate = r.ptpString(),
            keywords = r.ptpString(),
        )
    }
}

/** PTP event delivered on the event connection. */
data class PtpEvent(
    val code: Int,
    val transactionId: Long,
    val params: List<Long>,
) {
    companion object {
        fun parse(payload: ByteArray): PtpEvent {
            val r = LeReader(payload)
            val code = r.u16()
            val txnId = r.u32()
            val params = ArrayList<Long>(3)
            while (r.remaining >= 4) params.add(r.u32())
            return PtpEvent(code, txnId, params)
        }
    }
}
