package dev.nikonsnap.ptpip

import dev.nikonsnap.mockcamera.MockCameraServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * End-to-end integration tests: real [PtpIpClient] against [MockCameraServer]
 * over loopback TCP — full handshake, transactions, data phases, events,
 * fault injection and disconnect detection.
 */
class PtpIpClientIntegrationTest {

    private lateinit var server: MockCameraServer
    private val client = PtpIpClient(friendlyName = "TestHost").apply { keepAliveIntervalMs = 0 }

    @Before
    fun setUp() {
        server = MockCameraServer()
        server.start()
    }

    @After
    fun tearDown() = runBlocking {
        client.close()
        server.stop()
    }

    @Test
    fun `connect handshake and device info`() = runBlocking {
        client.connect("127.0.0.1", server.port)
        assertTrue(client.isConnected)
        assertEquals("NIKON Z 8", client.connectionName)

        val info = client.getDeviceInfo()
        assertEquals("NIKON Z 8", info.model)
        assertEquals("NIKON CORPORATION", info.manufacturer)
        assertEquals("8000123", info.serialNumber)
        assertTrue(info.supports(PtpOp.GET_OBJECT))
    }

    @Test
    fun `list storages and objects`() = runBlocking {
        client.connect("127.0.0.1", server.port)
        val storages = client.getStorageIds()
        assertArrayEquals(longArrayOf(0x00010001L), storages)

        val handles = client.getObjectHandles()
        assertTrue(handles.size >= 3)

        val info = client.getObjectInfo(handles[0])
        assertEquals("DSC_0001.JPG", info.filename)
        assertEquals(PtpObjectFormat.EXIF_JPEG, info.objectFormat)
        assertEquals(256 * 1024L, info.objectCompressedSize)
    }

    @Test
    fun `download object bytes match`() = runBlocking {
        client.connect("127.0.0.1", server.port)
        val handles = client.getObjectHandles()
        val target = server.objectByHandle(handles[2])!!
        val buf = ByteArrayOutputStream()
        client.getObject(handles[2], buf)
        assertArrayEquals(target.data, buf.toByteArray())
    }

    @Test
    fun `partial object resumes from offset`() = runBlocking {
        client.connect("127.0.0.1", server.port)
        val handles = client.getObjectHandles()
        val target = server.objectByHandle(handles[2])!!
        val buf = ByteArrayOutputStream()
        val written = client.getPartialObject(handles[2], 1_000_000, 64 * 1024, buf)
        assertEquals(64 * 1024L, written)
        assertArrayEquals(target.data.copyOfRange(1_000_000, 1_000_000 + 64 * 1024), buf.toByteArray())
    }

    @Test
    fun `thumb and large thumb`() = runBlocking {
        client.connect("127.0.0.1", server.port)
        val handles = client.getObjectHandles()
        val thumb = client.getThumb(handles[0])
        assertEquals(8 * 1024, thumb.size)
        val large = client.getLargeThumb(handles[0])
        assertEquals(64 * 1024, large.size)
    }

    @Test
    fun `battery level`() = runBlocking {
        client.connect("127.0.0.1", server.port)
        assertEquals(78, client.getBatteryLevel())
    }

    @Test
    fun `events are delivered on event connection`() = runBlocking {
        client.connect("127.0.0.1", server.port)
        val event = CompletableDeferred<PtpEvent>()
        client.onEvent = { event.complete(it) }

        val newHandle = server.addObject(
            MockCameraServer.PtpObjectFormatJpeg, "DSC_9999.JPG", ByteArray(1024)
        )
        server.pushEvent(MockCameraServer.PtpEventObjectAdded, newHandle)

        val received = withTimeout(5000) { event.await() }
        assertEquals(PtpEventCode.OBJECT_ADDED, received.code)
        assertEquals(newHandle, received.params[0])
    }

    @Test
    fun `access denied surfaces as ptp exception`() = runBlocking {
        server.accessLocked = true
        client.connect("127.0.0.1", server.port)
        val handles = client.getObjectHandles()
        val e = try {
            client.getObjectInfo(handles[0])
            null
        } catch (e: PtpException) {
            e
        }
        assertNotNull(e)
        assertEquals(PtpRc.ACCESS_DENIED, e!!.responseCode)
    }

