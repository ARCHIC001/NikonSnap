package dev.nikonsnap.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.nikonsnap.camera.CameraSession
import dev.nikonsnap.data.TransferJob
import dev.nikonsnap.transfer.HdrExportMode
import dev.nikonsnap.transfer.Speedometer
import dev.nikonsnap.transfer.TransferEngine
import dev.nikonsnap.transfer.TransferStats
import dev.nikonsnap.ui.components.BreathingStatusDot
import dev.nikonsnap.ui.components.CameraLcdScaleTicks
import dev.nikonsnap.ui.components.LiquidGlassCard
import dev.nikonsnap.ui.components.LiquidGlassIconButton
import dev.nikonsnap.ui.components.LiquidGlassPillBadge
import dev.nikonsnap.ui.components.LiquidGlassSecondaryButton
import dev.nikonsnap.ui.components.LiquidGlassSegmentedControl
import dev.nikonsnap.ui.components.LuminousSpectrumVisualizer
import dev.nikonsnap.ui.components.rememberCameraHaptics
import dev.nikonsnap.ui.theme.MixedText
import dev.nikonsnap.ui.theme.NikonsnapColors
import dev.nikonsnap.ui.theme.NikonsnapType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Restrained Liquid Glass transfer hub:
 * 54sp live speed hero card with calm 9-bar spectrum visualizer, architectural flat
 * sub-metrics, neutral segmented control, and frosted glass queue cards.
 */
