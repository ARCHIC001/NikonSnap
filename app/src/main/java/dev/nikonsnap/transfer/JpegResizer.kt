package dev.nikonsnap.transfer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import dev.nikonsnap.camera.CameraObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Target export specification when downloading JPEG photos from the camera.
 */
enum class JpegExportPreset(
    val targetMegapixels: Int,
    val label: String,
    val shortBadge: String,
    val detail: String,
    val jpegQuality: Int,
) {
    ORIGINAL(0, "原分辨率 JPG", "原图", "保留原始像素与完整画质", 100),
    MP_12(12, "12 MP 精选 JPG", "12MP", "高清均衡 · 适合修图与高清分享", 94),
    MP_5(5, "5 MP 轻量 JPG", "5MP", "轻量化体积 · 适合社交平台极速分享", 92),
    ;

    companion object {
        fun fromTargetMp(mp: Int): JpegExportPreset = when (mp) {
            12 -> MP_12
            5 -> MP_5
            else -> ORIGINAL
        }
    }
}

/**
 * High-quality aspect-preserving JPEG downscaler that samples via
 * [BitmapFactory.Options.inSampleSize], filters to exact even target pixel
 * dimensions, and copies core camera/GPS EXIF metadata to the exported file.
 */
object JpegResizer {

    internal val PRESERVED_EXIF_TAGS = arrayOf(
        ExifInterface.TAG_ORIENTATION,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_ISO_SPEED_RATINGS,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        "LensMake",
        "LensModel",
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_METERING_MODE,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_COPYRIGHT,
        ExifInterface.TAG_COLOR_SPACE,
    )

    /**
     * Computes even `(width, height)` pixel dimensions targeting [targetMegapixels]
     * while strictly preserving aspect ratio and never upscaling.
     */
    fun computeTargetDimensions(
        srcWidth: Int,
        srcHeight: Int,
        targetMegapixels: Int,
    ): Pair<Int, Int> {
        if (targetMegapixels <= 0 || srcWidth <= 0 || srcHeight <= 0) {
            return srcWidth to srcHeight
        }
        val srcPixels = srcWidth.toDouble() * srcHeight.toDouble()
        val targetPixels = targetMegapixels.toDouble() * 1_000_000.0
        if (srcPixels <= targetPixels * 1.03) {
            return srcWidth to srcHeight
        }
        val scale = sqrt(targetPixels / srcPixels)
        val rawW = (srcWidth * scale).roundToInt().coerceAtLeast(2)
        val rawH = (srcHeight * scale).roundToInt().coerceAtLeast(2)
        val w = (rawW - (rawW % 2)).coerceAtLeast(2)
        val h = (rawH - (rawH % 2)).coerceAtLeast(2)
        return w to h
    }

    fun computeInSampleSize(
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Int,
        dstHeight: Int,
    ): Int {
        var sample = 1
        if (srcWidth <= 0 || srcHeight <= 0 || dstWidth <= 0 || dstHeight <= 0) return sample
        while ((srcWidth / (sample * 2)) >= dstWidth && (srcHeight / (sample * 2)) >= dstHeight) {
            sample *= 2
        }
        return sample
    }

    fun outputDisplayName(originalFilename: String, preset: JpegExportPreset): String {
        if (preset == JpegExportPreset.ORIGINAL) return originalFilename
        val dotIdx = originalFilename.lastIndexOf('.')
        return if (dotIdx > 0) {
            val stem = originalFilename.substring(0, dotIdx)
            val ext = originalFilename.substring(dotIdx + 1)
            "${stem}_${preset.shortBadge}.$ext"
        } else {
            "${originalFilename}_${preset.shortBadge}.JPG"
        }
    }

    /**
     * Finds a RAW+JPG or RAW+HIF sibling in the same folder with matching base
     * stem (e.g. `DSC_0101.NEF` paired with `DSC_0101.JPG` or `DSC_0101.HIF`).
     */
    fun findPairedCompanion(
        target: CameraObject,
        folderObjects: List<CameraObject>,
    ): CameraObject? {
        val targetIsCompressedPhoto = target.isJpeg || target.isHeif
        if (!targetIsCompressedPhoto && !target.isRaw) return null
        return folderObjects.firstOrNull { candidate ->
            val candidateIsCompressedPhoto = candidate.isJpeg || candidate.isHeif
            candidate.handle != target.handle &&
                candidate.storageId == target.storageId &&
                candidate.baseStem.equals(target.baseStem, ignoreCase = true) &&
                ((targetIsCompressedPhoto && candidate.isRaw) || (target.isRaw && candidateIsCompressedPhoto))
        }
    }

