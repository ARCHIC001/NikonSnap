package dev.nikonsnap.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nikonsnap.camera.CameraObject
import dev.nikonsnap.transfer.DownloadRequest
import dev.nikonsnap.transfer.HdrExportMode
import dev.nikonsnap.transfer.JpegExportPreset
import dev.nikonsnap.transfer.JpegResizer
import dev.nikonsnap.transfer.UltraHdrConverter
import dev.nikonsnap.ui.components.GlassDivider
import dev.nikonsnap.ui.components.GlassFilterPill
import dev.nikonsnap.ui.components.LiquidGlassPillBadge
import dev.nikonsnap.ui.components.LuminousGradientButton
import dev.nikonsnap.ui.components.rememberCameraHaptics
import dev.nikonsnap.ui.theme.MixedText
import dev.nikonsnap.ui.theme.NikonsnapColors
import dev.nikonsnap.ui.theme.NikonsnapType

private enum class PhotoBatchScopeFilter(val label: String) {
    ALL("全部照片"),
    COMPRESSED_ONLY("仅 JPG / HIF"),
    RAW_ONLY("仅 RAW"),
}

/**
 * Dedicated photo download specification sheet (JPG, Nikon `.HIF`, `.NEF` RAW):
 * completely separated from video export controls.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PhotoDownloadSheet(
    selectedItems: List<CameraObject>,
    folderObjects: List<CameraObject>,
    effectiveJpgHdrMode: HdrExportMode = HdrExportMode.NONE,
    defaultHifExportMode: HdrExportMode = HdrExportMode.HIF_TO_ULTRA_HDR,
    onConfirm: (List<DownloadRequest>) -> Unit,
    onDismiss: () -> Unit,
) {
    val photoItems = remember(selectedItems) { selectedItems.filter { !it.isVideo } }
    if (photoItems.isEmpty()) {
        onDismiss()
        return
    }
    val p = NikonsnapColors
    val haptics = rememberCameraHaptics()
    val ultraHdrSupported = remember { UltraHdrConverter.isUltraHdrSupported() }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = p.sheetSurface,
        contentColor = p.ink,
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(bottom = 26.dp),
        ) {
            if (photoItems.size == 1) {
                val primary = photoItems.first()
                val companion = remember(primary, folderObjects) {
                    JpegResizer.findPairedCompanion(primary, folderObjects)
                }
                val jpgObj = listOfNotNull(primary, companion).firstOrNull { it.isJpeg }
                val hifObj = listOfNotNull(primary, companion).firstOrNull { it.isHeif }
                val rawObj = listOfNotNull(primary, companion).firstOrNull { it.isRaw }

                val headerBadge = if (companion != null) {
                    val rawExt = rawObj?.extension?.ifEmpty { "RAW" }
                    val photoExt = jpgObj?.extension?.ifEmpty { "JPG" } ?: hifObj?.extension?.ifEmpty { "HIF" }
                    val pairLabel = listOfNotNull(rawExt, photoExt).joinToString("+")
                    if (pairLabel.isNotEmpty()) "${primary.baseStem} · $pairLabel" else primary.baseStem
                } else {
                    primary.filename
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("照片下载规格", style = NikonsnapType.sectionTitle, color = p.ink)
                    LiquidGlassPillBadge(
                        text = headerBadge,
                        cameraAccent = true,
                    )
                }
                Spacer(Modifier.height(14.dp))

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (jpgObj != null) {
                        val origDim = formatDimensionTag(jpgObj.width, jpgObj.height)
                        val jpgHdr = effectiveJpgHdrMode.isUltraHdrOutput
                        PhotoOptionRow(
                            title = "JPG · 原分辨率",
                            subtitle = listOfNotNull(
                                origDim,
                                formatBytes(jpgObj.size),
                                if (jpgHdr) "Ultra HDR" else null,
                            ).joinToString(" · "),
                            badge = if (jpgHdr) "原图·HDR" else "原图",
                            warm = true,
                            onClick = {
                                haptics.shutterRelease()
                                onConfirm(listOf(DownloadRequest(jpgObj, JpegExportPreset.ORIGINAL, effectiveJpgHdrMode)))
                            },
                        )

                        JpegExportPreset.entries
                            .filter { it != JpegExportPreset.ORIGINAL }
                            .forEach { preset ->
                                val targetDim = if (jpgObj.width > 0 && jpgObj.height > 0) {
                                    val (w, h) = JpegResizer.computeTargetDimensions(
                                        jpgObj.width.toInt(),
                                        jpgObj.height.toInt(),
                                        preset.targetMegapixels,
                                    )
                                    "${w}×${h}"
                                } else {
                                    null
                                }
                                PhotoOptionRow(
                                    title = "JPG · ${preset.targetMegapixels} MP",
                                    subtitle = listOfNotNull(
                                        targetDim,
                                        preset.detail,
                                        if (jpgHdr) "Ultra HDR" else null,
                                    ).joinToString(" · "),
                                    badge = if (jpgHdr) "${preset.shortBadge}·HDR" else preset.shortBadge,
                                    warm = false,
                                    onClick = {
                                        haptics.shutterRelease()
                                        onConfirm(listOf(DownloadRequest(jpgObj, preset, effectiveJpgHdrMode)))
                                    },
                                )
                            }
                    }

                    if (hifObj != null) {
                        var hifPreset by remember(hifObj.handle) { mutableStateOf(JpegExportPreset.ORIGINAL) }
                        if (jpgObj != null) {
                            Spacer(Modifier.height(4.dp))
                            GlassDivider()
                            Spacer(Modifier.height(4.dp))
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("分辨率", style = NikonsnapType.caption, color = p.inkSecondary)
                            LiquidGlassPillBadge(hifPreset.shortBadge, cameraAccent = true)
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            JpegExportPreset.entries.forEach { preset ->
                                GlassFilterPill(
                                    label = if (preset == JpegExportPreset.ORIGINAL) "原分辨率" else "${preset.targetMegapixels} MP",
                                    selected = hifPreset == preset,
                                    onClick = { hifPreset = preset },
                                )
                            }
                        }

                        val hifDim = if (hifObj.width > 0 && hifObj.height > 0) {
                            val (w, h) = JpegResizer.computeTargetDimensions(
                                hifObj.width.toInt(),
                                hifObj.height.toInt(),
                                hifPreset.targetMegapixels,
                            )
                            "${w}×${h}"
                        } else {
                            null
                        }

                        if (ultraHdrSupported) {
                            PhotoOptionRow(
                                title = "Ultra HDR JPG",
                                subtitle = listOfNotNull(
                                    hifDim,
                                    "10-bit HLG → Ultra HDR",
                                ).joinToString(" · "),
                                badge = "HIF→HDR",
                                warm = true,
                                selected = defaultHifExportMode == HdrExportMode.HIF_TO_ULTRA_HDR,
                                onClick = {
                                    haptics.shutterRelease()
                                    onConfirm(listOf(DownloadRequest(hifObj, hifPreset, HdrExportMode.HIF_TO_ULTRA_HDR)))
                                },
                            )
                        }

                        PhotoOptionRow(
                            title = "标准 JPG",
                            subtitle = listOfNotNull(
                                hifDim,
                                "8-bit SDR · sRGB",
                            ).joinToString(" · "),
                            badge = "HIF→JPG",
                            warm = !ultraHdrSupported,
                            selected = defaultHifExportMode == HdrExportMode.HIF_TO_SDR_JPG,
                            onClick = {
                                haptics.shutterRelease()
                                onConfirm(listOf(DownloadRequest(hifObj, hifPreset, HdrExportMode.HIF_TO_SDR_JPG)))
                            },
                        )

                        val origHifDim = formatDimensionTag(hifObj.width, hifObj.height)
                        PhotoOptionRow(
                            title = "HEIC 原档 (.heic)",
                            subtitle = listOfNotNull(
                                origHifDim,
                                formatBytes(hifObj.size),
                                "10-bit HLG",
                            ).joinToString(" · "),
                            badge = "HEIC",
                            selected = defaultHifExportMode == HdrExportMode.HIF_ARCHIVE_HEIC,
                            onClick = {
                                haptics.shutterRelease()
                                onConfirm(listOf(DownloadRequest(hifObj, JpegExportPreset.ORIGINAL, HdrExportMode.HIF_ARCHIVE_HEIC)))
                            },
                        )

                        PhotoOptionRow(
                            title = "HIF 原档 (.HIF)",
                            subtitle = listOfNotNull(
                                origHifDim,
                                formatBytes(hifObj.size),
                                "10-bit HLG",
                            ).joinToString(" · "),
                            badge = "HIF",
                            selected = defaultHifExportMode == HdrExportMode.HIF_ARCHIVE_HIF,
                            onClick = {
                                haptics.shutterRelease()
                                onConfirm(listOf(DownloadRequest(hifObj, JpegExportPreset.ORIGINAL, HdrExportMode.HIF_ARCHIVE_HIF)))
                            },
                        )
                    }

                    if (rawObj != null) {
                        val ext = rawObj.extension.ifEmpty { "RAW" }
                        PhotoOptionRow(
                            title = "RAW ($ext)",
                            subtitle = listOfNotNull(
                                formatDimensionTag(rawObj.width, rawObj.height),
                                formatBytes(rawObj.size),
                            ).joinToString(" · "),
                            badge = ext,
                            warm = jpgObj == null && hifObj == null,
                            onClick = {
                                haptics.shutterRelease()
                                onConfirm(listOf(DownloadRequest(rawObj, JpegExportPreset.ORIGINAL, HdrExportMode.NONE)))
                            },
                        )
                    }
                }
            } else {
                var selectedPreset by remember { mutableStateOf(JpegExportPreset.ORIGINAL) }
                var scopeFilter by remember { mutableStateOf(PhotoBatchScopeFilter.ALL) }
                var batchHifMode by remember(defaultHifExportMode) {
                    mutableStateOf(
                        if (!ultraHdrSupported && defaultHifExportMode == HdrExportMode.HIF_TO_ULTRA_HDR) {
                            HdrExportMode.HIF_TO_SDR_JPG
                        } else {
                            defaultHifExportMode
                        }
                    )
                }

                val jpgCount = photoItems.count { it.isJpeg }
                val hifCount = photoItems.count { it.isHeif }
                val rawCount = photoItems.count { it.isRaw }
                val hasMixedPhotoRaw = (jpgCount + hifCount) > 0 && rawCount > 0

                val filteredItems = remember(photoItems, scopeFilter) {
                    when (scopeFilter) {
                        PhotoBatchScopeFilter.ALL -> photoItems
                        PhotoBatchScopeFilter.COMPRESSED_ONLY -> photoItems.filter { it.isJpeg || it.isHeif }
                        PhotoBatchScopeFilter.RAW_ONLY -> photoItems.filter { it.isRaw }
                    }
                }
                val activeJpgCount = filteredItems.count { it.isJpeg }
                val activeHifCount = filteredItems.count { it.isHeif }
                val hifNeedsResize = activeHifCount > 0 &&
                    (batchHifMode == HdrExportMode.HIF_TO_ULTRA_HDR || batchHifMode == HdrExportMode.HIF_TO_SDR_JPG)
                val showResolutionPicker = activeJpgCount > 0 || hifNeedsResize
                val hasRaw = filteredItems.any { it.isRaw }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("批量照片下载", style = NikonsnapType.sectionTitle, color = p.ink)
                    LiquidGlassPillBadge("已选 ${photoItems.size} 张", cameraAccent = true, glowing = true)
                }
                Spacer(Modifier.height(10.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (jpgCount > 0) LiquidGlassPillBadge("JPG ×$jpgCount", cameraAccent = true)
                    if (hifCount > 0) LiquidGlassPillBadge("HIF HDR ×$hifCount", glowing = true, warm = true, cameraAccent = true)
                    if (rawCount > 0) LiquidGlassPillBadge("RAW ×$rawCount", cameraAccent = true)
                }

                if (hasMixedPhotoRaw) {
                    Spacer(Modifier.height(16.dp))
                    Text("下载范围", style = NikonsnapType.caption, color = p.inkSecondary)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PhotoBatchScopeFilter.entries.forEach { scope ->
                            GlassFilterPill(
                                label = scope.label,
                                selected = scopeFilter == scope,
                                onClick = { scopeFilter = scope },
                            )
                        }
                    }
                }

                if (activeHifCount > 0) {
                    Spacer(Modifier.height(16.dp))
                    Text("HIF 导出格式", style = NikonsnapType.caption, color = p.inkSecondary)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        HdrExportMode.hifModes
                            .filter { ultraHdrSupported || it != HdrExportMode.HIF_TO_ULTRA_HDR }
                            .forEach { mode ->
                                GlassFilterPill(
                                    label = when (mode) {
                                        HdrExportMode.HIF_TO_ULTRA_HDR -> "Ultra HDR JPG"
                                        HdrExportMode.HIF_TO_SDR_JPG -> "标准 JPG"
                                        HdrExportMode.HIF_ARCHIVE_HEIC -> ".heic"
                                        else -> ".HIF 原档"
                                    },
                                    selected = batchHifMode == mode,
                                    onClick = { batchHifMode = mode },
                                )
                            }
                    }
                }

                if (showResolutionPicker) {
                    Spacer(Modifier.height(16.dp))
                    Text("输出分辨率", style = NikonsnapType.caption, color = p.inkSecondary)
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        JpegExportPreset.entries.forEach { preset ->
                            val isSelected = selectedPreset == preset
                            PhotoOptionRow(
                                title = if (preset == JpegExportPreset.ORIGINAL) "原分辨率" else "${preset.targetMegapixels} MP",
                                subtitle = listOfNotNull(
                                    preset.detail,
                                    if (effectiveJpgHdrMode.isUltraHdrOutput) "Ultra HDR" else null,
                                ).joinToString(" · "),
                                badge = preset.shortBadge,
                                warm = isSelected,
                                selected = isSelected,
                                onClick = {
                                    haptics.dialDetent()
                                    selectedPreset = preset
                                },
                            )
                        }
                    }
                }

                if (hasRaw) {
                    Spacer(Modifier.height(10.dp))
                    MixedText(
                        text = "RAW 保持原档",
                        style = NikonsnapType.caption,
                        color = p.inkSecondary,
                    )
                }

                Spacer(Modifier.height(18.dp))
                LuminousGradientButton(
                    text = "开始下载 (${filteredItems.size} 张照片)",
                    enabled = filteredItems.isNotEmpty(),
                    icon = Icons.Rounded.Download,
                    warm = true,
                    onClick = {
                        haptics.shutterRelease()
                        val requests = filteredItems.map { item ->
                            when {
                                item.isJpeg -> DownloadRequest(item, selectedPreset, effectiveJpgHdrMode)
                                item.isHeif -> {
                                    val p2 = if (hifNeedsResize) selectedPreset else JpegExportPreset.ORIGINAL
                                    DownloadRequest(item, p2, batchHifMode)
                                }
                                else -> DownloadRequest(item, JpegExportPreset.ORIGINAL, HdrExportMode.NONE)
                            }
                        }
                        onConfirm(requests)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun PhotoOptionRow(
    title: String,
    subtitle: String,
    badge: String,
    warm: Boolean = false,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val p = NikonsnapColors
    val shape = RoundedCornerShape(18.dp)
    val bg = when {
        selected -> Brush.verticalGradient(listOf(p.goldStart.copy(alpha = 0.14f), p.goldStart.copy(alpha = 0.06f)))
        else -> Brush.verticalGradient(listOf(p.glassFillTop, p.glassFillBottom))
    }
    val border = when {
        selected -> Brush.verticalGradient(listOf(p.goldStart.copy(alpha = 0.65f), p.goldEnd.copy(alpha = 0.35f)))
        else -> Brush.verticalGradient(listOf(p.glassBorderTop, p.glassBorderBottom))
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .border(0.9.dp, border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            MixedText(
                text = title,
                style = NikonsnapType.rowTitle,
                color = p.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            MixedText(
                text = subtitle,
                style = NikonsnapType.caption,
                color = p.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        LiquidGlassPillBadge(
            text = badge,
            glowing = warm || selected,
            warm = warm || selected,
            cameraAccent = true,
        )
    }
}

internal fun formatDimensionTag(width: Long, height: Long): String? =
    if (width > 0L && height > 0L) "${width}×${height}" else null
