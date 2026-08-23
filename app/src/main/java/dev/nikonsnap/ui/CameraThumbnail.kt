package dev.nikonsnap.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import dev.nikonsnap.camera.CameraSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Loads a camera thumbnail through [CameraSession] (memory + disk cached)
 * and renders it, showing a spinner until it arrives. Falls back to a
 * placeholder color when the camera cannot produce a thumbnail.
 */
@Composable
fun CameraThumbnail(
    session: CameraSession,
    handle: Long,
    large: Boolean = false,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val bytes by produceState<ByteArray?>(initialValue = null, key1 = handle, key2 = large) {
        value = withContext(Dispatchers.IO) { session.thumbnail(handle, large) }
    }
    val bitmap = remember(bytes) {
        bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
    }
    Box(modifier = modifier) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
            )
        } else {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center).size(20.dp),
                strokeWidth = 2.dp,
            )
        }
    }
}
