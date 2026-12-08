package dev.nikonsnap.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.rounded.Add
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
import dev.nikonsnap.data.LutCategory
import dev.nikonsnap.data.LutPreset
import dev.nikonsnap.transfer.DownloadRequest
import dev.nikonsnap.transfer.HdrExportMode
import dev.nikonsnap.transfer.JpegExportPreset
import dev.nikonsnap.transfer.VideoExportOptions
import dev.nikonsnap.ui.components.GlassDivider
import dev.nikonsnap.ui.components.GlassFilterPill
import dev.nikonsnap.ui.components.LiquidGlassPillBadge
import dev.nikonsnap.ui.components.LiquidGlassSecondaryButton
import dev.nikonsnap.ui.components.LuminousGradientButton
import dev.nikonsnap.ui.components.rememberCameraHaptics
import dev.nikonsnap.ui.theme.MixedText
import dev.nikonsnap.ui.theme.NikonsnapColors
import dev.nikonsnap.ui.theme.NikonsnapType

private enum class VideoBatchMode(val label: String, val detail: String) {
    FHD_WITH_LUT("1080p · 还原 LUT", "保持原帧率 · Rec.709 MP4 直出分享"),
    FHD_ORIGINAL_COLOR("1080p · 保持原色", "保持原帧率 · 仅压缩体积不套 LUT"),
    ORIGINAL("视频原片", "原分辨率与编码下载"),
}

