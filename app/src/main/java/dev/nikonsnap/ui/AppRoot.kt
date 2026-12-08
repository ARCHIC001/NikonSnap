package dev.nikonsnap.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import dev.nikonsnap.camera.CameraObject
import dev.nikonsnap.camera.SessionState
import dev.nikonsnap.data.TransferJob
import dev.nikonsnap.transfer.HdrExportMode
import dev.nikonsnap.transfer.JpegExportPreset
import dev.nikonsnap.ui.components.AuroraMood
import dev.nikonsnap.ui.components.FloatingTabItem
import dev.nikonsnap.ui.components.LiquidAuroraBackdrop
import dev.nikonsnap.ui.components.LiquidGlassTabBar
import dev.nikonsnap.ui.theme.MixedText
import dev.nikonsnap.ui.theme.NikonsnapColors
import dev.nikonsnap.ui.theme.NikonsnapTheme
import dev.nikonsnap.ui.theme.NikonsnapType

private enum class Tab(val label: String, val icon: ImageVector) {
    Connect("连接", Icons.Rounded.CameraAlt),
    Gallery("相册", Icons.Rounded.PhotoLibrary),
    Transfers("传输", Icons.Rounded.CloudDownload),
    Settings("设置", Icons.Rounded.Tune),
}

/**
 * Root shell: live GPU AGSL atmospheric aurora canvas + Liquid Glass screens +
 * spring-gliding Liquid Glass navigation dock + full-screen darkroom loupe.
 */
