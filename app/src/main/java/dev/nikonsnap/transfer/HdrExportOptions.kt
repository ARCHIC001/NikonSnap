package dev.nikonsnap.transfer

import dev.nikonsnap.camera.CameraObject

/**
 * Output conversion & enhancement modes supported during download.
 *
 * Codes [0..2] apply to JPEG photos (off / analytical algorithm / local GMNet AI);
 * codes [3..6] apply to Nikon 10-bit HLG `.HIF` photos (Ultra HDR JPG / tone-mapped
 * SDR JPG / `.heic` rename / `.HIF` raw archive).
 */
enum class HdrExportMode(
    val code: Int,
    val shortBadge: String,
    val label: String,
    val description: String,
) {
    NONE(0, "", "关闭", "保留原始标准动态范围"),
    SDR_TO_HDR_ALGO(1, "HDR·算法", "摄影算法 HDR", "极速本地高光延展 · 零阴影抬升"),
    SDR_TO_HDR_GMNET(2, "AI HDR", "GMNet AI HDR", "智能语义高光预测 · 接近手机原生 HDR"),
    HIF_TO_ULTRA_HDR(3, "HIF→HDR", "Ultra HDR JPG", "物理 10-bit HLG 转安卓原生 HDR"),
    HIF_TO_SDR_JPG(4, "HIF→JPG", "标准 JPG（HLG 校色）", "准确色调映射防发灰 · 兼容微信与旧机型"),
    HIF_ARCHIVE_HEIC(5, "HEIC", "原始 10-bit HEIF（.heic）", "保留 10-bit 原档并改为 .heic 后缀"),
    HIF_ARCHIVE_HIF(6, "HIF", "原始 10-bit HEIF（.HIF）", "原样保留尼康 .HIF 供电脑后期"),
    ;

    val isUltraHdrOutput: Boolean
        get() = this == SDR_TO_HDR_ALGO || this == SDR_TO_HDR_GMNET || this == HIF_TO_ULTRA_HDR

    companion object {
        val jpgModes: List<HdrExportMode> = listOf(NONE, SDR_TO_HDR_ALGO, SDR_TO_HDR_GMNET)
        val jpgEngineModes: List<HdrExportMode> = listOf(SDR_TO_HDR_GMNET, SDR_TO_HDR_ALGO)
        val hifModes: List<HdrExportMode> = listOf(
            HIF_TO_ULTRA_HDR,
            HIF_TO_SDR_JPG,
            HIF_ARCHIVE_HEIC,
            HIF_ARCHIVE_HIF,
        )

        fun fromCode(code: Int): HdrExportMode = entries.firstOrNull { it.code == code } ?: NONE

        fun sanitizeForJpg(code: Int): HdrExportMode {
            val mode = fromCode(code)
            return if (mode in jpgModes) mode else NONE
        }

        fun sanitizeForJpgEngine(code: Int): HdrExportMode =
            if (code == SDR_TO_HDR_ALGO.code) SDR_TO_HDR_ALGO else SDR_TO_HDR_GMNET

        fun sanitizeForHif(code: Int): HdrExportMode {
            val mode = fromCode(code)
            return if (mode in hifModes) mode else HIF_TO_ULTRA_HDR
        }
    }
}

data class DownloadRequest(
    val item: CameraObject,
    val jpegPreset: JpegExportPreset = JpegExportPreset.ORIGINAL,
    val hdrMode: HdrExportMode = HdrExportMode.NONE,
    val videoTargetHeight: Int = 0,
    val videoLutId: String = "",
)

object HdrExportOptions {

    /**
     * Generates a collision-free gallery display name encoding resolution preset
     * and HDR enhancement mode so users can compare results side-by-side.
     */
    fun outputDisplayName(
        originalFilename: String,
        preset: JpegExportPreset,
        hdrMode: HdrExportMode,
    ): String {
        val dotIdx = originalFilename.lastIndexOf('.')
        val stem = if (dotIdx > 0) originalFilename.substring(0, dotIdx) else originalFilename
        val origExt = if (dotIdx > 0) originalFilename.substring(dotIdx + 1) else "JPG"
        val resTag = if (preset == JpegExportPreset.ORIGINAL) "" else "_${preset.shortBadge}"

        return when (hdrMode) {
            HdrExportMode.NONE -> JpegResizer.outputDisplayName(originalFilename, preset)
            HdrExportMode.SDR_TO_HDR_ALGO -> "${stem}${resTag}_HDR_Algo.$origExt"
            HdrExportMode.SDR_TO_HDR_GMNET -> "${stem}${resTag}_HDR_AI.$origExt"
            HdrExportMode.HIF_TO_ULTRA_HDR -> "${stem}${resTag}_HDR.JPG"
            HdrExportMode.HIF_TO_SDR_JPG -> "${stem}${resTag}_SDR.JPG"
            HdrExportMode.HIF_ARCHIVE_HEIC -> "${stem}.heic"
            HdrExportMode.HIF_ARCHIVE_HIF -> originalFilename
        }
    }
}
