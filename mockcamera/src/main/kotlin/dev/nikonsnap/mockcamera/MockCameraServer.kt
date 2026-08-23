package dev.nikonsnap.mockcamera

import dev.nikonsnap.ptpip.LeReader
import dev.nikonsnap.ptpip.LeWriter
import dev.nikonsnap.ptpip.PtpIpPacket
import dev.nikonsnap.ptpip.PtpIpPacketType
import dev.nikonsnap.ptpip.PtpOp
import dev.nikonsnap.ptpip.PtpRc
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * A scriptable PTP/IP responder that emulates a Nikon Wi-Fi camera
 * (default identity "NIKON Z 8"). Used by integration tests to exercise the
 * real [dev.nikonsnap.ptpip.PtpIpClient] without hardware, and for
 * fault-injection (denials, drops, delays, events).
 */
class MockCameraServer(
    val model: String = "NIKON Z 8",
    val manufacturer: String = "NIKON CORPORATION",
    val serial: String = "8000123",
    var accessLocked: Boolean = false,
) {

    /** An object stored on the "memory card". */
    data class MockObject(
        val handle: Long,
        val format: Int,
        val filename: String,
        val data: ByteArray,
        val captureDate: String = "2026:08:01 10:00:00",
        val width: Long = 8256,
        val height: Long = 5504,
    )

    private val objects = CopyOnWriteArrayList<MockObject>()
    private val transferList = CopyOnWriteArrayList<Long>()
    private val nextHandle = AtomicLong(1)

    private val serverSocket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val running = AtomicBoolean(true)

    @Volatile
    var failOpOnceWith: Pair<Int, Int>? = null // (op, response code) → fail next call

    @Volatile
    var dropConnectionOnNextOp: Int? = null // op code → drop both sockets when seen

    @Volatile
    var chunkDelayMs: Long = 0 // artificial delay per data chunk

    @Volatile
    var chunkSize: Int = 64 * 1024

    /** When false (default), the second TCP client is rejected with INIT_FAIL,
     *  mirroring Nikon's single-client behaviour. */
    @Volatile
    var allowMultipleClients: Boolean = false

    private var cmdSocket: Socket? = null
    private var evtSocket: Socket? = null
    private val cmdLock = Object()

    /** Event connections (INIT_EVENT_REQUEST) waiting for their session. */
    private val evtQueue = java.util.concurrent.LinkedBlockingQueue<Socket>()

    val port: Int get() = serverSocket.localPort

    init {
        addObject(PtpObjectFormatJpeg, "DSC_0001.JPG", ByteArray(256 * 1024) { (it % 251).toByte() })
        addObject(PtpObjectFormatJpeg, "DSC_0002.JPG", ByteArray(512 * 1024) { (it % 249).toByte() })
        addObject(PtpObjectFormatNef, "DSC_0003.NEF", ByteArray(3 * 1024 * 1024) { (it % 247).toByte() })
    }

    companion object {
        const val PtpObjectFormatJpeg = 0x3801
        const val PtpObjectFormatNef = 0xB101
        const val PtpObjectFormatMov = 0x300D
        const val PtpObjectFormatAssociation = 0x3001
        const val PtpEventObjectAdded = 0x4002
        const val PtpEventObjectRemoved = 0x4003
    }

    fun addObject(format: Int, filename: String, data: ByteArray, captureDate: String = "2026:08:01 10:00:00"): Long {
        val handle = nextHandle.getAndIncrement()
        objects.add(MockObject(handle, format, filename, data, captureDate))
        return handle
    }

    fun markForTransfer(handle: Long) { transferList.addIfAbsent(handle) }
    fun unmarkForTransfer(handle: Long) { transferList.remove(handle) }
    fun transferListSnapshot(): List<Long> = transferList.toList()

    fun objectByHandle(handle: Long): MockObject? = objects.find { it.handle == handle }

    /** Pushes a PTP event to a connected client. */
    fun pushEvent(code: Int, vararg params: Long) {
        val evt = evtSocket ?: return
        synchronized(evt) {
            try {
                val payload = LeWriter().apply {
                    u16(code)
                    u32(0) // transaction id
                    for (p in params) u32(p)
                }.toByteArray()
                evt.getOutputStream().write(PtpIpPacket.encode(PtpIpPacketType.EVENT, payload))
                evt.getOutputStream().flush()
            } catch (_: Exception) {}
        }
    }

    /** Starts accepting connections. */
    fun start() {
        Thread({ acceptLoop() }, "mockcamera-accept").apply { isDaemon = true; start() }
    }

    /**
     * Accept loop stays free at all times. Each connection is inspected on its
     * own thread: an INIT_CMD_REQUEST starts a session (rejected with
     * INIT_FAIL when the single slot is taken, mirroring Nikon), and the
     * matching INIT_EVENT_REQUEST is paired via a queue.
     */
    private fun acceptLoop() {
        while (running.get()) {
            val client = try { serverSocket.accept() } catch (e: Exception) { break }
            Thread({ handleNewConnection(client) }, "mockcamera-conn").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handleNewConnection(client: Socket) {
        client.soTimeout = 10_000
        val first = try {
            PtpIpPacket.readFrom(client.getInputStream())
        } catch (e: Exception) {
            try { client.close() } catch (_: Exception) {}
            return
        }
        when (first.type) {
            PtpIpPacketType.INIT_CMD_REQUEST -> {
                val taken = synchronized(cmdLock) { cmdSocket != null } && !allowMultipleClients
                if (taken) {
                    replyInitFail(client)
                    return
                }
                synchronized(cmdLock) { cmdSocket = client }
                val r = LeReader(first.payload)
                r.bytes(16) // client GUID
                val ack = LeWriter().apply {
                    u32(1) // connection number
                    bytes(ByteArray(16)) // camera GUID
                    utf16LeNul(model)
                    u32(0x00010000)
                }.toByteArray()
                val ackOut = client.getOutputStream()
                ackOut.write(PtpIpPacket.encode(PtpIpPacketType.INIT_CMD_ACK, ack))
                ackOut.flush()

                // Wait for the event connection carrying our connection number.
                val evt = try {
                    evtQueue.poll(10, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    null
                }
                if (evt == null) {
                    synchronized(cmdLock) {
                        if (cmdSocket === client) cmdSocket = null
                    }
                    try { client.close() } catch (_: Exception) {}
                    return
                }
                if (allowMultipleClients) {
                    Thread({ serveSession(client, evt) }, "mockcamera-session").apply {
                        isDaemon = true
                        start()
                    }
                    return
                }
                serveSession(client, evt)
            }
            PtpIpPacketType.INIT_EVENT_REQUEST -> {
                evtQueue.offer(client)
            }
            else -> {
                try { client.close() } catch (_: Exception) {}
            }
        }
    }

    private fun serveSession(cmd: Socket, evt: Socket) {
        try {
            synchronized(cmdLock) { evtSocket = evt }
            val evtOut = evt.getOutputStream()
            evtOut.write(PtpIpPacket.encode(PtpIpPacketType.INIT_EVENT_ACK, ByteArray(0)))
            evtOut.flush()
            commandLoop(cmd, evt)
        } catch (e: Exception) {
            // client vanished
        } finally {
            synchronized(cmdLock) {
                if (cmdSocket === cmd) cmdSocket = null
                if (evtSocket === evt) evtSocket = null
            }
            try { cmd.close() } catch (_: Exception) {}
            try { evt.close() } catch (_: Exception) {}
        }
    }

    private fun replyInitFail(client: Socket) {
        try {
            val failOut = client.getOutputStream()
            failOut.write(PtpIpPacket.encode(PtpIpPacketType.INIT_FAIL, LeWriter().apply { u32(1) }.toByteArray()))
            failOut.flush()
        } catch (_: Exception) {}
        try { client.close() } catch (_: Exception) {}
    }

    private fun commandLoop(cmd: Socket, evt: Socket) {
        try {
            val input = cmd.getInputStream()
            while (running.get()) {
                val packet = try {
                    PtpIpPacket.readFrom(input)
                } catch (e: EOFException) { break } catch (e: SocketException) { break }
                val fail = failOpOnceWith
                when (packet.type) {
                    PtpIpPacketType.CMD_REQUEST -> {
                        val r = LeReader(packet.payload)
                        r.u32() // data phase
                        val op = r.u16()
                        val txn = r.u32()
                        val params = ArrayList<Long>(5)
                        while (r.remaining >= 4) params.add(r.u32())

                        if (fail != null && fail.first == op) {
                            failOpOnceWith = null
                            sendResponse(cmd, txn, fail.second)
                            continue
                        }
                        if (dropConnectionOnNextOp == op) {
                            dropConnectionOnNextOp = null
                            try { cmd.close() } catch (_: Exception) {}
                            try { evt.close() } catch (_: Exception) {}
                            return
                        }
                        handleOp(cmd, op, txn, params)
                    }
                    PtpIpPacketType.PROBE_REQUEST -> {
                        try {
                            val pongOut = cmd.getOutputStream()
                                pongOut.write(PtpIpPacket.encode(PtpIpPacketType.PROBE_RESPONSE, ByteArray(0)))
                                pongOut.flush()
                        } catch (_: Exception) {}
                    }
                    else -> Unit
                }
            }
        } finally {
            try { evt.close() } catch (_: Exception) {}
        }
    }

    private fun handleOp(cmd: Socket, op: Int, txn: Long, params: List<Long>) {
        when (op) {
            PtpOp.OPEN_SESSION -> sendResponse(cmd, txn, PtpRc.OK, params.getOrElse(0) { 1L })
            PtpOp.CLOSE_SESSION -> sendResponse(cmd, txn, PtpRc.OK)
            PtpOp.GET_DEVICE_INFO -> sendData(cmd, txn, deviceInfoPayload())
            PtpOp.GET_STORAGE_IDS -> sendData(cmd, txn, LeWriter().apply { u32(1); u32(0x00010001) }.toByteArray())
            PtpOp.GET_STORAGE_INFO -> sendData(cmd, txn, storageInfoPayload())
            PtpOp.GET_OBJECT_HANDLES -> {
                val handles = objects.map { it.handle }.toLongArray()
                val payload = LeWriter().apply {
                    u32(handles.size.toLong())
                    for (h in handles) u32(h)
                }.toByteArray()
                sendData(cmd, txn, payload)
            }
            PtpOp.GET_OBJECT_INFO -> {
                val handle = params.getOrElse(0) { -1L }
                val obj = objectByHandle(handle)
                if (obj == null) { sendResponse(cmd, txn, PtpRc.INVALID_OBJECT_HANDLE); return }
                if (accessLocked) { sendResponse(cmd, txn, PtpRc.ACCESS_DENIED); return }
                sendData(cmd, txn, objectInfoPayload(obj))
            }
            PtpOp.GET_THUMB -> {
                val handle = params.getOrElse(0) { -1L }
                val obj = objectByHandle(handle)
                if (obj == null) { sendResponse(cmd, txn, PtpRc.INVALID_OBJECT_HANDLE); return }
                if (accessLocked) { sendResponse(cmd, txn, PtpRc.ACCESS_DENIED); return }
                sendData(cmd, txn, ByteArray(8 * 1024) { (it % 200).toByte() })
            }
            PtpOp.NIKON_GET_LARGE_THUMB -> {
                val handle = params.getOrElse(0) { -1L }
                if (objectByHandle(handle) == null) { sendResponse(cmd, txn, PtpRc.INVALID_OBJECT_HANDLE); return }
                if (accessLocked) { sendResponse(cmd, txn, PtpRc.ACCESS_DENIED); return }
                sendData(cmd, txn, ByteArray(64 * 1024) { (it % 201).toByte() })
            }
            PtpOp.GET_OBJECT -> {
                val handle = params.getOrElse(0) { -1L }
                val obj = objectByHandle(handle)
                if (obj == null) { sendResponse(cmd, txn, PtpRc.INVALID_OBJECT_HANDLE); return }
                if (accessLocked) { sendResponse(cmd, txn, PtpRc.ACCESS_DENIED); return }
                sendData(cmd, txn, obj.data)
            }
            PtpOp.GET_PARTIAL_OBJECT -> {
                val handle = params.getOrElse(0) { -1L }
                val offset = params.getOrElse(1) { 0L }
                val maxBytes = params.getOrElse(2) { 0L }
                val obj = objectByHandle(handle)
                if (obj == null) { sendResponse(cmd, txn, PtpRc.INVALID_OBJECT_HANDLE); return }
                if (accessLocked) { sendResponse(cmd, txn, PtpRc.ACCESS_DENIED); return }
                val end = minOf(offset + maxBytes, obj.data.size.toLong())
                if (offset >= end) { sendData(cmd, txn, ByteArray(0)); return }
                val chunk = obj.data.copyOfRange(offset.toInt(), end.toInt())
                sendData(cmd, txn, chunk)
            }
            PtpOp.GET_DEVICE_PROP_VALUE -> {
                // BatteryLevel 0x5001 → 78%
                if (params.getOrElse(0) { 0L } == 0x5001L) {
                    sendData(cmd, txn, byteArrayOf(78))
                } else {
                    sendResponse(cmd, txn, PtpRc.DEVICE_PROP_NOT_SUPPORTED)
                }
            }
            PtpOp.NIKON_GET_TRANSFER_LIST -> {
                val payload = LeWriter().apply {
                    u32(transferList.size.toLong())
                    for (h in transferList) u32(h)
                }.toByteArray()
                sendData(cmd, txn, payload)
            }
            PtpOp.NIKON_SET_TRANSFER_LIST_LOCK -> sendResponse(cmd, txn, PtpRc.OK)
            PtpOp.NIKON_ADVANCED_TRANSFER -> sendResponse(cmd, txn, PtpRc.OK)
            else -> sendResponse(cmd, txn, PtpRc.OPERATION_NOT_SUPPORTED)
        }
    }

    private fun sendResponse(cmd: Socket, txn: Long, code: Int, vararg params: Long) {
        synchronized(cmd) {
            val payload = LeWriter().apply {
                u16(code)
                u32(txn)
                for (p in params) u32(p)
            }.toByteArray()
            cmd.getOutputStream().write(PtpIpPacket.encode(PtpIpPacketType.CMD_RESPONSE, payload))
            cmd.getOutputStream().flush()
        }
    }

    private fun sendData(cmd: Socket, txn: Long, data: ByteArray) {
        synchronized(cmd) {
            val out = cmd.getOutputStream()
            val start = LeWriter().apply { u32(txn); u64(data.size.toLong()) }.toByteArray()
            out.write(PtpIpPacket.encode(PtpIpPacketType.START_DATA, start))
            var off = 0
            while (off < data.size) {
                if (chunkDelayMs > 0) { try { Thread.sleep(chunkDelayMs) } catch (_: Exception) {} }
                val len = minOf(chunkSize, data.size - off)
                val isLast = off + len >= data.size
                val chunk = LeWriter().apply { u32(txn); bytes(data.copyOfRange(off, off + len)) }.toByteArray()
                out.write(PtpIpPacket.encode(if (isLast) PtpIpPacketType.END_DATA else PtpIpPacketType.DATA, chunk))
                off += len
            }
            if (data.isEmpty()) {
                val chunk = LeWriter().apply { u32(txn) }.toByteArray()
                out.write(PtpIpPacket.encode(PtpIpPacketType.END_DATA, chunk))
            }
            out.flush()
        }
        sendResponse(cmd, txn, PtpRc.OK)
    }

    private fun deviceInfoPayload(): ByteArray = LeWriter().apply {
        u16(100) // standard version
        u32(0) // vendor extension id
        u16(100)
        ptpString("microsoft.com: 1.0;")
        u16(0) // functional mode
        u16Array(intArrayOf(
            PtpOp.GET_DEVICE_INFO, PtpOp.OPEN_SESSION, PtpOp.CLOSE_SESSION,
            PtpOp.GET_STORAGE_IDS, PtpOp.GET_STORAGE_INFO, PtpOp.GET_OBJECT_HANDLES,
            PtpOp.GET_OBJECT_INFO, PtpOp.GET_OBJECT, PtpOp.GET_THUMB,
            PtpOp.GET_PARTIAL_OBJECT, PtpOp.GET_DEVICE_PROP_VALUE,
            PtpOp.NIKON_GET_LARGE_THUMB, PtpOp.NIKON_GET_TRANSFER_LIST,
            PtpOp.NIKON_SET_TRANSFER_LIST_LOCK, PtpOp.NIKON_ADVANCED_TRANSFER,
        ))
        u16Array(intArrayOf(PtpEventObjectAdded, PtpEventObjectRemoved))
        u16Array(intArrayOf(0x5001)) // battery
        u16Array(intArrayOf(0x3801, 0xB101)) // capture formats
        u16Array(intArrayOf(0x3801, 0xB101, 0x300D)) // image formats
        ptpString(manufacturer)
        ptpString(model)
        ptpString("1.01")
        ptpString(serial)
    }.toByteArray()

    private fun storageInfoPayload(): ByteArray = LeWriter().apply {
        u16(3) // fixed ROM
        u16(2) // generic hierarchical
        u16(0) // read-write
        u64(128L * 1024 * 1024 * 1024)
        u64(64L * 1024 * 1024 * 1024)
        u32(9999)
        ptpString("XD:  ")
        ptpString("NIKON Z 8")
    }.toByteArray()

    private fun objectInfoPayload(obj: MockObject): ByteArray = LeWriter().apply {
        u32(0x00010001) // storage id
        u16(obj.format)
        u16(0) // protection
        u32(obj.data.size.toLong())
        u16(0x3801) // thumb format
        u32(8 * 1024) // thumb size
        u32(160)
        u32(120)
        u32(obj.width)
        u32(obj.height)
        u32(24)
        u32(0xFFFFFFFFL) // parent
        u16(0)
        u32(0)
        u32(0)
        ptpString(obj.filename)
        ptpString(obj.captureDate)
        ptpString(obj.captureDate)
        ptpString("")
    }.toByteArray()

    fun stop() {
        running.set(false)
        try { serverSocket.close() } catch (_: Exception) {}
        cmdSocket?.let { try { it.close() } catch (_: Exception) {} }
        evtSocket?.let { try { it.close() } catch (_: Exception) {} }
    }
}