/**
 * Dedicated video download & 3D LUT transcode specification sheet.
 * Completely independent from [PhotoDownloadSheet].
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VideoDownloadSheet(
    selectedItems: List<CameraObject>,
    lutPresets: List<LutPreset>,
    initialLutId: String,
    onImportLuts: (List<Uri>, (LutPreset) -> Unit) -> Unit,
    onConfirm: (List<DownloadRequest>) -> Unit,
    onDismiss: () -> Unit,
) {
    val videoItems = remember(selectedItems) { selectedItems.filter { it.isVideo } }
    if (videoItems.isEmpty()) {
        onDismiss()
        return
    }
    val p = NikonsnapColors
    val haptics = rememberCameraHaptics()
    var activeLutId by remember(initialLutId) { mutableStateOf(initialLutId) }
    val activeLut = remember(activeLutId, lutPresets) {
        lutPresets.firstOrNull { it.id == activeLutId }
    }

    val cubePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            onImportLuts(uris) { imported ->
                activeLutId = imported.id
            }
        }
    }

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
            if (videoItems.size == 1) {
                val videoObj = videoItems.first()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("视频下载规格", style = NikonsnapType.sectionTitle, color = p.ink)
                    LiquidGlassPillBadge(videoObj.filename, cameraAccent = true)
                }
                Spacer(Modifier.height(6.dp))

                if (videoObj.isRawVideo) {
                    MixedText(
                        text = "RAW 视频保持机内无损原始码流保存",
                        style = NikonsnapType.caption,
                        color = p.inkSecondary,
                    )
                    Spacer(Modifier.height(16.dp))
                    VideoOptionRow(
                        title = if (videoObj.isNraw) "N-RAW 原始视频 (NEV)" else "RED RAW 原始视频 (R3D)",
                        subtitle = listOfNotNull(
                            formatDimensionTag(videoObj.width, videoObj.height),
                            formatBytes(videoObj.size),
                            "原样保留供桌面剪辑软件后期",
                        ).joinToString(" · "),
                        badge = videoObj.formatBadgeLabel,
                        warm = true,
                        onClick = {
                            haptics.shutterRelease()
                            onConfirm(
                                listOf(
                                    DownloadRequest(
                                        item = videoObj,
                                        jpegPreset = JpegExportPreset.ORIGINAL,
                                        hdrMode = HdrExportMode.NONE,
                                        videoTargetHeight = VideoExportOptions.TARGET_ORIGINAL,
                                        videoLutId = "",
                                    )
                                )
                            )
                        },
                    )
                } else {
                    MixedText(
                        text = "1080p 转码将严格保留拍摄原帧率，支持叠加 3D LUT 直接还原灰片",
                        style = NikonsnapType.caption,
                        color = p.inkSecondary,
                    )
                    Spacer(Modifier.height(14.dp))

                    val effectiveLut = activeLut ?: lutPresets.firstOrNull()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("选择还原 LUT", style = NikonsnapType.caption, color = p.inkSecondary)
                        LiquidGlassSecondaryButton(
                            text = "导入 .cube",
                            icon = Icons.Rounded.Add,
                            compact = true,
                            onClick = {
                                haptics.mechanicalToggle()
                                cubePickerLauncher.launch(arrayOf("*/*"))
                            },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    GroupedLutSelector(
                        lutPresets = lutPresets,
                        selectedLutId = effectiveLut?.id.orEmpty(),
                        onSelectLutId = { id ->
                            haptics.dialDetent()
                            activeLutId = id
                        },
                    )
                    if (effectiveLut != null) {
                        Spacer(Modifier.height(8.dp))
                        MixedText(
                            text = "${effectiveLut.name} · ${effectiveLut.subtitle}",
                            style = NikonsnapType.caption,
                            color = p.inkSecondary,
                        )
                    }

                    Spacer(Modifier.height(14.dp))
                    GlassDivider()
                    Spacer(Modifier.height(14.dp))

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (effectiveLut != null) {
                            val (dstW, dstH) = if (videoObj.width > 0 && videoObj.height > 0) {
                                VideoExportOptions.computeScaledDimensions(
                                    videoObj.width.toInt(),
                                    videoObj.height.toInt(),
                                    VideoExportOptions.TARGET_1080P,
                                )
                            } else {
                                1920 to 1080
                            }
                            VideoOptionRow(
                                title = "1080p · 还原 LUT（${effectiveLut.shortTag}）",
                                subtitle = "${dstW}×${dstH} · 保持原帧率 · Rec.709 MP4 直出",
                                badge = "1080p·LUT",
                                warm = true,
                                selected = activeLut != null,
                                onClick = {
                                    haptics.shutterRelease()
                                    onConfirm(
                                        listOf(
                                            DownloadRequest(
                                                item = videoObj,
                                                jpegPreset = JpegExportPreset.ORIGINAL,
                                                hdrMode = HdrExportMode.NONE,
                                                videoTargetHeight = VideoExportOptions.TARGET_1080P,
                                                videoLutId = effectiveLut.id,
                                            )
                                        )
                                    )
                                },
                            )
                        }

                        VideoOptionRow(
                            title = "1080p · 保持原色（无 LUT）",
                            subtitle = "保持原帧率与原始 Log 色彩 · 输出轻量 MP4",
                            badge = "1080p",
                            onClick = {
                                haptics.shutterRelease()
                                onConfirm(
                                    listOf(
                                        DownloadRequest(
                                            item = videoObj,
                                            jpegPreset = JpegExportPreset.ORIGINAL,
                                            hdrMode = HdrExportMode.NONE,
                                            videoTargetHeight = VideoExportOptions.TARGET_1080P,
                                            videoLutId = "",
                                        )
                                    )
                                )
                            },
                        )

                        VideoOptionRow(
                            title = "视频原片 (${videoObj.formatBadgeLabel})",
                            subtitle = listOfNotNull(
                                formatDimensionTag(videoObj.width, videoObj.height),
                                formatBytes(videoObj.size),
                                "原样保存至 Movies/Nikonsnap",
                            ).joinToString(" · "),
                            badge = "原片",
                            onClick = {
                                haptics.shutterRelease()
                                onConfirm(
                                    listOf(
                                        DownloadRequest(
                                            item = videoObj,
                                            jpegPreset = JpegExportPreset.ORIGINAL,
                                            hdrMode = HdrExportMode.NONE,
                                            videoTargetHeight = VideoExportOptions.TARGET_ORIGINAL,
                                            videoLutId = "",
                                        )
                                    )
                                )
                            },
                        )
                    }
                }
            } else {
                val stdVideos = videoItems.filter { !it.isRawVideo }
                val rawVideos = videoItems.filter { it.isRawVideo }
                var batchMode by remember {
                    mutableStateOf(
                        if (stdVideos.isNotEmpty()) VideoBatchMode.FHD_WITH_LUT else VideoBatchMode.ORIGINAL
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("批量视频下载", style = NikonsnapType.sectionTitle, color = p.ink)
                    LiquidGlassPillBadge("已选 ${videoItems.size} 个", cameraAccent = true, glowing = true)
                }
                Spacer(Modifier.height(10.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (stdVideos.isNotEmpty()) LiquidGlassPillBadge("标准视频 ×${stdVideos.size}", cameraAccent = true)
                    if (rawVideos.isNotEmpty()) LiquidGlassPillBadge("RAW 视频 ×${rawVideos.size}", cameraAccent = true)
                }

                if (stdVideos.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    Text("输出方式", style = NikonsnapType.caption, color = p.inkSecondary)
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        VideoBatchMode.entries.forEach { mode ->
                            val selected = batchMode == mode
                            VideoOptionRow(
                                title = mode.label,
                                subtitle = mode.detail,
                                badge = when (mode) {
                                    VideoBatchMode.FHD_WITH_LUT -> "1080p·LUT"
                                    VideoBatchMode.FHD_ORIGINAL_COLOR -> "1080p"
                                    VideoBatchMode.ORIGINAL -> "原片"
                                },
                                warm = selected,
                                selected = selected,
                                onClick = {
                                    haptics.dialDetent()
                                    batchMode = mode
                                },
                            )
                        }
                    }

                    if (batchMode == VideoBatchMode.FHD_WITH_LUT) {
                        Spacer(Modifier.height(14.dp))
                        val chosenLut = activeLut ?: lutPresets.firstOrNull()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("还原 LUT", style = NikonsnapType.caption, color = p.inkSecondary)
                            LiquidGlassSecondaryButton(
                                text = "导入 .cube",
                                icon = Icons.Rounded.Add,
                                compact = true,
                                onClick = {
                                    haptics.mechanicalToggle()
                                    cubePickerLauncher.launch(arrayOf("*/*"))
                                },
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        GroupedLutSelector(
                            lutPresets = lutPresets,
                            selectedLutId = chosenLut?.id.orEmpty(),
                            onSelectLutId = { id ->
                                haptics.dialDetent()
                                activeLutId = id
                            },
                        )
                    }
                }

                if (rawVideos.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    MixedText(
                        text = "N-RAW / R3D 视频将自动保持原始无损码流下载",
                        style = NikonsnapType.caption,
                        color = p.inkSecondary,
                    )
                }

                Spacer(Modifier.height(18.dp))
                val chosenLutId = (activeLut ?: lutPresets.firstOrNull())?.id.orEmpty()
                LuminousGradientButton(
                    text = "开始下载 (${videoItems.size} 个视频)",
                    icon = Icons.Rounded.Download,
                    warm = true,
                    onClick = {
                        haptics.shutterRelease()
                        val requests = videoItems.map { item ->
                            if (item.isRawVideo || batchMode == VideoBatchMode.ORIGINAL) {
                                DownloadRequest(item, JpegExportPreset.ORIGINAL, HdrExportMode.NONE, 0, "")
                            } else if (batchMode == VideoBatchMode.FHD_WITH_LUT) {
                                DownloadRequest(
                                    item = item,
                                    jpegPreset = JpegExportPreset.ORIGINAL,
                                    hdrMode = HdrExportMode.NONE,
                                    videoTargetHeight = VideoExportOptions.TARGET_1080P,
                                    videoLutId = chosenLutId,
                                )
                            } else {
                                DownloadRequest(
                                    item = item,
                                    jpegPreset = JpegExportPreset.ORIGINAL,
                                    hdrMode = HdrExportMode.NONE,
                                    videoTargetHeight = VideoExportOptions.TARGET_1080P,
                                    videoLutId = "",
                                )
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
private fun VideoOptionRow(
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

/**
 * Grouped LUT pill selector rendering Official, NikonSnap Self-Developed,
 * and imported Custom `.cube` presets cleanly across Settings and Video sheets.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GroupedLutSelector(
    lutPresets: List<LutPreset>,
    selectedLutId: String,
    onSelectLutId: (String) -> Unit,
    includeNoLutOption: Boolean = false,
) {
    val p = NikonsnapColors
    val grouped = remember(lutPresets) {
        LutCategory.entries.mapNotNull { cat ->
            val items = lutPresets.filter { it.category == cat }
            if (items.isEmpty()) null else cat to items
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (includeNoLutOption) {
            GlassFilterPill(
                label = "原片无 LUT",
                selected = selectedLutId.isEmpty(),
                onClick = { onSelectLutId("") },
            )
        }
        grouped.forEach { (category, presets) ->
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    text = category.label,
                    style = NikonsnapType.caption,
                    color = p.inkTertiary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    presets.forEach { preset ->
                        GlassFilterPill(
                            label = preset.shortTag,
                            selected = selectedLutId == preset.id,
                            onClick = { onSelectLutId(preset.id) },
                        )
                    }
                }
            }
        }
    }
}
