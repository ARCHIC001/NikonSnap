package dev.nikonsnap.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SettingsEthernet
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nikonsnap.camera.CameraStorage
import dev.nikonsnap.camera.NikonCameraCatalog
import dev.nikonsnap.camera.SessionState
import dev.nikonsnap.ui.components.BeaconMode
import dev.nikonsnap.ui.components.BreathingStatusDot
import dev.nikonsnap.ui.components.FullScreenOpticalStage
import dev.nikonsnap.ui.components.GlassDivider
import dev.nikonsnap.ui.components.LiquidGlassCard
import dev.nikonsnap.ui.components.LiquidGlassIconButton
import dev.nikonsnap.ui.components.LiquidGlassPillBadge
import dev.nikonsnap.ui.components.LiquidGlassSecondaryButton
import dev.nikonsnap.ui.components.LuminousGradientButton
import dev.nikonsnap.ui.components.MonumentalOpticalLensCore
import dev.nikonsnap.ui.components.rememberCameraHaptics
import dev.nikonsnap.ui.theme.MixedText
import dev.nikonsnap.ui.theme.NikonsnapColors
import dev.nikonsnap.ui.theme.NikonsnapType
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class ConnectConsoleMode {
    CONNECTED,
    CONNECTING,
    RECONNECTING,
    IDLE,
}

