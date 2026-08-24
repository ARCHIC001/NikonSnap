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
                    refreshObjects()
                } catch (e: Exception) {
                    Log.e(TAG, "background refreshObjects failed", e)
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
                    refreshObjects()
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
                scope.launch { refreshObjects() }
            }
        }
    }

    /**
     * Re-enumerates the camera's objects; only fetches ObjectInfo for handles
     * that are new or changed, so repeated refreshes stay cheap.
     */
    suspend fun refreshObjects(force: Boolean = false) {
        val c = client ?: return
        if (refreshing) return
        refreshing = true
        try {
            Log.d(TAG, "refreshObjects: collecting handles")
            val existing = _objects.value.associateBy { it.handle }
            val collected = mutableListOf<CameraObject>()
            collectObjects(c, PtpSelect.ALL_STORAGES, PtpSelect.ROOT_PARENT, collected, depth = 0)
            Log.d(TAG, "refreshObjects: collected ${collected.size} objects")

            val infos = withContext(Dispatchers.IO) {
                collected.mapNotNull { obj ->
                    if (!force && existing.containsKey(obj.handle)) {
                        existing[obj.handle]
                    } else {
                        try {
                            // Fetch the raw dataset so we can inspect what the
                            // camera actually returns for this body.
                            val buf = java.io.ByteArrayOutputStream()
                            c.transact(dev.nikonsnap.ptpip.PtpOp.GET_OBJECT_INFO, longArrayOf(obj.handle), dataIn = buf)
                            val raw = buf.toByteArray()
                            val info = dev.nikonsnap.ptpip.ObjectInfoParser.parse(raw)
                            Log.d(TAG, "getObjectInfo(handle=${obj.handle}): format=0x%04x file=%s size=%d".format(
                                info.objectFormat, info.filename, info.objectCompressedSize))
                            if (info.isAssociation) null
                            else CameraObject.fromObjectInfo(obj.handle, info)
                        } catch (e: PtpException) {
                            if (e.responseCode == PtpRc.ACCESS_DENIED) {
                                Log.w(TAG, "getObjectInfo(handle=${obj.handle}) -> AccessDenied")
                                null
                            } else throw e
                        }
                    }
                }
            }
            Log.d(TAG, "refreshObjects: resolved ${infos.size} objects")
            _objects.value = infos.sortedByDescending { it.handle }
        } catch (e: PtpException) {
            Log.w(TAG, "refreshObjects: ptp error ${e.responseCode} on op ${e.opCode}", e)
            if (e.responseCode == PtpRc.SESSION_NOT_OPEN) {
                // client auto-recovers; next refresh will succeed
            }
        } catch (e: Exception) {
            Log.e(TAG, "refreshObjects failed", e)
        } finally {
            refreshing = false
        }
    }

    /**
     * Collects photo/video objects from the camera.
     *
     * Preferred path: GetObjectHandles with parent=0 (PTP: "all objects in
     * the store", including nested folders) — one round-trip instead of a
     * recursive walk, which Z8 firmware answers very slowly. Falls back to a
     * recursive directory walk if the flat query is unsupported/empty.
     */
    private suspend fun collectObjects(
        c: dev.nikonsnap.ptpip.PtpIpClient,
        storageId: Long,
        parent: Long,
        out: MutableList<CameraObject>,
        depth: Int,
    ) {
        if (depth > 8) return
        val flat = try {
            if (parent == PtpSelect.ROOT_PARENT && depth == 0) {
                c.getObjectHandles(PtpSelect.ALL_STORAGES, PtpSelect.ALL_FORMATS, 0L)
            } else null
        } catch (e: Exception) {
            Log.w(TAG, "flat object query failed: ${e.message}; falling back to recursion")
            null
        }
        if (flat != null && flat.isNotEmpty()) {
            for (h in flat) {
                try {
                    val info = objectInfo(c, h) ?: continue
                    if (info.isAssociation) continue
                    out.add(CameraObject.fromObjectInfo(h, info))
                } catch (e: Exception) {
                    Log.w(TAG, "object info failed for handle=$h: ${e.message}")
                }
            }
            return
        }

        // Fallback: recursive directory walk.
        val handles = try {
            c.getObjectHandles(storageId, PtpSelect.ALL_FORMATS, parent)
        } catch (e: Exception) {
            Log.w(TAG, "getObjectHandles(storage=$storageId parent=$parent) failed: ${e.message}")
            return
        }
        for (h in handles) {
            try {
                val info = objectInfo(c, h) ?: continue
                if (info.isAssociation) {
                    collectObjects(c, info.storageId, h, out, depth + 1)
                } else {
                    out.add(CameraObject.fromObjectInfo(h, info))
                }
            } catch (e: PtpException) {
                if (e.responseCode == PtpRc.ACCESS_DENIED) {
                    Log.w(TAG, "getObjectInfo(handle=$h) -> AccessDenied")
                } else throw e
            }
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
        _battery.value = null
    }

    fun shutdown() {
        disconnect()
        scope.cancel()
    }

    companion object {
        private const val TAG = "Nikonsnap"
    }
}
