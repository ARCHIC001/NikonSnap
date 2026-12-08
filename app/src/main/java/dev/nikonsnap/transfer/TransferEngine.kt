package dev.nikonsnap.transfer

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import dev.nikonsnap.camera.CameraObject
import dev.nikonsnap.camera.CameraSession
import dev.nikonsnap.camera.SessionState
import dev.nikonsnap.data.LutRepository
import dev.nikonsnap.data.TransferDao
import dev.nikonsnap.data.TransferJob
import dev.nikonsnap.ptpip.PtpException
import dev.nikonsnap.ptpip.PtpRc
import dev.nikonsnap.ptpip.PtpTransportException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.SocketException
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

data class TransferStats(
    val activeJobId: Long,
    val handle: Long,
    val activeJobBytes: Long,
    val bytesPerSec: Double,
    val etaSeconds: Long?,
    val queueRemainingBytes: Long,
    val batchDoneBytes: Long = 0L,
    val batchTotalBytes: Long = 0L,
    val processingLabel: String? = null,
    val processingProgress: Int? = null,
)

/**
 * Downloads photos from the camera to the phone: a serial worker drains the
 * queue, streaming each object with 4 MiB GetPartialObject chunks (falling back
 * to GetObject when unsupported) so an interrupted transfer resumes from the
 * exact byte offset after a reconnect. Finished files are published to
 * MediaStore (Pictures/Nikonsnap).
 */
