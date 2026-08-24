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
import androidx.compose.foundation.lazy.grid.GridItemSpan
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
import androidx.compose.material3.FilterChip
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
import dev.nikonsnap.ptpip.PtpObjectFormat

/** Photo formats (PTP codes) treated as still images. */
private fun isPhotoFormat(f: Int): Boolean =
    f == PtpObjectFormat.EXIF_JPEG || f == PtpObjectFormat.NEF ||
        f == PtpObjectFormat.UNDEFINED || f == 0x380D || f == 0x380B

/** Video formats (PTP codes) treated as movies. */
private fun isVideoFormat(f: Int): Boolean =
    f == PtpObjectFormat.MOV || f == 0xB982 // QuickTime, MP4

private enum class MediaFilter(val label: String) {
    ALL("全部"), PHOTO("照片"), VIDEO("视频");

    fun matches(fmt: Int): Boolean = when (this) {
        ALL -> true
        PHOTO -> isPhotoFormat(fmt)
        VIDEO -> isVideoFormat(fmt)
    }
}

private enum class SortMode(val label: String, val grouped: Boolean) {
    TIME_DESC("时间降序", true),
    TIME_ASC("时间升序", true),
    NAME("文件名", false);
}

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
    storages: List<dev.nikonsnap.camera.CameraStorage>,
    downloadedHandles: Set<Long>,
    connected: Boolean,
    onDownloadSelected: (List<CameraObject>) -> Unit,
    onRefresh: () -> Unit,
    onEnterFolder: (CameraFolder) -> Unit,
    onGoUp: () -> Unit,
    onGoRoot: () -> Unit,
) {
    var selection by remember { mutableStateOf<Set<Long>>(emptySet()) }

    // Filter/sort state; reset when the folder changes.
    var mediaFilter by remember(folderPath) { mutableStateOf(MediaFilter.ALL) }
    var formatFilter by remember(folderPath, mediaFilter) { mutableStateOf<Int?>(null) }
    var sortMode by remember(folderPath) { mutableStateOf(SortMode.TIME_DESC) }

    val availableFormats = remember(objects, mediaFilter) {
        objects.map { it.format }.distinct().filter { mediaFilter.matches(it) }.sorted()
    }

    val visibleObjects = remember(objects, mediaFilter, formatFilter, sortMode) {
        val list = objects.filter { mediaFilter.matches(it.format) }
            .filter { formatFilter == null || it.format == formatFilter }
        when (sortMode) {
            SortMode.TIME_DESC -> list.sortedByDescending { it.captureDate }
            SortMode.TIME_ASC -> list.sortedBy { it.captureDate }
            SortMode.NAME -> list.sortedBy { it.filename }
        }
    }

    // Date groups (only for time sort): "2026:08:01" → list of objects.
    val dateGroups: List<Pair<String, List<CameraObject>>> =
        remember(visibleObjects, sortMode) {
            if (!sortMode.grouped) emptyList()
            else visibleObjects.groupBy { it.captureDate.take(10) }
                .toList()
                .sortedBy { it.first }
                .let { if (sortMode == SortMode.TIME_DESC) it.reversed() else it }
        }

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

        // Filter row: media type (照片/视频) + sort mode
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            MediaFilter.entries.forEach { m ->
                FilterChip(
                    selected = mediaFilter == m,
                    onClick = {
                        mediaFilter = m
                        formatFilter = null
                    },
                    label = { Text(m.label) },
                )
            }
            Text(
                "|", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SortMode.entries.forEach { s ->
                FilterChip(
                    selected = sortMode == s,
                    onClick = { sortMode = s },
                    label = { Text(s.label) },
                )
            }
        }

        // Format chips: only formats present in this folder are shown.
        if (availableFormats.isNotEmpty() && mediaFilter != MediaFilter.ALL) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                availableFormats.forEach { fmt ->
                    FilterChip(
                        selected = formatFilter == fmt,
                        onClick = { formatFilter = if (formatFilter == fmt) null else fmt },
                        label = { Text(PtpObjectFormat.shortName(fmt)) },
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
                    append("${visibleObjects.size} 个文件")
                },
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            if (selection.isNotEmpty()) {
                Button(onClick = {
                    val selected = visibleObjects.filter { it.handle in selection }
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
        } else if (folders.isEmpty() && visibleObjects.isEmpty()) {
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
                if (folderPath.isEmpty() && storages.isNotEmpty() && folders.isNotEmpty()) {
                    // Root view: group folders by card slot, storage header per slot.
                    val byStorage = folders.groupBy { it.storageId }
                    storages.forEachIndexed { index, storage ->
                        val slotFolders = byStorage[storage.id] ?: return@forEachIndexed
                        item(key = "s${storage.id}", span = { GridItemSpan(maxLineSpan) }) {
                            StorageHeader(slot = index + 1, storage = storage)
                        }
                        items(slotFolders, key = { "f${it.handle}" }) { folder ->
                            FolderTile(folder = folder, onClick = { onEnterFolder(folder) })
                        }
                    }
                } else {
                    items(folders, key = { "f${it.handle}" }) { folder ->
                        FolderTile(folder = folder, onClick = { onEnterFolder(folder) })
                    }
                }
                if (dateGroups.isEmpty()) {
                    items(visibleObjects, key = { "o${it.handle}" }) { obj ->
                        ObjectGridItem(
                            session = session, obj = obj,
                            selected = obj.handle in selection,
                            downloaded = obj.handle in downloadedHandles,
                            onToggle = {
                                selection = if (obj.handle in selection) selection - obj.handle
                                else selection + obj.handle
                            },
                        )
                    }
                } else {
                    dateGroups.forEach { (date, groupItems) ->
                        item(key = "d$date", span = { GridItemSpan(maxLineSpan) }) {
                            DateHeader(date)
                        }
                        items(groupItems, key = { "o${it.handle}" }) { obj ->
                            ObjectGridItem(
                                session = session, obj = obj,
                                selected = obj.handle in selection,
                                downloaded = obj.handle in downloadedHandles,
                                onToggle = {
                                    selection = if (obj.handle in selection) selection - obj.handle
                                    else selection + obj.handle
                                },
                            )
                        }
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
private fun ObjectGridItem(
    session: CameraSession,
    obj: CameraObject,
    selected: Boolean,
    downloaded: Boolean,
    onToggle: () -> Unit,
) {
    GridItem(
        obj = obj,
        selected = selected,
        downloaded = downloaded,
        onClick = onToggle,
    ) {
        CameraThumbnail(session, obj.handle, modifier = Modifier.fillMaxSize())
    }
}

/** Full-width storage (card slot) separator, e.g. "卡槽 1 · CFexpress Card". */
@Composable
private fun StorageHeader(slot: Int, storage: dev.nikonsnap.camera.CameraStorage) {
    val label = buildString {
        append("卡槽 $slot")
        if (storage.description.isNotBlank()) {
            append(" · ")
            append(storage.description)
        }
        if (storage.volumeLabel.isNotBlank()) {
            append(" · ")
            append(storage.volumeLabel)
        }
        if (storage.maxBytes > 0) {
            append(" · ")
            append(storage.maxGb)
        }
    }
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp),
    )
}

/** Full-width date separator, e.g. "2026-08-01". */
@Composable
private fun DateHeader(date: String) {
    Text(
        text = date.replace(':', '-'),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp),
    )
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
