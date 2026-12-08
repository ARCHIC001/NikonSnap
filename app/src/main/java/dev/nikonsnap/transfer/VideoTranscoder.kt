package dev.nikonsnap.transfer

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.effect.SingleColorLut
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Dual-tier camera video transcoder targeting 1080p MP4 while preserving original frame rate:
 * - Tier 1 (Hardware GPU): Jetpack Media3 Transformer + OpenGL ES `SingleColorLut` + `Presentation`
 * - Tier 2 (Universal Software Fallback): `libde265` 10-bit HEVC streaming decode + inline C++
 *   downscale & 3D LUT + `MediaCodec` H.264/AAC encoding (used automatically when device/emulator
 *   lacks hardware Main 10 HEVC decoding, or when Tier 1 reports decoding failure).
 */
object VideoTranscoder {

    enum class Tier {
        AUTO,
        HARDWARE_MEDIA3,
        SOFTWARE_LIBDE265,
    }

    data class VideoTrackProbe(
        val mime: String,
        val width: Int,
        val height: Int,
        val rotationDegrees: Int,
        val frameRate: Float,
        val durationUs: Long,
        val profile: Int,
        val colorRange: Int,
        val colorStandard: Int,
        val csd0: ByteArray?,
        val audioTrackIndex: Int,
        val audioMime: String?,
        val audioSampleRate: Int,
        val audioChannelCount: Int,
        val audioBitrate: Int,
        val audioPcmEncoding: Int,
    ) {
        val isHevc: Boolean
            get() = mime.equals(MimeTypes.VIDEO_H265, ignoreCase = true)

        val is10BitHevc: Boolean
            get() = isHevc && (
                profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                    profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                    profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus
                )
    }

    data class VideoTranscodeResult(
        val outputFile: File,
        val width: Int,
        val height: Int,
        val frameRate: Float,
        val durationMs: Long,
        val hasAudio: Boolean,
        val usedSoftwareFallback: Boolean,
    )

    suspend fun transcode(
        context: Context,
        inputFile: File,
        outputFile: File,
        targetShortSide: Int,
        lut: CubeLut?,
        forceTier: Tier = Tier.AUTO,
        onProgress: (Int) -> Unit = {},
    ): VideoTranscodeResult {
        val probe = withContext(Dispatchers.IO) { probeFile(inputFile) }
        val useTier1First = when (forceTier) {
            Tier.HARDWARE_MEDIA3 -> true
            Tier.SOFTWARE_LIBDE265 -> false
            Tier.AUTO -> !probe.is10BitHevc || hasHardwareHevcMain10Decoder()
        }

        if (useTier1First) {
            try {
                return transcodeWithMedia3(
                    context = context,
                    inputFile = inputFile,
                    outputFile = outputFile,
                    probe = probe,
                    targetShortSide = targetShortSide,
                    lut = lut,
                    onProgress = onProgress,
                )
            } catch (e: Exception) {
                if (forceTier == Tier.HARDWARE_MEDIA3 || !probe.isHevc) {
                    throw e
                }
                Log.w(TAG, "Media3 Transformer failed on HEVC (${e.message}), falling back to libde265 Tier 2")
                if (outputFile.exists()) outputFile.delete()
            }
        }

        return withContext(Dispatchers.Default) {
            transcodeWithLibde265(
                inputFile = inputFile,
                outputFile = outputFile,
                probe = probe,
                targetShortSide = targetShortSide,
                lut = lut,
                onProgress = onProgress,
            )
        }
    }