class TransferEngine(
    private val appContext: Context,
    private val dao: TransferDao,
    private val session: CameraSession,
    private val scope: CoroutineScope,
    private val lutRepository: LutRepository = LutRepository(appContext),
) {
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _activeHandle = MutableStateFlow<Long?>(null)
    val activeHandle: StateFlow<Long?> = _activeHandle.asStateFlow()

    private val _stats = MutableStateFlow<TransferStats?>(null)
    val stats: StateFlow<TransferStats?> = _stats.asStateFlow()

    private val running = AtomicBoolean(true)
    private val cancelledJobIds = Collections.synchronizedSet(mutableSetOf<Long>())
    private val pausedByUserIds = Collections.synchronizedSet(mutableSetOf<Long>())
    private val speedometer = Speedometer()

    @Volatile
    var organizeByModelAndDate: Boolean = false

    @Volatile
    private var batchCompletedBytes: Long = 0L

    private val gmnetEngine by lazy { GmnetGainmapEngine(appContext) }

    // NB: must be declared after every field workerLoop() touches — the scope
    // may run on Dispatchers.Main.immediate and execute workerLoop() during
    // construction, before later-declared fields are initialised.
    private val workerJob: Job = scope.launch { workerLoop() }

    private val reconnectObserverJob: Job = scope.launch {
        session.state.collectLatest { state ->
            if (state is SessionState.Connected) {
                kickWorker()
            }
        }
    }

    private val stageDir: File
        get() = File(
            appContext.getExternalFilesDir(Environment.DIRECTORY_PICTURES),
            "nikonsnap/staging",
        ).apply { mkdirs() }

    /** Marks interrupted jobs as paused (waiting for reconnect) so the worker can resume them. */
    suspend fun recoverInterrupted() {
        withContext(Dispatchers.IO) {
            dao.byStatus(TransferJob.STATUS_DOWNLOADING).forEach {
                dao.updateProgress(it.id, TransferJob.STATUS_PAUSED, it.transferredBytes)
            }
            dao.byStatus(TransferJob.STATUS_PROCESSING).forEach {
                dao.updateProgress(it.id, TransferJob.STATUS_PAUSED, it.transferredBytes)
            }
        }
        kickWorker()
    }

    suspend fun enqueue(
        obj: CameraObject,
        cameraModel: String = "",
        jpegPreset: JpegExportPreset = JpegExportPreset.ORIGINAL,
        hdrMode: HdrExportMode = HdrExportMode.NONE,
        videoTargetHeight: Int = 0,
        videoLutId: String = "",
    ) {
        val sanitizedHdr = when {
            obj.isJpeg -> HdrExportMode.sanitizeForJpg(hdrMode.code)
            obj.isHeif -> HdrExportMode.sanitizeForHif(hdrMode.code)
            else -> HdrExportMode.NONE
        }
        val allowResize = obj.isJpeg || (
            obj.isHeif && (
                sanitizedHdr == HdrExportMode.HIF_TO_ULTRA_HDR ||
                    sanitizedHdr == HdrExportMode.HIF_TO_SDR_JPG
                )
            )
        val targetMp = if (allowResize) jpegPreset.targetMegapixels else 0
        val isStdVideo = obj.isVideo && !obj.isRawVideo
        val sanitizedVideoHeight = if (isStdVideo && videoTargetHeight > 0) {
            VideoExportOptions.TARGET_1080P
        } else {
            0
        }
        val sanitizedVideoLutId = if (isStdVideo) videoLutId.trim() else ""

        if (dao.findActiveByHandle(
                obj.handle,
                targetMp,
                sanitizedHdr.code,
                sanitizedVideoHeight,
                sanitizedVideoLutId,
            ) != null
        ) {
            return
        }
        dao.insert(
            TransferJob(
                handle = obj.handle,
                storageId = obj.storageId,
                filename = obj.filename,
                format = obj.format,
                totalBytes = obj.size,
                cameraModel = cameraModel,
                captureDate = obj.captureDate,
                jpegTargetMp = targetMp,
                hdrMode = sanitizedHdr.code,
                videoTargetHeight = sanitizedVideoHeight,
                videoLutId = sanitizedVideoLutId,
            )
        )
        kickWorker()
    }

    suspend fun pause(jobId: Long) {
        val job = dao.findById(jobId) ?: return
        when (job.status) {
            TransferJob.STATUS_QUEUED, TransferJob.STATUS_PAUSED -> {
                dao.updateProgress(jobId, TransferJob.STATUS_USER_PAUSED, job.transferredBytes)
            }
            TransferJob.STATUS_DOWNLOADING -> {
                pausedByUserIds.add(jobId)
                dao.updateProgress(jobId, TransferJob.STATUS_USER_PAUSED, job.transferredBytes)
            }
        }
    }

    suspend fun resume(jobId: Long) {
        val job = dao.findById(jobId) ?: return
        if (job.status == TransferJob.STATUS_USER_PAUSED || job.status == TransferJob.STATUS_PAUSED) {
            pausedByUserIds.remove(jobId)
            dao.updateProgress(jobId, TransferJob.STATUS_QUEUED, job.transferredBytes)
            kickWorker()
        }
    }

    suspend fun retry(jobId: Long) {
        val job = dao.findById(jobId) ?: return
        if (job.status == TransferJob.STATUS_FAILED) {
            dao.updateFailure(jobId, TransferJob.STATUS_QUEUED, job.transferredBytes, "")
            kickWorker()
        }
    }

    suspend fun cancel(jobId: Long) {
        val job = dao.findById(jobId)
        cancelledJobIds.add(jobId)
        pausedByUserIds.remove(jobId)
        dao.delete(jobId)
        withContext(Dispatchers.IO) {
            historyThumbFile(appContext, jobId).delete()
            if (job != null) {
                deleteStagingFilesFor(job)
            }
        }
    }

    suspend fun clearCompleted() {
        withContext(Dispatchers.IO) {
            dao.clearCompleted()
            historyThumbsDir(appContext).listFiles()?.forEach { it.delete() }
        }
    }

    fun kickWorker() {
        if (_busy.value) return
        scope.launch { workerLoop() }
    }

    private suspend fun workerLoop() {
        if (!running.compareAndSet(true, false)) return
        batchCompletedBytes = 0L
        try {
            while (true) {
                val next = dao.byStatus(TransferJob.STATUS_QUEUED).firstOrNull()
                    ?: dao.byStatus(TransferJob.STATUS_PAUSED).firstOrNull()
                    ?: break
                if (!session.isConnected) {
                    // Wait for reconnect; if still disconnected, leave jobs paused until Connected state fires kickWorker().
                    if (next.status == TransferJob.STATUS_QUEUED) {
                        dao.updateProgress(next.id, TransferJob.STATUS_PAUSED, next.transferredBytes)
                    }
                    break
                }
                _busy.value = true
                _activeHandle.value = next.handle
                process(next)
            }
        } finally {
            batchCompletedBytes = 0L
            _stats.value = null
            _busy.value = false
            _activeHandle.value = null
            running.set(true)
        }
    }

    private suspend fun process(job: TransferJob) {
        if (cancelledJobIds.remove(job.id)) return
        if (pausedByUserIds.remove(job.id)) {
            dao.updateProgress(job.id, TransferJob.STATUS_USER_PAUSED, job.transferredBytes)
            return
        }
        val client = session.client ?: run {
            dao.updateProgress(job.id, TransferJob.STATUS_PAUSED, job.transferredBytes)
            return
        }

        dao.updateProgress(job.id, TransferJob.STATUS_DOWNLOADING, job.transferredBytes)
        speedometer.reset()

        val stageStem = stagingStem(job)
        val target = File(stageDir, stageStem)
        val part = File(stageDir, "$stageStem.part")
        var offset = job.transferredBytes.coerceAtLeast(0L)
        if (job.totalBytes > 0L) {
            offset = offset.coerceAtMost(job.totalBytes)
        }
        if (part.exists() && part.length() < offset) {
            offset = part.length()
        }

        try {
            var queuedOthersBytes = computeQueuedOthersBytes(job.id)
            withContext(Dispatchers.IO) {
                val raf = RandomAccessFile(part, "rw")
                try {
                    raf.setLength(offset)
                    raf.seek(offset)

                    var usePartial = session.capabilities.value.supportsPartialObject
                    var lastReportTimeMs = 0L

                    val streamingOut = object : OutputStream() {
                        private var liveBytes = offset

                        fun resetBase(base: Long) {
                            liveBytes = base
                        }

                        override fun write(b: Int) {
                            raf.write(b)
                            onChunkBytes(1)
                        }

                        override fun write(b: ByteArray, off: Int, len: Int) {
                            if (len <= 0) return
                            raf.write(b, off, len)
                            onChunkBytes(len)
                        }

                        private fun onChunkBytes(len: Int) {
                            liveBytes += len
                            speedometer.addBytes(len.toLong())
                            val now = System.currentTimeMillis()
                            if (now - lastReportTimeMs >= PROGRESS_UPDATE_INTERVAL_MS) {
                                lastReportTimeMs = now
                                publishLiveStats(job, liveBytes, queuedOthersBytes)
                            }
                        }

                        override fun flush() {
                            raf.fd.sync()
                        }
                    }

                    if (!usePartial && offset > 0L) {
                        offset = 0L
                        raf.setLength(0L)
                        raf.seek(0L)
                        streamingOut.resetBase(0L)
                        dao.updateProgress(job.id, TransferJob.STATUS_DOWNLOADING, 0L)
                    }

                    while (offset < job.totalBytes || (job.totalBytes == 0L && offset == 0L)) {
                        if (cancelledJobIds.contains(job.id)) throw CancelledException()
                        if (pausedByUserIds.contains(job.id)) throw PausedByUserException()
                        if (!session.isConnected) {
                            streamingOut.flush()
                            throw NotConnectedException()
                        }

                        if (usePartial && job.totalBytes > 0L) {
                            val remaining = job.totalBytes - offset
                            val chunk = minOf(remaining, CHUNK_SIZE)
                            val before = offset
                            streamingOut.resetBase(before)
                            try {
                                val written = client.getPartialObject(job.handle, offset, chunk, streamingOut)
                                offset += written
                                if (written == 0L && offset == before) {
                                    throw IOException("相机未返回文件数据（offset=$offset）")
                                }
                            } catch (e: PtpException) {
                                if (e.responseCode == PtpRc.OPERATION_NOT_SUPPORTED ||
                                    e.responseCode == PtpRc.PARAMETER_NOT_SUPPORTED
                                ) {
                                    Log.w(TAG, "GetPartialObject unsupported (${PtpRc.name(e.responseCode)}), falling back to GetObject")
                                    usePartial = false
                                    offset = 0L
                                    raf.setLength(0L)
                                    raf.seek(0L)
                                    streamingOut.resetBase(0L)
                                    dao.updateProgress(job.id, TransferJob.STATUS_DOWNLOADING, 0L)
                                    continue
                                }
                                throw e
                            }
                        } else {
                            // Full-object fallback for cameras without GetPartialObject (0x101B)
                            offset = 0L
                            raf.setLength(0L)
                            raf.seek(0L)
                            streamingOut.resetBase(0L)
                            var fullWritten = 0L
                            val countingFullOut = object : OutputStream() {
                                override fun write(b: Int) {
                                    streamingOut.write(b)
                                    fullWritten++
                                }

                                override fun write(b: ByteArray, off: Int, len: Int) {
                                    streamingOut.write(b, off, len)
                                    fullWritten += len
                                }

                                override fun flush() = streamingOut.flush()
                            }
                            client.getObject(job.handle, countingFullOut)
                            offset = fullWritten
                        }

                        if (!cancelledJobIds.contains(job.id) && !pausedByUserIds.contains(job.id)) {
                            dao.updateProgress(job.id, TransferJob.STATUS_DOWNLOADING, offset)
                            queuedOthersBytes = computeQueuedOthersBytes(job.id)
                            publishLiveStats(job, offset, queuedOthersBytes)
                        }
                        if (job.totalBytes == 0L) break
                    }
                } finally {
                    raf.close()
                }
            }

            if (cancelledJobIds.remove(job.id)) {
                withContext(Dispatchers.IO) { deleteStagingFilesFor(job) }
                return
            }
            if (pausedByUserIds.remove(job.id)) {
                dao.updateProgress(job.id, TransferJob.STATUS_USER_PAUSED, offset)
                return
            }
            if (job.totalBytes > 0L && offset < job.totalBytes) {
                throw IOException("传输不完整（$offset / ${job.totalBytes} 字节）")
            }

            withContext(Dispatchers.IO) {
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) {
                    throw IOException("无法整理临时文件：${part.name}")
                }
            }

            val isVideo = isVideoFile(job.format, job.filename)
            val isStdVideo = isVideo && !isRawVideoFile(job.format, job.filename)
            val needsVideoTranscode = isStdVideo && (job.videoTargetHeight > 0 || job.videoLutId.isNotEmpty())

            val savedUri = if (needsVideoTranscode) {
                dao.updateProgress(job.id, TransferJob.STATUS_PROCESSING, offset)
                val lutPreset = if (job.videoLutId.isNotEmpty()) {
                    lutRepository.findById(job.videoLutId)
                        ?: throw IOException("未找到指定的 3D LUT 预设")
                } else {
                    null
                }
                val cubeLut = if (lutPreset != null) {
                    lutRepository.loadCubeLut(lutPreset.id)
                        ?: throw IOException("无法加载 LUT 文件：${lutPreset.name}")
                } else {
                    null
                }
                val procLabel = buildString {
                    if (job.videoTargetHeight > 0) append("${job.videoTargetHeight}p")
                    if (lutPreset != null) {
                        if (isNotEmpty()) append(" · ")
                        append(lutPreset.shortTag)
                    }
                }.ifEmpty { "视频转码" }
                val outFile = File(stageDir, "${stageStem}_out.mp4")
                val queuedOthers = computeQueuedOthersBytes(job.id)
                val (procDone, procTotal) = computeBatchProgress(
                    batchCompletedBytes = batchCompletedBytes,
                    currentFileBytes = offset,
                    currentFileTotalBytes = offset,
                    queuedOthersBytes = queuedOthers,
                )
                _stats.value = TransferStats(
                    activeJobId = job.id,
                    handle = job.handle,
                    activeJobBytes = offset,
                    bytesPerSec = 0.0,
                    etaSeconds = null,
                    queueRemainingBytes = queuedOthers,
                    batchDoneBytes = procDone,
                    batchTotalBytes = procTotal,
                    processingLabel = procLabel,
                    processingProgress = 0,
                )
                try {
                    VideoTranscoder.transcode(
                        context = appContext,
                        inputFile = target,
                        outputFile = outFile,
                        targetShortSide = job.videoTargetHeight,
                        lut = cubeLut,
                    ) { pct ->
                        _stats.value = TransferStats(
                            activeJobId = job.id,
                            handle = job.handle,
                            activeJobBytes = offset,
                            bytesPerSec = 0.0,
                            etaSeconds = null,
                            queueRemainingBytes = queuedOthers,
                            batchDoneBytes = procDone,
                            batchTotalBytes = procTotal,
                            processingLabel = procLabel,
                            processingProgress = pct,
                        )
                    }
                    if (cancelledJobIds.remove(job.id)) {
                        withContext(Dispatchers.IO) { deleteStagingFilesFor(job) }
                        return
                    }
                    val displayName = VideoExportOptions.outputDisplayName(
                        originalFilename = job.filename,
                        targetShortSide = job.videoTargetHeight,
                        lutShortTag = lutPreset?.shortTag,
                    )
                    withContext(Dispatchers.IO) {
                        publishToMediaStore(outFile, job, displayName)
                    }
                } finally {
                    withContext(Dispatchers.IO) {
                        outFile.delete()
                        target.delete()
                    }
                }
            } else {
                withContext(Dispatchers.IO) {
                    val isJpeg = job.format == 0x3801 ||
                        job.filename.endsWith(".jpg", ignoreCase = true) ||
                        job.filename.endsWith(".jpeg", ignoreCase = true)
                    val isHeif = job.format == 0x3812 ||
                        job.filename.endsWith(".hif", ignoreCase = true) ||
                        job.filename.endsWith(".heif", ignoreCase = true) ||
                        job.filename.endsWith(".heic", ignoreCase = true)
                    val hdrMode = when {
                        isJpeg -> HdrExportMode.sanitizeForJpg(job.hdrMode)
                        isHeif -> HdrExportMode.sanitizeForHif(job.hdrMode)
                        else -> HdrExportMode.NONE
                    }
                    val allowResize = isJpeg || (
                        isHeif && (
                            hdrMode == HdrExportMode.HIF_TO_ULTRA_HDR ||
                                hdrMode == HdrExportMode.HIF_TO_SDR_JPG
                            )
                        )
                    val preset = if (allowResize) JpegExportPreset.fromTargetMp(job.jpegTargetMp) else JpegExportPreset.ORIGINAL
                    val fileToPublish = when {
                        isJpeg && hdrMode.isUltraHdrOutput ->
                            UltraHdrConverter.convertJpegToUltraHdr(target, preset, hdrMode, gmnetEngine)
                        isJpeg && preset != JpegExportPreset.ORIGINAL ->
                            JpegResizer.resizeJpegFile(target, preset)
                        isHeif && hdrMode == HdrExportMode.HIF_TO_ULTRA_HDR ->
                            UltraHdrConverter.convertHifToJpeg(target, preset, toUltraHdr = true)
                        isHeif && hdrMode == HdrExportMode.HIF_TO_SDR_JPG ->
                            UltraHdrConverter.convertHifToJpeg(target, preset, toUltraHdr = false)
                        else -> target
                    }
                    val displayName = HdrExportOptions.outputDisplayName(job.filename, preset, hdrMode)
                    try {
                        publishToMediaStore(fileToPublish, job, displayName)
                    } finally {
                        if (fileToPublish !== target) fileToPublish.delete()
                        target.delete()
                    }
                }
            }

            val finalTotal = if (job.totalBytes > 0L) job.totalBytes else offset
            withContext(Dispatchers.IO) {
                createCompactHistoryThumb(job.id, savedUri, job.handle)
            }
            batchCompletedBytes += finalTotal
            dao.update(
                job.copy(
                    status = TransferJob.STATUS_DONE,
                    totalBytes = finalTotal,
                    transferredBytes = finalTotal,
                    finishedAt = System.currentTimeMillis(),
                    localPath = savedUri.toString(),
                    errorMessage = "",
                )
            )
        } catch (_: CancelledException) {
            cancelledJobIds.remove(job.id)
            withContext(Dispatchers.IO) { deleteStagingFilesFor(job) }
        } catch (_: PausedByUserException) {
            pausedByUserIds.remove(job.id)
            dao.updateProgress(job.id, TransferJob.STATUS_USER_PAUSED, offset)
        } catch (e: NotConnectedException) {
            dao.updateProgress(job.id, TransferJob.STATUS_PAUSED, offset)
            waitForReconnect()
        } catch (e: Exception) {
            if (isConnectionLoss(e) || !session.isConnected) {
                dao.updateProgress(job.id, TransferJob.STATUS_PAUSED, offset)
                waitForReconnect()
            } else {
                val msg = formatFailureMessage(e)
                Log.e(TAG, "transfer failed for ${job.filename}: $msg", e)
                dao.updateFailure(job.id, TransferJob.STATUS_FAILED, offset, msg)
            }
        }
    }

    private suspend fun computeQueuedOthersBytes(activeJobId: Long): Long = runCatching {
        dao.byStatus(TransferJob.STATUS_QUEUED)
            .filter { it.id != activeJobId }
            .sumOf { (it.totalBytes - it.transferredBytes).coerceAtLeast(0L) } +
            dao.byStatus(TransferJob.STATUS_PAUSED)
                .filter { it.id != activeJobId }
                .sumOf { (it.totalBytes - it.transferredBytes).coerceAtLeast(0L) }
    }.getOrDefault(0L)

    private fun publishLiveStats(job: TransferJob, currentFileBytes: Long, queuedOthers: Long) {
        val currentRemaining = (job.totalBytes - currentFileBytes).coerceAtLeast(0L)
        val totalRemaining = currentRemaining + queuedOthers
        val (batchDone, batchTotal) = computeBatchProgress(
            batchCompletedBytes = batchCompletedBytes,
            currentFileBytes = currentFileBytes,
            currentFileTotalBytes = job.totalBytes,
            queuedOthersBytes = queuedOthers,
        )
        val speed = speedometer.bytesPerSecond()
        val eta = Speedometer.estimateEtaSeconds(speed, totalRemaining)
        _stats.value = TransferStats(
            activeJobId = job.id,
            handle = job.handle,
            activeJobBytes = currentFileBytes,
            bytesPerSec = speed,
            etaSeconds = eta,
            queueRemainingBytes = totalRemaining,
            batchDoneBytes = batchDone,
            batchTotalBytes = batchTotal,
        )
    }

    private suspend fun createCompactHistoryThumb(jobId: Long, savedUri: Uri, handle: Long) {
        val outFile = historyThumbFile(appContext, jobId)
        val fromMediaStore = runCatching {
            appContext.contentResolver.loadThumbnail(savedUri, Size(HISTORY_THUMB_MAX_PX, HISTORY_THUMB_MAX_PX), null)
        }.getOrNull()
        if (fromMediaStore != null) {
            saveCompactJpegThumb(fromMediaStore, outFile, HISTORY_THUMB_MAX_PX, HISTORY_THUMB_QUALITY)
            fromMediaStore.recycle()
            return
        }
        val thumbPair = runCatching { session.thumbnailWithOrientation(handle, large = false) }.getOrNull() ?: return
        val decoded = runCatching {
            dev.nikonsnap.ui.decodeCameraBitmap(
                bytes = thumbPair.first,
                preferHdr = false,
                fallbackExifOrientation = thumbPair.second,
                maxDecodePx = HISTORY_THUMB_MAX_PX,
            )
        }.getOrNull() ?: return
        saveCompactJpegThumb(decoded, outFile, HISTORY_THUMB_MAX_PX, HISTORY_THUMB_QUALITY)
        decoded.recycle()
    }

    private suspend fun waitForReconnect() {
        var waited = 0L
        while (!session.isConnected && waited < 120_000) {
            delay(2_000)
            waited += 2_000
        }
    }

    private fun isConnectionLoss(e: Throwable): Boolean =
        e is NotConnectedException ||
            e is PtpTransportException ||
            e is SocketException ||
            e is EOFException

    private fun formatFailureMessage(e: Throwable): String = when (e) {
        is PtpException -> when (e.responseCode) {
            PtpRc.ACCESS_DENIED -> "相机拒绝访问（${PtpRc.name(e.responseCode)}）"
            PtpRc.INVALID_OBJECT_HANDLE -> "相机中已找不到该文件"
            PtpRc.STORE_NOT_AVAILABLE -> "相机存储卡不可用"
            else -> "相机返回错误：${PtpRc.name(e.responseCode)}"
        }
        else -> e.message ?: "下载失败"
    }

    private fun publishToMediaStore(
        file: File,
        job: TransferJob,
        displayName: String = job.filename,
    ): Uri {
        val isVideo = isVideoFile(job.format, displayName)
        val isRawVideo = isRawVideoFile(job.format, displayName)
        val collection = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val relPath = buildMediaStoreRelativePath(
            organize = organizeByModelAndDate,
            cameraModel = job.cameraModel,
            captureDate = job.captureDate,
            isVideo = isVideo,
        )
        val resolver = appContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeFor(displayName))
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
            put(MediaStore.MediaColumns.SIZE, file.length())
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val uri: Uri = try {
            resolver.insert(collection, values)
        } catch (e: IllegalArgumentException) {
            if (!isRawVideo) throw e
            null
        } ?: if (isRawVideo) {
            // Strict Scoped Storage video tables may reject video/x-nikon-nev or video/x-red-r3d;
            // fall back cleanly to Downloads/Nikonsnap without mangling .NEV / .R3D.
            val fallbackRelPath = buildMediaStoreRelativePath(
                organize = organizeByModelAndDate,
                cameraModel = job.cameraModel,
                captureDate = job.captureDate,
                isVideo = true,
            ).replaceFirst("Movies/", "Download/")
            val dlValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                put(MediaStore.MediaColumns.RELATIVE_PATH, fallbackRelPath)
                put(MediaStore.MediaColumns.SIZE, file.length())
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            }
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, dlValues)
                ?: throw IOException("无法保存 RAW 视频（MediaStore insert 失败）")
        } else {
            throw IOException("无法写入系统相册（MediaStore insert 失败）")
        }
        try {
            val out = resolver.openOutputStream(uri)
                ?: throw IOException("无法打开相册输出流")
            out.use { stream ->
                file.inputStream().use { input -> input.copyTo(stream) }
            }
            if (Build.VERSION.SDK_INT >= 29) {
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return uri
    }

    private fun stagingStem(job: TransferJob): String = buildString {
        if (job.jpegTargetMp > 0) append("mp${job.jpegTargetMp}_")
        if (job.hdrMode != 0) append("hdr${job.hdrMode}_")
        if (job.videoTargetHeight > 0) append("vh${job.videoTargetHeight}_")
        if (job.videoLutId.isNotEmpty()) append("vlut${job.videoLutId.hashCode()}_")
        append(job.filename)
    }

    private fun deleteStagingFilesFor(job: TransferJob) {
        val stem = stagingStem(job)
        File(stageDir, "$stem.part").delete()
        File(stageDir, stem).delete()
        File(stageDir, "${stem}_out.mp4").delete()
        File(stageDir, "${stem}_out_audtmp.mp4").delete()
    }

    internal fun mimeFor(filename: String): String = when (filename.substringAfterLast('.').uppercase()) {
        "JPG", "JPEG" -> "image/jpeg"
        "HEIC" -> "image/heic"
        "HIF", "HEIF" -> "image/heif"
        "NEF" -> "image/x-nikon-nef"
        "PNG" -> "image/png"
        "MOV" -> "video/quicktime"
        "MP4" -> "video/mp4"
        "NEV", "NRAW" -> "video/x-nikon-nev"
        "R3D" -> "video/x-red-r3d"
        else -> "application/octet-stream"
    }

    class NotConnectedException : Exception("camera disconnected")
    private class CancelledException : Exception("job cancelled")
    private class PausedByUserException : Exception("job paused by user")

    companion object {
        private const val TAG = "Nikonsnap"
        private const val PROGRESS_UPDATE_INTERVAL_MS = 250L
        const val HISTORY_THUMB_MAX_PX = 144
        private const val HISTORY_THUMB_QUALITY = 72

        // 4 MiB chunks: high Wi-Fi throughput while intra-chunk OutputStream
        // still updates live progress & speed every ~250 ms.
        const val CHUNK_SIZE = 4L * 1024 * 1024

        fun historyThumbsDir(context: Context): File =
            File(context.cacheDir, "history_thumbs").apply { mkdirs() }

        fun historyThumbFile(context: Context, jobId: Long): File =
            File(historyThumbsDir(context), "job_$jobId.jpg")

        internal fun computeBatchProgress(
            batchCompletedBytes: Long,
            currentFileBytes: Long,
            currentFileTotalBytes: Long,
            queuedOthersBytes: Long,
        ): Pair<Long, Long> {
            val done = (batchCompletedBytes + currentFileBytes).coerceAtLeast(0L)
            val currentRemaining = (currentFileTotalBytes - currentFileBytes).coerceAtLeast(0L)
            val total = (done + currentRemaining + queuedOthersBytes.coerceAtLeast(0L)).coerceAtLeast(1L)
            return done.coerceAtMost(total) to total
        }

        internal fun saveCompactJpegThumb(src: Bitmap, dest: File, maxEdge: Int = HISTORY_THUMB_MAX_PX, quality: Int = HISTORY_THUMB_QUALITY) {
            val w = src.width
            val h = src.height
            if (w <= 0 || h <= 0) return
            val maxSide = maxOf(w, h)
            val scaled = if (maxSide > maxEdge) {
                val ratio = maxEdge.toFloat() / maxSide.toFloat()
                Bitmap.createScaledBitmap(
                    src,
                    (w * ratio).toInt().coerceAtLeast(1),
                    (h * ratio).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                src
            }
            val tmp = File(dest.parentFile, "${dest.name}.tmp")
            runCatching {
                dest.parentFile?.mkdirs()
                tmp.outputStream().use { out ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                }
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
            }.onFailure { tmp.delete() }
            if (scaled !== src) {
                scaled.recycle()
            }
        }

        fun isNrawFile(format: Int, filename: String): Boolean {
            val ext = filename.substringAfterLast('.', "").uppercase()
            return format == 0xB984 || ext == "NEV" || ext == "NRAW"
        }

        fun isRedRawFile(format: Int, filename: String): Boolean {
            val ext = filename.substringAfterLast('.', "").uppercase()
            return format == 0xB985 || ext == "R3D"
        }

        fun isRawVideoFile(format: Int, filename: String): Boolean =
            isNrawFile(format, filename) || isRedRawFile(format, filename)

        fun isVideoFile(format: Int, filename: String): Boolean {
            val ext = filename.substringAfterLast('.', "").uppercase()
            return isRawVideoFile(format, filename) ||
                format == 0x300D ||
                format == 0xB982 ||
                ext == "MOV" ||
                ext == "MP4"
        }

        fun buildMediaStoreRelativePath(
            organize: Boolean,
            cameraModel: String,
            captureDate: String,
            isVideo: Boolean = false,
        ): String {
            val base = if (isVideo) "Movies/Nikonsnap" else "Pictures/Nikonsnap"
            if (!organize) return base
            val modelPart = cameraModel.trim()
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trim('_')
            val digits = captureDate.filter { it.isDigit() }
            val ym = if (digits.length >= 6) digits.substring(0, 6) else ""
            return buildString {
                append(base)
                if (modelPart.isNotEmpty()) {
                    append('/')
                    append(modelPart)
                }
                if (ym.isNotEmpty()) {
                    append('/')
                    append(ym)
                }
            }
        }
    }
}
