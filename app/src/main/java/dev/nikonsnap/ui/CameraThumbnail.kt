package dev.nikonsnap.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Gainmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.nikonsnap.camera.CameraSession
import dev.nikonsnap.camera.MediaOrientationParser
import dev.nikonsnap.data.TransferJob
import dev.nikonsnap.transfer.TransferEngine
import dev.nikonsnap.ui.theme.NikonsnapColors
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private sealed interface ThumbLoadState {
    data object Loading : ThumbLoadState
    data class Ready(val bitmap: Bitmap) : ThumbLoadState
    data object Unavailable : ThumbLoadState
}

/**
 * Loads a camera thumbnail through [CameraSession] with silent crystal-tinted
 * placeholder blocks, accurate EXIF/HEIF/MOV portrait orientation, and crisp
 * 200ms fade-in. Uses [ImageDecoder] to preserve 10-bit HLG HDR color spaces &
 * Gainmap metadata for Nikon `.HIF` photos.
 */
@Composable
fun CameraThumbnail(
    session: CameraSession,
    handle: Long,
    large: Boolean = false,
    preferHdr: Boolean = false,
    maxDecodePx: Int? = null,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val p = NikonsnapColors
    val thumbState by produceState<ThumbLoadState>(
        initialValue = ThumbLoadState.Loading,
        key1 = handle,
        key2 = large,
        key3 = preferHdr,
    ) {
        if (large) {
            val smallPair = withContext(Dispatchers.IO) {
                runCatching { session.thumbnailWithOrientation(handle, large = false) }.getOrNull()
            }
            val smallBmp = decodeCameraBitmap(
                bytes = smallPair?.first,
                preferHdr = preferHdr,
                fallbackExifOrientation = smallPair?.second ?: 1,
                maxDecodePx = maxDecodePx,
            )
            if (smallBmp != null) {
                value = ThumbLoadState.Ready(smallBmp)
            }
        }
        val pair = withContext(Dispatchers.IO) { session.thumbnailWithOrientation(handle, large) }
        val bmp = decodeCameraBitmap(
            bytes = pair?.first,
            preferHdr = preferHdr,
            fallbackExifOrientation = pair?.second ?: 1,
            maxDecodePx = maxDecodePx,
        )
        value = if (bmp != null) ThumbLoadState.Ready(bmp) else ThumbLoadState.Unavailable
    }

    ThumbBox(
        state = thumbState,
        showLoadingSpinner = large,
        modifier = modifier,
        contentScale = contentScale,
    )
}

/**
 * Renders ultra-compact 144×144 thumbnails for completed Transfer History cards,
 * reading from `cache/history_thumbs/` first and lazily populating from MediaStore
 * without retaining full-resolution camera previews on disk.
 */
@Composable
fun HistoryThumbnail(
    session: CameraSession,
    job: TransferJob,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val thumbState by produceState<ThumbLoadState>(
        initialValue = ThumbLoadState.Loading,
        key1 = job.id,
        key2 = job.localPath,
    ) {
        val loaded = withContext(Dispatchers.IO) {
            val cacheFile = TransferEngine.historyThumbFile(context, job.id)
            if (cacheFile.exists() && cacheFile.length() > 0L) {
                runCatching { BitmapFactory.decodeFile(cacheFile.absolutePath) }.getOrNull()?.let {
                    return@withContext it
                }
            }
            if (job.localPath.isNotBlank()) {
                val msThumb = runCatching {
                    context.contentResolver.loadThumbnail(
                        Uri.parse(job.localPath),
                        Size(TransferEngine.HISTORY_THUMB_MAX_PX, TransferEngine.HISTORY_THUMB_MAX_PX),
                        null,
                    )
                }.getOrNull()
                if (msThumb != null) {
                    TransferEngine.saveCompactJpegThumb(msThumb, cacheFile)
                    return@withContext msThumb
                }
            }
            val camPair = runCatching { session.thumbnailWithOrientation(job.handle, large = false) }.getOrNull()
            if (camPair != null) {
                val bmp = decodeCameraBitmap(
                    bytes = camPair.first,
                    preferHdr = false,
                    fallbackExifOrientation = camPair.second,
                    maxDecodePx = TransferEngine.HISTORY_THUMB_MAX_PX,
                )
                if (bmp != null) {
                    TransferEngine.saveCompactJpegThumb(bmp, cacheFile)
                    return@withContext bmp
                }
            }
            null
        }
        value = if (loaded != null) ThumbLoadState.Ready(loaded) else ThumbLoadState.Unavailable
    }

    ThumbBox(
        state = thumbState,
        showLoadingSpinner = false,
        modifier = modifier,
        contentScale = ContentScale.Crop,
    )
}

