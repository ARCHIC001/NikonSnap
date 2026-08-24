package dev.nikonsnap.transfer

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import dev.nikonsnap.camera.CameraObject
import dev.nikonsnap.camera.CameraSession
import dev.nikonsnap.data.TransferDao
import dev.nikonsnap.data.TransferJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Downloads photos from the camera to the phone: a serial worker drains the
 * queue, streaming each object with 4 MiB GetPartialObject chunks so an
 * interrupted transfer resumes from the exact byte offset after a reconnect.
 * Finished files are published to MediaStore (Pictures/Nikonsnap).
 */
class TransferEngine(
    private val appContext: Context,
    private val dao: TransferDao,
    private val session: CameraSession,
    private val scope: CoroutineScope,
) {

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _activeHandle = MutableStateFlow<Long?>(null)
    val activeHandle: StateFlow<Long?> = _activeHandle.asStateFlow()

    private val running = AtomicBoolean(true)

    // NB: must be declared after every field workerLoop() touches — the scope
    // may run on Dispatchers.Main.immediate and execute workerLoop() during
    // construction, before later-declared fields are initialised.
    private val workerJob: Job = scope.launch { workerLoop() }

    private val stageDir: File
        get() = File(
            appContext.getExternalFilesDir(Environment.DIRECTORY_PICTURES),
            "nikonsnap/staging",
        ).apply { mkdirs() }

    /** Marks interrupted jobs as paused so the worker can resume them. */
    suspend fun recoverInterrupted() {
        withContext(Dispatchers.IO) {
            dao.byStatus(TransferJob.STATUS_DOWNLOADING).forEach {
                dao.updateProgress(it.id, TransferJob.STATUS_PAUSED, it.transferredBytes)
            }
        }
    }

    suspend fun enqueue(obj: CameraObject) {
        if (dao.findActiveByHandle(obj.handle) != null) return
        val id = dao.insert(
            TransferJob(
                handle = obj.handle,
                storageId = obj.storageId,
                filename = obj.filename,
                format = obj.format,
                totalBytes = obj.size,
            )
        )
        kickWorker()
    }

    suspend fun retry(jobId: Long) {
        val job = dao.byStatus(TransferJob.STATUS_FAILED).find { it.id == jobId } ?: return
        dao.updateProgress(jobId, TransferJob.STATUS_QUEUED, job.transferredBytes)
        kickWorker()
    }

    suspend fun cancel(jobId: Long) {
        val job = dao.byStatus(TransferJob.STATUS_DOWNLOADING).find { it.id == jobId }
        dao.delete(jobId)
        if (job != null) {
            // aborting an in-flight transfer: the next loop iteration is fine,
            // the file is removed below by deleteStaleFiles
        }
        deleteStaleFiles()
    }

    private fun kickWorker() {
        if (_busy.value) return
        scope.launch { workerLoop() }
    }

    private suspend fun workerLoop() {
        if (!running.compareAndSet(true, false)) return
        try {
            while (true) {
                val next = dao.byStatus(TransferJob.STATUS_QUEUED).minByOrNull { it.createdAt }
                    ?: dao.byStatus(TransferJob.STATUS_PAUSED).minByOrNull { it.createdAt }
                    ?: break
                _busy.value = true
                _activeHandle.value = next.handle
                process(next)
            }
        } finally {
            _busy.value = false
            _activeHandle.value = null
            running.set(true)
        }
    }

    private suspend fun process(job: TransferJob) {
        val client = session.client ?: run {
            dao.updateProgress(job.id, TransferJob.STATUS_PAUSED, job.transferredBytes)
            return
        }
        dao.updateProgress(job.id, TransferJob.STATUS_DOWNLOADING, job.transferredBytes)
        val target = File(stageDir, job.filename)
        val part = File(stageDir, job.filename + ".part")
        var offset = job.transferredBytes

        try {
            withContext(Dispatchers.IO) {
                // RandomAccessFile: seek to the resume offset and truncate any
                // stray bytes so a re-run after an interrupted transfer writes
                // at exactly the right position.
                val raf = java.io.RandomAccessFile(part, "rw")
                val out: OutputStream = object : OutputStream() {
                    override fun write(b: Int) { raf.write(b) }
                    override fun write(b: ByteArray, off: Int, len: Int) { raf.write(b, off, len) }
                    override fun flush() { raf.fd.sync() }
                }
                try {
                    raf.setLength(offset)
                    raf.seek(offset)
                    while (offset < job.totalBytes) {
                        if (!session.isConnected) {
                            out.flush()
                            throw NotConnectedException()
                        }
                        val remaining = job.totalBytes - offset
                        val chunk = minOf(remaining, CHUNK_SIZE)
                        val before = offset
                        val written = client.getPartialObject(job.handle, offset, chunk, out)
                        offset += written
                        if (written == 0L && offset == before) {
                            // Camera returned no data; avoid a busy loop.
                            throw IOException("no data from camera at offset $offset")
                        }
                        if (offset > before) {
                            dao.updateProgress(job.id, TransferJob.STATUS_DOWNLOADING, offset)
                        }
                    }
                } finally {
                    raf.close()
                }
            }
            if (offset < job.totalBytes) throw IOException("incomplete transfer")

            // Move to final name and publish to MediaStore.
            part.renameTo(target)
            publishToMediaStore(target, job)

            dao.updateProgress(job.id, TransferJob.STATUS_DONE, job.totalBytes)
            // DB update with localPath
            dao.update(job.copy(status = TransferJob.STATUS_DONE, transferredBytes = job.totalBytes, finishedAt = System.currentTimeMillis()))
        } catch (e: NotConnectedException) {
            dao.updateProgress(job.id, TransferJob.STATUS_PAUSED, offset)
            // Wait for the session to come back, then re-enter the loop.
            waitForReconnect()
        } catch (e: Exception) {
            dao.updateProgress(job.id, TransferJob.STATUS_PAUSED, offset)
        }
    }

    private suspend fun waitForReconnect() {
        var waited = 0L
        while (!session.isConnected && waited < 120_000) {
            delay(2_000)
            waited += 2_000
        }
    }

    private fun publishToMediaStore(file: File, job: TransferJob) {
        val isVideo = job.format == 0x300D
        val collection = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, job.filename)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeFor(job.filename))
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Nikonsnap")
            put(MediaStore.MediaColumns.SIZE, file.length())
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val resolver = appContext.contentResolver
        val uri: Uri? = resolver.insert(collection, values)
        if (uri != null) {
            resolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { it.copyTo(out) }
            }
            if (Build.VERSION.SDK_INT >= 29) {
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
        }
        file.delete()
    }

    private fun deleteStaleFiles() {
        stageDir.listFiles()?.forEach { f ->
            if (f.name.endsWith(".part")) f.delete()
        }
    }

    private fun mimeFor(filename: String): String = when (filename.substringAfterLast('.').uppercase()) {
        "JPG", "JPEG" -> "image/jpeg"
        "NEF" -> "image/x-nikon-nef"
        "PNG" -> "image/png"
        "HEIF", "HEIC" -> "image/heif"
        "MOV" -> "video/quicktime"
        "MP4" -> "video/mp4"
        else -> "application/octet-stream"
    }

    class NotConnectedException : Exception("camera disconnected")

    companion object {
        // 1 MiB chunks: smooth progress updates over Wi-Fi without adding
        // meaningful round-trip overhead.
        const val CHUNK_SIZE = 1L * 1024 * 1024
    }
}
