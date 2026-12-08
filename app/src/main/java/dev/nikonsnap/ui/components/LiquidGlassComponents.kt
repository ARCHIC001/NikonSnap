package dev.nikonsnap.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.nikonsnap.ui.theme.MixedText
import dev.nikonsnap.ui.theme.NikonsnapColors
import dev.nikonsnap.ui.theme.NikonsnapType
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

enum class BeaconMode {
    IDLE,
    READY,
    SEARCHING,
    CONNECTED,
    WARNING,
}

@Composable
fun GlassDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier,
        thickness = 0.75.dp,
        color = NikonsnapColors.hairline,
    )
}

/**
 * Quiet, translucent iOS 26 Liquid Glass panel:
 * neutral smoked/porcelain glass fill + 0.75dp Fresnel border + subtle centered top sheen.
 */
@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 24.dp,
    contentPadding: PaddingValues = PaddingValues(18.dp),
    beamActive: Boolean = false,
    beamWarm: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = NikonsnapColors
    val shape = RoundedCornerShape(cornerRadius)
    val sheenBase = if (beamActive) {
        lerp(p.glassHighlight, if (beamWarm) p.goldStart else p.sky, 0.35f)
    } else {
        p.glassHighlight
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(p.glassFillTop, p.glassFillBottom)
                )
            )
            .drawWithCache {
                val rPx = cornerRadius.toPx()
                val borderStroke = Stroke(width = 0.75.dp.toPx())
                val sheenWidth = 0.75.dp.toPx()

                onDrawWithContent {
                    drawContent()

                    val sheenStart = rPx.coerceAtLeast(18.dp.toPx())
                    val sheenEnd = (size.width - sheenStart).coerceAtLeast(sheenStart + 1f)
                    drawLine(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                sheenBase.copy(alpha = 0.35f),
                                Color.Transparent,
                            ),
                            startX = sheenStart,
                            endX = sheenEnd,
                        ),
                        start = Offset(sheenStart, 0.9.dp.toPx()),
                        end = Offset(sheenEnd, 0.9.dp.toPx()),
                        strokeWidth = sheenWidth,
                    )

                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(p.glassBorderTop, p.glassBorderBottom)
                        ),
                        topLeft = Offset(0.375.dp.toPx(), 0.375.dp.toPx()),
                        size = Size(size.width - 0.75.dp.toPx(), size.height - 0.75.dp.toPx()),
                        cornerRadius = CornerRadius(rPx, rPx),
                        style = borderStroke,
                    )
                }
            },
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            content = content,
        )
    }
}

/**
 * Circular frosted Liquid Glass utility button with whisper-thin Fresnel rim & mechanical snap haptic.
 */
@Composable
fun LiquidGlassIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    enabled: Boolean = true,
    hasLiveDot: Boolean = false,
    rejectHaptic: Boolean = false,
) {
    val p = NikonsnapColors
    val haptics = rememberCameraHaptics()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 480f),
        label = "glass-icon-scale",
    )

    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(
                    Brush.verticalGradient(
                        if (pressed && enabled) listOf(p.glassStrongFill, p.glassFillTop)
                        else listOf(p.glassFillTop, p.glassFillBottom)
                    )
                )
                .border(
                    width = 0.75.dp,
                    brush = Brush.verticalGradient(listOf(p.glassBorderTop, p.glassBorderBottom)),
                    shape = CircleShape,
                )
                .clickable(
                    enabled = enabled,
                    interactionSource = interactionSource,
                    indication = null,
                ) {
                    if (rejectHaptic) haptics.softReject() else haptics.mechanicalToggle()
                    onClick()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (enabled) p.ink else p.inkTertiary,
                modifier = Modifier.size(size * 0.46f),
            )
        }
        if (hasLiveDot) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF0D1017))
                    .padding(1.5.dp)
                    .clip(CircleShape)
                    .background(p.goldStart),
            )
        }
    }
}

