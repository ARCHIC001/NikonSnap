package dev.nikonsnap.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.nikonsnap.camera.CameraObject
import dev.nikonsnap.camera.CameraSession
import dev.nikonsnap.data.LutPreset
import dev.nikonsnap.transfer.CubeLut
import dev.nikonsnap.transfer.VideoExportOptions
import dev.nikonsnap.ui.components.GlassFilterPill
import dev.nikonsnap.ui.components.LiquidGlassSecondaryButton
import dev.nikonsnap.ui.components.LuminousGradientButton
import dev.nikonsnap.ui.components.rememberCameraHaptics
import dev.nikonsnap.ui.theme.MixedText
import dev.nikonsnap.ui.theme.NikonsnapType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen cinematic video preview monitor with real-time 3D LUT preview,
 * press-and-hold raw Log comparison, custom `.cube` import, and direct 1080p export.
 * Completely independent from [PhotoPreviewOverlay].
 */
@Composable
fun VideoPreviewOverlay(
    session: CameraSession,
    items: List<CameraObject>,
    initialIndex: Int,
    lutPresets: List<LutPreset>,
    defaultVideoLutId: String,
    downloadedHandles: Set<Long>,
    selectedHandles: Set<Long>,
    loadCubeLut: suspend (String) -> CubeLut?,
    onImportLuts: (List<Uri>, (LutPreset) -> Unit) -> Unit,
    onToggleSelect: (Long) -> Unit,
    onQuickDownload: (CameraObject, Int, String) -> Unit,
    onOpenDownloadSheet: (CameraObject, String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (items.isEmpty()) {
        onDismiss()
        return
    }
    BackHandler { onDismiss() }

    val safeInitial = initialIndex.coerceIn(0, items.lastIndex)
    val pagerState = rememberPagerState(initialPage = safeInitial) { items.size }
    val scope = rememberCoroutineScope()
    val haptics = rememberCameraHaptics()
    val currentObj = items[pagerState.currentPage]
    var showHud by remember { mutableStateOf(true) }
    var previousPage by remember { mutableIntStateOf(safeInitial) }
    var selectedLutId by remember(defaultVideoLutId) { mutableStateOf(defaultVideoLutId) }
    val gradedCache = remember { HashMap<String, Bitmap>() }

    val activeLutPreset = remember(selectedLutId, lutPresets) {
        lutPresets.firstOrNull { it.id == selectedLutId }
    }

    val cubePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            onImportLuts(uris) { imported ->
                selectedLutId = imported.id
            }
        }
    }

    val glassFill = Brush.verticalGradient(listOf(Color(0x22FFFFFF), Color(0x10FFFFFF)))
    val glassBorder = Brush.verticalGradient(listOf(Color(0x2EFFFFFF), Color(0x10FFFFFF)))
    val goldAccent = Color(0xFFE6BE4E)

    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage != previousPage) {
            previousPage = pagerState.currentPage
            haptics.dialDetent()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF07090D)),
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val item = items[page]
            var comparingRaw by remember(item.handle) { mutableStateOf(false) }
            val effectiveLutId = if (item.isRawVideo) "" else selectedLutId
            val activeLut = lutPresets.firstOrNull { it.id == effectiveLutId }

            val rawFrame by produceState<Bitmap?>(initialValue = null, key1 = item.handle) {
                value = withContext(Dispatchers.IO) {
                    val largePair = runCatching { session.thumbnailWithOrientation(item.handle, large = true) }.getOrNull()
                    decodeCameraBitmap(
                        bytes = largePair?.first,
                        preferHdr = false,
                        fallbackExifOrientation = largePair?.second ?: 1,
                    ) ?: runCatching { session.thumbnailWithOrientation(item.handle, large = false) }.getOrNull()
                        ?.let { (bytes, orient) ->
                            decodeCameraBitmap(
                                bytes = bytes,
                                preferHdr = false,
                                fallbackExifOrientation = orient,
                            )
                        }
                }
            }

            val gradedFrame by produceState<Bitmap?>(
                initialValue = null,
                key1 = rawFrame,
                key2 = effectiveLutId,
            ) {
                val base = rawFrame ?: run {
                    value = null
                    return@produceState
                }
                if (effectiveLutId.isEmpty()) {
                    value = base
                    return@produceState
                }
                val cacheKey = "${item.handle}|$effectiveLutId"
                gradedCache[cacheKey]?.let {
                    value = it
                    return@produceState
                }
                val lut = loadCubeLut(effectiveLutId)
                if (lut == null) {
                    value = base
                } else {
                    val rendered = withContext(Dispatchers.Default) {
                        lut.applyToBitmap(base)
                    }
                    if (gradedCache.size > 24) gradedCache.clear()
                    gradedCache[cacheKey] = rendered
                    value = rendered
                }
            }

            val displayBitmap = if (comparingRaw) rawFrame else (gradedFrame ?: rawFrame)

            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(item.handle, effectiveLutId) {
                        detectTapGestures(
                            onTap = { showHud = !showHud },
                            onPress = {
                                val compareJob = scope.launch {
                                    delay(160L)
                                    if (effectiveLutId.isNotEmpty() && rawFrame != null) {
                                        haptics.dialDetent()
                                        comparingRaw = true
                                    }
                                }
                                try {
                                    tryAwaitRelease()
                                } finally {
                                    compareJob.cancel()
                                    comparingRaw = false
                                }
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (displayBitmap != null) {
                    val imageBmp = remember(displayBitmap) { displayBitmap.asImageBitmap() }
                    Image(
                        bitmap = imageBmp,
                        contentDescription = item.filename,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else if (rawFrame == null) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            strokeWidth = 2.dp,
                            color = goldAccent,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "正在读取视频预览帧…",
                            style = NikonsnapType.caption,
                            color = Color.White.copy(alpha = 0.65f),
                        )
                    }
                } else {
                    Icon(
                        Icons.Rounded.BrokenImage,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.4f),
                        modifier = Modifier.size(36.dp),
                    )
                }

                if (rawFrame != null && activeLut != null) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .statusBarsPadding()
                            .padding(top = 66.dp)
                            .clip(CircleShape)
                            .background(Color(0xAA0C0F14))
                            .border(
                                0.75.dp,
                                if (comparingRaw) Color.White.copy(alpha = 0.35f) else goldAccent.copy(alpha = 0.55f),
                                CircleShape,
                            )
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Compare,
                            contentDescription = null,
                            tint = if (comparingRaw) Color.White else goldAccent,
                            modifier = Modifier.size(14.dp),
                        )
                        MixedText(
                            text = if (comparingRaw) {
                                "对比中 · 原始 Log 画面"
                            } else {
                                "LUT 预览 · ${activeLut.shortTag}（长按对比原片）"
                            },
                            style = NikonsnapType.caption,
                            color = if (comparingRaw) Color.White else goldAccent,
                        )
                    }
                }
            }
        }

        // Top Liquid Glass Chrome
        AnimatedVisibility(
            visible = showHud,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(glassFill)
                        .border(1.dp, glassBorder, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    IconButton(onClick = {
                        haptics.mechanicalToggle()
                        onDismiss()
                    }) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭视频预览", tint = Color.White)
                    }
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(CircleShape)
                        .background(glassFill)
                        .border(1.dp, glassBorder, CircleShape)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Videocam,
                            contentDescription = null,
                            tint = goldAccent,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            currentObj.filename,
                            color = Color.White,
                            style = NikonsnapType.telemetrySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${pagerState.currentPage + 1}/${items.size}",
                        color = Color.White.copy(alpha = 0.72f),
                        style = NikonsnapType.microStamp.copy(fontSize = 11.5.sp),
                    )
                }

                val isSelected = currentObj.handle in selectedHandles
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(
                            if (isSelected) SolidColor(goldAccent.copy(alpha = 0.16f)) else glassFill
                        )
                        .border(
                            1.dp,
                            if (isSelected) SolidColor(goldAccent) else glassBorder,
                            CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    IconButton(onClick = {
                        haptics.mechanicalToggle()
                        onToggleSelect(currentObj.handle)
                    }) {
                        Icon(
                            if (isSelected) Icons.Rounded.CheckCircle else Icons.Outlined.Circle,
                            contentDescription = "选择视频",
                            tint = if (isSelected) goldAccent else Color.White,
                        )
                    }
                }
            }
        }

        // Bottom Liquid Glass Video LUT Deck
        AnimatedVisibility(
            visible = showHud,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = Color(0xEB101319),
                border = BorderStroke(0.75.dp, Color(0x24FFFFFF)),
                shadowElevation = 14.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 14.dp),
                ) {
                    if (!currentObj.isRawVideo) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "还原 LUT 实时预览",
                                style = NikonsnapType.caption,
                                color = Color(0xFFB5BCCB),
                            )
                            Text(
                                activeLutPreset?.subtitle ?: "保持相机原始 Log 色彩",
                                style = NikonsnapType.caption,
                                color = if (activeLutPreset != null) goldAccent else Color(0xFF7D8596),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.height(8.dp))

                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            item(key = "lut-none") {
                                GlassFilterPill(
                                    label = "原片无 LUT",
                                    selected = selectedLutId.isEmpty(),
                                    onClick = {
                                        haptics.dialDetent()
                                        selectedLutId = ""
                                    },
                                )
                            }
                            items(lutPresets, key = { it.id }) { preset ->
                                GlassFilterPill(
                                    label = preset.shortTag,
                                    selected = selectedLutId == preset.id,
                                    onClick = {
                                        haptics.dialDetent()
                                        selectedLutId = preset.id
                                    },
                                )
                            }
                            item(key = "lut-import") {
                                GlassFilterPill(
                                    label = "+ 导入 .cube",
                                    selected = false,
                                    onClick = {
                                        haptics.mechanicalToggle()
                                        cubePickerLauncher.launch(arrayOf("*/*"))
                                    },
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }

                    val dateShort = formatCaptureDate(currentObj.captureDate)
                        .take(10)
                        .ifBlank { "—" }
                    val resText = if (currentObj.width > 0 && currentObj.height > 0) {
                        "${currentObj.width}×${currentObj.height}"
                    } else {
                        "—"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0x12FFFFFF))
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        VideoSpecCell("格式", currentObj.formatBadgeLabel, Modifier.weight(0.95f))
                        Box(Modifier.width(1.dp).height(24.dp).background(Color(0x1FFFFFFF)))
                        VideoSpecCell("大小", formatBytes(currentObj.size), Modifier.weight(0.9f))
                        Box(Modifier.width(1.dp).height(24.dp).background(Color(0x1FFFFFFF)))
                        VideoSpecCell("分辨率", resText, Modifier.weight(1.25f))
                        Box(Modifier.width(1.dp).height(24.dp).background(Color(0x1FFFFFFF)))
                        VideoSpecCell("日期", dateShort, Modifier.weight(1.1f))
                    }

                    Spacer(Modifier.height(12.dp))

                    val isDownloaded = currentObj.handle in downloadedHandles
                    if (currentObj.isRawVideo) {
                        LuminousGradientButton(
                            text = if (isDownloaded) "再次下载 RAW 视频原片" else "下载 RAW 视频原片",
                            icon = if (isDownloaded) Icons.Rounded.CheckCircle else Icons.Rounded.Download,
                            onClick = { onQuickDownload(currentObj, VideoExportOptions.TARGET_ORIGINAL, "") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp),
                        )
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val quickLabel = if (activeLutPreset != null) {
                                "下载 1080p · ${activeLutPreset.shortTag}"
                            } else {
                                "下载 1080p 原色"
                            }
                            LuminousGradientButton(
                                text = quickLabel,
                                icon = if (isDownloaded) Icons.Rounded.CheckCircle else Icons.Rounded.Download,
                                warm = activeLutPreset != null,
                                onClick = {
                                    onQuickDownload(
                                        currentObj,
                                        VideoExportOptions.TARGET_1080P,
                                        selectedLutId,
                                    )
                                },
                                modifier = Modifier.weight(1.62f),
                            )
                            LiquidGlassSecondaryButton(
                                text = "更多规格",
                                icon = Icons.Rounded.Tune,
                                onClick = { onOpenDownloadSheet(currentObj, selectedLutId) },
                                modifier = Modifier.weight(0.88f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoSpecCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = label,
            style = NikonsnapType.caption,
            color = Color(0xFF9AA1B2),
            maxLines = 1,
        )
        Spacer(Modifier.height(2.dp))
        MixedText(
            text = value,
            style = NikonsnapType.telemetrySmall,
            cameraAccent = true,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