    @Test
    fun `session not open is transparently recovered`() = runBlocking {
        client.connect("127.0.0.1", server.port)
        // Next GetObjectHandles answers SessionNotOpen once; client must
        // reopen the session and retry successfully.
        server.failOpOnceWith = PtpOp.GET_OBJECT_HANDLES to PtpRc.SESSION_NOT_OPEN
        val handles = client.getObjectHandles()
        assertTrue(handles.isNotEmpty())
    }

    @Test
    fun `server drop fires disconnect callback`() = runBlocking {
        client.connect("127.0.0.1", server.port)
        val disconnected = CompletableDeferred<Throwable>()
        client.onDisconnected = { disconnected.complete(it) }

        server.dropConnectionOnNextOp = PtpOp.GET_OBJECT_HANDLES
        try {
            client.getObjectHandles()
        } catch (_: Exception) {
        }
        val cause = withTimeout(5000) { disconnected.await() }
        assertNotNull(cause)
    }

    @Test
    fun `busy camera fails handshake with clear error`() = runBlocking {
        // Hold the camera's single client slot with a real client…
        val holder = PtpIpClient().apply { keepAliveIntervalMs = 0 }
        holder.connect("127.0.0.1", server.port)
        // …then a second client must be rejected with Init_Fail.
        val e = try {
            PtpIpClient().apply { dialTimeoutMs = 3_000 }.connect("127.0.0.1", server.port)
            null
        } catch (e: Exception) {
            e
        }
        assertTrue("expected busy rejection, got $e", e is PtpCameraBusyException)
        holder.close()
    }

    @Test
    fun `transfer list reports marked objects`() = runBlocking {
        client.connect("127.0.0.1", server.port)
        val handles = client.getObjectHandles()
        server.markForTransfer(handles[1])
        client.setTransferListLock(true)
        val list = client.getTransferList()
        client.setTransferListLock(false)
        assertArrayEquals(longArrayOf(handles[1]), list)
        server.unmarkForTransfer(handles[1])
        assertTrue(client.getTransferList().isEmpty())
    }

    @Test
    fun `large thumb operation not supported throws ptp exception`() = runBlocking {
        client.connect("127.0.0.1", server.port)
        val handles = client.getObjectHandles()
        server.failOpOnceWith = PtpOp.NIKON_GET_LARGE_THUMB to PtpRc.OPERATION_NOT_SUPPORTED
        val e = try {
            client.getLargeThumb(handles[0])
            null
        } catch (ex: PtpException) {
            ex
        }
        assertNotNull(e)
        assertEquals(PtpRc.OPERATION_NOT_SUPPORTED, e!!.responseCode)
        // Standard thumb still works right after
        assertEquals(8 * 1024, client.getThumb(handles[0]).size)
    }

    @Test
    fun `keep-alive interval can be updated live`() = runBlocking {
        client.connect("127.0.0.1", server.port)
        client.updateKeepAliveInterval(100)
        kotlinx.coroutines.delay(250)
        assertTrue(client.isConnected)
        client.updateKeepAliveInterval(0)
        assertTrue(client.isConnected)
    }

    @Test
    fun `concurrent transactions stay serialized`() = runBlocking {
        client.connect("127.0.0.1", server.port)
        server.chunkDelayMs = 1
        server.chunkSize = 64 * 1024
        val handles = client.getObjectHandles()

        val results = (0 until 4).map { i ->
            async {
                val buf = ByteArrayOutputStream()
                client.getObject(handles[i % handles.size], buf)
                buf.size()
            }
        }.map { it.await() }

        assertEquals(4, results.size)
        results.forEach { assertTrue(it > 0) }
    }

    @Test
    fun `repeated connect close cycles are stable`() = runBlocking {
        repeat(3) {
            val c = PtpIpClient().apply { keepAliveIntervalMs = 0 }
            c.connect("127.0.0.1", server.port)
            assertTrue(c.getObjectHandles().isNotEmpty())
            c.close()
        }
    }
}
