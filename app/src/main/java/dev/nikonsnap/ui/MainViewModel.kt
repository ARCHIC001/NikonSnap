package dev.nikonsnap.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.nikonsnap.ConnectionService
import dev.nikonsnap.NikonsnapApp
import dev.nikonsnap.camera.CameraCapabilities
import dev.nikonsnap.camera.CameraFolder
import dev.nikonsnap.camera.CameraObject
import dev.nikonsnap.camera.CameraSession
import dev.nikonsnap.camera.CameraStorage
import dev.nikonsnap.camera.SessionState
import dev.nikonsnap.data.AppSettings
import dev.nikonsnap.data.LutPreset
import dev.nikonsnap.data.LutRepository
import dev.nikonsnap.data.SettingsRepository
import dev.nikonsnap.data.TransferDao
import dev.nikonsnap.data.TransferJob
import dev.nikonsnap.ptpip.PTPIP_PORT
import dev.nikonsnap.ptpip.PtpCameraBusyException
import dev.nikonsnap.ptpip.PtpTransportException
import dev.nikonsnap.transfer.CubeLut
import dev.nikonsnap.transfer.HdrExportMode
import dev.nikonsnap.transfer.JpegExportPreset
import dev.nikonsnap.transfer.TransferEngine
import dev.nikonsnap.transfer.TransferStats
import dev.nikonsnap.transfer.UltraHdrConverter
import dev.nikonsnap.wifi.CameraDiscovery
import dev.nikonsnap.wifi.CameraWifiInfo
import dev.nikonsnap.wifi.WifiConnector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** UI state for the whole app. */
data class AppUiState(
    val wifiSsid: String? = null,
    val wifiGateway: String? = null,
    val wifiLocalIp: String? = null,
    val onWifi: Boolean = false,
    val wifiLostDuringSession: Boolean = false,
    val sessionState: SessionState = SessionState.Disconnected,
    val capabilities: CameraCapabilities = CameraCapabilities(),
    val accessDeniedHint: Boolean = false,
    val objects: List<CameraObject> = emptyList(),
    val folders: List<CameraFolder> = emptyList(),
    val folderPath: List<CameraFolder> = emptyList(),
    val folderLoading: Boolean = false,
    val storages: List<CameraStorage> = emptyList(),
    val transferQueueObjects: List<CameraObject> = emptyList(),
    val transferQueueLoading: Boolean = false,
    val transferQueueError: String? = null,
    val battery: Int? = null,
    val lastSsid: String? = null,
    val lastIp: String? = null,
    val lastName: String? = null,
    val autoReconnect: Boolean = true,
    val keepAliveMs: Long = AppSettings.DEFAULT_KEEPALIVE_MS,
    val subnetScanEnabled: Boolean = false,
    val organizeByModelAndDate: Boolean = false,
    val jpgHdrEnabled: Boolean = true,
    val jpgHdrEngine: Int = HdrExportMode.SDR_TO_HDR_GMNET.code,
    val defaultHifExportMode: Int = HdrExportMode.HIF_TO_ULTRA_HDR.code,
    val defaultVideoLutId: String = LutRepository.BUILTIN_NIKON_NLOG,
    val lutPresets: List<LutPreset> = LutRepository.BUILTIN_PRESETS,
    val thumbCacheBytes: Long = 0L,
    val galleryFilter: GalleryFilterState = GalleryFilterState(),
    val connectingInProgress: Boolean = false,
    val errorMessage: String? = null,
    val transfers: List<TransferJob> = emptyList(),
    val transferStats: TransferStats? = null,
) {
    /** Whether the current Wi-Fi is (or matches) a Nikon camera hotspot. */
    val onCameraNetwork: Boolean
        get() = isCameraSsid(wifiSsid, lastSsid)

    val effectiveJpgHdrMode: HdrExportMode
        get() = if (jpgHdrEnabled && UltraHdrConverter.isUltraHdrSupported()) {
            HdrExportMode.sanitizeForJpgEngine(jpgHdrEngine)
        } else {
            HdrExportMode.NONE
        }
}

fun isCameraSsid(ssid: String?, lastCameraSsid: String?): Boolean {
    if (ssid == null) return false
    if (ssid.startsWith(WifiConnector.NIKON_SSID_PREFIX, ignoreCase = true)) return true
    return lastCameraSsid != null && ssid == lastCameraSsid
}

