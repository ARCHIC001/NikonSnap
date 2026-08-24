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
import dev.nikonsnap.ptpip.NIKON_DEFAULT_CAMERA_IP
import dev.nikonsnap.ptpip.PtpCameraBusyException
import dev.nikonsnap.ptpip.PtpTransportException
import dev.nikonsnap.transfer.TransferEngine
import dev.nikonsnap.wifi.CameraDiscovery
import dev.nikonsnap.wifi.CameraWifiInfo
import dev.nikonsnap.wifi.WifiConnector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

    private val settingsFlow = settings.settings.stateIn(
        viewModelScope, SharingStarted.Eagerly, AppSettings()
    )

    private val sessionFlow = combine(
        session.state, session.objects, session.battery,
    ) { s, o, b -> Triple(s, o, b) }

    private val miscFlow = combine(
        settingsFlow, _connectingInProgress, _errorMessage, dao.observeAll(),
    ) { st, c, e, t -> Quad(st, c, e, t) }

    val uiState: StateFlow<AppUiState> = combine(
        _wifiInfo, sessionFlow, miscFlow,
    ) { wifi, (s, o, b), (st, c, e, t) ->
        AppUiState(
            wifiSsid = wifi?.ssid,
            onWifi = wifi?.network != null,
            sessionState = s,
            objects = o,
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
        // Watch the Wi-Fi connection: whenever the phone lands on the camera
        // hotspot, connect automatically via a real PTP handshake (no bare
        // port probes — they destabilise the camera's Wi-Fi). When the ROM
        // hides the SSID (e.g. MIUI), a best-effort attempt is made if the
        // gateway matches the camera AP subnet.
        viewModelScope.launch {
            wifiConnector.observeWifi().collect { info ->
                _wifiInfo.value = info
                if (info == null) return@collect
                if (session.isConnected || _connectingInProgress.value) return@collect
                val state = uiState.value
                val cameraSsid = isCameraSsid(info.ssid, state.lastSsid)
                Log.d(TAG, "wifi changed: ssid=${info.ssid} gateway=${info.gateway} cameraSsid=$cameraSsid")
                if (cameraSsid) {
                    autoConnect(info)
                } else if (info.ssid == null && info.gateway == NIKON_DEFAULT_CAMERA_IP) {
                    maybeBlindConnect(info)
                }
            }
        }
    }

    // One-shot blind attempt guard (SSID hidden by ROM): at most once per
    // gateway per 5 s — the camera hotspot only lives ~1 minute, so retries
    // must be quick without hammering the camera.
    private var lastBlindGateway: String? = null
    private var lastBlindTime: Long = 0

    private suspend fun maybeBlindConnect(info: CameraWifiInfo) {
        val now = System.currentTimeMillis()
        if (info.gateway == lastBlindGateway && now - lastBlindTime < 5_000) return
        lastBlindGateway = info.gateway
        lastBlindTime = now
        Log.d(TAG, "blind connect attempt (SSID hidden by ROM), gateway=${info.gateway}")
        autoConnect(info)
    }

    /**
     * User taps "连接相机": if we are already on the camera network we connect
     * right away; otherwise we guide them to the system Wi-Fi settings — the
     * watcher above picks the connection up automatically.
     */
    fun connect() {
        val info = _wifiInfo.value
        if (info == null) {
            _errorMessage.value = "请先到系统 Wi-Fi 设置中连接相机热点（SSID 与密码显示在相机屏幕上）。连接后本应用会自动检测并连接。"
            return
        }
        if (!isCameraSsid(info.ssid, uiState.value.lastSsid) && info.ssid != null) {
            _errorMessage.value = "当前 Wi-Fi（${info.ssid}）不是相机热点。请连接相机 SSID（如 ${WifiConnector.NIKON_SSID_PREFIX}…），或点下方按钮打开系统 Wi-Fi 设置。"
            return
        }
        viewModelScope.launch { autoConnect(info) }
    }

    private suspend fun autoConnect(info: CameraWifiInfo) {
        if (_connectingInProgress.value || session.isConnected) return
        _connectingInProgress.value = true
        _errorMessage.value = null
        try {
            val settingsNow = settingsFlow.value
            val ips = discovery.candidates(info.gateway, settingsNow.lastCameraIp)
            var connected = false
            var lastError: Throwable? = null
            for (ip in ips) {
                if (!session.isConnected) {
                    Log.d(TAG, "connecting to camera at $ip")
                    val result = session.connect(ip, info.network)
                    result.onSuccess { deviceInfo ->
                        Log.d(TAG, "connected to ${deviceInfo.model}")
                        viewModelScope.launch { settings.setLastCamera(ip, info.ssid, deviceInfo.model) }
                        connected = true
                    }.onFailure { e ->
                        Log.w(TAG, "connect attempt to $ip failed", e)
                        lastError = e
                    }
                }
            }
            if (!connected) {
                _errorMessage.value = when (lastError) {
                    is PtpCameraBusyException ->
                        lastError?.message ?: "相机正被其他应用占用（请退出 SnapBridge 等应用）"
                    is PtpTransportException ->
                        "无法连接相机：${lastError?.message ?: "握手失败"}。\n可能原因：① 相机热点已自动关闭 → 请在相机上重新选择「建立 Wi-Fi 连接」；② 手机已自动切回其他 Wi-Fi → 请重新连接相机热点（提示无互联网时选择「保持连接」）。"
                    else -> "连接相机失败：${lastError?.message ?: "未知错误"}"
                }
            }
        } finally {
            _connectingInProgress.value = false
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
    }

    fun refreshObjects() {
        viewModelScope.launch { session.refreshObjects(force = true) }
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
        session.disconnect()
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

    companion object {
        private const val TAG = "Nikonsnap"
    }
}