    /**
     * Downscales [sourceFile] to a sibling temp JPEG matching [preset] and
     * preserves EXIF metadata. Returns [sourceFile] unmodified if no downscale
     * is needed or decoding fails.
     */
    fun resizeJpegFile(sourceFile: File, preset: JpegExportPreset): File {
        if (preset == JpegExportPreset.ORIGINAL || !sourceFile.exists()) return sourceFile

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(sourceFile.absolutePath, boundsOpts)
        val srcW = boundsOpts.outWidth
        val srcH = boundsOpts.outHeight
        if (srcW <= 0 || srcH <= 0) return sourceFile

        val (dstW, dstH) = computeTargetDimensions(srcW, srcH, preset.targetMegapixels)
        if (dstW >= srcW && dstH >= srcH) return sourceFile

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(srcW, srcH, dstW, dstH)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(sourceFile.absolutePath, decodeOpts) ?: return sourceFile
        val finalBitmap = if (decoded.width != dstW || decoded.height != dstH) {
            Bitmap.createScaledBitmap(decoded, dstW, dstH, true).also {
                if (it !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }

        val outFile = File(sourceFile.parentFile, "${sourceFile.name}.${preset.shortBadge}.tmp.jpg")
        try {
            FileOutputStream(outFile).use { stream ->
                if (!finalBitmap.compress(Bitmap.CompressFormat.JPEG, preset.jpegQuality, stream)) {
                    outFile.delete()
                    return sourceFile
                }
            }
        } finally {
            finalBitmap.recycle()
        }

        copyExifMetadata(sourceFile, outFile, dstW, dstH)
        return outFile
    }

    internal fun copyExifMetadata(
        srcFile: File,
        dstFile: File,
        dstWidth: Int,
        dstHeight: Int,
        forceNormalOrientation: Boolean = false,
        overrideExifTiffBytes: ByteArray? = null,
    ) {
        runCatching {
            val srcExif = if (overrideExifTiffBytes != null && overrideExifTiffBytes.size >= 8) {
                ExifInterface(ByteArrayInputStream(wrapTiffAsJpegForExif(overrideExifTiffBytes)))
            } else {
                ExifInterface(srcFile)
            }
            val dstExif = ExifInterface(dstFile)
            for (tag in PRESERVED_EXIF_TAGS) {
                if (forceNormalOrientation && tag == ExifInterface.TAG_ORIENTATION) continue
                srcExif.getAttribute(tag)?.let { value ->
                    dstExif.setAttribute(tag, value)
                }
            }
            if (forceNormalOrientation) {
                dstExif.setAttribute(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL.toString(),
                )
            }
            dstExif.setAttribute(ExifInterface.TAG_IMAGE_WIDTH, dstWidth.toString())
            dstExif.setAttribute(ExifInterface.TAG_IMAGE_LENGTH, dstHeight.toString())
            dstExif.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, dstWidth.toString())
            dstExif.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, dstHeight.toString())
            dstExif.saveAttributes()
        }
    }

    private fun wrapTiffAsJpegForExif(tiffBytes: ByteArray): ByteArray {
        val segLen = (2 + 6 + tiffBytes.size).coerceAtMost(65535)
        val payloadLen = segLen - 8
        val out = ByteArrayOutputStream(segLen + 6)
        out.write(0xFF)
        out.write(0xD8) // SOI
        out.write(0xFF)
        out.write(0xE1) // APP1
        out.write((segLen ushr 8) and 0xFF)
        out.write(segLen and 0xFF)
        out.write('E'.code)
        out.write('x'.code)
        out.write('i'.code)
        out.write('f'.code)
        out.write(0)
        out.write(0)
        out.write(tiffBytes, 0, payloadLen)
        out.write(0xFF)
        out.write(0xD9) // EOI
        return out.toByteArray()
    }
}
