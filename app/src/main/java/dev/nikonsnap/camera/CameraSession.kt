package dev.nikonsnap.camera

import android.content.Context
import android.net.Network
import android.util.Log
import dev.nikonsnap.ptpip.DeviceInfo
import dev.nikonsnap.ptpip.ObjectInfo
import dev.nikonsnap.ptpip.ObjectInfoParser
import dev.nikonsnap.ptpip.PTPIP_PORT
import dev.nikonsnap.ptpip.PtpCameraBusyException
import dev.nikonsnap.ptpip.PtpEvent
import dev.nikonsnap.ptpip.PtpEventCode
import dev.nikonsnap.ptpip.PtpException
import dev.nikonsnap.ptpip.PtpIpClient
import dev.nikonsnap.ptpip.PtpOp
import dev.nikonsnap.ptpip.PtpRc
import dev.nikonsnap.ptpip.PtpSelect
import dev.nikonsnap.ptpip.PtpTransportException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Owns the PTP/IP session with the camera: connect → handshake → object
 * listing → event-driven refresh, plus automatic reconnection with
 * exponential backoff, thumbnail caching, and Nikon 0x9408 transfer list.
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

    private val _capabilities = MutableStateFlow(CameraCapabilities())
    val capabilities: StateFlow<CameraCapabilities> = _capabilities.asStateFlow()

    private val _accessDeniedHint = MutableStateFlow(false)
    val accessDeniedHint: StateFlow<Boolean> = _accessDeniedHint.asStateFlow()

    private val _transferQueueObjects = MutableStateFlow<List<CameraObject>>(emptyList())
    val transferQueueObjects: StateFlow<List<CameraObject>> = _transferQueueObjects.asStateFlow()

    private val _transferQueueLoading = MutableStateFlow(false)
    val transferQueueLoading: StateFlow<Boolean> = _transferQueueLoading.asStateFlow()

    private val _transferQueueError = MutableStateFlow<String?>(null)
    val transferQueueError: StateFlow<String?> = _transferQueueError.asStateFlow()

    @Volatile
    var client: PtpIpClient? = null
        private set

    @Volatile
    private var lastIp: String? = null

    @Volatile
    private var lastPort: Int = PTPIP_PORT

    @Volatile
    private var network: Network? = null

    @Volatile
    private var model: String? = null

    @Volatile
    private var serial: String = ""

    @Volatile
    private var autoReconnect = true

    @Volatile
    private var keepAliveMs: Long = 20_000L

    private var reconnectJob: Job? = null
    private var batteryJob: Job? = null
    private var closeJob: Job? = null
    private var refreshing = false

    private data class ThumbKey(val handle: Long, val large: Boolean)

    private val thumbMemoryCache = object : LinkedHashMap<ThumbKey, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ThumbKey, ByteArray>?): Boolean =
            size > 256
    }

    private val orientationCache = ConcurrentHashMap<Long, Int>()

    val isConnected: Boolean get() = client?.isConnected == true

    val cachedThumbCacheDir: File
        get() = File(appContext.cacheDir, "thumbs").apply { mkdirs() }

    fun markDiscovering() {
        if (!isConnected) {
            _state.value = SessionState.Discovering
        }
    }

    fun setError(message: String, retryable: Boolean = true) {
        _state.value = SessionState.Error(message, retryable)
    }

    fun setAutoReconnect(value: Boolean) {
        autoReconnect = value
    }

    fun setKeepAliveMs(value: Long) {
        keepAliveMs = value
        client?.updateKeepAliveInterval(value)
    }

    /** Attempts to connect to [ip]:[port] and lists objects. */
    suspend fun connect(
        ip: String,
        network: Network? = null,
        port: Int = PTPIP_PORT,
    ): Result<DeviceInfo> {
        reconnectJob?.cancel()
        lastIp = ip
        lastPort = port
        this.network = network
        _state.value = SessionState.Connecting
        Log.d(TAG, "connect: ip=$ip port=$port network=$network")
        return runCatching {
            val c = createConfiguredClient(network)
            c.connect(ip, port)
            Log.d(TAG, "ptpip handshake ok, connectionName=${c.connectionName}")
            client = c
            val info = c.getDeviceInfo()
            Log.d(TAG, "device info: model=${info.model} serial=${info.serialNumber}")
            applyConnectedInfo(info)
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

    private fun createConfiguredClient(network: Network?): PtpIpClient {
        val c = PtpIpClient(friendlyName = "NikonSnap")
        c.dialTimeoutMs = 10_000 // match Nikon WMU; cameras answer slowly after waking the radio
        c.keepAliveIntervalMs = keepAliveMs
        c.onDisconnected = { cause -> onLinkLost(cause) }
        c.onEvent = { ev -> onCameraEvent(ev) }
        if (network != null) {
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
        return c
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

    private fun applyConnectedInfo(info: DeviceInfo) {
        model = info.model
        serial = info.serialNumber
        val caps = CameraCapabilities(
            supportsLargeThumb = info.supports(PtpOp.NIKON_GET_LARGE_THUMB),
            supportsTransferList = info.supports(PtpOp.NIKON_GET_TRANSFER_LIST),
            supportsTransferListLock = info.supports(PtpOp.NIKON_SET_TRANSFER_LIST_LOCK),
            supportsPartialObject = info.supports(PtpOp.GET_PARTIAL_OBJECT),
        )
        _capabilities.value = caps
        // NB: battery polling DISABLED — GetDevicePropValue(0x5001) makes
        // the Z8 drop the connection (TCP RST).
        _state.value = SessionState.Connected(
            model = info.model,
            serial = info.serialNumber,
            battery = null,
            capabilities = caps,
        )
    }

    private fun startReconnectLoop() {
        val backoffs = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            for ((index, delayMs) in backoffs.withIndex()) {
                val attempt = index + 1
                _state.value = SessionState.Reconnecting(attempt, model)
                delay(delayMs)
                val ip = lastIp ?: return@launch
                if (connectInternal(ip, lastPort)) {
                    val activeClient = client ?: continue
                    runCatching {
                        applyConnectedInfo(activeClient.getDeviceInfo())
                    }.onFailure {
                        _state.value = SessionState.Connected(
                            model = model ?: "相机",
                            serial = serial,
                            battery = null,
                            capabilities = _capabilities.value,
                        )
                    }
                    runCatching { loadStorages() }
                    refreshCurrentFolder()
                    return@launch
                }
            }
            Log.w(TAG, "auto-reconnect gave up after ${backoffs.size} attempts")
            _state.value = SessionState.Disconnected
        }
    }

    private suspend fun connectInternal(ip: String, port: Int): Boolean = runCatching {
        val c = createConfiguredClient(network)
        c.connect(ip, port)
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

    private val _folderPath = MutableStateFlow<List<CameraFolder>>(emptyList())
    val folderPath: StateFlow<List<CameraFolder>> = _folderPath.asStateFlow()

    private val _folders = MutableStateFlow<List<CameraFolder>>(emptyList())
    val folders: StateFlow<List<CameraFolder>> = _folders.asStateFlow()

    private val _folderLoading = MutableStateFlow(false)
    val folderLoading: StateFlow<Boolean> = _folderLoading.asStateFlow()

    private val _storages = MutableStateFlow<List<CameraStorage>>(emptyList())
    val storages: StateFlow<List<CameraStorage>> = _storages.asStateFlow()

    private var browseGeneration = 0L

    private fun invalidateBrowse() {
        browseGeneration++
    }

    private val currentParent: Long
        get() = _folderPath.value.lastOrNull()?.handle ?: PtpSelect.ROOT_PARENT

    private val currentStorage: Long
        get() = _folderPath.value.lastOrNull()?.storageId ?: PtpSelect.ALL_STORAGES

    suspend fun refreshCurrentFolder(force: Boolean = false) {
        val c = client ?: return
        while (refreshing) delay(50)
        refreshing = true
        val gen = browseGeneration
        _folderLoading.value = true
        _accessDeniedHint.value = false
        try {
            val storage = currentStorage
            val parent = currentParent
            Log.d(TAG, "list folder: storage=$storage parent=$parent path=${_folderPath.value.joinToString("/") { it.name }}")
            val handles = c.getObjectHandles(storage, PtpSelect.ALL_FORMATS, parent)
            if (gen != browseGeneration) return

            val subFolders = mutableListOf<CameraFolder>()
            val photos = mutableListOf<CameraObject>()
            var deniedCount = 0
            var index = 0
            while (index < handles.size) {
                if (gen != browseGeneration) {
                    Log.d(TAG, "browse position changed during load; discarding remaining ${handles.size - index} objects")
                    return
                }
                val end = minOf(index + BATCH_SIZE, handles.size)
                for (i in index until end) {
                    try {
                        val info = objectInfo(c, handles[i])
                        if (info.isAssociation) {
                            subFolders.add(CameraFolder(handles[i], info.storageId, info.filename, parent))
                        } else {
                            photos.add(CameraObject.fromObjectInfo(handles[i], info))
                        }
                    } catch (e: PtpException) {
                        if (e.responseCode == PtpRc.ACCESS_DENIED) {
                            deniedCount++
                            Log.w(TAG, "getObjectInfo(handle=${handles[i]}) -> AccessDenied")
                        } else throw e
                    }
                }
                index = end
                _folders.value = subFolders.sortedBy { it.name }
                _objects.value = photos.toList()
            }
            if (deniedCount > 0 && photos.isEmpty() && subFolders.isEmpty()) {
                _accessDeniedHint.value = true
            }
            Log.d(TAG, "list folder done: ${subFolders.size} folders, ${photos.size} objects, denied=$deniedCount")
        } catch (e: Exception) {
            Log.e(TAG, "refreshCurrentFolder failed", e)
        } finally {
            if (gen == browseGeneration) {
                _folderLoading.value = false
            }
            refreshing = false
        }
    }

    /** Loads the Nikon "Send to smart device" transfer queue (0x9408). */
    suspend fun loadTransferList() {
        val c = client ?: return
        _transferQueueLoading.value = true
        _transferQueueError.value = null
        try {
            if (_capabilities.value.supportsTransferListLock) {
                runCatching { c.setTransferListLock(true) }
            }
            val handles = try {
                c.getTransferList()
            } finally {
                if (_capabilities.value.supportsTransferListLock) {
                    runCatching { c.setTransferListLock(false) }
                }
            }
            val list = mutableListOf<CameraObject>()
            for (handle in handles) {
                try {
                    val info = objectInfo(c, handle)
                    if (!info.isAssociation) {
                        list.add(CameraObject.fromObjectInfo(handle, info))
                    }
                } catch (e: PtpException) {
                    Log.w(TAG, "transferList objectInfo($handle) failed: ${e.message}")
                }
            }
            _transferQueueObjects.value = list
        } catch (e: PtpException) {
            _transferQueueError.value = if (e.responseCode == PtpRc.OPERATION_NOT_SUPPORTED) {
                "当前机身不支持读取机内传图标记"
            } else {
                "读取相机标记队列失败：${PtpRc.name(e.responseCode)}"
            }
            _transferQueueObjects.value = emptyList()
        } catch (e: Exception) {
            _transferQueueError.value = "读取相机标记队列失败：${e.message ?: "未知错误"}"
        } finally {
            _transferQueueLoading.value = false
        }
    }

    fun enterFolder(folder: CameraFolder) {
        if (_folderPath.value.any { it.handle == folder.handle }) return
        invalidateBrowse()
        _folderPath.value = _folderPath.value + folder
        _folders.value = emptyList()
        _objects.value = emptyList()
        scope.launch { refreshCurrentFolder() }
    }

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
        c: PtpIpClient,
        handle: Long,
    ): ObjectInfo {
        val buf = ByteArrayOutputStream()
        c.transact(PtpOp.GET_OBJECT_INFO, longArrayOf(handle), dataIn = buf)
        return ObjectInfoParser.parse(buf.toByteArray())
    }

    /**
     * Thumbnail with memory + disk cache keyed by `(handle, large)`.
     * When [large] is true and `GetLargeThumb(0x90C4)` is unsupported or fails,
     * transparently falls back to the standard `GetThumb(0x100A)`.
     */
    suspend fun thumbnail(handle: Long, large: Boolean = false): ByteArray? {
        val key = ThumbKey(handle, large)
        synchronized(thumbMemoryCache) {
            thumbMemoryCache[key]?.let { return it }
        }
        val cacheFile = File(cachedThumbCacheDir, "$handle.${if (large) "l" else "t"}.jpg")
        if (cacheFile.exists() && cacheFile.length() > 0) {
            val bytes = cacheFile.readBytes()
            synchronized(thumbMemoryCache) { thumbMemoryCache[key] = bytes }
            return bytes
        }

        val c = client ?: return if (large) thumbnail(handle, large = false) else null

        if (large) {
            val largeBytes = try {
                c.getLargeThumb(handle)
            } catch (e: PtpException) {
                if (e.responseCode == PtpRc.OPERATION_NOT_SUPPORTED) {
                    _capabilities.value = _capabilities.value.copy(supportsLargeThumb = false)
                }
                null
            } catch (_: Exception) {
                null
            }
            if (largeBytes != null && largeBytes.isNotEmpty()) {
                runCatching { FileOutputStream(cacheFile).use { it.write(largeBytes) } }
                pruneThumbCacheIfNeeded()
                synchronized(thumbMemoryCache) { thumbMemoryCache[key] = largeBytes }
                return largeBytes
            }
            return thumbnail(handle, large = false)
        }

        val bytes = try {
            c.getThumb(handle)
        } catch (_: Exception) {
            null
        } ?: return null
        if (bytes.isEmpty()) return null
        runCatching { FileOutputStream(cacheFile).use { it.write(bytes) } }
        pruneThumbCacheIfNeeded()
        synchronized(thumbMemoryCache) { thumbMemoryCache[key] = bytes }
        return bytes
    }

    /**
     * Reads and caches the full media file's EXIF / HEIF / MOV orientation (`1..8`)
     * using only a lightweight 16 KiB header read via `GetPartialObject`.
     */
    suspend fun orientation(handle: Long): Int {
        orientationCache[handle]?.let { return it }
        val orientFile = File(cachedThumbCacheDir, "$handle.orient")
        if (orientFile.exists()) {
            val cached = runCatching { orientFile.readText().trim().toIntOrNull() }.getOrNull()
            if (cached != null && cached in 1..8) {
                orientationCache[handle] = cached
                return cached
            }
        }
        val c = client ?: return 1
        if (!_capabilities.value.supportsPartialObject) return 1

        val knownSize = _objects.value.firstOrNull { it.handle == handle }?.size
            ?: _transferQueueObjects.value.firstOrNull { it.handle == handle }?.size
        val headLen = if (knownSize != null && knownSize > 0L) minOf(HEADER_PEEK_BYTES, knownSize) else HEADER_PEEK_BYTES
        val parsed = runCatching {
            val baos = ByteArrayOutputStream(headLen.toInt())
            c.getPartialObject(handle, 0L, headLen, baos)
            val headBytes = baos.toByteArray()
            var orient = MediaOrientationParser.parseOrientation(headBytes)
            // Support mdat-before-moov MP4/MOV portrait videos by checking trailing moov box when needed
            if (orient == 1 &&
                headBytes.size >= 12 &&
                headBytes[4] == 'f'.code.toByte() &&
                headBytes[5] == 't'.code.toByte() &&
                headBytes[6] == 'y'.code.toByte() &&
                headBytes[7] == 'p'.code.toByte() &&
                knownSize != null &&
                knownSize > 65536L &&
                MediaOrientationParser.parseTrailingMoovOrientation(headBytes) == 1
            ) {
                val tailLen = minOf(65536L, knownSize)
                val tailOffset = knownSize - tailLen
                val tailBuf = ByteArrayOutputStream(tailLen.toInt())
                c.getPartialObject(handle, tailOffset, tailLen, tailBuf)
                val tailOrient = MediaOrientationParser.parseTrailingMoovOrientation(tailBuf.toByteArray())
                if (tailOrient in 2..8) orient = tailOrient
            }
            orient
        }.getOrDefault(1).coerceIn(1, 8)

        orientationCache[handle] = parsed
        runCatching { orientFile.writeText(parsed.toString()) }
        return parsed
    }

    /**
     * Fetches thumbnail bytes paired with fallback EXIF orientation when the camera's
     * embedded thumbnail strips EXIF orientation metadata.
     */
    suspend fun thumbnailWithOrientation(handle: Long, large: Boolean = false): Pair<ByteArray, Int>? {
        val bytes = thumbnail(handle, large) ?: return null
        if (MediaOrientationParser.hasExplicitJpegOrientationTag(bytes)) {
            return bytes to 1
        }
        val orient = orientation(handle)
        return bytes to orient
    }

    private fun pruneThumbCacheIfNeeded() {
        val files = cachedThumbCacheDir.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_THUMB_CACHE_BYTES) return
        val evictionCandidates = files
            .filter { !it.name.endsWith(".orient") }
            .sortedWith(compareBy<File> { !it.name.endsWith(".l.jpg") }.thenBy { it.lastModified() })
        for (f in evictionCandidates) {
            if (total <= MAX_THUMB_CACHE_TARGET_BYTES) break
            val len = f.length()
            if (f.delete()) total -= len
        }
    }

    fun invalidateThumb(handle: Long) {
        synchronized(thumbMemoryCache) {
            thumbMemoryCache.remove(ThumbKey(handle, false))
            thumbMemoryCache.remove(ThumbKey(handle, true))
        }
        orientationCache.remove(handle)
    }

    suspend fun clearThumbCache(): Int = withContext(Dispatchers.IO) {
        synchronized(thumbMemoryCache) { thumbMemoryCache.clear() }
        orientationCache.clear()
        var count = 0
        cachedThumbCacheDir.listFiles()?.forEach { f ->
            if (f.delete()) count++
        }
        dev.nikonsnap.transfer.TransferEngine.historyThumbsDir(appContext).listFiles()?.forEach { f ->
            if (f.delete()) count++
        }
        count
    }

    suspend fun thumbCacheBytes(): Long = withContext(Dispatchers.IO) {
        val thumbBytes = cachedThumbCacheDir.listFiles()?.sumOf { it.length() } ?: 0L
        val historyBytes = dev.nikonsnap.transfer.TransferEngine.historyThumbsDir(appContext).listFiles()?.sumOf { it.length() } ?: 0L
        thumbBytes + historyBytes
    }

    fun disconnect() {
        reconnectJob?.cancel()
        invalidateBrowse()
        lastIp = null
        val c = client
        client = null
        if (c != null) {
            closeJob = scope.launch {
                runCatching { c.close() }
                if (client == null && _state.value !is SessionState.Connecting && _state.value !is SessionState.Discovering) {
                    _state.value = SessionState.Disconnected
                }
            }
        } else {
            _state.value = SessionState.Disconnected
        }
        _objects.value = emptyList()
        _folders.value = emptyList()
        _folderPath.value = emptyList()
        _storages.value = emptyList()
        _transferQueueObjects.value = emptyList()
        _transferQueueError.value = null
        _accessDeniedHint.value = false
        _capabilities.value = CameraCapabilities()
        _battery.value = null
    }

    /** Disconnects any active camera session and awaits socket teardown before switching targets. */
    suspend fun disconnectAndAwait() {
        disconnect()
        closeJob?.join()
    }

    fun shutdown() {
        disconnect()
        scope.cancel()
    }

    companion object {
        private const val TAG = "Nikonsnap"
        private const val BATCH_SIZE = 15
        private const val HEADER_PEEK_BYTES = 16_384L
        private const val MAX_THUMB_CACHE_BYTES = 24L * 1024 * 1024
        private const val MAX_THUMB_CACHE_TARGET_BYTES = 16L * 1024 * 1024
    }
}
