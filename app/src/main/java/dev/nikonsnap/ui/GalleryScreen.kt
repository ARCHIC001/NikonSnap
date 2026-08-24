package dev.nikonsnap.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nikonsnap.camera.CameraFolder
import dev.nikonsnap.camera.CameraObject
import dev.nikonsnap.camera.CameraSession
import dev.nikonsnap.data.TransferJob

/**
 * Hierarchical gallery: shows folders first; tapping a folder loads only
 * that folder's photos (on-demand, so thousands of photos stay fast).
 */
@Composable
fun GalleryScreen(
    session: CameraSession,
    objects: List<CameraObject>,
    folders: List<CameraFolder>,
    folderPath: List<CameraFolder>,
    loading: Boolean,
    downloadedHandles: Set<Long>,
    connected: Boolean,
    onDownloadSelected: (List<CameraObject>) -> Unit,
    onRefresh: () -> Unit,
    onEnterFolder: (CameraFolder) -> Unit,
    onGoUp: () -> Unit,
    onGoRoot: () -> Unit,
) {
    var selection by remember { mutableStateOf<Set<Long>>(emptySet()) }

    Column(Modifier.fillMaxSize()) {
        // Breadcrumb bar: 根 / DCIM / 100Z8_01
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (folderPath.isNotEmpty()) {
                IconButton(onClick = onGoUp) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "上一级")
                }
            }
            androidx.compose.foundation.layout.Row(
                Modifier.horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                    androidx.compose.foundation.text.BasicText(
                        text = "根目录",
                        style = MaterialTheme.typography.labelLarge.copy(
                            color = if (folderPath.isEmpty()) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = if (folderPath.isEmpty()) FontWeight.Bold else FontWeight.Normal,
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = folderPath.isNotEmpty()) { onGoRoot() }
                            .padding(4.dp),
                    )
                    folderPath.forEach { folder ->
                        Text(" / ", style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        androidx.compose.foundation.text.BasicText(
                            text = folder.name,
                            style = MaterialTheme.typography.labelLarge.copy(
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                            modifier = Modifier.padding(4.dp),
                        )
                    }
                }
            }

        // Action row
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = buildString {
                    if (folders.isNotEmpty()) append("${folders.size} 个文件夹 · ")
                    append("${objects.size} 个文件")
                },
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            if (selection.isNotEmpty()) {
                Button(onClick = {
                    val selected = objects.filter { it.handle in selection }
                    selection = emptySet()
                    onDownloadSelected(selected)
                }) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("下载所选 (${selection.size})")
                }
            } else {
                Button(onClick = onRefresh) { Text("刷新") }
            }
        }

        if (loading && folders.isEmpty() && objects.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "正在加载…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (folders.isEmpty() && objects.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    if (connected) "此文件夹为空"
                    else "暂无内容\n连接相机后即可浏览",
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
                items(folders, key = { "f${it.handle}" }) { folder ->
                    FolderTile(folder = folder, onClick = { onEnterFolder(folder) })
                }
                items(objects, key = { "o${it.handle}" }) { obj ->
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
private fun FolderTile(folder: CameraFolder, onClick: () -> Unit) {
    Column(
        Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Default.Folder,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(36.dp),
        )
        Spacer(Modifier.size(6.dp))
        Text(
            folder.name,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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
