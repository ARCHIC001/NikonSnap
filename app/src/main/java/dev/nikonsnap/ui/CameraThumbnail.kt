package dev.nikonsnap.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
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
import androidx.compose.ui.unit.dp
import dev.nikonsnap.camera.CameraSession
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
 * placeholder blocks and a crisp 200ms fade-in. Uses [ImageDecoder] to preserve
 * 10-bit HLG HDR color spaces & Gainmap metadata for Nikon `.HIF` photos.
 */
@Composable
fun CameraThumbnail(
    session: CameraSession,
    handle: Long,
    large: Boolean = false,
    preferHdr: Boolean = false,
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
            val smallBytes = withContext(Dispatchers.IO) {
                runCatching { session.thumbnail(handle, large = false) }.getOrNull()
            }
            val smallBmp = decodeCameraBitmap(smallBytes, preferHdr)
            if (smallBmp != null) {
                value = ThumbLoadState.Ready(smallBmp)
            }
        }
        val bytes = withContext(Dispatchers.IO) { session.thumbnail(handle, large) }
        val bmp = decodeCameraBitmap(bytes, preferHdr)
        value = if (bmp != null) ThumbLoadState.Ready(bmp) else ThumbLoadState.Unavailable
    }

    val state = thumbState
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
                if (large) {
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

internal fun decodeCameraBitmap(bytes: ByteArray?, preferHdr: Boolean): Bitmap? {
    if (bytes == null || bytes.isEmpty()) return null
    val decoded = runCatching {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_DEFAULT
            if (!preferHdr) {
                decoder.isMutableRequired = false
            }
        }
    }.getOrNull()
    if (decoded != null) return decoded
    return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
}
