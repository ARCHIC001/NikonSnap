package dev.nikonsnap.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.nikonsnap.camera.CameraObject
import dev.nikonsnap.camera.CameraSession
import dev.nikonsnap.data.TransferJob

/** The photo grid: thumbnails with format badges, multi-select download. */
@Composable
fun GalleryScreen(
    session: CameraSession,
    objects: List<CameraObject>,
    downloadedHandles: Set<Long>,
    connected: Boolean,
    onDownload: (CameraObject) -> Unit,
    onRefresh: () -> Unit,
) {
    var selection by remember { mutableStateOf<Set<Long>>(emptySet()) }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "相机照片 · ${objects.size} 张",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            if (selection.isNotEmpty()) {
                Button(onClick = {
                    objects.filter { it.handle in selection }.forEach(onDownload)
                    selection = emptySet()
                }) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("下载所选 (${selection.size})")
                }
            } else {
                Button(onClick = onRefresh) { Text("刷新") }
            }
        }

        if (objects.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    if (connected) "正在加载相机照片…\n照片较多时可能需要一点时间"
                    else "暂无照片\n连接相机后即可浏览",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(objects, key = { it.handle }) { obj ->
                    GridItem(
                        obj = obj,
                        selected = obj.handle in selection,
                        downloaded = obj.handle in downloadedHandles,
                        onClick = {
                            selection = if (obj.handle in selection) selection - obj.handle
                            else selection + obj.handle
                        },
                    ) {
                        CameraThumbnail(session, obj.handle, modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}

@Composable
private fun GridItem(
    obj: CameraObject,
    selected: Boolean,
    downloaded: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(
                width = if (selected) 3.dp else 0.dp,
                color = MaterialTheme.colorScheme.primary,
                shape = RoundedCornerShape(4.dp),
            )
            .clickable(onClick = onClick),
    ) {
        content()
        // format badge
        Surface(
            color = Color.Black.copy(alpha = 0.55f),
            shape = RoundedCornerShape(3.dp),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(3.dp),
        ) {
            Text(
                text = obj.extension.ifEmpty { "?" },
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
        // downloaded badge
        if (downloaded) {
            Icon(
                Icons.Default.CheckCircle,
                contentDescription = "已下载",
                tint = Color(0xFF4CAF50),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(18.dp),
            )
        }
        if (selected) {
            Icon(
                Icons.Default.CheckCircle,
                contentDescription = "已选择",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .size(18.dp),
            )
        }
    }
}

private fun downloadedHandles(transfers: List<TransferJob>): Set<Long> =
    transfers.filter { it.status == TransferJob.STATUS_DONE }.map { it.handle }.toSet()