@Composable
fun TransferScreen(
    session: CameraSession,
    transfers: List<TransferJob>,
    stats: TransferStats?,
    wifiLostDuringSession: Boolean,
    onPause: (Long) -> Unit,
    onResume: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onCancel: (Long) -> Unit,
    onClearHistory: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onOpenHistoryItem: (TransferJob) -> Unit = {},
) {
    val p = NikonsnapColors
    val active = transfers.filter { it.status != TransferJob.STATUS_DONE }
    val history = transfers.filter { it.status == TransferJob.STATUS_DONE }
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                MixedText(
                    text = if (active.isEmpty()) "传输队列空闲" else "正在进行 ${active.size} 项任务",
                    style = NikonsnapType.caption,
                    color = p.inkSecondary,
                )
                Text("传输", style = NikonsnapType.pageTitle, color = p.ink)
            }
            if (tabIndex == 1 && history.isNotEmpty()) {
                LiquidGlassSecondaryButton(
                    text = "清空记录",
                    icon = Icons.Rounded.DeleteSweep,
                    compact = true,
                    onClick = onClearHistory,
                )
            }
        }

        LiquidGlassSegmentedControl(
            items = listOf(
                "进行中" to "${active.size}",
                "已完成" to "${history.size}",
            ),
            selectedIndex = tabIndex,
            onSelect = { tabIndex = it },
            modifier = Modifier.padding(horizontal = 20.dp),
        )

        Spacer(Modifier.height(10.dp))

        if (wifiLostDuringSession && active.isNotEmpty()) {
            LiquidGlassCard(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                cornerRadius = 20.dp,
                contentPadding = PaddingValues(14.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    LiquidGlassPillBadge("热点已断开", danger = true)
                    MixedText(
                        text = "切回相机 Wi-Fi 后自动续传",
                        style = NikonsnapType.caption,
                        color = p.inkSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    LiquidGlassSecondaryButton(
                        text = "Wi-Fi",
                        compact = true,
                        danger = true,
                        onClick = onOpenWifiSettings,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        if (tabIndex == 0) {
            if (active.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 104.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    LiquidGlassCard(cornerRadius = 26.dp) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            LuminousSpectrumVisualizer(
                                active = false,
                                modifier = Modifier
                                    .fillMaxWidth(0.75f)
                                    .height(48.dp),
                            )
                            Spacer(Modifier.height(16.dp))
                            Text("暂无传输任务", style = NikonsnapType.sectionTitle, color = p.ink)
                            Spacer(Modifier.height(6.dp))
                            MixedText(
                                text = "在「相册」轻触预览或长按多选，即可开启无线传图",
                                style = NikonsnapType.caption,
                                color = p.inkSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            } else {
                val isDownloadingNow = active.any { it.status == TransferJob.STATUS_DOWNLOADING }
                val isProcessingNow = active.any { it.status == TransferJob.STATUS_PROCESSING }
                val isBusyNow = isDownloadingNow || isProcessingNow
                val batchDone = stats?.batchDoneBytes ?: active.sumOf { it.transferredBytes }
                val batchTotal = stats?.batchTotalBytes?.takeIf { it > 0L }
                    ?: active.sumOf { it.totalBytes }.coerceAtLeast(1L)
                val overallProgress = when {
                    active.size == 1 && isProcessingNow && stats?.processingProgress != null ->
                        (stats.processingProgress / 100f).coerceIn(0f, 1f)
                    else -> (batchDone.toFloat() / batchTotal.toFloat()).coerceIn(0f, 1f)
                }
                val smoothSpeed by animateFloatAsState(
                    targetValue = (stats?.bytesPerSec ?: 0.0).toFloat(),
                    animationSpec = tween(durationMillis = 380),
                    label = "smooth-speed",
                )
                val (speedNum, speedUnit) = if (isProcessingNow && stats?.processingProgress != null) {
                    "${stats.processingProgress}%" to (stats.processingLabel ?: "视频转码中")
                } else {
                    splitSpeedParts(smoothSpeed.toDouble())
                }
                val remainingBytes = stats?.queueRemainingBytes
                    ?: active.sumOf { (it.totalBytes - it.transferredBytes).coerceAtLeast(0L) }
                val etaText = if (isProcessingNow) "处理中" else (stats?.etaSeconds?.let(::formatEta) ?: "计算中")

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 20.dp,
                        end = 20.dp,
                        top = 4.dp,
                        bottom = 114.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "hero-speed") {
                        LiquidGlassCard(
                            cornerRadius = 26.dp,
                            contentPadding = PaddingValues(18.dp),
                            beamActive = isBusyNow,
                            beamWarm = true,
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LiquidGlassPillBadge(
                                    text = when {
                                        isProcessingNow -> "视频转码与 LUT 渲染"
                                        isDownloadingNow -> "正在高速传输"
                                        else -> "队列待命中"
                                    },
                                    glowing = isBusyNow,
                                    warm = isBusyNow,
                                )
                                LiquidGlassPillBadge("${(overallProgress * 100).toInt()}%", cameraAccent = true)
                            }

                            Spacer(Modifier.height(14.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(verticalAlignment = Alignment.Bottom) {
                                    Text(
                                        text = speedNum,
                                        style = NikonsnapType.telemetryHero,
                                        color = p.ink,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = speedUnit,
                                        style = NikonsnapType.microStamp.copy(fontSize = 13.sp),
                                        color = p.inkSecondary,
                                        modifier = Modifier.padding(bottom = 8.dp),
                                    )
                                }
                                LuminousSpectrumVisualizer(
                                    active = isBusyNow,
                                    modifier = Modifier
                                        .width(104.dp)
                                        .height(42.dp),
                                )
                            }

                            Spacer(Modifier.height(14.dp))
                            LuminousProgressBar(progress = overallProgress, warm = isBusyNow, height = 4.dp)
                            Spacer(Modifier.height(4.dp))
                            CameraLcdScaleTicks()
                            Spacer(Modifier.height(14.dp))

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(IntrinsicSize.Min),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                GlassSubMetricColumn(
                                    label = "剩余数据量",
                                    value = formatBytes(remainingBytes),
                                    modifier = Modifier.weight(1f),
                                )
                                Box(
                                    Modifier
                                        .width(1.dp)
                                        .fillMaxHeight()
                                        .padding(vertical = 4.dp)
                                        .background(p.hairline)
                                )
                                GlassSubMetricColumn(
                                    label = "预计耗时",
                                    value = etaText,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(start = 18.dp),
                                )
                            }
                        }
                    }

                    itemsIndexed(active, key = { _, it -> it.id }) { _, job ->
                        TransferGlassRow(
                            session = session,
                            job = job,
                            stats = if (stats?.activeJobId == job.id) stats else null,
                            onPause = onPause,
                            onResume = onResume,
                            onRetry = onRetry,
                            onCancel = onCancel,
                        )
                    }
                }
            }
        } else {
            if (history.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 104.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    LiquidGlassCard(cornerRadius = 24.dp) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text("暂无已完成记录", style = NikonsnapType.sectionTitle, color = p.ink)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "已保存到手机相册的照片与视频将自动记录于此",
                                style = NikonsnapType.caption,
                                color = p.inkSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 20.dp,
                        end = 20.dp,
                        top = 4.dp,
                        bottom = 114.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(history, key = { _, it -> it.id }) { _, job ->
                        HistoryGlassRow(
                            session = session,
                            job = job,
                            onClick = { onOpenHistoryItem(job) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassSubMetricColumn(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val p = NikonsnapColors
    Column(modifier = modifier) {
        Text(label, style = NikonsnapType.caption, color = p.inkSecondary)
        Spacer(Modifier.height(3.dp))
        MixedText(
            text = value,
            style = NikonsnapType.telemetryMedium,
            cameraAccent = true,
            color = p.ink,
            maxLines = 1,
        )
    }
}

@Composable
private fun LuminousProgressBar(
    progress: Float,
    warm: Boolean,
    height: androidx.compose.ui.unit.Dp = 3.dp,
) {
    val p = NikonsnapColors
    val animated by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(180),
        label = "glass-progress",
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(p.hairline),
    ) {
        if (animated > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animated)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(if (warm) p.goldStart else p.inkSecondary),
            )
        }
    }
}

@Composable
private fun TransferGlassRow(
    session: CameraSession,
    job: TransferJob,
    stats: TransferStats?,
    onPause: (Long) -> Unit,
    onResume: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onCancel: (Long) -> Unit,
) {
    val p = NikonsnapColors
    val transferred = if (stats != null) maxOf(job.transferredBytes, stats.activeJobBytes) else job.transferredBytes
    val isDownloading = job.status == TransferJob.STATUS_DOWNLOADING
    val isProcessing = job.status == TransferJob.STATUS_PROCESSING
    val progress = when {
        isProcessing && stats?.processingProgress != null ->
            (stats.processingProgress / 100f).coerceIn(0f, 1f)
        job.totalBytes > 0 -> (transferred.toFloat() / job.totalBytes).coerceIn(0f, 1f)
        else -> 0f
    }
    val isFailed = job.status == TransferJob.STATUS_FAILED

    LiquidGlassCard(
        cornerRadius = 20.dp,
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, p.hairline, RoundedCornerShape(10.dp)),
            ) {
                CameraThumbnail(
                    session = session,
                    handle = job.handle,
                    maxDecodePx = TransferEngine.HISTORY_THUMB_MAX_PX,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = job.filename,
                        style = NikonsnapType.rowTitle,
                        color = p.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    transferJobTag(job)?.let { tag ->
                        val isSilver = tag.contains("AI HDR")
                        val isWarm = !isSilver && (tag == "HDR" || tag.contains("LUT") || tag == "HIF→HDR")
                        LiquidGlassPillBadge(
                            text = tag,
                            glowing = true,
                            warm = isWarm,
                            silver = isSilver,
                            cameraAccent = true,
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                if (isProcessing) {
                    val procPct = stats?.processingProgress
                    val procText = buildString {
                        append("视频转码中")
                        stats?.processingLabel?.let { append(" · $it") }
                        if (procPct != null) append(" · $procPct%")
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        BreathingStatusDot(
                            color = p.goldStart,
                            pulsing = true,
                            dotSize = 7.dp,
                        )
                        MixedText(
                            text = procText,
                            style = NikonsnapType.caption,
                            color = p.goldStart,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else if (isDownloading) {
                    val remaining = (job.totalBytes - transferred).coerceAtLeast(0L)
                    val etaPart = stats?.let { Speedometer.estimateEtaSeconds(it.bytesPerSec, remaining) }
                        ?.let { formatEta(it) } ?: ""
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        BreathingStatusDot(
                            color = p.goldStart,
                            pulsing = true,
                            dotSize = 7.dp,
                        )
                        MixedText(
                            text = if (etaPart.isNotEmpty()) "传输中 · $etaPart" else "传输中",
                            style = NikonsnapType.caption,
                            color = p.inkSecondary,
                            maxLines = 1,
                        )
                    }
                } else {
                    val statusMeta = "${TransferJob.statusName(job.status)} · ${formatBytes(transferred)} / ${formatBytes(job.totalBytes)}"
                    MixedText(
                        text = statusMeta,
                        style = NikonsnapType.caption,
                        color = if (isFailed) p.danger else p.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.width(8.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                when (job.status) {
                    TransferJob.STATUS_DOWNLOADING, TransferJob.STATUS_QUEUED, TransferJob.STATUS_PAUSED -> {
                        LiquidGlassIconButton(
                            icon = Icons.Rounded.Pause,
                            contentDescription = "暂停",
                            onClick = { onPause(job.id) },
                            size = 36.dp,
                        )
                    }
                    TransferJob.STATUS_USER_PAUSED -> {
                        LiquidGlassIconButton(
                            icon = Icons.Rounded.PlayArrow,
                            contentDescription = "继续",
                            onClick = { onResume(job.id) },
                            size = 36.dp,
                            hasLiveDot = true,
                        )
                    }
                    TransferJob.STATUS_FAILED -> {
                        LiquidGlassIconButton(
                            icon = Icons.Rounded.Refresh,
                            contentDescription = "重试",
                            onClick = { onRetry(job.id) },
                            size = 36.dp,
                        )
                    }
                }
                LiquidGlassIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "取消",
                    onClick = { onCancel(job.id) },
                    size = 36.dp,
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        LuminousProgressBar(progress = progress, warm = isDownloading || isProcessing, height = 3.dp)

        if (isFailed && job.errorMessage.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            MixedText(
                text = job.errorMessage,
                style = NikonsnapType.caption,
                color = p.danger,
            )
        }
    }
}

@Composable
private fun HistoryGlassRow(
    session: CameraSession,
    job: TransferJob,
    onClick: () -> Unit,
) {
    val p = NikonsnapColors
    val haptics = rememberCameraHaptics()
    LiquidGlassCard(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .clickable {
                haptics.mechanicalToggle()
                onClick()
            },
        cornerRadius = 20.dp,
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, p.hairline, RoundedCornerShape(10.dp)),
            ) {
                HistoryThumbnail(
                    session = session,
                    job = job,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        job.filename,
                        style = NikonsnapType.rowTitle,
                        color = p.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    transferJobTag(job)?.let { tag ->
                        val isSilver = tag.contains("AI HDR")
                        val isWarm = !isSilver && (tag == "HDR" || tag.contains("LUT") || tag == "HIF→HDR")
                        LiquidGlassPillBadge(
                            text = tag,
                            glowing = true,
                            warm = isWarm,
                            silver = isSilver,
                            cameraAccent = true,
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                MixedText(
                    text = formatTimestamp(job.finishedAt),
                    style = NikonsnapType.caption,
                    color = p.inkSecondary,
                )
            }
            LiquidGlassPillBadge(formatBytes(job.totalBytes), cameraAccent = true)
        }
    }
}

internal fun transferJobTag(job: TransferJob): String? {
    val hdr = HdrExportMode.fromCode(job.hdrMode)
    val resTag = if (job.jpegTargetMp > 0) "${job.jpegTargetMp}MP" else null
    if (TransferEngine.isNrawFile(job.format, job.filename)) return "N-RAW"
    if (TransferEngine.isRedRawFile(job.format, job.filename)) return "R3D"
    if (TransferEngine.isVideoFile(job.format, job.filename)) {
        return when {
            job.videoTargetHeight > 0 && job.videoLutId.isNotEmpty() -> "${job.videoTargetHeight}p·LUT"
            job.videoTargetHeight > 0 -> "${job.videoTargetHeight}p"
            job.videoLutId.isNotEmpty() -> "LUT"
            else -> null
        }
    }
    return when (hdr) {
        HdrExportMode.SDR_TO_HDR_ALGO -> if (resTag != null) "$resTag·算法" else "HDR·算法"
        HdrExportMode.SDR_TO_HDR_GMNET -> if (resTag != null) "$resTag·AI HDR" else "AI HDR"
        HdrExportMode.HIF_TO_ULTRA_HDR -> if (resTag != null) "$resTag·HDR" else "HIF→HDR"
        HdrExportMode.HIF_TO_SDR_JPG -> if (resTag != null) "$resTag·JPG" else "HIF→JPG"
        HdrExportMode.HIF_ARCHIVE_HEIC -> "HEIC"
        HdrExportMode.HIF_ARCHIVE_HIF -> "HIF"
        HdrExportMode.NONE -> when {
            resTag != null -> resTag
            job.filename.endsWith(".hif", ignoreCase = true) ||
                job.filename.endsWith(".heif", ignoreCase = true) ||
                job.filename.endsWith(".heic", ignoreCase = true) ||
                job.format == 0x3812 -> "HDR"
            else -> null
        }
    }
}

private fun splitSpeedParts(bytesPerSec: Double): Pair<String, String> = when {
    bytesPerSec >= (1L shl 20) ->
        String.format(Locale.US, "%.1f", bytesPerSec / (1L shl 20)) to "MB/s"
    bytesPerSec >= (1L shl 10) ->
        String.format(Locale.US, "%.0f", bytesPerSec / (1L shl 10)) to "KB/s"
    bytesPerSec > 0 ->
        String.format(Locale.US, "%.0f", bytesPerSec) to "B/s"
    else -> "0.0" to "MB/s"
}

fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.US, "%.2f GB", bytes.toDouble() / (1L shl 30))
    bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes.toDouble() / (1L shl 20))
    bytes >= 1L shl 10 -> String.format(Locale.US, "%.0f KB", bytes.toDouble() / (1L shl 10))
    else -> "$bytes B"
}

fun formatSpeed(bytesPerSec: Double): String = "${formatBytes(bytesPerSec.toLong())}/s"

fun formatEta(seconds: Long): String {
    val s = seconds.coerceAtLeast(0L)
    val hrs = s / 3600
    val mins = (s % 3600) / 60
    val secs = s % 60
    return if (hrs > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}

private fun formatTimestamp(ms: Long): String {
    if (ms <= 0) return "—"
    val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    return sdf.format(Date(ms))
}
