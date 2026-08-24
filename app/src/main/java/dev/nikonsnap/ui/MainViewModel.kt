package dev.nikonsnap.ui

import android.content.Context
import android.content.Intent
import android.net.Network
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.nikonsnap.NikonsnapApp
import dev.nikonsnap.camera.CameraObject
import dev.nikonsnap.camera.CameraSession
import dev.nikonsnap.camera.SessionState
import dev.nikonsnap.data.AppSettings
import dev.nikonsnap.data.SettingsRepository
import dev.nikonsnap.data.TransferDao
import dev.nikonsnap.data.TransferJob
import dev.nikonsnap.ptpip.PtpCameraBusyException
import dev.nikonsnap.ptpip.PtpTransportException
import dev.nikonsnap.transfer.TransferEngine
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
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** UI state for the whole app. */
data class AppUiState(
    val wifiSsid: String? = null,
    val onWifi: Boolean = false,
    val sessionState: SessionState = SessionState.Disconnected,
    val objects: List<CameraObject> = emptyList(),
    val folders: List<dev.nikonsnap.camera.CameraFolder> = emptyList(),
    val folderPath: List<dev.nikonsnap.camera.CameraFolder> = emptyList(),
    val folderLoading: Boolean = false,
    val storages: List<dev.nikonsnap.camera.CameraStorage> = emptyList(),
    val battery: Int? = null,
    val lastSsid: String? = null,
    val lastIp: String? = null,
    val connectingInProgress: Boolean = false,
    val errorMessage: String? = null,
    val transfers: List<TransferJob> = emptyList(),
) {
    /** Whether the current Wi-Fi is (or matches) a Nikon camera hotspot. */
    val onCameraNetwork: Boolean
        get() = isCameraSsid(wifiSsid, lastSsid)
}

