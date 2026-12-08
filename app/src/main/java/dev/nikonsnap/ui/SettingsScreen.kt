package dev.nikonsnap.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.nikonsnap.BuildConfig
import dev.nikonsnap.data.LutPreset
import dev.nikonsnap.data.LutRepository
import dev.nikonsnap.transfer.HdrExportMode
import dev.nikonsnap.transfer.UltraHdrConverter
import dev.nikonsnap.ui.components.GlassDivider
import dev.nikonsnap.ui.components.GlassFilterPill
import dev.nikonsnap.ui.components.LiquidGlassCard
import dev.nikonsnap.ui.components.LiquidGlassKeepAliveTrack
import dev.nikonsnap.ui.components.LiquidGlassPillBadge
import dev.nikonsnap.ui.components.LiquidGlassSecondaryButton
import dev.nikonsnap.ui.components.LiquidGlassSwitch
import dev.nikonsnap.ui.theme.MixedText
import dev.nikonsnap.ui.theme.NikonsnapColors
import dev.nikonsnap.ui.theme.NikonsnapType

private val KEEP_ALIVE_OPTIONS = listOf(
    10_000L to "10s",
    20_000L to "20s",
    45_000L to "45s",
    90_000L to "90s",
    0L to "关闭",
)

/**
 * Liquid Glass Preferences hub:
 * interactive gliding-droplet keep-alive dial, translucent glass switch cards,
 * and consumer-friendly specs.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    lastCameraName: String?,
    lastCameraSsid: String?,
    lastCameraIp: String?,
    autoReconnect: Boolean,
    keepAliveMs: Long,
    subnetScanEnabled: Boolean,
    organizeByModelAndDate: Boolean,
    jpgHdrEnabled: Boolean = true,
    jpgHdrEngine: HdrExportMode = HdrExportMode.SDR_TO_HDR_GMNET,
    defaultHifExportMode: HdrExportMode = HdrExportMode.HIF_TO_ULTRA_HDR,
    defaultVideoLutId: String = LutRepository.BUILTIN_NIKON_NLOG,
    lutPresets: List<LutPreset> = LutRepository.BUILTIN_PRESETS,
    thumbCacheBytes: Long,
    onAutoReconnectChange: (Boolean) -> Unit,
    onKeepAliveChange: (Long) -> Unit,
    onSubnetScanChange: (Boolean) -> Unit,
    onOrganizeChange: (Boolean) -> Unit,
    onJpgHdrEnabledChange: (Boolean) -> Unit = {},
    onJpgHdrEngineChange: (HdrExportMode) -> Unit = {},
    onDefaultHifExportModeChange: (HdrExportMode) -> Unit = {},
    onDefaultVideoLutChange: (String) -> Unit = {},
    onImportCustomLuts: (List<Uri>) -> Unit = {},
    onDeleteCustomLut: (String) -> Unit = {},
    onClearLastCamera: () -> Unit,
    onClearThumbCache: () -> Unit,
    onRefreshCacheSize: () -> Unit,
) {
    val p = NikonsnapColors
    val ultraHdrSupported = remember { UltraHdrConverter.isUltraHdrSupported() }
    val cubePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) onImportCustomLuts(uris)
    }

    LaunchedEffect(Unit) {
        onRefreshCacheSize()
    }

    val selectedStopIdx = KEEP_ALIVE_OPTIONS
        .indexOfFirst { it.first == keepAliveMs }
        .let { if (it >= 0) it else 1 }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text("偏好与系统选项", style = NikonsnapType.caption, color = p.inkSecondary)
                Text("设置", style = NikonsnapType.pageTitle, color = p.ink)
            }
            LiquidGlassPillBadge("v${BuildConfig.VERSION_NAME}", cameraAccent = true)
        }

        // Keep-Alive Interactive Droplet Track Card
        LiquidGlassCard(cornerRadius = 24.dp, contentPadding = PaddingValues(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("空闲保活探测", style = NikonsnapType.sectionTitle, color = p.ink)
                LiquidGlassPillBadge(
                    text = KEEP_ALIVE_OPTIONS[selectedStopIdx].second,
                    glowing = false,
                    cameraAccent = true,
                )
            }
            Spacer(Modifier.height(12.dp))
            LiquidGlassKeepAliveTrack(
                stops = KEEP_ALIVE_OPTIONS.map { it.second },
                selectedIndex = selectedStopIdx,
                onSelectIndex = { idx -> onKeepAliveChange(KEEP_ALIVE_OPTIONS[idx].first) },
            )
            Spacer(Modifier.height(10.dp))
            val keepAliveSummary = if (keepAliveMs > 0L) {
                "拨动表盘或轻触刻度，每 ${keepAliveMs / 1000}s 发送轻量保活信号"
            } else {
                "已关闭定时保活，拨动表盘可重新开启"
            }
            MixedText(
                text = keepAliveSummary,
                style = NikonsnapType.caption,
                color = p.inkSecondary,
            )
        }

        // Connectivity & Storage Glass Controls Card
        LiquidGlassCard(cornerRadius = 24.dp, contentPadding = PaddingValues(18.dp)) {
            Text("连接与存储", style = NikonsnapType.sectionTitle, color = p.ink)
            Spacer(Modifier.height(6.dp))

            SwitchSettingRow(
                title = "断线自动重连",
                subtitle = "意外断开后自动重连并无缝续传未完成队列",
                checked = autoReconnect,
                onCheckedChange = onAutoReconnectChange,
            )
            GlassDivider()

            SwitchSettingRow(
                title = "同网段自动发现",
                subtitle = "手机与相机共连同一路由器时自动搜寻相机",
                checked = subnetScanEnabled,
                onCheckedChange = onSubnetScanChange,
            )
            GlassDivider()

            SwitchSettingRow(
                title = "按机型与拍摄年月归档",
                subtitle = if (organizeByModelAndDate) {
                    "Pictures / Movies / Nikonsnap/<机型>/<YYYYMM>"
                } else {
                    "Pictures / Movies / Nikonsnap"
                },
                checked = organizeByModelAndDate,
                onCheckedChange = onOrganizeChange,
            )
            GlassDivider()

            val savedText = listOfNotNull(
                lastCameraName?.takeIf { it.isNotBlank() },
                lastCameraSsid?.takeIf { it.isNotBlank() },
                lastCameraIp?.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            ActionSettingRow(
                title = "已记住的相机",
                subtitle = savedText.ifEmpty { "暂无已保存相机" },
                actionLabel = "清除",
                actionEnabled = savedText.isNotEmpty(),
                onAction = onClearLastCamera,
            )
            GlassDivider()

            ActionSettingRow(
                title = "缩略图缓存",
                subtitle = "已占用 ${formatBytes(thumbCacheBytes)}",
                actionLabel = "清理",
                actionEnabled = thumbCacheBytes > 0L,
                onAction = onClearThumbCache,
            )
        }

        // HDR & Format Adaptation Card
        LiquidGlassCard(cornerRadius = 24.dp, contentPadding = PaddingValues(18.dp)) {
            Text("HDR 与画质增强", style = NikonsnapType.sectionTitle, color = p.ink)
            Spacer(Modifier.height(6.dp))

            SwitchSettingRow(
                title = "AI Ultra HDR 增强",
                subtitle = when {
                    !ultraHdrSupported -> "需 Android 14 及以上系统支持 Ultra HDR"
                    jpgHdrEnabled -> "下载 JPG 时默认开启，相册激发原生 HDR 高亮"
                    else -> "已关闭，按原始标准 JPG 保存"
                },
                checked = jpgHdrEnabled && ultraHdrSupported,
                onCheckedChange = { enabled ->
                    if (ultraHdrSupported) onJpgHdrEnabledChange(enabled)
                },
            )

            if (jpgHdrEnabled && ultraHdrSupported) {
                Spacer(Modifier.height(4.dp))
                Text("HDR 增强引擎", style = NikonsnapType.caption, color = p.inkSecondary)
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HdrExportMode.jpgEngineModes.forEach { mode ->
                        GlassFilterPill(
                            label = if (mode == HdrExportMode.SDR_TO_HDR_GMNET) "AI 智能（推荐）" else "摄影算法（极速）",
                            selected = jpgHdrEngine == mode,
                            onClick = { onJpgHdrEngineChange(mode) },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                MixedText(
                    text = jpgHdrEngine.description,
                    style = NikonsnapType.caption,
                    color = p.inkSecondary,
                )
            }

            Spacer(Modifier.height(14.dp))
            GlassDivider()
            Spacer(Modifier.height(14.dp))

            MixedText(
                text = "默认 HIF 导出格式",
                style = NikonsnapType.rowTitle,
                color = p.ink,
            )
            Spacer(Modifier.height(2.dp))
            MixedText(
                text = defaultHifExportMode.description,
                style = NikonsnapType.caption,
                color = p.inkSecondary,
            )
            Spacer(Modifier.height(10.dp))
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
                            selected = defaultHifExportMode == mode,
                            onClick = { onDefaultHifExportModeChange(mode) },
                        )
                    }
            }
        }

        // Video LUT & Grading Glass Card
        LiquidGlassCard(cornerRadius = 24.dp, contentPadding = PaddingValues(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("视频 LUT 与调色", style = NikonsnapType.sectionTitle, color = p.ink)
                LiquidGlassSecondaryButton(
                    text = "导入 .cube",
                    icon = Icons.Rounded.Add,
                    compact = true,
                    onClick = { cubePickerLauncher.launch(arrayOf("*/*")) },
                )
            }
            Spacer(Modifier.height(6.dp))
            MixedText(
                text = "内置 5 款尼康与 RED 官方 N-Log 还原 LUT，并支持导入任意 33×/65× 第三方 .cube",
                style = NikonsnapType.caption,
                color = p.inkSecondary,
            )
            Spacer(Modifier.height(12.dp))
            Text("默认视频预览 LUT", style = NikonsnapType.caption, color = p.inkSecondary)
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GlassFilterPill(
                    label = "原片无 LUT",
                    selected = defaultVideoLutId.isEmpty(),
                    onClick = { onDefaultVideoLutChange("") },
                )
                lutPresets.forEach { preset ->
                    GlassFilterPill(
                        label = preset.shortTag,
                        selected = defaultVideoLutId == preset.id,
                        onClick = { onDefaultVideoLutChange(preset.id) },
                    )
                }
            }

            val customLuts = remember(lutPresets) { lutPresets.filter { !it.isBuiltIn } }
            if (customLuts.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                GlassDivider()
                Spacer(Modifier.height(10.dp))
                Text("已导入的自定义 LUT", style = NikonsnapType.caption, color = p.inkSecondary)
                Spacer(Modifier.height(4.dp))
                customLuts.forEachIndexed { idx, preset ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            MixedText(text = preset.name, style = NikonsnapType.rowTitle, color = p.ink)
                            MixedText(text = preset.subtitle, style = NikonsnapType.caption, color = p.inkSecondary)
                        }
                        IconButton(onClick = { onDeleteCustomLut(preset.id) }) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = "删除 ${preset.name}",
                                tint = p.inkSecondary,
                            )
                        }
                    }
                    if (idx < customLuts.lastIndex) GlassDivider()
                }
            }
        }

        // About Glass Card (consumer-grade copy, zero raw protocol numbers)
        LiquidGlassCard(cornerRadius = 24.dp, contentPadding = PaddingValues(18.dp)) {
            Text("关于 NikonSnap", style = NikonsnapType.sectionTitle, color = p.ink)
            Spacer(Modifier.height(10.dp))
            AboutInfoRow("应用版本", "NikonSnap · v${BuildConfig.VERSION_NAME}")
            GlassDivider()
            AboutInfoRow("连接方式", "尼康无线高速直连 · 局域网发现")
            GlassDivider()
            AboutInfoRow("支持机身", "尼康 Z 系列无反相机")
        }

        Spacer(Modifier.navigationBarsPadding().height(98.dp))
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val p = NikonsnapColors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onCheckedChange(!checked) }
            .padding(vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 14.dp)) {
            MixedText(text = title, style = NikonsnapType.rowTitle, color = p.ink)
            Spacer(Modifier.height(2.dp))
            MixedText(text = subtitle, style = NikonsnapType.caption, color = p.inkSecondary)
        }
        LiquidGlassSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun ActionSettingRow(
    title: String,
    subtitle: String,
    actionLabel: String,
    actionEnabled: Boolean,
    onAction: () -> Unit,
) {
    val p = NikonsnapColors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            MixedText(text = title, style = NikonsnapType.rowTitle, color = p.ink)
            Spacer(Modifier.height(2.dp))
            MixedText(text = subtitle, style = NikonsnapType.caption, color = p.inkSecondary)
        }
        LiquidGlassSecondaryButton(
            text = actionLabel,
            compact = true,
            enabled = actionEnabled,
            onClick = onAction,
        )
    }
}

@Composable
private fun AboutInfoRow(key: String, value: String) {
    val p = NikonsnapColors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(key, style = NikonsnapType.caption, color = p.inkSecondary)
        MixedText(text = value, style = NikonsnapType.caption, color = p.ink)
    }
}