class MainViewModel(
    private val appContext: Context,
    private val wifiConnector: WifiConnector,
    private val discovery: CameraDiscovery,
    val session: CameraSession,
    private val engine: TransferEngine,
    private val dao: TransferDao,
    private val settings: SettingsRepository,
    val lutRepository: LutRepository,
) : ViewModel() {

    private val _wifiInfo = MutableStateFlow<CameraWifiInfo?>(null)
    private val _connectingInProgress = MutableStateFlow(false)
    private val _errorMessage = MutableStateFlow<String?>(null)
    private val _wifiLostDuringSession = MutableStateFlow(false)
    private val _thumbCacheBytes = MutableStateFlow(0L)
    private val _galleryFilter = MutableStateFlow(GalleryFilterState())

    private var retryJob: Job? = null
    private var lastAutoAttemptTime: Long = 0
    private var wasOnCameraWifi: Boolean = false
    private var serviceActive: Boolean = false

    @Volatile
    private var userDisconnected: Boolean = false

    private val settingsFlow = settings.settings.stateIn(
        viewModelScope, SharingStarted.Eagerly, AppSettings()
    )

    private val browseFlow = combine(
        session.state, session.objects, session.folders, session.folderPath, session.folderLoading,
    ) { s, o, f, p, l -> BrowseSlice(s, o, f, p, l) }

    private val sessionExtrasFlow = combine(
        session.storages,
        session.capabilities,
        session.accessDeniedHint,
        session.transferQueueObjects,
        session.transferQueueLoading,
    ) { st, cap, denied, tq, tql -> SessionExtrasSlice(st, cap, denied, tq, tql) }

    private val transferFlow = combine(
        dao.observeAll(),
        engine.stats,
        session.transferQueueError,
        _wifiLostDuringSession,
        _thumbCacheBytes,
    ) { t, ts, tqe, lost, cacheBytes -> TransferSlice(t, ts, tqe, lost, cacheBytes) }

    private val miscFlow = combine(
        settingsFlow, _connectingInProgress, _errorMessage, lutRepository.presets, _galleryFilter,
    ) { st, c, e, luts, gf -> MiscSlice(st, c, e, luts, gf) }

    val uiState: StateFlow<AppUiState> = combine(
        _wifiInfo, browseFlow, sessionExtrasFlow, transferFlow, miscFlow,
    ) { wifi, browse, extras, xfer, misc ->
        AppUiState(
            wifiSsid = wifi?.ssid,
            wifiGateway = wifi?.gateway,
            wifiLocalIp = wifi?.localIpv4,
            onWifi = wifi?.network != null,
            wifiLostDuringSession = xfer.wifiLostDuringSession,
            sessionState = browse.state,
            capabilities = extras.capabilities,
            accessDeniedHint = extras.accessDeniedHint,
            objects = browse.objects,
            folders = browse.folders,
            folderPath = browse.folderPath,
            folderLoading = browse.folderLoading,
            storages = extras.storages,
            transferQueueObjects = extras.transferQueueObjects,
            transferQueueLoading = extras.transferQueueLoading,
            transferQueueError = xfer.transferQueueError,
            battery = null,
            lastSsid = misc.settings.lastCameraSsid,
            lastIp = misc.settings.lastCameraIp,
            lastName = misc.settings.lastCameraName,
            autoReconnect = misc.settings.autoReconnect,
            keepAliveMs = misc.settings.keepAliveMs,
            subnetScanEnabled = misc.settings.subnetScanEnabled,
            organizeByModelAndDate = misc.settings.organizeByModelAndDate,
            jpgHdrEnabled = misc.settings.jpgHdrEnabled,
            jpgHdrEngine = misc.settings.jpgHdrEngine,
            defaultHifExportMode = misc.settings.defaultHifExportMode,
            defaultVideoLutId = misc.settings.defaultVideoLutId,
            lutPresets = misc.lutPresets,
            thumbCacheBytes = xfer.thumbCacheBytes,
            galleryFilter = misc.galleryFilter,
            connectingInProgress = misc.connecting,
            errorMessage = misc.error,
            transfers = xfer.transfers,
            transferStats = xfer.stats,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, AppUiState())

    init {
        viewModelScope.launch {
            engine.recoverInterrupted()
            refreshThumbCacheSize()
        }
        viewModelScope.launch {
            settings.settings.collect { s ->
                session.setAutoReconnect(s.autoReconnect)
                session.setKeepAliveMs(s.keepAliveMs)
                engine.organizeByModelAndDate = s.organizeByModelAndDate
            }
        }
        viewModelScope.launch {
            wifiConnector.observeWifi().collect { info ->
                _wifiInfo.value = info
                val settingsNow = settingsFlow.value
                val isCamWifi = isCameraSsid(info?.ssid, settingsNow.lastCameraSsid)

                if (wasOnCameraWifi && !isCamWifi) {
                    userDisconnected = false
                    val hasPausedOrActive = uiState.value.transfers.any {
                        it.status == TransferJob.STATUS_QUEUED ||
                            it.status == TransferJob.STATUS_DOWNLOADING ||
                            it.status == TransferJob.STATUS_PAUSED
                    }
                    if (session.isConnected || hasPausedOrActive) {
                        _wifiLostDuringSession.value = true
                        if (serviceActive) {
                            ConnectionService.start(appContext, "手机已离开相机热点，请切回相机 Wi-Fi")
                        }
                    }
                } else if (isCamWifi) {
                    _wifiLostDuringSession.value = false
                    if (session.isConnected && serviceActive) {
                        ConnectionService.start(appContext, "正在保持与相机的连接")
                    }
                }
                wasOnCameraWifi = isCamWifi

                if (info == null) return@collect
                if (userDisconnected || session.isConnected || _connectingInProgress.value) return@collect
                if (System.currentTimeMillis() - lastAutoAttemptTime < AUTO_RETRY_COOLDOWN_MS) return@collect
                Log.d(TAG, "wifi changed: ssid=${info.ssid} gateway=${info.gateway} localIp=${info.localIpv4} cameraSsid=$isCamWifi")
                if (isCamWifi) {
                    autoConnect(info)
                }
            }
        }
    }

    fun onPermissionsResult(granted: Boolean) {
        Log.d(TAG, "permissions result: granted=$granted")
        viewModelScope.launch {
            val info = wifiConnector.currentWifiInfo()
            _wifiInfo.value = info
            if (info == null) return@launch
            if (userDisconnected || session.isConnected || _connectingInProgress.value) return@launch
            val state = uiState.value
            if (isCameraSsid(info.ssid, state.lastSsid)) {
                wasOnCameraWifi = true
                autoConnect(info)
            }
        }
    }

    /** User taps "连接相机" (or "在当前 Wi-Fi 搜索相机" in STA mode). */
    fun connect(allowAnyWifi: Boolean = false) {
        userDisconnected = false
        val info = _wifiInfo.value
        if (info == null) {
            _errorMessage.value = "请先到系统 Wi-Fi 设置中连接相机热点（SSID 与密码显示在相机屏幕上），再回到本应用点击「连接相机」。"
            return
        }
        val settingsNow = settingsFlow.value
        val onCameraHotspot = isCameraSsid(info.ssid, settingsNow.lastCameraSsid)
        if (!allowAnyWifi && info.ssid != null && !onCameraHotspot && !settingsNow.subnetScanEnabled) {
            _errorMessage.value = "当前 Wi-Fi（${info.ssid}）不是相机热点。请连接相机 SSID（如 ${WifiConnector.NIKON_SSID_PREFIX}…），或在下方展开面板中使用 STA 搜索 / 手动 IP 连接。"
            return
        }
        viewModelScope.launch {
            autoConnect(info, fromUser = true, forceSubnetScan = allowAnyWifi)
        }
    }

    /** Connects directly to a user-specified IP (or host:port). */
    fun connectManual(addressInput: String) {
        val parsed = CameraDiscovery.parseHostPort(addressInput)
        if (parsed == null) {
            _errorMessage.value = "IP 地址格式无效，请输入如 192.168.1.1 或 192.168.31.88:15740"
            return
        }
        userDisconnected = false
        val (host, port) = parsed
        viewModelScope.launch {
            if (_connectingInProgress.value) return@launch
            _connectingInProgress.value = true
            _errorMessage.value = null
            try {
                if (session.isConnected) {
                    session.disconnectAndAwait()
                }
                val info = _wifiInfo.value
                val result = session.connect(host, info?.network, port)
                result.onSuccess { deviceInfo ->
                    onConnectSuccess(host, info?.ssid, deviceInfo.model)
                }.onFailure { e ->
                    _errorMessage.value = formatUserConnectError(e)
                }
            } finally {
                _connectingInProgress.value = false
            }
        }
    }

    private suspend fun autoConnect(
        info: CameraWifiInfo,
        fromUser: Boolean = false,
        forceSubnetScan: Boolean = false,
    ) {
        if (_connectingInProgress.value || session.isConnected) return
        _connectingInProgress.value = true
        lastAutoAttemptTime = System.currentTimeMillis()
        _errorMessage.value = null
        try {
            val settingsNow = settingsFlow.value
            val isCamHotspot = isCameraSsid(info.ssid, settingsNow.lastCameraSsid) || info.ssid == null

            // In AP mode try gateway → 192.168.1.1 → lastIp; in STA mode (router)
            // prefer lastIp first before falling back to subnet scan.
            val primaryCandidates = if (isCamHotspot) {
                discovery.candidates(info.gateway, settingsNow.lastCameraIp)
            } else {
                buildList {
                    settingsNow.lastCameraIp?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                    discovery.candidates(info.gateway, settingsNow.lastCameraIp).forEach {
                        if (it !in this) add(it)
                    }
                }
            }

            if (primaryCandidates.size > 1) {
                session.markDiscovering()
            }

            var lastError: Throwable? = null
            for (ip in primaryCandidates) {
                Log.d(TAG, "trying camera candidate $ip")
                val result = session.connect(ip, info.network)
                if (result.isSuccess) {
                    onConnectSuccess(ip, info.ssid, result.getOrThrow().model)
                    return
                }
                val err = result.exceptionOrNull()
                lastError = err
                if (err is PtpCameraBusyException) {
                    if (fromUser) _errorMessage.value = formatUserConnectError(err)
                    return
                }
            }

            // Optional /24 subnet scan (STA mode or explicit user search on non-AP Wi-Fi)
            val shouldScan = (settingsNow.subnetScanEnabled || forceSubnetScan) && info.localIpv4 != null
            if (shouldScan) {
                session.markDiscovering()
                Log.d(TAG, "scanning /24 subnet of ${info.localIpv4}")
                val scanned = discovery.scanSubnet(
                    localIpv4 = info.localIpv4,
                    network = info.network,
                    exclude = primaryCandidates.toSet(),
                )
                for (ip in scanned) {
                    Log.d(TAG, "probing scanned responder $ip")
                    val result = session.connect(ip, info.network)
                    if (result.isSuccess) {
                        onConnectSuccess(ip, info.ssid, result.getOrThrow().model)
                        return
                    }
                    val err = result.exceptionOrNull()
                    lastError = err
                    if (err is PtpCameraBusyException) {
                        if (fromUser) _errorMessage.value = formatUserConnectError(err)
                        return
                    }
                }
            }

            scheduleSilentRetry()
            if (fromUser && lastError != null) {
                _errorMessage.value = formatUserConnectError(lastError)
            } else if (fromUser) {
                _errorMessage.value = "未在当前网络中发现可用相机，请确认相机已开启 Wi-Fi 连接。"
            }
        } finally {
            _connectingInProgress.value = false
        }
    }

    private fun onConnectSuccess(ip: String, ssid: String?, model: String) {
        Log.d(TAG, "connected to $model at $ip")
        _wifiLostDuringSession.value = false
        serviceActive = true
        ConnectionService.start(appContext, "已连接 $model")
        viewModelScope.launch { settings.setLastCamera(ip, ssid, model) }
        engine.kickWorker()
    }

    private fun formatUserConnectError(e: Throwable): String = when (e) {
        is PtpCameraBusyException ->
            e.message ?: "相机正被其他应用占用（请退出 SnapBridge 等应用）"
        is java.net.ConnectException ->
            "相机未响应（15740 端口无服务）。请在相机上重新选择「建立 Wi-Fi 连接」，然后稍等片刻再试。"
        is java.net.SocketException ->
            "相机拒绝了连接（可能保留了上次的会话）。请在相机上重新选择「建立 Wi-Fi 连接」，本应用稍后会自动重试。"
        is PtpTransportException ->
            "无法连接相机：${e.message ?: "握手失败"}。\n可能原因：① 相机热点已自动关闭 → 请在相机上重新选择「建立 Wi-Fi 连接」；② 手机已自动切回其他 Wi-Fi → 请重新连接相机热点（提示无互联网时选择「保持连接」）。"
        else -> "连接相机失败：${e.message ?: "未知错误"}"
    }

    private fun scheduleSilentRetry() {
        retryJob?.cancel()
        retryJob = viewModelScope.launch {
            delay(30_000)
            val info = _wifiInfo.value ?: return@launch
            val state = uiState.value
            if (userDisconnected || session.isConnected || _connectingInProgress.value) return@launch
            if (isCameraSsid(info.ssid, state.lastSsid)) {
                Log.d(TAG, "scheduled silent retry")
                autoConnect(info)
            }
        }
    }

    fun reconnectCamera() {
        val ip = settingsFlow.value.lastCameraIp ?: return
        userDisconnected = false
        viewModelScope.launch {
            val result = session.connect(ip, _wifiInfo.value?.network)
            result.onSuccess {
                onConnectSuccess(ip, _wifiInfo.value?.ssid, it.model)
            }.onFailure {
                _errorMessage.value = formatUserConnectError(it)
            }
        }
    }

    fun disconnect() {
        userDisconnected = true
        retryJob?.cancel()
        _wifiLostDuringSession.value = false
        _galleryFilter.value = GalleryFilterState()
        serviceActive = false
        session.disconnect()
        ConnectionService.stop(appContext)
    }

    fun updateGalleryFilter(transform: (GalleryFilterState) -> GalleryFilterState) {
        _galleryFilter.update(transform)
    }

    fun openInSystemGallery(job: TransferJob) {
        if (job.localPath.isBlank()) {
            _errorMessage.value = "未找到该文件的本地保存路径"
            return
        }
        val uri = runCatching { Uri.parse(job.localPath) }.getOrNull() ?: run {
            _errorMessage.value = "文件路径无效"
            return
        }
        val exists = runCatching {
            appContext.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns._ID),
                null,
                null,
                null,
            )?.use { it.moveToFirst() } ?: false
        }.getOrDefault(false)
        if (!exists) {
            _errorMessage.value = "系统相册中未找到该文件，可能已被移动或删除"
            return
        }

        val isVideo = TransferEngine.isVideoFile(job.format, job.filename)
        val fallbackMime = if (isVideo) "video/*" else "image/*"
        val mime = runCatching { appContext.contentResolver.getType(uri) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: fallbackMime

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            appContext.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            try {
                appContext.startActivity(
                    Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, fallbackMime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            } catch (_: ActivityNotFoundException) {
                _errorMessage.value = "未找到可打开该格式文件的系统应用"
            }
        }
    }

    fun refreshObjects() {
        viewModelScope.launch { session.refreshCurrentFolder(force = true) }
    }

    fun loadTransferList() {
        viewModelScope.launch { session.loadTransferList() }
    }

    fun enterFolder(folder: CameraFolder) = session.enterFolder(folder)
    fun goUp() = session.goUp()
    fun goToRoot() = session.goToRoot()

    fun download(
        obj: CameraObject,
        jpegPreset: JpegExportPreset = JpegExportPreset.ORIGINAL,
        hdrMode: HdrExportMode = HdrExportMode.NONE,
        videoTargetHeight: Int = 0,
        videoLutId: String = "",
    ) {
        val model = (uiState.value.sessionState as? SessionState.Connected)?.model
            ?: uiState.value.lastName
            ?: ""
        viewModelScope.launch {
            engine.enqueue(
                obj = obj,
                cameraModel = model,
                jpegPreset = jpegPreset,
                hdrMode = hdrMode,
                videoTargetHeight = videoTargetHeight,
                videoLutId = videoLutId,
            )
        }
    }

    fun pauseTransfer(jobId: Long) {
        viewModelScope.launch { engine.pause(jobId) }
    }

    fun resumeTransfer(jobId: Long) {
        viewModelScope.launch { engine.resume(jobId) }
    }

    fun retryTransfer(jobId: Long) {
        viewModelScope.launch { engine.retry(jobId) }
    }

    fun cancelTransfer(jobId: Long) {
        viewModelScope.launch { engine.cancel(jobId) }
    }

    fun clearTransferHistory() {
        viewModelScope.launch { engine.clearCompleted() }
    }

    fun setAutoReconnect(enabled: Boolean) {
        viewModelScope.launch { settings.setAutoReconnect(enabled) }
    }

    fun setKeepAliveMs(ms: Long) {
        viewModelScope.launch { settings.setKeepAliveMs(ms) }
    }

    fun setSubnetScanEnabled(enabled: Boolean) {
        viewModelScope.launch { settings.setSubnetScanEnabled(enabled) }
    }

    fun setOrganizeByModelAndDate(enabled: Boolean) {
        viewModelScope.launch { settings.setOrganizeByModelAndDate(enabled) }
    }

    fun setJpgHdrEnabled(enabled: Boolean) {
        viewModelScope.launch { settings.setJpgHdrEnabled(enabled) }
    }

    fun setJpgHdrEngine(mode: HdrExportMode) {
        viewModelScope.launch {
            settings.setJpgHdrEngine(HdrExportMode.sanitizeForJpgEngine(mode.code).code)
        }
    }

    fun setDefaultHifExportMode(mode: HdrExportMode) {
        viewModelScope.launch { settings.setDefaultHifExportMode(mode.code) }
    }

    fun setDefaultVideoLutId(lutId: String) {
        viewModelScope.launch { settings.setDefaultVideoLutId(lutId) }
    }

    suspend fun loadCubeLut(id: String): CubeLut? = lutRepository.loadCubeLut(id)

    fun importCustomLuts(uris: List<Uri>, onImported: ((LutPreset) -> Unit)? = null) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            var count = 0
            var lastPreset: LutPreset? = null
            var lastError: String? = null
            for (uri in uris) {
                lutRepository.importFromUri(uri)
                    .onSuccess { preset ->
                        count++
                        lastPreset = preset
                    }
                    .onFailure { e ->
                        lastError = e.message ?: "格式无效"
                    }
            }
            if (count > 0) {
                _errorMessage.value = "已导入 $count 个 3D LUT"
                lastPreset?.let { onImported?.invoke(it) }
            } else if (lastError != null) {
                _errorMessage.value = "导入 LUT 失败：$lastError"
            }
        }
    }

    fun deleteCustomLut(id: String) {
        viewModelScope.launch {
            lutRepository.deleteCustomLut(id)
            if (settingsFlow.value.defaultVideoLutId == id) {
                settings.setDefaultVideoLutId(LutRepository.BUILTIN_NIKON_NLOG)
            }
        }
    }

    fun clearSavedCamera() {
        viewModelScope.launch { settings.clearLastCamera() }
    }

    fun clearThumbCache() {
        viewModelScope.launch {
            session.clearThumbCache()
            refreshThumbCacheSize()
        }
    }

    fun refreshThumbCacheSize() {
        viewModelScope.launch {
            _thumbCacheBytes.value = session.thumbCacheBytes()
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    fun dismissWifiLostBanner() {
        _wifiLostDuringSession.value = false
    }

    fun openWifiSettings() {
        try {
            appContext.startActivity(
                Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) {
        }
    }

    override fun onCleared() {
        retryJob?.cancel()
        serviceActive = false
        session.disconnect()
        ConnectionService.stop(appContext)
    }

    class Factory(private val app: NikonsnapApp) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val wifi = WifiConnector(app)
            val discovery = CameraDiscovery()
            val session = CameraSession(app, scope)
            val dao = app.database.transferDao()
            val engine = TransferEngine(app, dao, session, scope, app.lutRepository)
            return MainViewModel(app, wifi, discovery, session, engine, dao, app.settings, app.lutRepository) as T
        }
    }

    private data class BrowseSlice(
        val state: SessionState,
        val objects: List<CameraObject>,
        val folders: List<CameraFolder>,
        val folderPath: List<CameraFolder>,
        val folderLoading: Boolean,
    )

    private data class SessionExtrasSlice(
        val storages: List<CameraStorage>,
        val capabilities: CameraCapabilities,
        val accessDeniedHint: Boolean,
        val transferQueueObjects: List<CameraObject>,
        val transferQueueLoading: Boolean,
    )

    private data class TransferSlice(
        val transfers: List<TransferJob>,
        val stats: TransferStats?,
        val transferQueueError: String?,
        val wifiLostDuringSession: Boolean,
        val thumbCacheBytes: Long,
    )

    private data class MiscSlice(
        val settings: AppSettings,
        val connecting: Boolean,
        val error: String?,
        val lutPresets: List<LutPreset>,
        val galleryFilter: GalleryFilterState,
    )

    companion object {
        private const val TAG = "Nikonsnap"
        private const val AUTO_RETRY_COOLDOWN_MS = 5_000L
    }
}
