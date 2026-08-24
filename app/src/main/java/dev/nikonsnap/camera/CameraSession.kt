package dev.nikonsnap.camera

import android.content.Context
import android.net.Network
import android.util.Log
import dev.nikonsnap.ptpip.DeviceInfo
import dev.nikonsnap.ptpip.PtpCameraBusyException
import dev.nikonsnap.ptpip.PtpEvent
import dev.nikonsnap.ptpip.PtpEventCode
import dev.nikonsnap.ptpip.PtpException
import dev.nikonsnap.ptpip.PtpIpClient
import dev.nikonsnap.ptpip.PtpRc
import dev.nikonsnap.ptpip.PtpSelect
import dev.nikonsnap.ptpip.PtpTransportException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Owns the PTP/IP session with the camera: connect → handshake → object
 * listing → event-driven refresh, plus automatic reconnection with
 * exponential backoff and thumbnail caching.
 */
class CameraSession(
    private val appContext: Context,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<SessionState>(SessionState.Disconnected)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _objects = MutableStateFlow<List<CameraObject>>(emptyList())
    val objects: StateFlow<List<CameraObject>> = _objects.asStateFlow()

    private val _battery = MutableStateFlow<Int?>(null)
    val battery: StateFlow<Int?> = _battery.asStateFlow()

    @Volatile
    var client: PtpIpClient? = null
        private set

    @Volatile
    private var lastIp: String? = null

    @Volatile
    private var network: Network? = null

    @Volatile
    private var model: String? = null

    private var reconnectJob: Job? = null
    private var batteryJob: Job? = null
    private var refreshing = false

    private val thumbMemoryCache = object : LinkedHashMap<Long, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
            size > 256
    }

    val isConnected: Boolean get() = client?.isConnected == true

    val cachedThumbCacheDir: File
        get() = File(appContext.cacheDir, "thumbs").apply { mkdirs() }

    /** Attempts to connect to [ip] (e.g. from discovery) and lists objects. */
    suspend fun connect(ip: String, network: Network? = null): Result<DeviceInfo> {
        reconnectJob?.cancel()
        lastIp = ip
        this.network = network
        _state.value = SessionState.Connecting
        Log.d(TAG, "connect: ip=$ip network=$network")
        return runCatching {
            val c = PtpIpClient(friendlyName = "NikonSnap")
            c.dialTimeoutMs = 10_000 // match Nikon WMU; cameras answer slowly after waking the radio
            c.keepAliveIntervalMs = 20_000
            c.onDisconnected = { cause -> onLinkLost(cause) }
            c.onEvent = { ev -> onCameraEvent(ev) }
            if (network != null) {
                // ensure the client's sockets bind to the camera network; a
                // failed bind is non-fatal (the client recreates the socket)
                c.socketBinder = { socket ->
                    try {
                        network.bindSocket(socket)
                        true
                    } catch (e: Exception) {
                        Log.w(TAG, "bindSocket failed: ${e.message}")
                        false
                    }
                }
            }
            c.connect(ip)
            Log.d(TAG, "ptpip handshake ok, connectionName=${c.connectionName}")
            client = c
            val info = c.getDeviceInfo()
            Log.d(TAG, "device info: model=${info.model} serial=${info.serialNumber}")
            model = info.model
            // NB: battery polling DISABLED — GetDevicePropValue(0x5001) makes
            // the Z8 drop the connection (TCP RST). Re-enable once a safe
            // property query is confirmed for the Z8.
            // startBatteryPolling(c)
            _state.value = SessionState.Connected(
                model = info.model,
                serial = info.serialNumber,
                battery = null,
            )
            // Object listing runs in the background: connecting must never
            // block on the (slow) enumeration — the UI shows "已连接" and the
            // gallery fills in progressively.
            scope.launch {
                try {
                    loadStorages()
                    refreshCurrentFolder()
                } catch (e: Exception) {
                    Log.e(TAG, "background load failed", e)
                }
            }
            info
        }.onFailure { e ->
            Log.e(TAG, "connect failed", e)
            client?.close()
            client = null
            _state.value = when (e) {
                is PtpCameraBusyException -> SessionState.Error(e.message ?: "相机正被占用", retryable = false)
                is PtpTransportException -> SessionState.Error(e.message ?: "连接失败", retryable = true)
                else -> SessionState.Error(e.message ?: "连接失败", retryable = true)
            }
        }
    }

    private fun startBatteryPolling(c: PtpIpClient) {
        batteryJob?.cancel()
        batteryJob = scope.launch {
            while (c.isConnected) {
                _battery.value = c.getBatteryLevel()
                delay(60_000)
            }
        }
    }

    private fun onLinkLost(cause: Throwable) {
        Log.w(TAG, "link lost: ${cause.message}", cause)
        scope.launch {
            client = null
            _state.value = SessionState.Disconnected
            if (autoReconnect && lastIp != null) {
                startReconnectLoop()
            }
        }
    }

    @Volatile
    private var autoReconnect = true

    fun setAutoReconnect(value: Boolean) {
        autoReconnect = value
    }

    private fun startReconnectLoop() {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            var attempt = 1
            while (isActive && lastIp != null) {
                _state.value = SessionState.Reconnecting(attempt, model)
                val backoff = minOf(1_000L shl (attempt - 1), 30_000L)
                delay(backoff)
                val ip = lastIp ?: return@launch
                val result = connectInternal(ip)
                if (result) {
                    _state.value = SessionState.Connected(
                        model = model ?: "相机",
                        serial = "",
                        battery = null,
                    )
                    refreshCurrentFolder()
                    return@launch
                }
                attempt++
                if (attempt > 3) {
                    // The hotspot is probably gone (camera closed Wi-Fi or the
                    // phone fell back to another network). Stop hammering it;
                    // the user must re-establish the connection.
                    Log.w(TAG, "auto-reconnect gave up after $attempt attempts")
                    _state.value = SessionState.Disconnected
                    return@launch
                }
            }
        }
    }

    private suspend fun connectInternal(ip: String): Boolean = runCatching {
        val c = PtpIpClient(friendlyName = "NikonSnap")
        c.dialTimeoutMs = 10_000
        c.keepAliveIntervalMs = 20_000
        c.onDisconnected = { cause -> onLinkLost(cause) }
        c.onEvent = { ev -> onCameraEvent(ev) }
        val net = network
        if (net != null) {
            c.socketBinder = { socket ->
                try {
                    net.bindSocket(socket)
                    true
                } catch (e: Exception) {
                    Log.w(TAG, "bindSocket failed: ${e.message}")
                    false
                }
            }
        }
        c.connect(ip)
        client = c
        true
    }.getOrDefault(false)

    private fun onCameraEvent(event: PtpEvent) {
        when (event.code) {
            PtpEventCode.OBJECT_ADDED, PtpEventCode.OBJECT_REMOVED -> {
                scope.launch { refreshCurrentFolder() }
            }
        }
    }

    // ------------------------------------------------------------------
    // Hierarchical browsing: folders first, photos loaded on demand.
    // ------------------------------------------------------------------

    /** Current folder breadcrumb; empty = camera root. */
    private val _folderPath = MutableStateFlow<List<CameraFolder>>(emptyList())
    val folderPath: StateFlow<List<CameraFolder>> = _folderPath.asStateFlow()

    private val _folders = MutableStateFlow<List<CameraFolder>>(emptyList())
    val folders: StateFlow<List<CameraFolder>> = _folders.asStateFlow()

    private val _folderLoading = MutableStateFlow(false)
    val folderLoading: StateFlow<Boolean> = _folderLoading.asStateFlow()

    private val _storages = MutableStateFlow<List<CameraStorage>>(emptyList())
    val storages: StateFlow<List<CameraStorage>> = _storages.asStateFlow()

    /** Incremented on every navigation; in-flight loads check it before
     *  writing results so a slow load can never paint the wrong folder. */
    private var browseGeneration = 0L

    private fun invalidateBrowse() {
        browseGeneration++
    }

    private val currentParent: Long
        get() = _folderPath.value.lastOrNull()?.handle ?: PtpSelect.ROOT_PARENT

    private val currentStorage: Long
        get() = _folderPath.value.lastOrNull()?.storageId ?: PtpSelect.ALL_STORAGES

    /** Loads the current folder in BATCHES: the first batch (folders + first
     *  photos) appears quickly, later batches fill in progressively. Each
     *  batch boundary checks whether the user navigated away; if so the load
     *  stops immediately and lets the new folder's load take over — so going
     *  back during a slow load never blocks on the old folder finishing. */
    suspend fun refreshCurrentFolder(force: Boolean = false) {
        val c = client ?: return
        while (refreshing) delay(50) // yield to the in-flight load's current batch
        refreshing = true
        val gen = browseGeneration
        _folderLoading.value = true
        try {
            val storage = currentStorage
            val parent = currentParent
            Log.d(TAG, "list folder: storage=$storage parent=$parent path=${_folderPath.value.joinToString("/") { it.name }}")
            val handles = c.getObjectHandles(storage, PtpSelect.ALL_FORMATS, parent)
            if (gen != browseGeneration) return

            val subFolders = mutableListOf<CameraFolder>()
            val photos = mutableListOf<CameraObject>()
            var index = 0
            while (index < handles.size) {
                if (gen != browseGeneration) {
                    Log.d(TAG, "browse position changed during load; discarding remaining ${handles.size - index} objects")
                    return
                }
                val end = minOf(index + BATCH_SIZE, handles.size)
                for (i in index until end) {
                    try {
                        val info = objectInfo(c, handles[i]) ?: continue
                        if (info.isAssociation) {
                            subFolders.add(CameraFolder(handles[i], info.storageId, info.filename, parent))
                        } else {
                            photos.add(CameraObject.fromObjectInfo(handles[i], info))
                        }
                    } catch (e: PtpException) {
                        if (e.responseCode == PtpRc.ACCESS_DENIED) {
                            Log.w(TAG, "getObjectInfo(handle=${handles[i]}) -> AccessDenied")
                        } else throw e
                    }
                }
                index = end
                // Publish incrementally so the grid fills up as it loads.
                _folders.value = subFolders.sortedBy { it.name }
                _objects.value = photos.sortedByDescending { it.handle }
            }
            Log.d(TAG, "list folder done: ${subFolders.size} folders, ${photos.size} objects")
        } catch (e: Exception) {
            Log.e(TAG, "refreshCurrentFolder failed", e)
        } finally {
            if (gen == browseGeneration) {
                _folderLoading.value = false
            }
            refreshing = false
        }
    }

    /** Navigates into a folder. */
    fun enterFolder(folder: CameraFolder) {
        if (_folderPath.value.any { it.handle == folder.handle }) return
        invalidateBrowse()
        _folderPath.value = _folderPath.value + folder
        _folders.value = emptyList()
        _objects.value = emptyList()
        scope.launch { refreshCurrentFolder() }
    }

    /** Navigates up one level (or to the camera root). */
    fun goUp() {
        val path = _folderPath.value
        if (path.isEmpty()) return
        invalidateBrowse()
        _folderPath.value = path.dropLast(1)
        _folders.value = emptyList()
        _objects.value = emptyList()
        scope.launch { refreshCurrentFolder() }
    }

    fun goToRoot() {
        if (_folderPath.value.isEmpty()) return
        invalidateBrowse()
        _folderPath.value = emptyList()
        _folders.value = emptyList()
        _objects.value = emptyList()
        scope.launch { refreshCurrentFolder() }
    }

    /** Reads the card slots: storage IDs + per-card info (description, volume label, capacity). */
    suspend fun loadStorages() {
        val c = client ?: return
        try {
            val ids = c.getStorageIds()
            Log.d(TAG, "storage ids: ${ids.toList()}")
            val list = ids.toList().mapNotNull { id ->
                try {
                    val info = c.getStorageInfo(id)
                    CameraStorage(
                        id = id,
                        description = info.storageDescription.trim(),
                        volumeLabel = info.volumeLabel.trim(),
                        maxBytes = info.maxCapability,
                        freeBytes = info.freeSpaceInBytes,
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "getStorageInfo($id) failed: ${e.message}")
                    null
                }
            }
            Log.d(TAG, "storages: ${list.map { "${it.id}: ${it.description}/${it.volumeLabel}" }}")
            _storages.value = list
        } catch (e: Exception) {
            Log.w(TAG, "loadStorages failed: ${e.message}")
        }
    }

    private suspend fun objectInfo(
        c: dev.nikonsnap.ptpip.PtpIpClient,
        handle: Long,
    ): dev.nikonsnap.ptpip.ObjectInfo? {
        val buf = java.io.ByteArrayOutputStream()
        c.transact(dev.nikonsnap.ptpip.PtpOp.GET_OBJECT_INFO, longArrayOf(handle), dataIn = buf)
        return dev.nikonsnap.ptpip.ObjectInfoParser.parse(buf.toByteArray())
    }

    /** Thumbnail with memory + disk cache; falls back gracefully. */
    suspend fun thumbnail(handle: Long, large: Boolean = false): ByteArray? {
        val c = client ?: return null
        synchronized(thumbMemoryCache) {
            thumbMemoryCache[handle]?.let { return it }
        }
        val cacheFile = File(cachedThumbCacheDir, "$handle.${if (large) "l" else "t"}.jpg")
        if (cacheFile.exists() && cacheFile.length() > 0) {
            val bytes = cacheFile.readBytes()
            synchronized(thumbMemoryCache) { thumbMemoryCache[handle] = bytes }
            return bytes
        }
        val bytes = try {
            if (large) c.getLargeThumb(handle) else c.getThumb(handle)
        } catch (e: PtpException) {
            if (large && e.responseCode == PtpRc.OPERATION_NOT_SUPPORTED) {
                try { c.getThumb(handle) } catch (_: Exception) { null }
            } else null
        } catch (_: Exception) {
            null
        } ?: return null
        runCatching {
            FileOutputStream(cacheFile).use { it.write(bytes) }
        }
        synchronized(thumbMemoryCache) { thumbMemoryCache[handle] = bytes }
        return bytes
    }

    fun invalidateThumb(handle: Long) {
        synchronized(thumbMemoryCache) { thumbMemoryCache.remove(handle) }
    }

    /** Clears the connection (used on manual disconnect). */
    fun disconnect() {
        reconnectJob?.cancel()
        lastIp = null
        val c = client
        client = null
        if (c != null) {
            scope.launch {
                runCatching { c.close() }
                _state.value = SessionState.Disconnected
            }
        } else {
            _state.value = SessionState.Disconnected
        }
        _objects.value = emptyList()
        _folders.value = emptyList()
        _folderPath.value = emptyList()
        _storages.value = emptyList()
        _battery.value = null
    }

    fun shutdown() {
        disconnect()
        scope.cancel()
    }

    companion object {
        private const val TAG = "Nikonsnap"

        /** Objects resolved per incremental batch while listing a folder. */
        private const val BATCH_SIZE = 15
    }
}
