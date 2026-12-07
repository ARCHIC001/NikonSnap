package dev.nikonsnap.ptpip

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * PTP/IP client (ISO 15740 over TCP) for Nikon Wi-Fi cameras.
 *
 * Modeled on the battle-tested implementations in libgphoto2 (ptpip.c) and
 * aero-shutter: two TCP connections to port 15740 (command/data + event),
 * little-endian wire format, serialized transactions, streaming data phases,
 * keep-alive, and explicit disconnect detection.
 */
class PtpIpClient(
    private val friendlyName: String = "NikonSnap",
    private val guid: ByteArray = WMU_INITIATOR_GUID,
) {

    /** Called on the event reader thread for every camera event. Must not block. */
    var onEvent: ((PtpEvent) -> Unit)? = null

    /** Called exactly once per connection when the link is observed dead. */
    var onDisconnected: ((Throwable) -> Unit)? = null

    /** I/O timeout per socket read (no-data timeout), ms. */
    var ioTimeoutMs: Long = 30_000

    /** TCP dial timeout, ms. Matches Nikon WMU (10 s). */
    var dialTimeoutMs: Long = 10_000

    /** App-level keep-alive interval; 0 disables. */
    @Volatile
    var keepAliveIntervalMs: Long = 9_000

    /**
     * Optional hook invoked on every freshly-created socket BEFORE connect —
     * used on Android to bind the socket to the Wi-Fi network
     * ([android.net.Network.bindSocket]) so traffic never falls back to
     * cellular. Returns true when the bind succeeded; a false (or exception)
     * means the socket was discarded and recreated unbound — binding is an
     * optimisation, never a requirement. Runs on the caller's IO thread.
     */
    var socketBinder: ((Socket) -> Boolean)? = null

    @Volatile
    private var cmdSocket: Socket? = null

    @Volatile
    private var evtSocket: Socket? = null

    private val txnLock = Mutex()
    private var nextTxn: Long = 0
    private val disconnectedFired = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    private var scope: CoroutineScope? = null
    private var keepAliveJob: Job? = null
    private var eventThread: Thread? = null

    @Volatile
    private var lastActivityMs: Long = System.currentTimeMillis()

    @Volatile
    var connectionName: String? = null
        private set

    @Volatile
    var connectionNumber: Long = 0
        private set

    val isConnected: Boolean get() = cmdSocket != null

    /**
     * Establishes the PTP/IP session: command connection → init handshake →
     * event connection → init event → OpenSession.
     */
    suspend fun connect(host: String, port: Int = PTPIP_PORT): Unit = withContext(Dispatchers.IO) {
        closed.set(false)
        disconnectedFired.set(false)

        var cmd = Socket()
        try {
            // Bind to the target network BEFORE connect — Android's
            // Network.bindSocket on an already-connected socket corrupts the
            // connection. If binding fails, recreate a clean unbound socket:
            // routing through the default network still works.
            var bound = try { socketBinder?.invoke(cmd) != false } catch (_: Exception) { false }
            if (!bound) {
                try { cmd.close() } catch (_: Exception) {}
                cmd = Socket()
            }
            cmd.connect(InetSocketAddress(host, port), dialTimeoutMs.toInt())
            tuneSocket(cmd)
            cmd.soTimeout = dialTimeoutMs.toInt() // handshake must not hang
            val ack = initCommand(cmd)

            var evt = Socket()
            try {
                bound = try { socketBinder?.invoke(evt) != false } catch (_: Exception) { false }
                if (!bound) {
                    try { evt.close() } catch (_: Exception) {}
                    evt = Socket()
                }
                evt.connect(InetSocketAddress(host, port), dialTimeoutMs.toInt())
                tuneSocket(evt)
                evt.soTimeout = dialTimeoutMs.toInt()
                initEvent(evt, ack.first)
            } catch (e: Exception) {
                try { evt.close() } catch (_: Exception) {}
                throw e
            }

            cmdSocket = cmd
            evtSocket = evt
            connectionName = ack.second
            connectionNumber = ack.first

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            this@PtpIpClient.scope = scope
            startEventThread(evt)
            if (keepAliveIntervalMs > 0) startKeepAlive(scope)

            // Open the PTP session; SessionAlreadyOpen after a reconnect is fine.
            try {
                openSessionInternal(1)
            } catch (e: PtpException) {
                if (e.responseCode != PtpRc.SESSION_ALREADY_OPEN) throw e
            }
        } catch (e: Exception) {
            keepAliveJob?.cancel()
            keepAliveJob = null
            scope?.cancel()
            scope = null
            try { cmd.close() } catch (_: Exception) {}
            cmdSocket = null
            evtSocket?.let { try { it.close() } catch (_: Exception) {} }
            evtSocket = null
            throw e
        }
    }

    private fun initCommand(socket: Socket): Pair<Long, String> {
        val payload = LeWriter().apply {
            bytes(guid)
            utf16LeNul(friendlyName)
            u32(PTPIP_VERSION_1_0)
        }.toByteArray()
        // NB: never close the stream — closing a socket OutputStream closes the socket.
        val out = socket.getOutputStream()
        writeFully(out, PtpIpPacket.encode(PtpIpPacketType.INIT_CMD_REQUEST, payload))
        val packet = PtpIpPacket.readFrom(socket.getInputStream())
        when (packet.type) {
            PtpIpPacketType.INIT_CMD_ACK -> {
                val r = LeReader(packet.payload)
                val connNumber = r.u32()
                r.bytes(16) // camera GUID, not needed
                val (name, _) = decodeUtf16LeNul(packet.payload, r.position())
                return connNumber to name
            }
            PtpIpPacketType.INIT_FAIL -> throw PtpCameraBusyException()
            else -> throw PtpTransportException("unexpected init reply type ${packet.type}")
        }
    }

    private fun initEvent(socket: Socket, connectionNumber: Long) {
        val payload = LeWriter().apply { u32(connectionNumber) }.toByteArray()
        val out = socket.getOutputStream()
        writeFully(out, PtpIpPacket.encode(PtpIpPacketType.INIT_EVENT_REQUEST, payload))
        val packet = PtpIpPacket.readFrom(socket.getInputStream())
        when (packet.type) {
            PtpIpPacketType.INIT_EVENT_ACK -> Unit
            PtpIpPacketType.INIT_FAIL -> throw PtpCameraBusyException()
            else -> throw PtpTransportException("unexpected init event reply type ${packet.type}")
        }
    }

    private fun tuneSocket(socket: Socket) {
        try { socket.tcpNoDelay = true } catch (_: Exception) {}
        try { socket.keepAlive = true } catch (_: Exception) {}
        try { socket.receiveBufferSize = 4 * 1024 * 1024 } catch (_: Exception) {}
    }

    private fun startEventThread(socket: Socket) {
        val thread = Thread {
            try {
                // The event connection is idle by design: the camera only
                // sends packets when something happens. A read timeout here
                // must NEVER be treated as a dead link — that previously made
                // us tear down a healthy session after ~10 s of quiet.
                socket.soTimeout = 0
                val input: InputStream = socket.getInputStream()
                while (!closed.get() && isConnected) {
                    val packet = PtpIpPacket.readFrom(input)
                    lastActivityMs = System.currentTimeMillis()
                    when (packet.type) {
                        PtpIpPacketType.EVENT -> {
                            val event = PtpEvent.parse(packet.payload)
                            onEvent?.invoke(event)
                        }
                        PtpIpPacketType.PROBE_REQUEST -> {
                            // Camera pings us; answer on the same socket (do not close the stream!).
                            try {
                                val out = socket.getOutputStream()
                                writeFully(out, PtpIpPacket.encode(PtpIpPacketType.PROBE_RESPONSE, ByteArray(0)))
                            } catch (_: Exception) {}
                        }
                        else -> Unit // ignore stray packets
                    }
                }
            } catch (e: Exception) {
                if (!closed.get() && disconnectedFired.compareAndSet(false, true)) {
                    onDisconnected?.invoke(e)
                }
            }
        }
        thread.isDaemon = true
        thread.name = "ptpip-events"
        eventThread = thread
        thread.start()
    }

    private fun startKeepAlive(scope: CoroutineScope) {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch {
            while (isActive && isConnected) {
                val interval = keepAliveIntervalMs
                if (interval <= 0) break
                delay(interval)
                val idleFor = System.currentTimeMillis() - lastActivityMs
                if (idleFor >= interval && isConnected) {
                    try {
                        // Cheap round-trip; also detects a dead socket early.
                        getStorageIds()
                    } catch (_: Exception) {
                        // Disconnect is reported through onDisconnected.
                    }
                }
            }
        }
    }

    /** Updates the keep-alive interval live; 0 disables keep-alive. */
    fun updateKeepAliveInterval(intervalMs: Long) {
        keepAliveIntervalMs = intervalMs
        keepAliveJob?.cancel()
        keepAliveJob = null
        val s = scope
        if (intervalMs > 0 && isConnected && s != null) {
            startKeepAlive(s)
        }
    }

    /**
     * Runs one PTP transaction, serialized against all other transactions.
     * All socket I/O happens on Dispatchers.IO — never on the caller's thread
     * (a NetworkOnMainThreadException here previously killed the session the
     * camera had just accepted, which made the camera drop its hotspot).
     *
     * @param dataIn streams the data phase to this sink (null = discard);
     *        PTP datasets for GetObject/GetThumb/etc are delivered chunk by chunk.
     */
    suspend fun transact(
        op: Int,
        params: LongArray = LongArray(0),
        dataOut: ByteArray? = null,
        dataIn: OutputStream? = null,
    ): OperationResponse = withContext(Dispatchers.IO) {
        txnLock.withLock {
            try {
                transactLocked(op, params, dataOut, dataIn)
            } catch (e: PtpException) {
                // Transparent session re-open on idle drops.
                if (op != PtpOp.OPEN_SESSION && e.responseCode == PtpRc.SESSION_NOT_OPEN && isConnected) {
                    try {
                        openSessionInternal(1)
                        return@withLock transactLocked(op, params, dataOut, dataIn)
                    } catch (_: Exception) {
                        throw e
                    }
                }
                throw e
            }
        }
    }

    private suspend fun transactLocked(
        op: Int,
        params: LongArray,
        dataOut: ByteArray?,
        dataIn: OutputStream?,
    ): OperationResponse {
        val socket = cmdSocket ?: throw PtpTransportException("not connected")
        val txnId = ++nextTxn
        touch()

        // Build and send the operation request.
        val payload = LeWriter().apply {
            u32(if (dataOut != null) 2L else 1L) // data phase: 1 = none/in, 2 = out
            u16(op)
            u32(txnId)
            for (p in params) u32(p)
        }.toByteArray()
        val output = socket.getOutputStream()
        try {
            writeFully(output, PtpIpPacket.encode(PtpIpPacketType.CMD_REQUEST, payload))

            if (dataOut != null) {
                val start = LeWriter().apply { u32(txnId); u64(dataOut.size.toLong()) }.toByteArray()
                writeFully(output, PtpIpPacket.encode(PtpIpPacketType.START_DATA, start))
                val chunk = LeWriter().apply { u32(txnId); bytes(dataOut) }.toByteArray()
                writeFully(output, PtpIpPacket.encode(PtpIpPacketType.END_DATA, chunk))
            }
        } catch (e: Exception) {
            dropConnection(e)
            throw e
        }

        val input = socket.getInputStream()
        var expectedData: Long = -1
        while (true) {
            val packet = try {
                readPacketWithTimeout(input)
            } catch (e: Exception) {
                dropConnection(e)
                throw e
            }
            touch()
            when (packet.type) {
                PtpIpPacketType.START_DATA -> {
                    val r = LeReader(packet.payload)
                    r.u32() // txn id
                    expectedData = r.u64()
                }
                PtpIpPacketType.DATA, PtpIpPacketType.END_DATA -> {
                    val r = LeReader(packet.payload)
                    r.u32() // txn id
                    val chunk = packet.payload.copyOfRange(r.position(), packet.payload.size)
                    if (dataIn != null && chunk.isNotEmpty()) {
                        try {
                            dataIn.write(chunk)
                        } catch (e: Exception) {
                            dropConnection(e)
                            throw e
                        }
                    }
                }
                PtpIpPacketType.CMD_RESPONSE -> {
                    val r = LeReader(packet.payload)
                    val code = r.u16()
                    r.u32() // txn id
                    val respParams = ArrayList<Long>(5)
                    while (r.remaining >= 4) respParams.add(r.u32())
                    if (code != PtpRc.OK) throw ptpError(op, code)
                    return OperationResponse(code, respParams.toLongArray())
                }
                PtpIpPacketType.PROBE_REQUEST -> {
                    try {
                        writeFully(output, PtpIpPacket.encode(PtpIpPacketType.PROBE_RESPONSE, ByteArray(0)))
                    } catch (_: Exception) {}
                }
                else -> Unit // ignore stray packets
            }
        }
    }

    private fun readPacketWithTimeout(input: InputStream): PtpIpPacket {
        val socket = cmdSocket ?: throw PtpTransportException("not connected")
        socket.soTimeout = ioTimeoutMs.toInt()
        return PtpIpPacket.readFrom(input)
    }

    private fun touch() {
        lastActivityMs = System.currentTimeMillis()
    }

    private suspend fun openSessionInternal(sessionId: Long) {
        transactLocked(PtpOp.OPEN_SESSION, longArrayOf(sessionId), null, null)
    }

    /** Marks the connection dead and fires the disconnect callback once. */
    private fun dropConnection(cause: Throwable) {
        cmdSocket?.let {
            try { it.close() } catch (_: Exception) {}
        }
        evtSocket?.let {
            try { it.close() } catch (_: Exception) {}
        }
        cmdSocket = null
        evtSocket = null
        if (disconnectedFired.compareAndSet(false, true)) {
            onDisconnected?.invoke(cause)
        }
    }

    /** Graceful close: best-effort CloseSession then close both sockets. */
    suspend fun close() = withContext(Dispatchers.IO) {
        if (closed.compareAndSet(false, true)) {
            try {
                if (cmdSocket != null) {
                    try {
                        txnLock.withLock {
                            val socket = cmdSocket
                            if (socket != null) {
                                val payload = LeWriter().apply {
                                    u32(1); u16(PtpOp.CLOSE_SESSION); u32(++nextTxn)
                                }.toByteArray()
                                try {
                                    writeFully(socket.getOutputStream(), PtpIpPacket.encode(PtpIpPacketType.CMD_REQUEST, payload))
                                    socket.soTimeout = 2_000
                                    PtpIpPacket.readFrom(socket.getInputStream())
                                } catch (_: Exception) {}
                            }
                        }
                    } catch (_: Exception) {}
                }
            } finally {
                cmdSocket?.let { try { it.close() } catch (_: Exception) {} }
                evtSocket?.let { try { it.close() } catch (_: Exception) {} }
                cmdSocket = null
                evtSocket = null
                keepAliveJob?.cancel()
                scope?.cancel()
                scope = null
                eventThread?.let { t ->
                    try { t.join(1000) } catch (_: Exception) {}
                }
                eventThread = null
            }
        }
    }

    /** Hard abort (used to cancel an in-flight transfer). */
    fun abort() {
        cmdSocket?.let { try { it.close() } catch (_: Exception) {} }
        evtSocket?.let { try { it.close() } catch (_: Exception) {} }
        cmdSocket = null
        evtSocket = null
    }

    // ------------------------------------------------------------------
    // Typed operations
    // ------------------------------------------------------------------

    suspend fun getDeviceInfo(): DeviceInfo {
        val buf = ByteArrayOutputStream()
        transact(PtpOp.GET_DEVICE_INFO, dataIn = buf)
        return DeviceInfoParser.parse(buf.toByteArray())
    }

    suspend fun getStorageIds(): LongArray {
        val buf = ByteArrayOutputStream()
        transact(PtpOp.GET_STORAGE_IDS, dataIn = buf)
        return LeReader(buf.toByteArray()).u32Array()
    }

    suspend fun getStorageInfo(storageId: Long): StorageInfo {
        val buf = ByteArrayOutputStream()
        transact(PtpOp.GET_STORAGE_INFO, longArrayOf(storageId), dataIn = buf)
        return StorageInfoParser.parse(buf.toByteArray())
    }

    suspend fun getObjectHandles(
        storageId: Long = PtpSelect.ALL_STORAGES,
        format: Long = PtpSelect.ALL_FORMATS,
        parent: Long = PtpSelect.ROOT_PARENT,
    ): LongArray {
        val buf = ByteArrayOutputStream()
        transact(PtpOp.GET_OBJECT_HANDLES, longArrayOf(storageId, format, parent), dataIn = buf)
        return LeReader(buf.toByteArray()).u32Array()
    }

    suspend fun getObjectInfo(handle: Long): ObjectInfo {
        val buf = ByteArrayOutputStream()
        transact(PtpOp.GET_OBJECT_INFO, longArrayOf(handle), dataIn = buf)
        return ObjectInfoParser.parse(buf.toByteArray())
    }

    suspend fun getThumb(handle: Long): ByteArray {
        val buf = ByteArrayOutputStream()
        transact(PtpOp.GET_THUMB, longArrayOf(handle), dataIn = buf)
        return buf.toByteArray()
    }

    /** Nikon vendor 0x90C4: larger (~640 px) JPEG preview; may be unsupported. */
    suspend fun getLargeThumb(handle: Long): ByteArray {
        val buf = ByteArrayOutputStream()
        transact(PtpOp.NIKON_GET_LARGE_THUMB, longArrayOf(handle), dataIn = buf)
        return buf.toByteArray()
    }

    /** Streams the full object to [dataIn]. */
    suspend fun getObject(handle: Long, dataIn: OutputStream) {
        transact(PtpOp.GET_OBJECT, longArrayOf(handle), dataIn = dataIn)
    }

    /** Streams up to [maxBytes] starting at [offset]; returns bytes written. */
    suspend fun getPartialObject(handle: Long, offset: Long, maxBytes: Long, dataIn: OutputStream): Long {
        var written = 0L
        val counting = object : OutputStream() {
            override fun write(b: Int) {
                dataIn.write(b); written++
            }
            override fun write(b: ByteArray, off: Int, len: Int) {
                dataIn.write(b, off, len); written += len
            }
        }
        val resp = transact(PtpOp.GET_PARTIAL_OBJECT, longArrayOf(handle, offset, maxBytes), dataIn = counting)
        return if (resp.params.isNotEmpty()) resp.params[0] else written
    }

    /** Nikon vendor 0x9407: locks (true = 3) or unlocks (false = 0) the
     *  camera's "Send to smart device" queue while reading it. */
    suspend fun setTransferListLock(locked: Boolean) {
        transact(PtpOp.NIKON_SET_TRANSFER_LIST_LOCK, longArrayOf(if (locked) 3L else 0L))
    }

    /** Nikon vendor 0x9408: handles the user marked for "Send to smart device". */
    suspend fun getTransferList(): LongArray {
        val buf = ByteArrayOutputStream()
        transact(PtpOp.NIKON_GET_TRANSFER_LIST, dataIn = buf)
        return if (buf.size() == 0) LongArray(0) else LeReader(buf.toByteArray()).u32Array()
    }

    suspend fun getBatteryLevel(): Int? = try {
        val buf = ByteArrayOutputStream()
        transact(PtpOp.GET_DEVICE_PROP_VALUE, longArrayOf(PtpDeviceProp.BATTERY_LEVEL.toLong()), dataIn = buf)
        val b = buf.toByteArray()
        if (b.isEmpty()) null else b[0].toInt() and 0xFF
    } catch (e: Exception) {
        null
    }
}

data class OperationResponse(val code: Int, val params: LongArray)