/**
 * Connect home experience aligned with restrained iOS 26 Liquid Glass philosophy:
 * spacious hero headline, 240dp precision optical glass orb, clean monochrome CTA,
 * and surgical champagne-gold status accents. Zero raw protocol codes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectScreen(
    wifiSsid: String?,
    wifiGateway: String?,
    onWifi: Boolean,
    onCameraNetwork: Boolean,
    wifiLostDuringSession: Boolean,
    lastIp: String?,
    lastCameraName: String? = null,
    subnetScanEnabled: Boolean,
    sessionState: SessionState,
    connecting: Boolean,
    storages: List<CameraStorage>,
    onConnect: (allowAnyWifi: Boolean) -> Unit,
    onConnectManual: (String) -> Unit,
    onDisconnect: () -> Unit,
    onReconnect: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onDismissWifiLost: () -> Unit,
    onGoGallery: () -> Unit,
) {
    val p = NikonsnapColors
    val haptics = rememberCameraHaptics()
    val scope = rememberCoroutineScope()
    var showManualSheet by remember { mutableStateOf(false) }
    var showGuideSheet by remember { mutableStateOf(false) }
    var manualIp by remember(lastIp) { mutableStateOf(lastIp ?: "192.168.1.1") }

    var rootOriginInWindow by remember { mutableStateOf(Offset.Zero) }
    var lensCenterPx by remember { mutableStateOf(Offset.Unspecified) }
    val connectedState = sessionState as? SessionState.Connected
    val isConnected = connectedState != null
    val latestIsConnected by rememberUpdatedState(isConnected)

    val shutterActuation = remember { Animatable(0f) }
    val pulseAnim = remember { Animatable(0f) }
    val irisReveal = remember { Animatable(0f) }
    val portalExpand = remember { Animatable(0f) }
    val portalGlow = remember { Animatable(if (isConnected) 0.65f else 0.12f) }
    var navigatingToGallery by remember { mutableStateOf(false) }

    var shutterJob by remember { mutableStateOf<Job?>(null) }
    var pulseJob by remember { mutableStateOf<Job?>(null) }
    var glowJob by remember { mutableStateOf<Job?>(null) }

    val launchPortalBloomAndWave: () -> Unit = {
        pulseJob?.cancel()
        pulseJob = scope.launch {
            pulseAnim.snapTo(0.001f)
            pulseAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 2200, easing = FastOutSlowInEasing),
            )
            pulseAnim.snapTo(0f)
        }
        glowJob?.cancel()
        glowJob = scope.launch {
            portalGlow.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 680, easing = FastOutSlowInEasing),
            )
            portalGlow.animateTo(
                targetValue = if (latestIsConnected) 0.65f else 0.14f,
                animationSpec = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
            )
        }
    }

    val triggerShutterAndPulse: () -> Unit = {
        shutterJob?.cancel()
        shutterJob = scope.launch {
            shutterActuation.snapTo(0f)
            shutterActuation.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
            )
            shutterActuation.animateTo(
                targetValue = 0f,
                animationSpec = spring(dampingRatio = 0.72f, stiffness = 140f),
            )
        }
        launchPortalBloomAndWave()
    }

    LaunchedEffect(Unit) {
        delay(160)
        if (latestIsConnected || onCameraNetwork) {
            launchPortalBloomAndWave()
        }
        irisReveal.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 1750, easing = FastOutSlowInEasing),
        )
    }

    var prevConnected by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(isConnected) {
        if (prevConnected == false && isConnected) {
            haptics.shutterRelease()
            triggerShutterAndPulse()
        } else if (prevConnected == true && !isConnected) {
            glowJob?.cancel()
            glowJob = scope.launch {
                portalGlow.animateTo(
                    targetValue = 0.10f,
                    animationSpec = tween(durationMillis = 1400, easing = FastOutSlowInEasing),
                )
            }
        }
        prevConnected = isConnected
    }

    val beaconMode = when {
        wifiLostDuringSession -> BeaconMode.WARNING
        connecting || sessionState is SessionState.Reconnecting -> BeaconMode.SEARCHING
        connectedState != null -> BeaconMode.CONNECTED
        onCameraNetwork -> BeaconMode.READY
        else -> BeaconMode.IDLE
    }

    val statusDotColor = when (beaconMode) {
        BeaconMode.CONNECTED -> p.goldStart
        BeaconMode.SEARCHING -> p.sky
        BeaconMode.READY -> p.success
        BeaconMode.WARNING -> p.danger
        BeaconMode.IDLE -> p.inkTertiary
    }
    val statusPulsing = beaconMode == BeaconMode.CONNECTED || beaconMode == BeaconMode.SEARCHING

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                rootOriginInWindow = coords.positionInWindow()
            },
    ) {
        // Full-bleed edge-to-edge optical camera stage locked to the center lens element
        FullScreenOpticalStage(
            mode = beaconMode,
            lensCenterPx = lensCenterPx,
            shutterActuation = shutterActuation.value,
            pulseProgress = pulseAnim.value,
            portalOpen = (portalGlow.value + portalExpand.value).coerceIn(0f, 1f),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp),
        ) {
            Spacer(Modifier.height(8.dp))

        // Top Bar: Breathing Camera Status LED + Wordmark + Frosted Glass Utility Orbs
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                BreathingStatusDot(
                    color = statusDotColor,
                    pulsing = statusPulsing,
                    dotSize = 9.dp,
                )
                Text(
                    text = "NikonSnap",
                    style = NikonsnapType.wordmark,
                    color = p.ink,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LiquidGlassIconButton(
                    icon = Icons.Rounded.SettingsEthernet,
                    contentDescription = "手动连接",
                    onClick = { showManualSheet = true },
                    size = 40.dp,
                    hasLiveDot = subnetScanEnabled || !lastIp.isNullOrBlank(),
                )
                LiquidGlassIconButton(
                    icon = Icons.AutoMirrored.Rounded.HelpOutline,
                    contentDescription = "使用指引",
                    onClick = { showGuideSheet = true },
                    size = 40.dp,
                )
            }
        }

        // Hotspot departure warning card
        if (wifiLostDuringSession) {
            Spacer(Modifier.height(14.dp))
            LiquidGlassCard(
                cornerRadius = 20.dp,
                contentPadding = PaddingValues(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    LiquidGlassPillBadge("相机热点已断开", danger = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LiquidGlassSecondaryButton(
                            text = "切换 Wi-Fi",
                            compact = true,
                            danger = true,
                            onClick = onOpenWifiSettings,
                        )
                        LiquidGlassSecondaryButton(
                            text = "忽略",
                            compact = true,
                            onClick = onDismissWifiLost,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                MixedText(
                    text = "未完成的传图任务已自动暂停，重连相机热点即可恢复传输。",
                    style = NikonsnapType.caption,
                    color = p.inkSecondary,
                )
            }
        }

        Spacer(Modifier.height(22.dp))

        val activeModelRaw = when (sessionState) {
            is SessionState.Connected -> sessionState.model
            is SessionState.Reconnecting -> sessionState.model ?: lastCameraName
            else -> lastCameraName
        }
        val cameraProfile = remember(activeModelRaw) {
            NikonCameraCatalog.resolve(activeModelRaw)
        }

        // Grand Hero Headline + Restrained Subtitle
        val headline = when (sessionState) {
            is SessionState.Connected -> cameraProfile.displayName
            is SessionState.Reconnecting -> sessionState.model
                ?.let { NikonCameraCatalog.resolve(it).displayName }
                ?: "正在重连相机"
            SessionState.Discovering -> "正在搜索相机"
            SessionState.Connecting -> "正在建立直连"
            else -> if (onCameraNetwork) "相机热点已就绪" else "连接你的尼康相机"
        }
        MixedText(
            text = headline,
            style = NikonsnapType.displayHero,
            color = p.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(5.dp))
        MixedText(
            text = if (connectedState != null) {
                "${cameraProfile.sensorFormat.shortLabel} ${cameraProfile.sensorFormat.zhLabel} · 无线高速直连"
            } else {
                sessionSubtitle(sessionState, onCameraNetwork)
            },
            style = NikonsnapType.body,
            color = p.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        Spacer(Modifier.height(26.dp))

        // Grand 212dp Sculptural Optical Lens Core (locked to FullScreenOpticalStage)
        val (orbDesc, orbEnabled, orbAction) = when {
            connectedState != null -> OrbActionSpec(
                desc = "进入相机相册",
                enabled = !navigatingToGallery,
                action = {
                    if (!navigatingToGallery) {
                        navigatingToGallery = true
                        scope.launch {
                            portalExpand.animateTo(
                                targetValue = 1f,
                                animationSpec = tween(durationMillis = 580, easing = FastOutSlowInEasing),
                            )
                            onGoGallery()
                            delay(120)
                            portalExpand.snapTo(0f)
                            navigatingToGallery = false
                        }
                    }
                },
            )
            sessionState is SessionState.Reconnecting -> OrbActionSpec(
                desc = "取消自动重连",
                enabled = true,
                action = onDisconnect,
            )
            connecting -> OrbActionSpec(
                desc = "正在握手",
                enabled = false,
                action = {},
            )
            else -> OrbActionSpec(
                desc = "连接相机",
                enabled = true,
                action = { onConnect(false) },
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(216.dp),
            contentAlignment = Alignment.Center,
        ) {
            MonumentalOpticalLensCore(
                mode = beaconMode,
                contentDescription = orbDesc,
                shutterActuation = shutterActuation,
                irisReveal = irisReveal.value,
                portalExpand = portalExpand.value,
                portalGlow = portalGlow.value,
                onTriggerShutterAndPulse = {
                    if (connectedState != null) {
                        launchPortalBloomAndWave()
                    } else {
                        triggerShutterAndPulse()
                    }
                },
                onClick = orbAction,
                enabled = orbEnabled,
                sensorFormat = cameraProfile.sensorFormat,
                modifier = Modifier.onGloballyPositioned { coords ->
                    val pos = coords.positionInWindow() - rootOriginInWindow
                    val center = Offset(pos.x + coords.size.width / 2f, pos.y + coords.size.height / 2f)
                    if (lensCenterPx != center) {
                        lensCenterPx = center
                    }
                },
            )
        }

        Spacer(Modifier.height(26.dp))

        // Centered Frosted Telemetry Pill directly under the orb
        val pillStatusText = when {
            connectedState != null -> {
                val snPart = connectedState.serial.takeLast(6).takeIf { it.isNotBlank() }?.let { "序列号 $it · " } ?: ""
                val cardPart = if (storages.isNotEmpty()) "${storages.size} 张存储卡就绪" else "存储卡已连通"
                "$snPart$cardPart"
            }
            wifiSsid != null && !wifiGateway.isNullOrBlank() -> "$wifiSsid · $wifiGateway"
            wifiSsid != null -> "$wifiSsid · 已连接"
            onWifi -> "已连接 Wi-Fi · 等待网关"
            else -> "未连接 Wi-Fi · 请先开启相机热点"
        }
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Brush.verticalGradient(listOf(p.glassFillTop, p.glassFillBottom)))
                    .border(0.75.dp, Brush.verticalGradient(listOf(p.glassBorderTop, p.glassBorderBottom)), CircleShape)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BreathingStatusDot(
                    color = statusDotColor,
                    pulsing = statusPulsing,
                    dotSize = 7.dp,
                )
                MixedText(
                    text = pillStatusText,
                    style = NikonsnapType.telemetrySmall,
                    cameraAccent = true,
                    color = p.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.height(22.dp))

        // Liquid Glass Action Console with smooth mechanical state transition
        val consoleMode = when {
            connectedState != null -> ConnectConsoleMode.CONNECTED
            connecting -> ConnectConsoleMode.CONNECTING
            sessionState is SessionState.Reconnecting -> ConnectConsoleMode.RECONNECTING
            else -> ConnectConsoleMode.IDLE
        }

        LiquidGlassCard(
            cornerRadius = 26.dp,
            contentPadding = PaddingValues(18.dp),
            beamActive = connectedState != null || onCameraNetwork || connecting,
            beamWarm = connectedState != null,
        ) {
            AnimatedContent(
                targetState = consoleMode,
                transitionSpec = {
                    (fadeIn(tween(240)) + scaleIn(initialScale = 0.98f, animationSpec = tween(240))) togetherWith
                        fadeOut(tween(140))
                },
                label = "connect-console",
            ) { mode ->
                Column(modifier = Modifier.fillMaxWidth()) {
                    when (mode) {
                        ConnectConsoleMode.CONNECTED -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                LiquidGlassPillBadge("无线高速直连", glowing = true, warm = true)
                                val slotSummary = storages
                                    .map { it.displayDescription() }
                                    .distinct()
                                    .joinToString(" · ")
                                    .ifEmpty { if (storages.size == 1) "单卡槽在线" else "存储卡在线" }
                                MixedText(
                                    text = slotSummary,
                                    style = NikonsnapType.caption,
                                    cameraAccent = true,
                                    color = p.inkSecondary,
                                    maxLines = 1,
                                )
                            }
                            Spacer(Modifier.height(14.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                LuminousGradientButton(
                                    text = "进入相机相册",
                                    onClick = onGoGallery,
                                    icon = Icons.Rounded.PhotoLibrary,
                                    warm = true,
                                    modifier = Modifier.weight(1f),
                                )
                                LiquidGlassIconButton(
                                    icon = Icons.Rounded.LinkOff,
                                    contentDescription = "断开连接",
                                    onClick = onDisconnect,
                                    size = 50.dp,
                                    rejectHaptic = true,
                                )
                            }
                        }

                        ConnectConsoleMode.CONNECTING -> {
                            MixedText(
                                text = if (sessionState is SessionState.Discovering) {
                                    "正在搜索局域网内的尼康相机…"
                                } else {
                                    "正在与相机建立无线直连通道…"
                                },
                                style = NikonsnapType.body,
                                color = p.ink,
                            )
                            Spacer(Modifier.height(12.dp))
                            LiquidGlassSecondaryButton(
                                text = "取消连接",
                                onClick = onDisconnect,
                                icon = Icons.Rounded.Close,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        ConnectConsoleMode.RECONNECTING -> {
                            val attemptNum = (sessionState as? SessionState.Reconnecting)?.attempt ?: 1
                            MixedText(
                                text = "正在尝试第 $attemptNum 次自动恢复连接…",
                                style = NikonsnapType.body,
                                color = p.ink,
                            )
                            Spacer(Modifier.height(12.dp))
                            LiquidGlassSecondaryButton(
                                text = "取消重连",
                                onClick = onDisconnect,
                                icon = Icons.Rounded.Close,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        ConnectConsoleMode.IDLE -> {
                            LuminousGradientButton(
                                text = if (onCameraNetwork) "立即连接相机" else "连接相机",
                                onClick = { onConnect(false) },
                                icon = Icons.Rounded.Link,
                                warm = onCameraNetwork,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                LiquidGlassSecondaryButton(
                                    text = "系统 Wi-Fi",
                                    onClick = onOpenWifiSettings,
                                    icon = Icons.Rounded.Wifi,
                                    modifier = Modifier.weight(1f),
                                )
                                LiquidGlassSecondaryButton(
                                    text = "手动连接",
                                    onClick = { showManualSheet = true },
                                    icon = Icons.Rounded.SettingsEthernet,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (sessionState is SessionState.Error) {
                                Spacer(Modifier.height(10.dp))
                                LiquidGlassSecondaryButton(
                                    text = "重新连接上次相机",
                                    onClick = onReconnect,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // Quiet single-line advisory
        Text(
            text = "提示：相机热点无互联网属正常现象，弹窗时请选择「保持连接」",
            style = NikonsnapType.caption,
            color = p.inkTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )

        Spacer(Modifier.navigationBarsPadding().height(98.dp))
        }
    }

    // Manual IP / LAN Discovery Bottom Sheet
    if (showManualSheet) {
        ModalBottomSheet(
            onDismissRequest = { showManualSheet = false },
            containerColor = p.sheetSurface,
            contentColor = p.ink,
            shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 26.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("局域网发现与直连", style = NikonsnapType.sectionTitle, color = p.ink)
                    lastIp?.takeIf { it.isNotBlank() }?.let {
                        LiquidGlassPillBadge("上次 $it", cameraAccent = true)
                    }
                }
                Spacer(Modifier.height(6.dp))
                MixedText(
                    text = "相机与手机连入同一路由器，或自定义了热点名称时，可在当前 Wi-Fi 搜索或直接填写相机 IP。",
                    style = NikonsnapType.caption,
                    color = p.inkSecondary,
                )
                Spacer(Modifier.height(14.dp))
                LiquidGlassSecondaryButton(
                    text = "在当前 Wi-Fi 自动搜索相机",
                    onClick = {
                        showManualSheet = false
                        onConnect(true)
                    },
                    enabled = onWifi,
                    icon = Icons.Rounded.Search,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = manualIp,
                    onValueChange = { manualIp = it },
                    label = { MixedText("相机 IP 地址", style = NikonsnapType.caption) },
                    placeholder = { Text("192.168.1.1", style = NikonsnapType.telemetrySmall) },
                    textStyle = NikonsnapType.telemetrySmall.copy(color = p.ink),
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = p.ink,
                        unfocusedBorderColor = p.hairline,
                        focusedTextColor = p.ink,
                        unfocusedTextColor = p.ink,
                        focusedLabelColor = p.ink,
                        unfocusedLabelColor = p.inkSecondary,
                        cursorColor = p.ink,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(14.dp))
                LuminousGradientButton(
                    text = "立即直连",
                    onClick = {
                        showManualSheet = false
                        onConnectManual(manualIp)
                    },
                    enabled = manualIp.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    // Quick Guide Bottom Sheet
    if (showGuideSheet) {
        ModalBottomSheet(
            onDismissRequest = { showGuideSheet = false },
            containerColor = p.sheetSurface,
            contentColor = p.ink,
            shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 26.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("连接步骤与排障", style = NikonsnapType.sectionTitle, color = p.ink)
                    LiquidGlassPillBadge("4 步指引", glowing = true)
                }
                Spacer(Modifier.height(16.dp))
                GuideStep("01", "相机 MENU → 网络菜单 → 连接至智能设备 → Wi-Fi 连接（AP 模式）→ 建立 Wi-Fi 连接")
                Spacer(Modifier.height(12.dp))
                GlassDivider()
                Spacer(Modifier.height(12.dp))
                GuideStep("02", "前往系统 Wi-Fi 设置连接相机热点，遇到无互联网弹窗时请选择「保持连接」")
                Spacer(Modifier.height(12.dp))
                GlassDivider()
                Spacer(Modifier.height(12.dp))
                GuideStep("03", "回到 NikonSnap，轻触中央光学镜头或点击「连接相机」（建议先关闭其他传图 App）")
                Spacer(Modifier.height(12.dp))
                GlassDivider()
                Spacer(Modifier.height(12.dp))
                GuideStep("04", "若相机长时间未连自动关闭热点，在机身重新开启「建立 Wi-Fi 连接」即可")
            }
        }
    }
}

private data class OrbActionSpec(
    val desc: String,
    val enabled: Boolean,
    val action: () -> Unit,
)

@Composable
private fun GuideStep(index: String, text: String) {
    val p = NikonsnapColors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        LiquidGlassPillBadge(index, glowing = true, cameraAccent = true)
        MixedText(
            text = text,
            style = NikonsnapType.caption,
            color = p.inkSecondary,
            modifier = Modifier
                .weight(1f)
                .padding(top = 2.dp),
        )
    }
}

private fun sessionSubtitle(state: SessionState, onCameraNetwork: Boolean): String = when (state) {
    is SessionState.Connected -> "无线高速传输已就绪"
    is SessionState.Reconnecting -> "正在尝试第 ${state.attempt} 次自动恢复连接…"
    SessionState.Discovering -> "正在搜索当前网络中的尼康相机…"
    SessionState.Connecting -> "正在与相机握手建立通道…"
    is SessionState.Error -> if (onCameraNetwork) "已连上相机热点，轻触光学镜头即可建链" else state.message
    SessionState.Disconnected -> if (onCameraNetwork) "检测到相机 Wi-Fi 热点，轻触光学镜头立即连接" else "连接相机热点后，轻触光学镜头开启无线图传"
}