    fun probeFile(file: File): VideoTrackProbe {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.absolutePath)
        try {
            var vIdx = -1
            var vFormat: MediaFormat? = null
            var aIdx = -1
            var aFormat: MediaFormat? = null

            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && vIdx < 0) {
                    vIdx = i
                    vFormat = fmt
                } else if (mime.startsWith("audio/") && aIdx < 0) {
                    aIdx = i
                    aFormat = fmt
                }
            }
            val vf = vFormat ?: throw IllegalArgumentException("未在文件中检测到视频轨: ${file.name}")
            val width = vf.getIntegerOrDefault(MediaFormat.KEY_WIDTH, 0)
            val height = vf.getIntegerOrDefault(MediaFormat.KEY_HEIGHT, 0)
            val rotation = vf.getIntegerOrDefault(MediaFormat.KEY_ROTATION, 0)
            val durationUs = vf.getLongOrDefault(MediaFormat.KEY_DURATION, 0L)
            val profile = vf.getIntegerOrDefault(MediaFormat.KEY_PROFILE, -1)
            val colorRange = vf.getIntegerOrDefault(MediaFormat.KEY_COLOR_RANGE, -1)
            val colorStandard = vf.getIntegerOrDefault(MediaFormat.KEY_COLOR_STANDARD, -1)
            var fps = vf.getFloatOrDefault(MediaFormat.KEY_FRAME_RATE, 0f)
            if (fps <= 0f) {
                fps = estimateFrameRateFromExtractor(file, vIdx)
            }
            val csd0Buf = if (vf.containsKey("csd-0")) vf.getByteBuffer("csd-0") else null
            val csd0 = csd0Buf?.let { buf ->
                val dup = buf.duplicate()
                ByteArray(dup.remaining()).also { dup.get(it) }
            }

            return VideoTrackProbe(
                mime = vf.getString(MediaFormat.KEY_MIME).orEmpty(),
                width = width,
                height = height,
                rotationDegrees = rotation,
                frameRate = fps.coerceIn(1f, 240f),
                durationUs = durationUs,
                profile = profile,
                colorRange = colorRange,
                colorStandard = colorStandard,
                csd0 = csd0,
                audioTrackIndex = aIdx,
                audioMime = aFormat?.getString(MediaFormat.KEY_MIME),
                audioSampleRate = aFormat?.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 48_000) ?: 48_000,
                audioChannelCount = aFormat?.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2) ?: 2,
                audioBitrate = aFormat?.getIntegerOrDefault(MediaFormat.KEY_BIT_RATE, 0) ?: 0,
                audioPcmEncoding = aFormat?.getIntegerOrDefault(MediaFormat.KEY_PCM_ENCODING, 0) ?: 0,
            )
        } finally {
            extractor.release()
        }
    }

    fun hasHardwareHevcMain10Decoder(): Boolean {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        for (info in list) {
            if (info.isEncoder) continue
            if (info.isSoftwareOnly) continue
            val isHevc = info.supportedTypes.any { it.equals(MimeTypes.VIDEO_H265, ignoreCase = true) }
            if (!isHevc) continue
            val caps = runCatching { info.getCapabilitiesForType(MimeTypes.VIDEO_H265) }.getOrNull() ?: continue
            val hasMain10 = caps.profileLevels.any {
                it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                    it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                    it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus
            }
            if (hasMain10) return true
        }
        return false
    }

    private suspend fun transcodeWithMedia3(
        context: Context,
        inputFile: File,
        outputFile: File,
        probe: VideoTrackProbe,
        targetShortSide: Int,
        lut: CubeLut?,
        onProgress: (Int) -> Unit,
    ): VideoTranscodeResult = withContext(Dispatchers.Main.immediate) {
        if (outputFile.exists()) outputFile.delete()
        outputFile.parentFile?.mkdirs()

        val videoEffects = buildList<androidx.media3.common.Effect> {
            val shortSide = minOf(probe.width, probe.height)
            if (targetShortSide > 0 && shortSide > targetShortSide) {
                add(Presentation.createForShortSide(targetShortSide))
            }
            if (lut != null) {
                add(SingleColorLut.createFromCube(lut.toMedia3Cube()))
            }
        }

        val mediaItem = MediaItem.fromUri(Uri.fromFile(inputFile))
        val edited = EditedMediaItem.Builder(mediaItem)
            .setEffects(Effects(emptyList(), videoEffects))
            .build()
        val sequence = EditedMediaItemSequence.Builder(edited).build()
        val compositionBuilder = Composition.Builder(sequence)
        if (lut != null) {
            compositionBuilder.setHdrMode(Composition.HDR_MODE_EXPERIMENTAL_FORCE_INTERPRET_HDR_AS_SDR)
        }
        val composition = compositionBuilder.build()

        val exportResult = suspendCancellableCoroutine<ExportResult> { cont ->
            val listener = object : Transformer.Listener {
                override fun onCompleted(comp: Composition, result: ExportResult) {
                    if (cont.isActive) cont.resume(result)
                }

                override fun onError(comp: Composition, result: ExportResult, exception: ExportException) {
                    if (cont.isActive) cont.resumeWithException(exception)
                }
            }
            val transformer = Transformer.Builder(context)
                .setLooper(Looper.getMainLooper())
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(listener)
                .build()

            val progressJob = CoroutineScope(Dispatchers.Main.immediate).launch {
                val holder = ProgressHolder()
                while (isActive && cont.isActive) {
                    val state = transformer.getProgress(holder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress(holder.progress.coerceIn(0, 99))
                    }
                    delay(250L)
                }
            }

            cont.invokeOnCancellation {
                progressJob.cancel()
                Handler(Looper.getMainLooper()).post {
                    runCatching { transformer.cancel() }
                    runCatching { outputFile.delete() }
                }
            }

            transformer.start(composition, outputFile.absolutePath)
        }

        onProgress(100)
        val (fallbackW, fallbackH) = VideoExportOptions.computeScaledDimensions(
            probe.width,
            probe.height,
            targetShortSide,
        )
        VideoTranscodeResult(
            outputFile = outputFile,
            width = if (exportResult.width > 0) exportResult.width else fallbackW,
            height = if (exportResult.height > 0) exportResult.height else fallbackH,
            frameRate = probe.frameRate,
            durationMs = if (exportResult.durationMs > 0) exportResult.durationMs else (probe.durationUs / 1000L),
            hasAudio = probe.audioTrackIndex >= 0,
            usedSoftwareFallback = false,
        )
    }

    private fun transcodeWithLibde265(
        inputFile: File,
        outputFile: File,
        probe: VideoTrackProbe,
        targetShortSide: Int,
        lut: CubeLut?,
        onProgress: (Int) -> Unit,
    ): VideoTranscodeResult {
        if (outputFile.exists()) outputFile.delete()
        outputFile.parentFile?.mkdirs()

        val (dstW, dstH) = VideoExportOptions.computeScaledDimensions(probe.width, probe.height, targetShortSide)
        val hasExtractorAudio = probe.audioTrackIndex >= 0
        val qtPcmTrack = if (!hasExtractorAudio) QuickTimePcmReader.parse(inputFile) else null
        var tempAudioFile: File? = null
        val needsAudioTranscode = (hasExtractorAudio && !probe.audioMime.equals(MimeTypes.AUDIO_AAC, ignoreCase = true)) ||
            (!hasExtractorAudio && qtPcmTrack != null)

        if (needsAudioTranscode) {
            val candidateAudioFile = File(outputFile.parentFile, "${outputFile.nameWithoutExtension}_audtmp.mp4")
            val audioResult = runCatching {
                if (hasExtractorAudio) {
                    transcodeAudioToAacTempFile(inputFile, probe, candidateAudioFile)
                } else {
                    transcodeQuickTimePcmToAacTempFile(inputFile, qtPcmTrack!!, candidateAudioFile)
                }
            }
            if (audioResult.isSuccess && candidateAudioFile.exists()) {
                tempAudioFile = candidateAudioFile
            } else {
                Log.w(TAG, "Audio track transcode skipped (${audioResult.exceptionOrNull()?.message})")
                candidateAudioFile.delete()
            }
        }

        val audioSourceFile = when {
            hasExtractorAudio && probe.audioMime.equals(MimeTypes.AUDIO_AAC, ignoreCase = true) -> inputFile
            tempAudioFile?.exists() == true -> tempAudioFile
            else -> null
        }

        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        if (probe.rotationDegrees != 0) {
            muxer.setOrientationHint(probe.rotationDegrees)
        }

        val extractor = MediaExtractor()
        var audioExtractor: MediaExtractor? = null
        var audioTrackIdInMuxer = -1
        var videoTrackIdInMuxer = -1
        var muxerStarted = false

        val decoderCtx = Libde265Native.nativeCreateContext(
            Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        )
        if (decoderCtx == 0L) throw IllegalStateException("无法初始化 libde265 视频解码器")

        val videoEncoder = MediaCodec.createEncoderByType(MimeTypes.VIDEO_H264)
        val encFormat = MediaFormat.createVideoFormat(MimeTypes.VIDEO_H264, dstW, dstH).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, (dstW.toLong() * dstH * 8L).coerceIn(10_000_000L, 20_000_000L).toInt())
            setInteger(MediaFormat.KEY_FRAME_RATE, probe.frameRate.roundToInt().coerceIn(15, 120))
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        videoEncoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        videoEncoder.start()

        try {
            extractor.setDataSource(inputFile.absolutePath)
            var videoTrackIndex = -1
            for (i in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    videoTrackIndex = i
                    break
                }
            }
            require(videoTrackIndex >= 0) { "视频轨不存在" }
            extractor.selectTrack(videoTrackIndex)

            var nalLengthSize = 4
            probe.csd0?.let { csd ->
                val annexBCsd = if (hasAnnexBStartCode(csd, csd.size)) {
                    csd
                } else {
                    HeifBoxParser.hvcCConfigToAnnexB(csd)?.also { nalLengthSize = it.first }?.second
                }
                if (annexBCsd != null && annexBCsd.isNotEmpty()) {
                    Libde265Native.nativeVideoPushData(decoderCtx, annexBCsd, annexBCsd.size, 0L)
                }
            }

            if (audioSourceFile != null) {
                val ax = MediaExtractor()
                ax.setDataSource(audioSourceFile.absolutePath)
                for (i in 0 until ax.trackCount) {
                    val af = ax.getTrackFormat(i)
                    if (af.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                        ax.selectTrack(i)
                        audioTrackIdInMuxer = muxer.addTrack(af)
                        audioExtractor = ax
                        break
                    }
                }
                if (audioExtractor == null) ax.release()
            }

            val yuvSize = dstW * dstH + 2 * (dstW / 2) * (dstH / 2)
            val yuvBuf = ByteArray(yuvSize)
            val lutData = lut?.data
            val lutSize = lut?.size ?: 0
            val defaultFullRange = probe.colorRange != MediaFormat.COLOR_RANGE_LIMITED
            val defaultBt2020 = probe.colorStandard == MediaFormat.COLOR_STANDARD_BT2020
            val outPts = LongArray(1)
            val encInfo = MediaCodec.BufferInfo()
            val audInfo = MediaCodec.BufferInfo()
            val sampleBuf = ByteBuffer.allocateDirect(4 * 1024 * 1024)
            val audSampleBuf = ByteBuffer.allocateDirect(256 * 1024)
            var packetBytes = ByteArray(1024 * 1024)
            var inputDone = false
            var decoderFlushed = false
            var encoderEosSent = false
            var outputDone = false
            var audioDone = audioExtractor == null || audioTrackIdInMuxer < 0
            var lastEncodedPtsUs = -1L
            var lastReportedPct = -1

            fun writeAudioUpTo(maxPtsUs: Long) {
                val ax = audioExtractor ?: return
                if (!muxerStarted || audioTrackIdInMuxer < 0 || audioDone) return
                while (true) {
                    val samplePts = ax.sampleTime
                    if (samplePts < 0L) {
                        audioDone = true
                        return
                    }
                    if (samplePts > maxPtsUs) return
                    audSampleBuf.clear()
                    val sz = ax.readSampleData(audSampleBuf, 0)
                    if (sz < 0) {
                        audioDone = true
                        return
                    }
                    audInfo.offset = 0
                    audInfo.size = sz
                    audInfo.presentationTimeUs = samplePts.coerceAtLeast(0L)
                    audInfo.flags = if ((ax.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else {
                        0
                    }
                    muxer.writeSampleData(audioTrackIdInMuxer, audSampleBuf, audInfo)
                    if (!ax.advance()) {
                        audioDone = true
                        return
                    }
                }
            }

            fun drainEncoder(waitUs: Long) {
                while (true) {
                    val outIdx = videoEncoder.dequeueOutputBuffer(encInfo, waitUs)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            check(!muxerStarted)
                            videoTrackIdInMuxer = muxer.addTrack(videoEncoder.outputFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        outIdx >= 0 -> {
                            val outBuf = videoEncoder.getOutputBuffer(outIdx)
                            if (outBuf != null && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && encInfo.size > 0 && muxerStarted) {
                                outBuf.position(encInfo.offset)
                                outBuf.limit(encInfo.offset + encInfo.size)
                                muxer.writeSampleData(videoTrackIdInMuxer, outBuf, encInfo)
                            }
                            videoEncoder.releaseOutputBuffer(outIdx, false)
                            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                                return
                            }
                        }
                    }
                }
            }

            fun feedDecodedFrame(): Boolean {
                val pollStatus = Libde265Native.nativeVideoPollFrameToYuv(
                    ctxPtr = decoderCtx,
                    dstYuv = yuvBuf,
                    dstW = dstW,
                    dstH = dstH,
                    planarI420 = true,
                    lutData = lutData,
                    lutSize = lutSize,
                    defaultFullRange = defaultFullRange,
                    defaultBt2020Matrix = defaultBt2020,
                    outMetaPts = outPts,
                )
                if (pollStatus != 1) return false

                val ptsUs = max(lastEncodedPtsUs + 1L, outPts[0].coerceAtLeast(0L))
                lastEncodedPtsUs = ptsUs

                var inIdx = -1
                while (inIdx < 0) {
                    drainEncoder(0L)
                    inIdx = videoEncoder.dequeueInputBuffer(10_000L)
                }
                val img = runCatching { videoEncoder.getInputImage(inIdx) }.getOrNull()
                if (img != null) {
                    copyI420ToMediaImage(yuvBuf, dstW, dstH, img)
                    val totalSize = (dstW * dstH * 3) / 2
                    videoEncoder.queueInputBuffer(inIdx, 0, totalSize, ptsUs, 0)
                } else {
                    val inBuf = videoEncoder.getInputBuffer(inIdx)!!
                    inBuf.clear()
                    val copyLen = minOf(inBuf.remaining(), yuvBuf.size)
                    inBuf.put(yuvBuf, 0, copyLen)
                    videoEncoder.queueInputBuffer(inIdx, 0, copyLen, ptsUs, 0)
                }

                if (probe.durationUs > 0L) {
                    val pct = ((ptsUs * 92L) / probe.durationUs).toInt().coerceIn(0, 92)
                    if (pct > lastReportedPct) {
                        lastReportedPct = pct
                        onProgress(pct)
                    }
                }
                drainEncoder(0L)
                writeAudioUpTo(ptsUs)
                return true
            }

            while (!outputDone) {
                while (feedDecodedFrame()) {
                    // Drain all immediately available reordered frames before pushing more bitstream
                }
                if (!inputDone) {
                    sampleBuf.clear()
                    val sampleSize = extractor.readSampleData(sampleBuf, 0)
                    if (sampleSize < 0) {
                        inputDone = true
                    } else {
                        val ptsUs = extractor.sampleTime
                        if (packetBytes.size < sampleSize) {
                            packetBytes = ByteArray(sampleSize)
                        }
                        sampleBuf.position(0)
                        sampleBuf.limit(sampleSize)
                        sampleBuf.get(packetBytes, 0, sampleSize)

                        val annexBPacket = if (hasAnnexBStartCode(packetBytes, sampleSize)) {
                            packetBytes to sampleSize
                        } else {
                            val converted = HeifBoxParser.lengthPrefixedToAnnexB(
                                tileData = packetBytes.copyOf(sampleSize),
                                nalLengthSize = nalLengthSize,
                            )
                            converted to converted.size
                        }
                        Libde265Native.nativeVideoPushData(
                            ctxPtr = decoderCtx,
                            annexB = annexBPacket.first,
                            length = annexBPacket.second,
                            ptsUs = ptsUs,
                        )
                        extractor.advance()
                    }
                } else if (!decoderFlushed) {
                    Libde265Native.nativeVideoFlush(decoderCtx)
                    decoderFlushed = true
                    while (feedDecodedFrame()) {
                        // Drain remaining DPB frames
                    }
                } else if (!encoderEosSent) {
                    var inIdx = -1
                    while (inIdx < 0) {
                        drainEncoder(0L)
                        inIdx = videoEncoder.dequeueInputBuffer(10_000L)
                    }
                    videoEncoder.queueInputBuffer(
                        inIdx,
                        0,
                        0,
                        max(lastEncodedPtsUs + 1L, 0L),
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                    )
                    encoderEosSent = true
                    drainEncoder(10_000L)
                } else {
                    drainEncoder(10_000L)
                }
            }

            if (muxerStarted && !audioDone) {
                writeAudioUpTo(Long.MAX_VALUE)
            }
            onProgress(100)

            return VideoTranscodeResult(
                outputFile = outputFile,
                width = dstW,
                height = dstH,
                frameRate = probe.frameRate,
                durationMs = max(probe.durationUs / 1000L, lastEncodedPtsUs / 1000L),
                hasAudio = audioTrackIdInMuxer >= 0,
                usedSoftwareFallback = true,
            )
        } finally {
            runCatching { videoEncoder.stop() }
            runCatching { videoEncoder.release() }
            runCatching { extractor.release() }
            runCatching { audioExtractor?.release() }
            Libde265Native.nativeDestroyContext(decoderCtx)
            if (muxerStarted) {
                runCatching { muxer.stop() }
            }
            runCatching { muxer.release() }
            tempAudioFile?.delete()
        }
    }

    private fun transcodeAudioToAacTempFile(
        inputFile: File,
        probe: VideoTrackProbe,
        outFile: File,
    ) {
        if (outFile.exists()) outFile.delete()
        val extractor = MediaExtractor()
        extractor.setDataSource(inputFile.absolutePath)
        extractor.selectTrack(probe.audioTrackIndex)
        val inFormat = extractor.getTrackFormat(probe.audioTrackIndex)
        val mime = inFormat.getString(MediaFormat.KEY_MIME).orEmpty()
        val sampleRate = inFormat.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, probe.audioSampleRate)
        val channels = inFormat.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, probe.audioChannelCount)
        val isRawPcm = mime.equals("audio/raw", ignoreCase = true)

        val pcmBitsPerSample = when {
            probe.audioPcmEncoding == AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
            probe.audioPcmEncoding == AudioFormat.ENCODING_PCM_32BIT -> 32
            probe.audioBitrate > 0 && sampleRate > 0 && channels > 0 -> {
                val computed = (probe.audioBitrate.toDouble() / (sampleRate.toLong() * channels)).roundToInt()
                if (computed in listOf(8, 16, 24, 32)) computed else 16
            }
            else -> 16
        }

        val decoder: MediaCodec? = if (isRawPcm) {
            null
        } else {
            MediaCodec.createDecoderByType(mime).apply {
                configure(inFormat, null, null, 0)
                start()
            }
        }

        val encoder = MediaCodec.createEncoderByType(MimeTypes.AUDIO_AAC)
        val aacFormat = MediaFormat.createAudioFormat(MimeTypes.AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }
        encoder.configure(aacFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()

        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxTrackIdx = -1
        var muxStarted = false

        try {
            val readBuf = ByteBuffer.allocateDirect(256 * 1024)
            var rawScratch = ByteArray(256 * 1024)
            val decInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var decodedPcmBytes = ByteArray(0)

            val session = AacTempMuxSession(encoder, muxer, sampleRate, channels)

            while (!session.outputDone) {
                if (isRawPcm) {
                    if (!inputDone) {
                        readBuf.clear()
                        val sz = extractor.readSampleData(readBuf, 0)
                        if (sz < 0) {
                            inputDone = true
                        } else {
                            val pts = extractor.sampleTime
                            if (rawScratch.size < sz) rawScratch = ByteArray(sz)
                            readBuf.position(0)
                            readBuf.limit(sz)
                            readBuf.get(rawScratch, 0, sz)
                            val pcm16 = QuickTimePcmReader.convertToPcm16Le(
                                rawScratch,
                                sz,
                                pcmBitsPerSample,
                                bigEndian = false,
                            )
                            session.feedPcmChunk(pcm16.first, 0, pcm16.second, pts)
                            extractor.advance()
                        }
                    } else {
                        session.finish()
                    }
                } else {
                    val dec = decoder!!
                    if (!inputDone) {
                        val dInIdx = dec.dequeueInputBuffer(5_000L)
                        if (dInIdx >= 0) {
                            val dBuf = dec.getInputBuffer(dInIdx)!!
                            val sz = extractor.readSampleData(dBuf, 0)
                            if (sz < 0) {
                                dec.queueInputBuffer(dInIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                dec.queueInputBuffer(dInIdx, 0, sz, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                    val dOutIdx = dec.dequeueOutputBuffer(decInfo, 5_000L)
                    if (dOutIdx >= 0) {
                        val ob = dec.getOutputBuffer(dOutIdx)
                        if (ob != null && decInfo.size > 0) {
                            if (decodedPcmBytes.size < decInfo.size) decodedPcmBytes = ByteArray(decInfo.size)
                            ob.position(decInfo.offset)
                            ob.limit(decInfo.offset + decInfo.size)
                            ob.get(decodedPcmBytes, 0, decInfo.size)
                            session.feedPcmChunk(decodedPcmBytes, 0, decInfo.size, decInfo.presentationTimeUs)
                        }
                        val decEos = (decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        dec.releaseOutputBuffer(dOutIdx, false)
                        if (decEos) {
                            session.finish()
                        }
                    } else {
                        session.drain(0L)
                    }
                }
            }
            muxStarted = session.muxStarted
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { extractor.release() }
            if (muxStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private fun transcodeQuickTimePcmToAacTempFile(
        inputFile: File,
        track: QuickTimePcmReader.QuickTimePcmTrack,
        outFile: File,
    ) {
        if (outFile.exists()) outFile.delete()
        val encoder = MediaCodec.createEncoderByType(MimeTypes.AUDIO_AAC)
        val aacFormat = MediaFormat.createAudioFormat(MimeTypes.AUDIO_AAC, track.sampleRate, track.channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }
        encoder.configure(aacFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val session = AacTempMuxSession(encoder, muxer, track.sampleRate, track.channels)

        try {
            RandomAccessFile(inputFile, "r").use { raf ->
                var rawChunk = ByteArray(256 * 1024)
                for (chunk in track.chunks) {
                    if (rawChunk.size < chunk.byteLength) {
                        rawChunk = ByteArray(chunk.byteLength)
                    }
                    raf.seek(chunk.fileOffset)
                    raf.readFully(rawChunk, 0, chunk.byteLength)
                    val pcm16 = QuickTimePcmReader.convertToPcm16Le(
                        rawChunk,
                        chunk.byteLength,
                        track.bitsPerChannel,
                        track.bigEndian,
                    )
                    session.feedPcmChunk(pcm16.first, 0, pcm16.second, chunk.ptsUs)
                }
            }
            session.finish()
        } finally {
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            if (session.muxStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private class AacTempMuxSession(
        private val encoder: MediaCodec,
        private val muxer: MediaMuxer,
        private val sampleRate: Int,
        private val channels: Int,
    ) {
        private val encInfo = MediaCodec.BufferInfo()
        private var muxTrackIdx = -1
        private var eosSignaled = false
        var muxStarted = false
            private set
        var outputDone = false
            private set

        fun drain(waitUs: Long = 0L) {
            while (true) {
                val outIdx = encoder.dequeueOutputBuffer(encInfo, waitUs)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxStarted) {
                            muxTrackIdx = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                            muxStarted = true
                        }
                    }
                    outIdx >= 0 -> {
                        val ob = encoder.getOutputBuffer(outIdx)
                        if (ob != null && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                            encInfo.size > 0 && muxStarted
                        ) {
                            ob.position(encInfo.offset)
                            ob.limit(encInfo.offset + encInfo.size)
                            muxer.writeSampleData(muxTrackIdx, ob, encInfo)
                        }
                        encoder.releaseOutputBuffer(outIdx, false)
                        if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                            return
                        }
                    }
                }
            }
        }

        fun finish() {
            var eosRetries = 0
            while (!outputDone && eosRetries < 2_000) {
                if (!eosSignaled) signalEos()
                drain(if (eosSignaled) 10_000L else 2_000L)
                eosRetries++
            }
        }

        fun feedPcmChunk(pcm16: ByteArray, off: Int, len: Int, ptsUs: Long) {
            var pos = off
            var rem = len
            val bytesPerSampleAllCh = channels * 2
            var curPts = ptsUs
            while (rem > 0) {
                drain(0L)
                val inIdx = encoder.dequeueInputBuffer(10_000L)
                if (inIdx < 0) continue
                val inBuf = encoder.getInputBuffer(inIdx)!!
                inBuf.clear()
                val chunk = minOf(rem, inBuf.remaining())
                inBuf.put(pcm16, pos, chunk)
                encoder.queueInputBuffer(inIdx, 0, chunk, curPts, 0)
                pos += chunk
                rem -= chunk
                if (bytesPerSampleAllCh > 0 && sampleRate > 0) {
                    curPts += (chunk.toLong() * 1_000_000L) / (bytesPerSampleAllCh.toLong() * sampleRate)
                }
            }
        }

        fun signalEos(): Boolean {
            if (eosSignaled) return true
            val inIdx = encoder.dequeueInputBuffer(10_000L)
            if (inIdx >= 0) {
                encoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                eosSignaled = true
            }
            return eosSignaled
        }
    }

    private fun copyI420ToMediaImage(
        i420: ByteArray,
        w: Int,
        h: Int,
        image: android.media.Image,
    ) {
        try {
            val planes = image.planes
            val yCount = w * h
            val uvW = w / 2
            val uvH = h / 2
            val uvCount = uvW * uvH

            copyPlaneFromPacked(i420, 0, w, h, planes[0].buffer, planes[0].pixelStride, planes[0].rowStride)
            copyPlaneFromPacked(i420, yCount, uvW, uvH, planes[1].buffer, planes[1].pixelStride, planes[1].rowStride)
            copyPlaneFromPacked(i420, yCount + uvCount, uvW, uvH, planes[2].buffer, planes[2].pixelStride, planes[2].rowStride)
        } finally {
            image.close()
        }
    }

    private fun copyPlaneFromPacked(
        src: ByteArray,
        srcStart: Int,
        planeW: Int,
        planeH: Int,
        dstBuf: ByteBuffer,
        pixelStride: Int,
        rowStride: Int,
    ) {
        if (pixelStride == 1 && rowStride == planeW) {
            dstBuf.position(0)
            dstBuf.put(src, srcStart, planeW * planeH)
            return
        }
        var sOff = srcStart
        var dRowOff = 0
        if (pixelStride == 1) {
            for (y in 0 until planeH) {
                dstBuf.position(dRowOff)
                dstBuf.put(src, sOff, planeW)
                sOff += planeW
                dRowOff += rowStride
            }
        } else {
            for (y in 0 until planeH) {
                var dPos = dRowOff
                for (x in 0 until planeW) {
                    dstBuf.put(dPos, src[sOff++])
                    dPos += pixelStride
                }
                dRowOff += rowStride
            }
        }
    }

    private fun hasAnnexBStartCode(data: ByteArray, len: Int): Boolean {
        if (len >= 4 && data[0] == 0.toByte() && data[1] == 0.toByte() &&
            data[2] == 0.toByte() && data[3] == 1.toByte()
        ) {
            return true
        }
        if (len >= 3 && data[0] == 0.toByte() && data[1] == 0.toByte() && data[2] == 1.toByte()) {
            return true
        }
        return false
    }

    private fun estimateFrameRateFromExtractor(file: File, videoTrackIdx: Int): Float {
        if (videoTrackIdx < 0) return 25f
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(file.absolutePath)
            ex.selectTrack(videoTrackIdx)
            val times = mutableListOf<Long>()
            while (times.size < 16) {
                val t = ex.sampleTime
                if (t < 0) break
                times.add(t)
                if (!ex.advance()) break
            }
            val sorted = times.distinct().sorted()
            if (sorted.size >= 2) {
                val span = sorted.last() - sorted.first()
                if (span > 0L) ((sorted.size - 1) * 1_000_000.0 / span).toFloat() else 25f
            } else {
                25f
            }
        } catch (_: Exception) {
            25f
        } finally {
            ex.release()
        }
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, default: Int): Int =
        if (containsKey(key)) runCatching { getNumber(key)?.toInt() }.getOrNull() ?: default else default

    private fun MediaFormat.getLongOrDefault(key: String, default: Long): Long =
        if (containsKey(key)) runCatching { getNumber(key)?.toLong() }.getOrNull() ?: default else default

    private fun MediaFormat.getFloatOrDefault(key: String, default: Float): Float =
        if (containsKey(key)) runCatching { getNumber(key)?.toFloat() }.getOrNull() ?: default else default

    private const val TAG = "VideoTranscoder"
}
