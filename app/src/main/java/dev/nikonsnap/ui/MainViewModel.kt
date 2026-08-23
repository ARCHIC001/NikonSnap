package dev.nikonsnap.ui

import android.content.Context
import android.net.Network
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
import dev.nikonsnap.transfer.TransferEngine
import dev.nikonsnap.wifi.CameraDiscovery
import dev.nikonsnap.wifi.WifiConnectionState
import dev.nikonsnap.wifi.WifiConnector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    val wifiState: WifiConnectionState = WifiConnectionState.Idle,
    val sessionState: SessionState = SessionState.Disconnected,
    val objects: List<CameraObject> = emptyList(),
    val battery: Int? = null,
    val lastSsid: String? = null,
    val lastIp: String? = null,
    val connectingInProgress: Boolean = false,
    val errorMessage: String? = null,
    val transfers: List<TransferJob> = emptyList(),
)

class MainViewModel(
    private val appContext: Context,
    private val wifiConnector: WifiConnector,
    private val discovery: CameraDiscovery,
    val session: CameraSession,
    private val engine: TransferEngine,
    private val dao: TransferDao,
    private val settings: SettingsRepository,
) : ViewModel() {

    private val _wifiState = MutableStateFlow<WifiConnectionState>(WifiConnectionState.Idle)
    private val _connectingInProgress = MutableStateFlow(false)
    private val _errorMessage = MutableStateFlow<String?>(null)
    private var wifiJob: Job? = null
    private var connectedNetwork: Network? = null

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
        _wifiState, sessionFlow, miscFlow,
    ) { wifi, (s, o, b), (st, c, e, t) ->
        AppUiState(
            wifiState = wifi,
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
    }

    /** Full one-tap flow: connect to the camera hotspot, discover it, open the session. */
    fun connect() {
        if (_connectingInProgress.value) return
        _connectingInProgress.value = true
        _errorMessage.value = null
        wifiJob?.cancel()

        wifiJob = viewModelScope.launch {
            val settingsNow = settingsFlow.value

            wifiConnector.connectToCamera(WifiConnector.DEFAULT_SSID_PREFIX).collect { state ->
                _wifiState.value = state
                when (state) {
                    is WifiConnectionState.Connected -> {
                        val gateway = gatewayIp()
                        val result = discovery.discover(
                            gatewayIp = gateway,
                            lastKnownIp = settingsNow.lastCameraIp,
                            includeSubnetScan = settingsNow.subnetScanEnabled,
                        )
                        val ip = result.firstOrNull()
                        if (ip == null) {
                            _errorMessage.value =
                                "已连接 Wi-Fi，但未找到相机（15740 端口无响应）。请确认相机上已选择「建立 Wi-Fi 连接」。"
                            _connectingInProgress.value = false
                            return@collect
                        }
                        connectedNetwork = state.network
                        session.connect(ip, state.network).onSuccess { info ->
                            viewModelScope.launch {
                                settings.setLastCamera(ip, state.ssid, info.model)
                            }
                        }.onFailure { e ->
                            _errorMessage.value = e.message ?: "连接相机失败"
                        }
                        _connectingInProgress.value = false
                    }
                    is WifiConnectionState.Failed -> {
                        _errorMessage.value = state.message
                        _connectingInProgress.value = false
                    }
                    WifiConnectionState.UserCancelled -> {
                        _errorMessage.value = "已取消选择 Wi-Fi 网络"
                        _connectingInProgress.value = false
                    }
                    else -> Unit
                }
            }
        }
    }

    fun reconnectCamera() {
        val ip = settingsFlow.value.lastCameraIp ?: return
        viewModelScope.launch {
            session.connect(ip, connectedNetwork)
        }
    }

    fun disconnect() {
        wifiJob?.cancel()
        session.disconnect()
        _wifiState.value = WifiConnectionState.Idle
        _connectingInProgress.value = false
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

    private fun gatewayIp(): String? = try {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE)
            as android.net.ConnectivityManager
        cm.getLinkProperties(cm.activeNetwork)
            ?.routes
            ?.firstOrNull { it.hasGateway() }
            ?.gateway
            ?.hostAddress
    } catch (_: Exception) {
        null
    }

    override fun onCleared() {
        wifiJob?.cancel()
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
}