@Composable
private fun ThumbBox(
    state: ThumbLoadState,
    showLoadingSpinner: Boolean,
    modifier: Modifier,
    contentScale: ContentScale,
) {
    val p = NikonsnapColors
    val fadeAlpha by animateFloatAsState(
        targetValue = if (state is ThumbLoadState.Ready) 1f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "thumb-fade",
    )

    Box(modifier = modifier.background(p.thumbPlaceholder)) {
        when (state) {
            is ThumbLoadState.Ready -> {
                val imageBitmap = remember(state.bitmap) { state.bitmap.asImageBitmap() }
                Image(
                    bitmap = imageBitmap,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = fadeAlpha },
                    contentScale = contentScale,
                )
            }
            ThumbLoadState.Loading -> {
                if (showLoadingSpinner) {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.Center).size(22.dp),
                        strokeWidth = 2.dp,
                        color = p.accentEnd,
                    )
                }
            }
            ThumbLoadState.Unavailable -> {
                Icon(
                    Icons.Rounded.BrokenImage,
                    contentDescription = null,
                    tint = p.inkTertiary,
                    modifier = Modifier.align(Alignment.Center).size(20.dp),
                )
            }
        }
    }
}

internal fun decodeCameraBitmap(
    bytes: ByteArray?,
    preferHdr: Boolean,
    fallbackExifOrientation: Int = 1,
    maxDecodePx: Int? = null,
): Bitmap? {
    if (bytes == null || bytes.isEmpty()) return null
    val decoded = runCatching {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_DEFAULT
            if (!preferHdr) {
                decoder.isMutableRequired = false
            }
            if (maxDecodePx != null && maxDecodePx > 0) {
                val srcW = info.size.width
                val srcH = info.size.height
                val maxSide = maxOf(srcW, srcH)
                if (maxSide > maxDecodePx) {
                    val ratio = maxDecodePx.toFloat() / maxSide.toFloat()
                    decoder.setTargetSize(
                        (srcW * ratio).toInt().coerceAtLeast(1),
                        (srcH * ratio).toInt().coerceAtLeast(1),
                    )
                }
            }
        }
    }.getOrNull() ?: runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
        ?: return null

    if (fallbackExifOrientation !in 2..8 || MediaOrientationParser.hasExplicitJpegOrientationTag(bytes)) {
        return decoded
    }
    // Guard: if the camera already rotated the pixels to upright portrait, never twist them sideways
    val isRightAngle = fallbackExifOrientation in 5..8
    if (isRightAngle && decoded.height > decoded.width) {
        return decoded
    }
    val matrix = exifOrientationMatrix(fallbackExifOrientation) ?: return decoded
    val rotated = runCatching {
        Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
    }.getOrNull() ?: return decoded

    if (Build.VERSION.SDK_INT >= 34 && decoded.hasGainmap()) {
        runCatching {
            val origGm = decoded.gainmap
            if (origGm != null) {
                val gmBmp = origGm.gainmapContents
                val rotGmBmp = Bitmap.createBitmap(gmBmp, 0, 0, gmBmp.width, gmBmp.height, matrix, true)
                val newGm = Gainmap(rotGmBmp).apply {
                    setRatioMin(origGm.ratioMin[0], origGm.ratioMin[1], origGm.ratioMin[2])
                    setRatioMax(origGm.ratioMax[0], origGm.ratioMax[1], origGm.ratioMax[2])
                    setGamma(origGm.gamma[0], origGm.gamma[1], origGm.gamma[2])
                    setEpsilonSdr(origGm.epsilonSdr[0], origGm.epsilonSdr[1], origGm.epsilonSdr[2])
                    setEpsilonHdr(origGm.epsilonHdr[0], origGm.epsilonHdr[1], origGm.epsilonHdr[2])
                    setDisplayRatioForFullHdr(origGm.displayRatioForFullHdr)
                    setMinDisplayRatioForHdrTransition(origGm.minDisplayRatioForHdrTransition)
                }
                rotated.setGainmap(newGm)
            }
        }
    }
    if (rotated !== decoded) {
        decoded.recycle()
    }
    return rotated
}

private fun exifOrientationMatrix(orientation: Int): Matrix? {
    val m = Matrix()
    when (orientation) {
        2 -> m.setScale(-1f, 1f)
        3 -> m.setRotate(180f)
        4 -> m.setScale(1f, -1f)
        5 -> {
            m.setRotate(90f)
            m.postScale(-1f, 1f)
        }
        6 -> m.setRotate(90f)
        7 -> {
            m.setRotate(270f)
            m.postScale(-1f, 1f)
        }
        8 -> m.setRotate(270f)
        else -> return null
    }
    return m
}