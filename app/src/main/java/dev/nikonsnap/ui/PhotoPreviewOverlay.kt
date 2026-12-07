package dev.nikonsnap.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.nikonsnap.camera.CameraObject
import dev.nikonsnap.camera.CameraSession
import dev.nikonsnap.ui.components.CameraScrubDial
import dev.nikonsnap.ui.components.LuminousGradientButton
import dev.nikonsnap.ui.components.rememberCameraHaptics
import dev.nikonsnap.ui.theme.MixedText
import dev.nikonsnap.ui.theme.NikonsnapType
import kotlinx.coroutines.launch

/**
 * Full-screen darkroom loupe with frosted Liquid Glass floating chrome,
 * live horizontal filmstrip scrubber, pinch/double-tap zoom, and glowing
 * full-resolution download button.
 */
@Composable
fun PhotoPreviewOverlay(
    session: CameraSession,
    items: List<CameraObject>,
    initialIndex: Int,
    downloadedHandles: Set<Long>,
    selectedHandles: Set<Long>,
    onToggleSelect: (Long) -> Unit,
    onDownload: (CameraObject) -> Unit,
    onDismiss: () -> Unit,
) {
    if (items.isEmpty()) {
        onDismiss()
        return
    }
    BackHandler { onDismiss() }

    val safeInitial = initialIndex.coerceIn(0, items.lastIndex)
    val pagerState = rememberPagerState(initialPage = safeInitial) { items.size }
    val stripState = rememberLazyListState(initialFirstVisibleItemIndex = safeInitial)
    val scope = rememberCoroutineScope()
    val haptics = rememberCameraHaptics()
    val density = LocalDensity.current
    val tickSpacingPx = with(density) { 26.dp.toPx() }
    val context = LocalContext.current
    val activity = remember(context) { context.findHostActivity() }
    val currentObj = items[pagerState.currentPage]
    var currentPageZoomed by remember { mutableStateOf(false) }
    var showHud by remember { mutableStateOf(true) }
    var pagerWidthPx by remember { mutableFloatStateOf(1080f) }
    var previousPage by remember { mutableIntStateOf(safeInitial) }

    val glassFill = Brush.verticalGradient(listOf(Color(0x22FFFFFF), Color(0x10FFFFFF)))
    val glassBorder = Brush.verticalGradient(listOf(Color(0x2EFFFFFF), Color(0x10FFFFFF)))
    val goldAccent = Color(0xFFE6BE4E)

    // Enable hardware HDR luminance headroom when viewing Nikon 10-bit HLG .HIF photos.
    DisposableEffect(currentObj.isHdrPhoto, activity) {
        val window = activity?.window
        if (window != null) {
            window.colorMode = if (currentObj.isHdrPhoto) {
                ActivityInfo.COLOR_MODE_HDR
            } else {
                ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
            }
        }
        onDispose {
            activity?.window?.colorMode = ActivityInfo.COLOR_MODE_HDR
        }
    }

    LaunchedEffect(pagerState.currentPage) {
        currentPageZoomed = false
        if (pagerState.currentPage != previousPage) {
            previousPage = pagerState.currentPage
            haptics.dialDetent()
        }
        stripState.animateScrollToItem((pagerState.currentPage - 2).coerceAtLeast(0))
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF08090C))
            .onSizeChanged { pagerWidthPx = it.width.toFloat().coerceAtLeast(1f) },
    ) {
        HorizontalPager(
            state = pagerState,
            userScrollEnabled = !currentPageZoomed,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val item = items[page]
            var scale by remember(item.handle) { mutableFloatStateOf(1f) }
            var offset by remember(item.handle) { mutableStateOf(Offset.Zero) }

            LaunchedEffect(scale, pagerState.currentPage) {
                if (page == pagerState.currentPage) {
                    currentPageZoomed = scale > 1.05f
                }
            }

            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(item.handle) {
                        detectTapGestures(
                            onTap = { showHud = !showHud },
                            onDoubleTap = {
                                if (scale > 1.05f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.5f
                                }
                            },
                        )
                    }
                    .pointerInput(item.handle) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val event = awaitPointerEvent()
                                val pressedCount = event.changes.count { it.pressed }
                                if (pressedCount >= 2 || scale > 1.05f) {
                                    val zoomChange = event.calculateZoom()
                                    val panChange = event.calculatePan()
                                    val newScale = (scale * zoomChange).coerceIn(1f, 5f)
                                    scale = newScale
                                    offset = if (newScale > 1.05f) offset + panChange else Offset.Zero
                                    event.changes.forEach {
                                        if (it.positionChanged()) it.consume()
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                CameraThumbnail(
                    session = session,
                    handle = item.handle,
                    large = true,
                    preferHdr = item.isHdrPhoto,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        },
                )
            }
        }

        // Floating Liquid Glass Top Header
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
                        Icon(Icons.Rounded.Close, contentDescription = "关闭预览", tint = Color.White)
                    }
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(CircleShape)
                        .background(glassFill)
                        .border(1.dp, glassBorder, CircleShape)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        currentObj.filename,
                        color = Color.White,
                        style = NikonsnapType.telemetrySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (currentObj.isHdrPhoto) {
                        Spacer(Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(goldAccent.copy(alpha = 0.16f))
                                .border(0.75.dp, goldAccent.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "HDR",
                                style = NikonsnapType.microStamp,
                                color = goldAccent,
                            )
                        }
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
                            contentDescription = "选择",
                            tint = if (isSelected) goldAccent else Color.White,
                        )
                    }
                }
            }
        }

        // Bottom Frosted Liquid Glass Deck with Live Filmstrip, Command Wheel & Specs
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
                color = Color(0xE8111319),
                border = BorderStroke(0.75.dp, Color(0x24FFFFFF)),
                shadowElevation = 14.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 14.dp),
                ) {
                    LazyRow(
                        state = stripState,
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        itemsIndexed(items, key = { _, it -> "strip${it.handle}" }) { idx, obj ->
                            val active = idx == pagerState.currentPage
                            val tileShape = RoundedCornerShape(8.dp)
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(tileShape)
                                    .border(
                                        width = if (active) 1.8.dp else 0.75.dp,
                                        brush = if (active) SolidColor(goldAccent) else glassBorder,
                                        shape = tileShape,
                                    )
                                    .clickable {
                                        scope.launch { pagerState.animateScrollToPage(idx) }
                                    },
                            ) {
                                CameraThumbnail(
                                    session = session,
                                    handle = obj.handle,
                                    preferHdr = obj.isHdrPhoto,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }

                    if (items.size > 1) {
                        Spacer(Modifier.height(6.dp))
                        CameraScrubDial(
                            currentPosition = pagerState.currentPage + pagerState.currentPageOffsetFraction,
                            itemCount = items.size,
                            onScrubDelta = { dragAmount ->
                                val scale = pagerWidthPx / tickSpacingPx.coerceAtLeast(1f)
                                scope.launch {
                                    pagerState.scrollBy(-dragAmount * scale)
                                }
                            },
                            onScrubEnd = {
                                scope.launch {
                                    pagerState.animateScrollToPage(pagerState.currentPage)
                                }
                            },
                            modifier = Modifier.padding(horizontal = 14.dp),
                        )
                        Spacer(Modifier.height(6.dp))
                    } else {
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
                    val formatLabel = when {
                        currentObj.isHdrPhoto -> "HIF HDR"
                        currentObj.isNraw -> "N-RAW"
                        currentObj.isRedRaw -> "R3D"
                        else -> currentObj.extension.ifEmpty { "RAW" }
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
                        SpecCell("格式", formatLabel, Modifier.weight(1.0f))
                        Box(Modifier.width(1.dp).height(24.dp).background(Color(0x1FFFFFFF)))
                        SpecCell("大小", formatBytes(currentObj.size), Modifier.weight(0.9f))
                        Box(Modifier.width(1.dp).height(24.dp).background(Color(0x1FFFFFFF)))
                        SpecCell("分辨率", resText, Modifier.weight(1.25f))
                        Box(Modifier.width(1.dp).height(24.dp).background(Color(0x1FFFFFFF)))
                        SpecCell("日期", dateShort, Modifier.weight(1.1f))
                    }

                    Spacer(Modifier.height(12.dp))

                    val isDownloaded = currentObj.handle in downloadedHandles
                    LuminousGradientButton(
                        text = if (isDownloaded) "再次下载" else "下载选项",
                        icon = if (isDownloaded) Icons.Rounded.CheckCircle else Icons.Rounded.Download,
                        onClick = { onDownload(currentObj) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SpecCell(label: String, value: String, modifier: Modifier = Modifier) {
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

internal fun formatCaptureDate(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.length >= 15 && trimmed[8] == 'T') {
        val y = trimmed.substring(0, 4)
        val m = trimmed.substring(4, 6)
        val d = trimmed.substring(6, 8)
        val hh = trimmed.substring(9, 11)
        val mm = trimmed.substring(11, 13)
        val ss = trimmed.substring(13, 15)
        return "$y-$m-$d $hh:$mm:$ss"
    }
    return if (trimmed.length >= 10) {
        trimmed.substring(0, 10).replace(':', '-') + trimmed.substring(10)
    } else {
        trimmed.replace(':', '-')
    }
}

private fun Context.findHostActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