@Composable
fun AppRoot(viewModel: MainViewModel, onRequestPermissions: () -> Unit = {}) {
    val uiState by viewModel.uiState.collectAsState()
    var currentTab by rememberSaveable { mutableStateOf(Tab.Connect) }
    var gallerySelection by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var gallerySelectionMode by remember { mutableStateOf(false) }
    var photoPreviewData by remember { mutableStateOf<Pair<List<CameraObject>, Int>?>(null) }
    var videoPreviewData by remember { mutableStateOf<Pair<List<CameraObject>, Int>?>(null) }
    var pendingPhotoDownloadItems by remember { mutableStateOf<List<CameraObject>?>(null) }
    var pendingVideoDownloadItems by remember { mutableStateOf<List<CameraObject>?>(null) }
    var pendingVideoInitialLutId by remember { mutableStateOf("") }
    var followUpVideos by remember { mutableStateOf<List<CameraObject>>(emptyList()) }
    val anyPreviewOpen = photoPreviewData != null || videoPreviewData != null
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(uiState.errorMessage) {
        uiState.errorMessage?.let {
            snackbar.showSnackbar(it)
            viewModel.clearError()
        }
    }

    val downloadedHandles = remember(uiState.transfers) {
        uiState.transfers
            .filter { it.status == TransferJob.STATUS_DONE }
            .map { it.handle }
            .toSet()
    }

    val hasActiveTransfers = uiState.transfers.any {
        it.status == TransferJob.STATUS_QUEUED ||
            it.status == TransferJob.STATUS_DOWNLOADING ||
            it.status == TransferJob.STATUS_PROCESSING
    }

    val connectingNow = uiState.connectingInProgress ||
        uiState.sessionState is SessionState.Connecting ||
        uiState.sessionState is SessionState.Discovering ||
        uiState.sessionState is SessionState.Reconnecting

    val auroraMood = when (currentTab) {
        Tab.Gallery -> AuroraMood.GALLERY
        Tab.Transfers -> if (hasActiveTransfers) AuroraMood.TRANSFER else AuroraMood.STANDBY
        Tab.Settings -> AuroraMood.STANDBY
        Tab.Connect -> when {
            uiState.sessionState is SessionState.Connected -> AuroraMood.CONNECTED
            connectingNow -> AuroraMood.SEARCHING
            uiState.onCameraNetwork -> AuroraMood.READY
            else -> AuroraMood.STANDBY
        }
    }

    NikonsnapTheme {
        val p = NikonsnapColors
        Box(modifier = Modifier.fillMaxSize()) {
            // Live volumetric GPU aurora flowing behind every Liquid Glass layer
            LiquidAuroraBackdrop(mood = auroraMood)

            Box(
                modifier = Modifier.fillMaxSize(),
            ) {
                AnimatedContent(
                    targetState = currentTab,
                    transitionSpec = {
                        fadeIn(tween(180, delayMillis = 60)) togetherWith fadeOut(tween(100))
                    },
                    label = "tab-content",
                ) { tab ->
                    when (tab) {
                        Tab.Connect -> ConnectScreen(
                            wifiSsid = uiState.wifiSsid,
                            wifiGateway = uiState.wifiGateway,
                            onWifi = uiState.onWifi,
                            onCameraNetwork = uiState.onCameraNetwork,
                            wifiLostDuringSession = uiState.wifiLostDuringSession,
                            lastIp = uiState.lastIp,
                            lastCameraName = uiState.lastName,
                            subnetScanEnabled = uiState.subnetScanEnabled,
                            sessionState = uiState.sessionState,
                            connecting = uiState.connectingInProgress ||
                                uiState.sessionState is SessionState.Connecting ||
                                uiState.sessionState is SessionState.Discovering,
                            storages = uiState.storages,
                            onConnect = viewModel::connect,
                            onConnectManual = viewModel::connectManual,
                            onDisconnect = viewModel::disconnect,
                            onReconnect = viewModel::reconnectCamera,
                            onOpenWifiSettings = viewModel::openWifiSettings,
                            onDismissWifiLost = viewModel::dismissWifiLostBanner,
                            onGoGallery = { currentTab = Tab.Gallery },
                        )
                        Tab.Gallery -> {
                            BackHandler(enabled = uiState.folderPath.isNotEmpty() && !anyPreviewOpen) {
                                viewModel.goUp()
                            }
                            GalleryScreen(
                                session = viewModel.session,
                                objects = uiState.objects,
                                folders = uiState.folders,
                                folderPath = uiState.folderPath,
                                loading = uiState.folderLoading,
                                storages = uiState.storages,
                                capabilities = uiState.capabilities,
                                accessDeniedHint = uiState.accessDeniedHint,
                                transferQueueObjects = uiState.transferQueueObjects,
                                transferQueueLoading = uiState.transferQueueLoading,
                                transferQueueError = uiState.transferQueueError,
                                downloadedHandles = downloadedHandles,
                                connected = uiState.sessionState is SessionState.Connected,
                                selection = gallerySelection,
                                selectionMode = gallerySelectionMode,
                                previewOpen = anyPreviewOpen,
                                onSelectionChange = { nextSet, nextMode ->
                                    gallerySelection = nextSet
                                    gallerySelectionMode = nextMode
                                },
                                onOpenPreview = { items, idx ->
                                    val clicked = items.getOrNull(idx)
                                    if (clicked != null && clicked.isVideo) {
                                        val videos = items.filter { it.isVideo }
                                        val vIdx = videos.indexOfFirst { it.handle == clicked.handle }.coerceAtLeast(0)
                                        photoPreviewData = null
                                        videoPreviewData = videos to vIdx
                                    } else if (clicked != null) {
                                        val photos = items.filter { !it.isVideo }
                                        val pIdx = photos.indexOfFirst { it.handle == clicked.handle }.coerceAtLeast(0)
                                        videoPreviewData = null
                                        photoPreviewData = photos to pIdx
                                    }
                                },
                                onDownloadSelected = { selected ->
                                    val (videos, photos) = selected.partition { it.isVideo }
                                    if (photos.isNotEmpty()) {
                                        followUpVideos = videos
                                        pendingPhotoDownloadItems = photos
                                    } else if (videos.isNotEmpty()) {
                                        followUpVideos = emptyList()
                                        pendingVideoInitialLutId = uiState.defaultVideoLutId
                                        pendingVideoDownloadItems = videos
                                    }
                                },
                                onRefresh = viewModel::refreshObjects,
                                onLoadTransferList = viewModel::loadTransferList,
                                onEnterFolder = viewModel::enterFolder,
                                onGoUp = viewModel::goUp,
                                onGoRoot = viewModel::goToRoot,
                            )
                        }
                        Tab.Transfers -> TransferScreen(
                            session = viewModel.session,
                            transfers = uiState.transfers,
                            stats = uiState.transferStats,
                            wifiLostDuringSession = uiState.wifiLostDuringSession,
                            onPause = viewModel::pauseTransfer,
                            onResume = viewModel::resumeTransfer,
                            onRetry = viewModel::retryTransfer,
                            onCancel = viewModel::cancelTransfer,
                            onClearHistory = viewModel::clearTransferHistory,
                            onOpenWifiSettings = viewModel::openWifiSettings,
                        )
                        Tab.Settings -> SettingsScreen(
                            lastCameraName = uiState.lastName,
                            lastCameraSsid = uiState.lastSsid,
                            lastCameraIp = uiState.lastIp,
                            autoReconnect = uiState.autoReconnect,
                            keepAliveMs = uiState.keepAliveMs,
                            subnetScanEnabled = uiState.subnetScanEnabled,
                            organizeByModelAndDate = uiState.organizeByModelAndDate,
                            jpgHdrEnabled = uiState.jpgHdrEnabled,
                            jpgHdrEngine = HdrExportMode.sanitizeForJpgEngine(uiState.jpgHdrEngine),
                            defaultHifExportMode = HdrExportMode.sanitizeForHif(uiState.defaultHifExportMode),
                            defaultVideoLutId = uiState.defaultVideoLutId,
                            lutPresets = uiState.lutPresets,
                            thumbCacheBytes = uiState.thumbCacheBytes,
                            onAutoReconnectChange = viewModel::setAutoReconnect,
                            onKeepAliveChange = viewModel::setKeepAliveMs,
                            onSubnetScanChange = viewModel::setSubnetScanEnabled,
                            onOrganizeChange = viewModel::setOrganizeByModelAndDate,
                            onJpgHdrEnabledChange = viewModel::setJpgHdrEnabled,
                            onJpgHdrEngineChange = viewModel::setJpgHdrEngine,
                            onDefaultHifExportModeChange = viewModel::setDefaultHifExportMode,
                            onDefaultVideoLutChange = viewModel::setDefaultVideoLutId,
                            onImportCustomLuts = { uris -> viewModel.importCustomLuts(uris) },
                            onDeleteCustomLut = viewModel::deleteCustomLut,
                            onClearLastCamera = viewModel::clearSavedCamera,
                            onClearThumbCache = viewModel::clearThumbCache,
                            onRefreshCacheSize = viewModel::refreshThumbCacheSize,
                        )
                    }
                }
            }

            // Soft bottom dissolve scrim under the Liquid Glass dock on scrolling tabs
            if (currentTab != Tab.Connect) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(98.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    p.canvasBottom.copy(alpha = 0.85f),
                                    p.canvasBottom.copy(alpha = 0.96f),
                                )
                            )
                        ),
                )
            }

            SnackbarHost(
                hostState = snackbar,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 82.dp, start = 20.dp, end = 20.dp),
            ) { data ->
                Surface(
                    shape = CircleShape,
                    color = p.sheetSurface,
                    border = BorderStroke(
                        width = 0.75.dp,
                        brush = Brush.verticalGradient(listOf(p.glassBorderTop, p.glassBorderBottom)),
                    ),
                    shadowElevation = 10.dp,
                ) {
                    MixedText(
                        text = data.visuals.message,
                        style = NikonsnapType.caption,
                        color = p.ink,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }

            LiquidGlassTabBar(
                items = Tab.entries.map { tab ->
                    FloatingTabItem(
                        label = tab.label,
                        icon = tab.icon,
                        hasBadgeDot = tab == Tab.Transfers && hasActiveTransfers,
                    )
                },
                selectedIndex = currentTab.ordinal,
                onSelect = { idx -> currentTab = Tab.entries[idx] },
                modifier = Modifier.align(Alignment.BottomCenter),
            )

            // Full-screen Photo Loupe (completely independent from Video)
            photoPreviewData?.let { (items, initialIdx) ->
                PhotoPreviewOverlay(
                    session = viewModel.session,
                    items = items,
                    initialIndex = initialIdx,
                    downloadedHandles = downloadedHandles,
                    selectedHandles = gallerySelection,
                    onToggleSelect = { handle ->
                        val next = if (handle in gallerySelection) gallerySelection - handle else gallerySelection + handle
                        gallerySelection = next
                        if (next.isNotEmpty()) gallerySelectionMode = true
                    },
                    onDownload = { obj ->
                        followUpVideos = emptyList()
                        pendingPhotoDownloadItems = listOf(obj)
                    },
                    onDismiss = { photoPreviewData = null },
                )
            }

            // Full-screen Cinematic Video Monitor & Live 3D LUT Preview (independent from Photo)
            videoPreviewData?.let { (items, initialIdx) ->
                VideoPreviewOverlay(
                    session = viewModel.session,
                    items = items,
                    initialIndex = initialIdx,
                    lutPresets = uiState.lutPresets,
                    defaultVideoLutId = uiState.defaultVideoLutId,
                    downloadedHandles = downloadedHandles,
                    selectedHandles = gallerySelection,
                    loadCubeLut = viewModel::loadCubeLut,
                    onImportLuts = { uris, onImported ->
                        viewModel.importCustomLuts(uris, onImported)
                    },
                    onToggleSelect = { handle ->
                        val next = if (handle in gallerySelection) gallerySelection - handle else gallerySelection + handle
                        gallerySelection = next
                        if (next.isNotEmpty()) gallerySelectionMode = true
                    },
                    onQuickDownload = { obj, targetHeight, lutId ->
                        viewModel.download(
                            obj = obj,
                            jpegPreset = JpegExportPreset.ORIGINAL,
                            hdrMode = HdrExportMode.NONE,
                            videoTargetHeight = targetHeight,
                            videoLutId = lutId,
                        )
                        videoPreviewData = null
                        gallerySelection = emptySet()
                        gallerySelectionMode = false
                        currentTab = Tab.Transfers
                    },
                    onOpenDownloadSheet = { obj, currentLutId ->
                        followUpVideos = emptyList()
                        pendingVideoInitialLutId = currentLutId
                        pendingVideoDownloadItems = listOf(obj)
                    },
                    onDismiss = { videoPreviewData = null },
                )
            }

            // Photo Download Options Bottom Sheet
            pendingPhotoDownloadItems?.let { photosToDownload ->
                val folderObjects = remember(uiState.objects, uiState.transferQueueObjects) {
                    (uiState.objects + uiState.transferQueueObjects).distinctBy { it.handle }
                }
                PhotoDownloadSheet(
                    selectedItems = photosToDownload,
                    folderObjects = folderObjects,
                    effectiveJpgHdrMode = uiState.effectiveJpgHdrMode,
                    defaultHifExportMode = HdrExportMode.sanitizeForHif(uiState.defaultHifExportMode),
                    followUpVideoCount = followUpVideos.size,
                    onConfirm = { requests ->
                        requests.forEach { req ->
                            viewModel.download(req.item, req.jpegPreset, req.hdrMode)
                        }
                        pendingPhotoDownloadItems = null
                        photoPreviewData = null
                        if (followUpVideos.isNotEmpty()) {
                            pendingVideoInitialLutId = uiState.defaultVideoLutId
                            pendingVideoDownloadItems = followUpVideos
                            followUpVideos = emptyList()
                        } else {
                            gallerySelection = emptySet()
                            gallerySelectionMode = false
                            currentTab = Tab.Transfers
                        }
                    },
                    onDismiss = {
                        pendingPhotoDownloadItems = null
                        followUpVideos = emptyList()
                    },
                )
            }

            // Video Download & LUT Transcode Options Bottom Sheet
            pendingVideoDownloadItems?.let { videosToDownload ->
                VideoDownloadSheet(
                    selectedItems = videosToDownload,
                    lutPresets = uiState.lutPresets,
                    initialLutId = pendingVideoInitialLutId.ifEmpty { uiState.defaultVideoLutId },
                    onImportLuts = { uris, onImported ->
                        viewModel.importCustomLuts(uris, onImported)
                    },
                    onConfirm = { requests ->
                        requests.forEach { req ->
                            viewModel.download(
                                obj = req.item,
                                jpegPreset = req.jpegPreset,
                                hdrMode = req.hdrMode,
                                videoTargetHeight = req.videoTargetHeight,
                                videoLutId = req.videoLutId,
                            )
                        }
                        pendingVideoDownloadItems = null
                        videoPreviewData = null
                        gallerySelection = emptySet()
                        gallerySelectionMode = false
                        currentTab = Tab.Transfers
                    },
                    onDismiss = { pendingVideoDownloadItems = null },
                )
            }
        }
    }
}
