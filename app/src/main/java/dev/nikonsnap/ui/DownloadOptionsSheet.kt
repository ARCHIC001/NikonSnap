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
import dev.nikonsnap.transfer.JpegExportPreset
import dev.nikonsnap.transfer.JpegResizer
import dev.nikonsnap.ui.components.GlassFilterPill
import dev.nikonsnap.ui.components.LiquidGlassPillBadge
import dev.nikonsnap.ui.components.LuminousGradientButton
import dev.nikonsnap.ui.components.rememberCameraHaptics
import dev.nikonsnap.ui.theme.MixedText
import dev.nikonsnap.ui.theme.NikonsnapColors
import dev.nikonsnap.ui.theme.NikonsnapType

private enum class BatchScopeFilter(val label: String) {
    ALL("全部已选"),
    COMPRESSED_ONLY("仅 JPG / HIF"),
    RAW_ONLY("仅 RAW"),
}

/**
 * Interactive Liquid Glass download specification picker:
 * - Single selection: auto-detects paired JPG/HIF + RAW siblings and offers
 *   one-tap choices (JPG Original / 12 MP / 5 MP, HIF HDR, RAW Original, MOV/N-RAW).
 * - Multi-selection: lets users choose format filter & shared JPG downscale preset.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DownloadOptionsSheet(
    selectedItems: List<CameraObject>,
    folderObjects: List<CameraObject>,
    onConfirm: (List<Pair<CameraObject, JpegExportPreset>>) -> Unit,
    onDismiss: () -> Unit,
) {
    if (selectedItems.isEmpty()) {
        onDismiss()
        return
    }
    val p = NikonsnapColors
    val haptics = rememberCameraHaptics()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
            if (selectedItems.size == 1) {
                val primary = selectedItems.first()
                val companion = remember(primary, folderObjects) {
                    JpegResizer.findPairedCompanion(primary, folderObjects)
                }
                val jpgObj = listOfNotNull(primary, companion).firstOrNull { it.isJpeg }
                val hifObj = listOfNotNull(primary, companion).firstOrNull { it.isHeif }
                val rawObj = listOfNotNull(primary, companion).firstOrNull { it.isRaw }
                val videoObj = if (primary.isVideo) primary else null

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("选择下载规格", style = NikonsnapType.sectionTitle, color = p.ink)
                    LiquidGlassPillBadge(
                        text = if (companion != null) "${primary.baseStem} · RAW+照片" else primary.filename,
                        cameraAccent = true,
                    )
                }
                Spacer(Modifier.height(6.dp))
                MixedText(
                    text = "点按下方任意规格立即开始传输并保存至系统相册",
                    style = NikonsnapType.caption,
                    color = p.inkSecondary,
                )
                Spacer(Modifier.height(16.dp))

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (jpgObj != null) {
                        val origDim = formatDimensionTag(jpgObj.width, jpgObj.height)
                        DownloadOptionRow(
                            title = "JPG · 原分辨率",
                            subtitle = listOfNotNull(
                                origDim,
                                formatBytes(jpgObj.size),
                                "保留完整像素",
                            ).joinToString(" · "),
                            badge = "原图",
                            warm = true,
                            onClick = {
                                haptics.shutterRelease()
                                onConfirm(listOf(jpgObj to JpegExportPreset.ORIGINAL))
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
                                DownloadOptionRow(
                                    title = "JPG · ${preset.targetMegapixels} MP",
                                    subtitle = listOfNotNull(
                                        targetDim,
                                        preset.detail,
                                    ).joinToString(" · "),
                                    badge = preset.shortBadge,
                                    warm = false,
                                    onClick = {
                                        haptics.shutterRelease()
                                        onConfirm(listOf(jpgObj to preset))
                                    },
                                )
                            }
                    }

                    if (hifObj != null) {
                        DownloadOptionRow(
                            title = "HIF · 原分辨率 (10-bit HDR)",
                            subtitle = listOfNotNull(
                                formatDimensionTag(hifObj.width, hifObj.height),
                                formatBytes(hifObj.size),
                                "保留 HLG 高动态范围信息",
                            ).joinToString(" · "),
                            badge = "HIF · HDR",
                            warm = true,
                            onClick = {
                                haptics.shutterRelease()
                                onConfirm(listOf(hifObj to JpegExportPreset.ORIGINAL))
                            },
                        )
                    }

                    if (rawObj != null) {
                        val ext = rawObj.extension.ifEmpty { "RAW" }
                        DownloadOptionRow(
                            title = "RAW 原始文件 ($ext)",
                            subtitle = listOfNotNull(
                                formatDimensionTag(rawObj.width, rawObj.height),
                                formatBytes(rawObj.size),
                                "无损原始数据",
                            ).joinToString(" · "),
                            badge = ext,
                            warm = jpgObj == null && hifObj == null,
                            onClick = {
                                haptics.shutterRelease()
                                onConfirm(listOf(rawObj to JpegExportPreset.ORIGINAL))
                            },
                        )
                    }

                    if (videoObj != null) {
                        val badge = videoObj.formatBadgeLabel
                        DownloadOptionRow(
                            title = when {
                                videoObj.isNraw -> "N-RAW 原始视频 (NEV)"
                                videoObj.isRedRaw -> "RED RAW 原始视频 (R3D)"
                                else -> "视频原片 ($badge)"
                            },
                            subtitle = listOfNotNull(
                                formatDimensionTag(videoObj.width, videoObj.height),
                                formatBytes(videoObj.size),
                                when {
                                    videoObj.isNraw -> "尼康高比特无损 RAW 视频"
                                    videoObj.isRedRaw -> "REDCODE RAW 无损电影视频"
                                    else -> "保存至 Movies/Nikonsnap"
                                },
                            ).joinToString(" · "),
                            badge = badge,
                            warm = true,
                            onClick = {
                                haptics.shutterRelease()
                                onConfirm(listOf(videoObj to JpegExportPreset.ORIGINAL))
                            },
                        )
                    }
                }
            } else {
                var selectedPreset by remember { mutableStateOf(JpegExportPreset.ORIGINAL) }
                var scopeFilter by remember { mutableStateOf(BatchScopeFilter.ALL) }

                val jpgCount = selectedItems.count { it.isJpeg }
                val hifCount = selectedItems.count { it.isHeif }
                val rawCount = selectedItems.count { it.isRaw }
                val nrawCount = selectedItems.count { it.isNraw }
                val r3dCount = selectedItems.count { it.isRedRaw }
                val stdVideoCount = selectedItems.count { it.isVideo && !it.isRawVideo }

                val hasMixedPhotoRaw = (jpgCount + hifCount) > 0 && rawCount > 0
                val filteredItems = remember(selectedItems, scopeFilter) {
                    when (scopeFilter) {
                        BatchScopeFilter.ALL -> selectedItems
                        BatchScopeFilter.COMPRESSED_ONLY -> selectedItems.filter { it.isJpeg || it.isHeif }
                        BatchScopeFilter.RAW_ONLY -> selectedItems.filter { it.isRaw }
                    }
                }
                val activeJpgCount = filteredItems.count { it.isJpeg }
                val hasNonJpgOriginals = filteredItems.any { !it.isJpeg }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("批量下载选项", style = NikonsnapType.sectionTitle, color = p.ink)
                    LiquidGlassPillBadge("已选 ${selectedItems.size} 项", cameraAccent = true, glowing = true)
                }
                Spacer(Modifier.height(10.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (jpgCount > 0) LiquidGlassPillBadge("JPG ×$jpgCount", cameraAccent = true)
                    if (hifCount > 0) LiquidGlassPillBadge("HIF HDR ×$hifCount", glowing = true, warm = true, cameraAccent = true)
                    if (rawCount > 0) LiquidGlassPillBadge("RAW ×$rawCount", cameraAccent = true)
                    if (nrawCount > 0) LiquidGlassPillBadge("N-RAW ×$nrawCount", cameraAccent = true)
                    if (r3dCount > 0) LiquidGlassPillBadge("R3D ×$r3dCount", cameraAccent = true)
                    if (stdVideoCount > 0) LiquidGlassPillBadge("视频 ×$stdVideoCount", cameraAccent = true)
                }

                if (hasMixedPhotoRaw) {
                    Spacer(Modifier.height(16.dp))
                    Text("下载范围", style = NikonsnapType.caption, color = p.inkSecondary)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BatchScopeFilter.entries.forEach { scope ->
                            GlassFilterPill(
                                label = scope.label,
                                selected = scopeFilter == scope,
                                onClick = { scopeFilter = scope },
                            )
                        }
                    }
                }

                if (activeJpgCount > 0) {
                    Spacer(Modifier.height(16.dp))
                    Text("JPG 输出规格", style = NikonsnapType.caption, color = p.inkSecondary)
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        JpegExportPreset.entries.forEach { preset ->
                            val isSelected = selectedPreset == preset
                            DownloadOptionRow(
                                title = preset.label,
                                subtitle = preset.detail,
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

                if (hasNonJpgOriginals) {
                    Spacer(Modifier.height(10.dp))
                    MixedText(
                        text = "HIF (HDR)、RAW 与视频文件（含 N-RAW / R3D）将保持原始无损格式下载",
                        style = NikonsnapType.caption,
                        color = p.inkSecondary,
                    )
                }

                Spacer(Modifier.height(18.dp))
                LuminousGradientButton(
                    text = "开始下载 (${filteredItems.size} 项)",
                    enabled = filteredItems.isNotEmpty(),
                    icon = Icons.Rounded.Download,
                    warm = true,
                    onClick = {
                        haptics.shutterRelease()
                        val requests = filteredItems.map { item ->
                            val preset = if (item.isJpeg) selectedPreset else JpegExportPreset.ORIGINAL
                            item to preset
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
private fun DownloadOptionRow(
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

private fun formatDimensionTag(width: Long, height: Long): String? =
    if (width > 0L && height > 0L) "${width}×${height}" else null