/**
 * Crisp monochrome-inverted capsule primary CTA (`primaryFill` with `onPrimaryFill` ink)
 * with tactile shutter-release haptic confirmation.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun LuminousGradientButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    warm: Boolean = false,
) {
    val p = NikonsnapColors
    val haptics = rememberCameraHaptics()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.965f else 1f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 480f),
        label = "lum-btn-scale",
    )

    val textCol = if (enabled) p.onPrimaryFill else p.inkTertiary

    Box(
        modifier = modifier
            .heightIn(min = 50.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(if (enabled) p.primaryFill else p.glassFillTop)
            .border(
                width = 0.75.dp,
                brush = Brush.verticalGradient(
                    listOf(
                        if (enabled) Color.White.copy(alpha = 0.35f) else p.hairline,
                        Color.Transparent,
                    )
                ),
                shape = CircleShape,
            )
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
            ) {
                haptics.shutterRelease()
                onClick()
            }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = textCol,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(7.dp))
            }
            MixedText(
                text = text,
                style = NikonsnapType.ctaLabel,
                color = textCol,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Frosted glass secondary capsule action button with mechanical haptic click.
 */
@Composable
fun LiquidGlassSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    compact: Boolean = false,
    danger: Boolean = false,
) {
    val p = NikonsnapColors
    val haptics = rememberCameraHaptics()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.97f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 480f),
        label = "glass-sec-scale",
    )

    val fg = when {
        !enabled -> p.inkTertiary
        danger -> p.danger
        else -> p.ink
    }
    val borderBrush = if (danger && enabled) {
        Brush.verticalGradient(listOf(p.danger.copy(0.45f), p.danger.copy(0.18f)))
    } else {
        Brush.verticalGradient(listOf(p.glassBorderTop, p.glassBorderBottom))
    }

    Box(
        modifier = modifier
            .heightIn(min = if (compact) 34.dp else 46.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(
                when {
                    danger && enabled -> Brush.verticalGradient(
                        listOf(p.danger.copy(0.14f), p.danger.copy(0.08f))
                    )
                    pressed && enabled -> Brush.verticalGradient(listOf(p.glassStrongFill, p.glassFillTop))
                    else -> Brush.verticalGradient(listOf(p.glassFillTop, p.glassFillBottom))
                }
            )
            .border(0.75.dp, borderBrush, CircleShape)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
            ) {
                if (danger) haptics.softReject() else haptics.mechanicalToggle()
                onClick()
            }
            .padding(
                horizontal = if (compact) 12.dp else 16.dp,
                vertical = if (compact) 6.dp else 11.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(if (compact) 15.dp else 17.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
            MixedText(
                text = text,
                color = fg,
                style = if (compact) NikonsnapType.caption else NikonsnapType.ctaLabel,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Understated tinted Liquid Glass pill badge.
 */
@Composable
fun LiquidGlassPillBadge(
    text: String,
    glowing: Boolean = false,
    warm: Boolean = false,
    silver: Boolean = false,
    danger: Boolean = false,
    cameraAccent: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val p = NikonsnapColors
    val bgColor = when {
        danger -> p.danger.copy(alpha = 0.14f)
        silver -> Color(0x24DCE3F0)
        glowing && warm -> p.goldStart.copy(alpha = 0.15f)
        glowing -> p.glassStrongFill
        else -> p.glassFillTop
    }
    val borderColor = when {
        danger -> p.danger.copy(alpha = 0.30f)
        silver -> Color(0x6BD5DFEE)
        glowing && warm -> p.goldStart.copy(alpha = 0.32f)
        glowing -> p.glassBorderTop
        else -> p.hairline
    }
    val fg = when {
        danger -> p.danger
        silver -> Color(0xFFE8EEF8)
        glowing && warm -> p.goldStart
        glowing -> p.ink
        else -> p.inkSecondary
    }

    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(bgColor)
            .border(0.75.dp, borderColor, CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        MixedText(
            text = text,
            style = if (cameraAccent) NikonsnapType.microStamp else NikonsnapType.badge,
            cameraAccent = cameraAccent,
            color = fg,
            maxLines = 1,
        )
    }
}

/**
 * Clean iOS 26 Liquid Glass segmented control with neutral frosted sliding capsule & dial detent haptics.
 */
@Composable
fun LiquidGlassSegmentedControl(
    items: List<Pair<String, String?>>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = NikonsnapColors
    val haptics = rememberCameraHaptics()
    val safeCount = items.size.coerceAtLeast(1)
    val safeIdx = selectedIndex.coerceIn(0, safeCount - 1)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(CircleShape)
            .background(Brush.verticalGradient(listOf(p.glassFillTop, p.glassFillBottom)))
            .border(0.75.dp, Brush.verticalGradient(listOf(p.glassBorderTop, p.glassBorderBottom)), CircleShape)
            .padding(3.5.dp),
    ) {
        val segWidth = maxWidth / safeCount
        val indicatorX by animateDpAsState(
            targetValue = segWidth * safeIdx,
            animationSpec = spring(dampingRatio = 0.76f, stiffness = Spring.StiffnessMediumLow),
            label = "seg-droplet-x",
        )

        Box(
            modifier = Modifier
                .offset(x = indicatorX)
                .width(segWidth)
                .fillMaxHeight()
                .clip(CircleShape)
                .background(Color(0x20FFFFFF))
                .border(
                    width = 0.75.dp,
                    brush = Brush.verticalGradient(listOf(Color.White.copy(0.28f), Color.White.copy(0.06f))),
                    shape = CircleShape,
                ),
        )

        Row(modifier = Modifier.fillMaxSize()) {
            items.forEachIndexed { idx, (label, badgeText) ->
                val isSelected = idx == safeIdx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            if (idx != safeIdx) haptics.dialDetent()
                            onSelect(idx)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MixedText(
                            text = label,
                            style = NikonsnapType.ctaLabel.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                            ),
                            color = if (isSelected) p.ink else p.inkSecondary,
                            maxLines = 1,
                        )
                        if (!badgeText.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(
                                        if (isSelected) Color(0x24FFFFFF) else p.hairline
                                    )
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            ) {
                                MixedText(
                                    text = badgeText,
                                    style = NikonsnapType.badge,
                                    color = if (isSelected) p.ink else p.inkTertiary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Filter/sort selectable monochrome Liquid Glass pill chip with crisp mechanical click haptic.
 */
@Composable
fun GlassFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tabular: Boolean = false,
) {
    val p = NikonsnapColors
    val haptics = rememberCameraHaptics()
    Box(
        modifier = modifier
            .heightIn(min = 36.dp)
            .clip(CircleShape)
            .background(
                if (selected) {
                    Brush.verticalGradient(listOf(p.primaryFill, p.primaryFill))
                } else {
                    Brush.verticalGradient(listOf(p.glassFillTop, p.glassFillBottom))
                }
            )
            .border(
                width = 0.75.dp,
                brush = if (selected) {
                    Brush.verticalGradient(listOf(Color.White.copy(0.24f), Color.Transparent))
                } else {
                    Brush.verticalGradient(listOf(p.glassBorderTop, p.glassBorderBottom))
                },
                shape = CircleShape,
            )
            .clickable {
                haptics.mechanicalToggle()
                onClick()
            }
            .padding(horizontal = 14.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        MixedText(
            text = label,
            color = if (selected) p.onPrimaryFill else p.inkSecondary,
            style = if (tabular) NikonsnapType.telemetrySmall else NikonsnapType.caption,
            maxLines = 1,
        )
    }
}

/**
 * Calm flat-emerald Liquid Glass Switch (`50x30dp`) with subtle mid-travel elastic droplet squish.
 */
@Composable
fun LiquidGlassSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = NikonsnapColors
    val haptics = rememberCameraHaptics()
    val thumbProgress by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.70f, stiffness = 440f),
        label = "glass-switch",
    )
    val trackColor by animateColorAsState(
        targetValue = if (checked) p.success else Color(0x22FFFFFF),
        animationSpec = tween(180),
        label = "glass-switch-track",
    )

    val stretchDp = (sin(thumbProgress * PI).toFloat() * 3.dp.value).dp

    Box(
        modifier = modifier
            .width(50.dp)
            .height(30.dp)
            .clip(CircleShape)
            .background(trackColor)
            .border(
                width = 0.75.dp,
                color = if (checked) p.success else p.hairline,
                shape = CircleShape,
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                haptics.mechanicalToggle()
                onCheckedChange(!checked)
            }
            .padding(3.dp),
    ) {
        val density = LocalDensity.current
        Box(
            modifier = Modifier
                .offset {
                    val travelPx = with(density) { (20.dp - stretchDp).toPx() }
                    IntOffset((travelPx * thumbProgress).roundToInt(), 0)
                }
                .width(24.dp + stretchDp)
                .height(24.dp)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

/**
 * Recessed 64dp Nikon Zf / FM2 Knurled Command Dial selector:
 * horizontal cylindrical barrel shading, fixed top-center champagne-gold index pointer,
 * scrolling engraved scale ticks, drag-to-spin & tap-to-detent physics with realistic haptics.
 */
@Composable
fun MechanicalCameraDial(
    stops: List<String>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (stops.isEmpty()) return
    val p = NikonsnapColors
    val haptics = rememberCameraHaptics()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val safeIdx = selectedIndex.coerceIn(0, stops.lastIndex)
    val latestOnSelect by rememberUpdatedState(onSelectIndex)
    val latestStops by rememberUpdatedState(stops)

    val dialPos = remember { Animatable(safeIdx.toFloat()) }
    var isDragging by remember { mutableStateOf(false) }
    var lastMajorIdx by remember { mutableIntStateOf(safeIdx) }
    var lastMicroTick by remember { mutableIntStateOf(safeIdx * 4) }

    LaunchedEffect(safeIdx) {
        if (!isDragging) {
            lastMajorIdx = safeIdx
            lastMicroTick = safeIdx * 4
            if (abs(dialPos.value - safeIdx) > 0.01f) {
                dialPos.animateTo(
                    targetValue = safeIdx.toFloat(),
                    animationSpec = spring(dampingRatio = 0.74f, stiffness = Spring.StiffnessMediumLow),
                )
            }
        }
    }

    val shape = RoundedCornerShape(18.dp)
    val stopSpacingPx = with(density) { 76.dp.toPx() }
    val subTicksPerStop = 4
    val totalMicroTicks = stops.lastIndex * subTicksPerStop

    val barrelBg = Brush.horizontalGradient(
        listOf(Color(0xD80A0C12), Color(0xEE181B24), Color(0xD80A0C12))
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(shape)
            .background(barrelBg)
            .border(0.75.dp, Brush.verticalGradient(listOf(p.glassBorderTop, p.glassBorderBottom)), shape)
            .pointerInput(stops) {
                detectTapGestures { offset ->
                    val centerX = size.width / 2f
                    val tappedIdx = (dialPos.value + (offset.x - centerX) / stopSpacingPx)
                        .roundToInt()
                        .coerceIn(0, latestStops.lastIndex)
                    haptics.dialDetent()
                    lastMajorIdx = tappedIdx
                    lastMicroTick = tappedIdx * subTicksPerStop
                    latestOnSelect(tappedIdx)
                    scope.launch {
                        dialPos.animateTo(
                            targetValue = tappedIdx.toFloat(),
                            animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
                        )
                    }
                }
            }
            .pointerInput(stops) {
                detectHorizontalDragGestures(
                    onDragStart = {
                        isDragging = true
                        scope.launch { dialPos.stop() }
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        val rawNext = dialPos.value - dragAmount / stopSpacingPx
                        val clamped = rawNext.coerceIn(-0.28f, latestStops.lastIndex + 0.28f)
                        scope.launch { dialPos.snapTo(clamped) }

                        val microBucket = (clamped * subTicksPerStop).roundToInt()
                        if (microBucket != lastMicroTick) {
                            lastMicroTick = microBucket
                            if (microBucket % subTicksPerStop != 0) {
                                haptics.dialMicroTick()
                            }
                        }
                        val nearest = clamped.roundToInt().coerceIn(0, latestStops.lastIndex)
                        if (nearest != lastMajorIdx) {
                            lastMajorIdx = nearest
                            haptics.dialDetent()
                        }
                    },
                    onDragEnd = {
                        isDragging = false
                        val snapped = dialPos.value.roundToInt().coerceIn(0, latestStops.lastIndex)
                        if (snapped != safeIdx) {
                            haptics.dialDetent()
                            latestOnSelect(snapped)
                        }
                        scope.launch {
                            dialPos.animateTo(
                                targetValue = snapped.toFloat(),
                                animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
                            )
                        }
                    },
                    onDragCancel = {
                        isDragging = false
                        val snapped = dialPos.value.roundToInt().coerceIn(0, latestStops.lastIndex)
                        latestOnSelect(snapped)
                        scope.launch {
                            dialPos.animateTo(
                                targetValue = snapped.toFloat(),
                                animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
                            )
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val currentPos = dialPos.value
        val dialMaxWidth = maxWidth

        // Scrolling knurled tick ruler + fixed champagne-gold top center index triangle
        Canvas(modifier = Modifier.fillMaxSize()) {
            val centerX = size.width / 2f
            val majorH = 12.dp.toPx()
            val minorH = 6.dp.toPx()
            val topY = 8.dp.toPx()

            // Faint vertical center index hairline
            drawLine(
                color = p.goldStart.copy(alpha = 0.22f),
                start = Offset(centerX, 6.dp.toPx()),
                end = Offset(centerX, size.height - 6.dp.toPx()),
                strokeWidth = 0.75.dp.toPx(),
            )

            // Draw minor & major ticks including 2 extra notches on each end for smooth barrel feel
            for (k in -2..(totalMicroTicks + 2)) {
                val stopCoord = k.toFloat() / subTicksPerStop
                val x = centerX + (stopCoord - currentPos) * stopSpacingPx
                if (x < -12f || x > size.width + 12f) continue

                val edgeFade = (1f - abs(x - centerX) / (size.width * 0.54f)).coerceIn(0f, 1f)
                val inBounds = k in 0..totalMicroTicks
                val isMajor = inBounds && (k % subTicksPerStop == 0)
                val h = if (isMajor) majorH else minorH
                val tickColor = if (isMajor) {
                    val centerHighlight = (1f - abs(stopCoord - currentPos) * 2f).coerceIn(0f, 1f)
                    lerp(p.inkTertiary, p.ink, centerHighlight).copy(alpha = (0.35f + 0.55f * centerHighlight) * edgeFade)
                } else {
                    p.inkTertiary.copy(alpha = 0.50f * edgeFade)
                }

                drawLine(
                    color = tickColor,
                    start = Offset(x, topY),
                    end = Offset(x, topY + h),
                    strokeWidth = if (isMajor) 1.25.dp.toPx() else 0.75.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            // Fixed top-center champagne-gold index triangle
            val triW = 7.dp.toPx()
            val triH = 4.5.dp.toPx()
            val pointerPath = Path().apply {
                moveTo(centerX - triW / 2f, 1.dp.toPx())
                lineTo(centerX + triW / 2f, 1.dp.toPx())
                lineTo(centerX, 1.dp.toPx() + triH)
                close()
            }
            drawPath(path = pointerPath, color = p.goldStart)
        }

        // Curved-barrel stop labels positioned smoothly beneath tick marks
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 22.dp, bottom = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            val halfSpanPx = with(density) { (dialMaxWidth * 0.52f).toPx() }.coerceAtLeast(1f)
            stops.forEachIndexed { idx, label ->
                val dxPx = (idx - currentPos) * stopSpacingPx
                val distFrac = (abs(idx - currentPos) / 1.8f).coerceIn(0f, 1f)
                val radialFade = (1f - abs(dxPx) / halfSpanPx).coerceIn(0f, 1f)
                if (radialFade > 0.04f) {
                    val isCenter = abs(idx - currentPos) < 0.35f
                    val scaleVal = 1.06f - 0.16f * distFrac
                    val alphaVal = (0.28f + 0.72f * (1f - distFrac)) * (0.3f + 0.7f * radialFade)
                    MixedText(
                        text = label,
                        style = NikonsnapType.telemetryMedium.copy(
                            fontSize = 15.sp,
                            fontWeight = if (isCenter) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        cameraAccent = true,
                        color = if (isCenter) p.ink else p.inkSecondary,
                        maxLines = 1,
                        modifier = Modifier.graphicsLayer {
                            translationX = dxPx
                            scaleX = scaleVal
                            scaleY = scaleVal
                            alpha = alphaVal.coerceIn(0.22f, 1f)
                        },
                    )
                }
            }
        }
    }
}

/**
 * Legacy wrapper preserved so existing callers seamlessly adopt [MechanicalCameraDial].
 */
@Composable
fun LiquidGlassKeepAliveTrack(
    stops: List<String>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    MechanicalCameraDial(
        stops = stops,
        selectedIndex = selectedIndex,
        onSelectIndex = onSelectIndex,
        modifier = modifier,
    )
}

/**
 * Slim 30dp rear camera command-wheel scrub ruler for darkroom photo preview.
 */
@Composable
fun CameraScrubDial(
    currentPosition: Float,
    itemCount: Int,
    onScrubDelta: (Float) -> Unit,
    onScrubEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (itemCount <= 1) return
    val haptics = rememberCameraHaptics()
    val density = LocalDensity.current
    val tickSpacingPx = with(density) { 26.dp.toPx() }
    val latestOnScrub by rememberUpdatedState(onScrubDelta)
    val latestOnEnd by rememberUpdatedState(onScrubEnd)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(30.dp)
            .pointerInput(itemCount) {
                var accumTicks = 0
                detectHorizontalDragGestures(
                    onDragStart = {
                        accumTicks = (currentPosition * 2f).roundToInt()
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        latestOnScrub(dragAmount)
                        val tickNow = ((currentPosition * 2f) - dragAmount / (tickSpacingPx * 0.5f)).roundToInt()
                        if (tickNow != accumTicks) {
                            accumTicks = tickNow
                            haptics.dialMicroTick()
                        }
                    },
                    onDragEnd = { latestOnEnd() },
                    onDragCancel = { latestOnEnd() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val centerX = size.width / 2f
            val subDiv = 4
            val minTick = -4
            val maxTick = (itemCount - 1) * subDiv + 4
            val tickTop = 8.dp.toPx()

            for (k in minTick..maxTick) {
                val frameCoord = k.toFloat() / subDiv
                val x = centerX + (frameCoord - currentPosition) * tickSpacingPx
                if (x < 4f || x > size.width - 4f) continue

                val edgeFade = (1f - abs(x - centerX) / (size.width * 0.50f)).coerceIn(0f, 1f)
                val inBounds = k in 0..((itemCount - 1) * subDiv)
                val isMajor = inBounds && (k % subDiv == 0)
                val h = if (isMajor) 12.dp.toPx() else 6.dp.toPx()
                val col = Color.White.copy(alpha = (if (isMajor) 0.55f else 0.24f) * edgeFade)

                drawLine(
                    color = col,
                    start = Offset(x, tickTop + (12.dp.toPx() - h) * 0.5f),
                    end = Offset(x, tickTop + (12.dp.toPx() + h) * 0.5f),
                    strokeWidth = if (isMajor) 1.1.dp.toPx() else 0.75.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            // Fixed center champagne-gold command needle
            drawLine(
                color = Color(0xFFE6BE4E),
                start = Offset(centerX, 4.dp.toPx()),
                end = Offset(centerX, 22.dp.toPx()),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

/**
 * 10-interval engraved camera LCD micro-tick ruler beneath capacity & transfer bars.
 */
@Composable
fun CameraLcdScaleTicks(
    modifier: Modifier = Modifier,
) {
    val p = NikonsnapColors
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(6.dp),
    ) {
        val segments = 10
        val step = size.width / segments
        val tickStroke = 0.75.dp.toPx()
        val shortH = 3.dp.toPx()
        val tallH = 5.dp.toPx()
        for (i in 0..segments) {
            val isMajor = i == 0 || i == segments / 2 || i == segments
            val x = (i * step).coerceIn(tickStroke / 2f, size.width - tickStroke / 2f)
            val h = if (isMajor) tallH else shortH
            drawLine(
                color = p.inkTertiary.copy(alpha = if (isMajor) 0.52f else 0.34f),
                start = Offset(x, 0f),
                end = Offset(x, h),
                strokeWidth = tickStroke,
                cap = StrokeCap.Round,
            )
        }
    }
}

/**
 * Calm 9-bar slim spectrum visualizer with smooth multi-harmonic organic wave cadence.
 */
@Composable
fun LuminousSpectrumVisualizer(
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val p = NikonsnapColors
    val transition = rememberInfiniteTransition(label = "xfer-spectrum")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "spec-phase",
    )
    val activityFactor by animateFloatAsState(
        targetValue = if (active) 1f else 0.32f,
        animationSpec = tween(durationMillis = 520),
        label = "spec-activity",
    )

    Canvas(modifier = modifier.height(42.dp)) {
        val count = 9
        val barW = 3.dp.toPx()
        val gap = (size.width - count * barW) / (count - 1).coerceAtLeast(1)
        val baseProfile = floatArrayOf(0.36f, 0.56f, 0.78f, 0.54f, 0.88f, 0.68f, 0.96f, 0.74f, 0.86f)
        for (i in 0 until count) {
            val harmonic = 0.58f +
                0.28f * abs(sin(phase + i * 0.6)).toFloat() +
                0.14f * cos(phase * 2.0 - i * 0.4).toFloat()
            val eff = 0.32f + (harmonic - 0.32f) * activityFactor
            val barH = (size.height * baseProfile[i] * eff).coerceAtLeast(6.dp.toPx())
            val x = i * (barW + gap)
            val isPeak = i >= count - 2
            val barColor = when {
                activityFactor < 0.45f -> lerp(p.hairline, p.inkSecondary.copy(alpha = 0.45f), activityFactor)
                isPeak -> p.goldStart
                else -> p.inkSecondary.copy(alpha = 0.55f)
            }
            drawRoundRect(
                color = barColor,
                topLeft = Offset(x, size.height - barH),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}

/**
 * Compact 4-bar slim equalizer.
 */
@Composable
fun MiniGlassEqualizer(
    activeColor: Color,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "mini-eq")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "eq-phase",
    )

    Canvas(modifier = modifier.size(width = 16.dp, height = 11.dp)) {
        val count = 4
        val w = 1.8.dp.toPx()
        val gap = (size.width - count * w) / (count - 1).coerceAtLeast(1)
        val profile = floatArrayOf(0.52f, 0.92f, 0.66f, 0.84f)
        for (i in 0 until count) {
            val anim = 0.55f + 0.45f * abs(sin(phase + i * 0.75)).toFloat()
            val h = size.height * profile[i] * anim
            val x = i * (w + gap)
            drawRoundRect(
                color = activeColor,
                topLeft = Offset(x, size.height - h),
                size = Size(w, h),
                cornerRadius = CornerRadius(0.9.dp.toPx()),
            )
        }
    }
}

data class FloatingTabItem(
    val label: String,
    val icon: ImageVector,
    val hasBadgeDot: Boolean = false,
)

/**
 * Sleek floating iOS 26 Liquid Glass navigation dock (`60dp` capsule, 0.75dp Fresnel rim,
 * pure neutral frosted sliding lens pill, spring icon lift & dial detent haptic).
 */
@Composable
fun LiquidGlassTabBar(
    items: List<FloatingTabItem>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = NikonsnapColors
    val haptics = rememberCameraHaptics()
    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = p.dockSurface,
            border = BorderStroke(
                width = 0.75.dp,
                brush = Brush.verticalGradient(listOf(p.glassBorderTop, p.glassBorderBottom)),
            ),
            shadowElevation = 14.dp,
            tonalElevation = 0.dp,
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp),
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(4.dp),
            ) {
                val count = items.size.coerceAtLeast(1)
                val tabWidth = maxWidth / count
                val indicatorX by animateDpAsState(
                    targetValue = tabWidth * selectedIndex,
                    animationSpec = spring(
                        dampingRatio = 0.74f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                    label = "tab-droplet-x",
                )

                Box(
                    modifier = Modifier
                        .offset(x = indicatorX)
                        .width(tabWidth)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(Color(0x1BFFFFFF))
                        .border(
                            width = 0.75.dp,
                            brush = Brush.verticalGradient(
                                listOf(
                                    Color.White.copy(alpha = 0.24f),
                                    Color.Transparent,
                                )
                            ),
                            shape = CircleShape,
                        ),
                )

                Row(modifier = Modifier.fillMaxSize()) {
                    items.forEachIndexed { index, item ->
                        val isSelected = index == selectedIndex
                        val tint by animateColorAsState(
                            targetValue = if (isSelected) p.ink else p.inkTertiary,
                            animationSpec = tween(160),
                            label = "tab-tint-$index",
                        )
                        val iconScale by animateFloatAsState(
                            targetValue = if (isSelected) 1.08f else 1f,
                            animationSpec = spring(dampingRatio = 0.68f, stiffness = 420f),
                            label = "tab-icon-scale-$index",
                        )
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) {
                                    if (index != selectedIndex) haptics.dialDetent()
                                    onSelect(index)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Box(
                                    modifier = Modifier.graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    },
                                ) {
                                    Icon(
                                        imageVector = item.icon,
                                        contentDescription = item.label,
                                        tint = tint,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    if (item.hasBadgeDot) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .align(Alignment.TopEnd)
                                                .offset(x = 3.dp, y = (-2).dp)
                                                .clip(CircleShape)
                                                .background(p.goldStart),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = item.label,
                                    color = tint,
                                    style = NikonsnapType.caption.copy(
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                    ),
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