fun isCameraSsid(ssid: String?, lastCameraSsid: String?): Boolean {
    if (ssid == null) return false
    if (ssid.startsWith(WifiConnector.NIKON_SSID_PREFIX)) return true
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
) : ViewModel() {

    private val _wifiInfo = MutableStateFlow<CameraWifiInfo?>(null)
    private val _connectingInProgress = MutableStateFlow(false)
    private val _errorMessage = MutableStateFlow<String?>(null)

    private var retryJob: Job? = null

    private val settingsFlow = settings.settings.stateIn(
        viewModelScope, SharingStarted.Eagerly, AppSettings()
    )

    private val sessionCore = combine(
        session.state, session.objects, session.folders, session.folderPath, session.folderLoading,
    ) { s, o, f, p, l -> Quintuple(s, o, f, p, l) }

    private val sessionFlow = combine(sessionCore, session.battery) { (s, o, f, p, l), b ->
        Sextuple(s, o, f, p, l, b)
    }

    private val miscFlow = combine(
        settingsFlow, _connectingInProgress, _errorMessage, dao.observeAll(),
    ) { st, c, e, t -> Quad(st, c, e, t) }

    val uiState: StateFlow<AppUiState> = combine(
        _wifiInfo, sessionFlow, miscFlow, session.storages,
    ) { wifi, (s, o, f, p, l, b), (st, c, e, t), storages ->
        AppUiState(
            wifiSsid = wifi?.ssid,
            onWifi = wifi?.network != null,
            sessionState = s,
            objects = o,
            folders = f,
            folderPath = p,
            folderLoading = l,
            storages = storages,
            battery = b,
            lastSsid = st.lastCameraSsid,
            lastIp = st.lastCameraIp,
            connectingInProgress = c,
            errorMessage = e,
            transfers = t,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, AppUiState())

    init {
        viewModelScope.launch {
            session.setAutoReconnect(settingsFlow.value.autoReconnect)
            engine.recoverInterrupted()
        }
        // Watch the Wi-Fi connection. Auto-connect ONLY when the SSID is
        // readable and matches a camera hotspot, with a cooldown after each
        // failed attempt (MIUI fires capabilities callbacks in bursts, which
        // otherwise turns a failure into a retry storm).
        viewModelScope.launch {
            wifiConnector.observeWifi().collect { info ->
                _wifiInfo.value = info
                if (info == null) return@collect
                if (session.isConnected || _connectingInProgress.value) return@collect
                if (System.currentTimeMillis() - lastAutoAttemptTime < AUTO_RETRY_COOLDOWN_MS) return@collect
                val state = uiState.value
                val cameraSsid = isCameraSsid(info.ssid, state.lastSsid)
                Log.d(TAG, "wifi changed: ssid=${info.ssid} gateway=${info.gateway} cameraSsid=$cameraSsid")
                if (cameraSsid) {
                    autoConnect(info)
                }
            }
        }
    }

    private var lastAutoAttemptTime: Long = 0

    /** Called after the user answers the runtime permission prompt (MIUI only
     *  exposes the SSID to apps holding location). Re-reads the network and
     *  auto-connects if we are on the camera hotspot. */
    fun onPermissionsResult(granted: Boolean) {
        Log.d(TAG, "permissions result: granted=$granted")
        viewModelScope.launch {
            val info = wifiConnector.currentWifiInfo()
            _wifiInfo.value = info
            if (info == null) return@launch
            if (session.isConnected || _connectingInProgress.value) return@launch
            val state = uiState.value
            if (isCameraSsid(info.ssid, state.lastSsid)) {
                autoConnect(info)
            }
        }
    }

    /**
     * User taps "连接相机": one clean, full PTP handshake attempt against the
     * gateway (the camera in AP mode). No probing, no retry loops — a failed
     * attempt must never disturb the camera; the user simply taps again.
     */
    fun connect() {
        val info = _wifiInfo.value
        if (info == null) {
            _errorMessage.value = "请先到系统 Wi-Fi 设置中连接相机热点（SSID 与密码显示在相机屏幕上），再回到本应用点击「连接相机」。"
            return
        }
        if (info.ssid != null && !isCameraSsid(info.ssid, uiState.value.lastSsid)) {
            _errorMessage.value = "当前 Wi-Fi（${info.ssid}）不是相机热点。请连接相机 SSID（如 ${WifiConnector.NIKON_SSID_PREFIX}…），或点下方按钮打开系统 Wi-Fi 设置。"
            return
        }
        viewModelScope.launch { autoConnect(info, fromUser = true) }
    }

    private suspend fun autoConnect(info: CameraWifiInfo, fromUser: Boolean = false) {
        if (_connectingInProgress.value || session.isConnected) return
        _connectingInProgress.value = true
        lastAutoAttemptTime = System.currentTimeMillis()
        _errorMessage.value = null
        try {
            val settingsNow = settingsFlow.value
            val ip = discovery.candidates(info.gateway, settingsNow.lastCameraIp).first()
            Log.d(TAG, "connecting to camera at $ip")
            val result = session.connect(ip, info.network)
            result.onSuccess { deviceInfo ->
                Log.d(TAG, "connected to ${deviceInfo.model}")
                dev.nikonsnap.ConnectionService.start(appContext)
                viewModelScope.launch { settings.setLastCamera(ip, info.ssid, deviceInfo.model) }
            }.onFailure { e ->
                Log.w(TAG, "connect attempt to $ip failed", e)
                // The camera may still hold a stale session (rejecting new
                // handshakes with RST); schedule a silent retry once it has
                // had time to clean up.
                scheduleSilentRetry()
                // Background auto-attempts fail silently (the camera may still
                // be waking up; the user's own tap is the authoritative try).
                // Only surface errors for explicit user actions.
                if (fromUser) {
                    _errorMessage.value = when (e) {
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
                }
            }
        } finally {
            _connectingInProgress.value = false
        }
    }

    /** Retries connecting silently ~30 s after a failure, while still on the
     *  camera hotspot — gives the camera firmware time to drop a stale
     *  session that rejects new handshakes with RST. */
    private fun scheduleSilentRetry() {
        retryJob?.cancel()
        retryJob = viewModelScope.launch {
            delay(30_000)
            val info = _wifiInfo.value ?: return@launch
            val state = uiState.value
            if (session.isConnected || _connectingInProgress.value) return@launch
            if (isCameraSsid(info.ssid, state.lastSsid)) {
                Log.d(TAG, "scheduled silent retry")
                autoConnect(info)
            }
        }
    }

    fun reconnectCamera() {
        val ip = settingsFlow.value.lastCameraIp ?: return
        viewModelScope.launch {
            session.connect(ip, _wifiInfo.value?.network)
        }
    }

    fun disconnect() {
        session.disconnect()
        dev.nikonsnap.ConnectionService.stop(appContext)
    }

    fun refreshObjects() {
        viewModelScope.launch { session.refreshCurrentFolder(force = true) }
    }

    fun enterFolder(folder: dev.nikonsnap.camera.CameraFolder) {
        session.enterFolder(folder)
    }

    fun goUp() {
        session.goUp()
    }

    fun goToRoot() {
        session.goToRoot()
    }

    fun download(obj: CameraObject) {
        viewModelScope.launch { engine.enqueue(obj) }
    }

    fun retryTransfer(jobId: Long) {
        viewModelScope.launch { engine.retry(jobId) }
    }

    fun cancelTransfer(jobId: Long) {
        viewModelScope.launch { engine.cancel(jobId) }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    /** Opens the system Wi-Fi settings so the user can pick the camera hotspot. */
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
        session.disconnect()
        dev.nikonsnap.ConnectionService.stop(appContext)
    }

    class Factory(private val app: NikonsnapApp) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val wifi = WifiConnector(app)
            val discovery = CameraDiscovery()
            val session = CameraSession(app, scope)
            val dao = app.database.transferDao()
            val engine = TransferEngine(app, dao, session, scope)
            return MainViewModel(app, wifi, discovery, session, engine, dao, app.settings) as T
        }
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    private data class Quintuple<A, B, C, D, E>(
        val a: A, val b: B, val c: C, val d: D, val e: E,
    )

    private data class Sextuple<A, B, C, D, E, F>(
        val a: A, val b: B, val c: C, val d: D, val e: E, val f: F,
    )

    companion object {
        private const val TAG = "Nikonsnap"

        /** Cooldown between automatic connect attempts triggered by network
         *  callbacks (MIUI bursts several per second). */
        private const val AUTO_RETRY_COOLDOWN_MS = 5_000L
    }
}
