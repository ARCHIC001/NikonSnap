package dev.nikonsnap.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nikonsnap.camera.CameraCapabilities
import dev.nikonsnap.camera.CameraFolder
import dev.nikonsnap.camera.CameraObject
import dev.nikonsnap.camera.CameraSession
import dev.nikonsnap.camera.CameraStorage
import dev.nikonsnap.ptpip.PtpObjectFormat
import dev.nikonsnap.ui.components.CameraLcdScaleTicks
import dev.nikonsnap.ui.components.GlassDivider
import dev.nikonsnap.ui.components.GlassFilterPill
import dev.nikonsnap.ui.components.LiquidGlassCard
import dev.nikonsnap.ui.components.LiquidGlassIconButton
import dev.nikonsnap.ui.components.LiquidGlassPillBadge
import dev.nikonsnap.ui.components.LiquidGlassSecondaryButton
import dev.nikonsnap.ui.components.LiquidGlassSegmentedControl
import dev.nikonsnap.ui.components.LuminousGradientButton
import dev.nikonsnap.ui.components.rememberCameraHaptics
import dev.nikonsnap.ui.theme.MixedText
import dev.nikonsnap.ui.theme.NikonsnapColors
import dev.nikonsnap.ui.theme.NikonsnapType
import java.util.Locale

enum class GalleryMediaTab(val label: String) {
    PHOTO("照片"),
    VIDEO("视频");

    fun matches(obj: CameraObject): Boolean = when (this) {
        PHOTO -> !obj.isVideo
        VIDEO -> obj.isVideo
    }
}

enum class GallerySortMode(val label: String, val grouped: Boolean) {
    TIME_ASC("时间升序", true),
    TIME_DESC("时间降序", true),
    NAME("文件名", false);
}

data class GalleryFilterState(
    val mediaTab: GalleryMediaTab = GalleryMediaTab.PHOTO,
    val onlyCameraMarked: Boolean = false,
    val formatFilter: String? = null,
    val sortMode: GallerySortMode = GallerySortMode.TIME_ASC,
)

/**
 * Liquid Glass gallery:
 * strictly separated Photo and Video tabs at top level, optional camera-marked filter
 * inside the Filter & Sort sheet, luminous storage slot cards, contact sheet grid,
 * and independent preview/download triggers per media type.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GalleryScreen(
    session: CameraSession,
    objects: List<CameraObject>,
    folders: List<CameraFolder>,
    folderPath: List<CameraFolder>,
    loading: Boolean,
    storages: List<CameraStorage>,
    capabilities: CameraCapabilities,
    accessDeniedHint: Boolean,
    transferQueueObjects: List<CameraObject>,
    transferQueueLoading: Boolean,
    transferQueueError: String?,
    downloadedHandles: Set<Long>,
    connected: Boolean,
    selection: Set<Long>,
    selectionMode: Boolean,
    previewOpen: Boolean,
    filterState: GalleryFilterState = GalleryFilterState(),
    onFilterChange: ((GalleryFilterState) -> GalleryFilterState) -> Unit = {},
    onSelectionChange: (Set<Long>, Boolean) -> Unit,
    onOpenPreview: (List<CameraObject>, Int) -> Unit,
    onDownloadSelected: (List<CameraObject>) -> Unit,
    onRefresh: () -> Unit,
    onLoadTransferList: () -> Unit,
    onEnterFolder: (CameraFolder) -> Unit,
    onGoUp: () -> Unit,
    onGoRoot: () -> Unit,
) {
    val p = NikonsnapColors
    val haptics = rememberCameraHaptics()
    val mediaTab = filterState.mediaTab
    val onlyCameraMarked = filterState.onlyCameraMarked
    val formatFilter = filterState.formatFilter
    val sortMode = filterState.sortMode
    var showFilterSheet by remember { mutableStateOf(false) }

    val activeObjects = if (onlyCameraMarked) transferQueueObjects else objects
    val activeFolders = if (onlyCameraMarked) emptyList() else folders
    val activeLoading = if (onlyCameraMarked) transferQueueLoading else loading

    LaunchedEffect(onlyCameraMarked, connected) {
        if (connected && onlyCameraMarked) {
            onLoadTransferList()
        }
    }

    val tabObjects = remember(activeObjects, mediaTab) {
        activeObjects.filter { mediaTab.matches(it) }
    }

    val availableFormats = remember(tabObjects) {
        tabObjects.map { it.formatBadgeLabel }
            .distinct()
            .sorted()
    }

    val visibleObjects = remember(tabObjects, formatFilter, sortMode) {
        val list = tabObjects.filter { formatFilter == null || it.formatBadgeLabel == formatFilter }
        when (sortMode) {
            GallerySortMode.TIME_ASC -> list.sortedWith(compareBy<CameraObject> { it.captureDate }.thenBy { it.handle })
            GallerySortMode.TIME_DESC -> list.sortedWith(compareByDescending<CameraObject> { it.captureDate }.thenByDescending { it.handle })
            GallerySortMode.NAME -> list.sortedBy { it.filename }
        }
    }

    val dateGroups: List<Pair<String, List<CameraObject>>> =
        remember(visibleObjects, sortMode) {
            if (!sortMode.grouped) emptyList()
            else visibleObjects.groupBy { extractDateGroupKey(it.captureDate) }
                .toList()
                .sortedBy { it.first }
                .let { if (sortMode == GallerySortMode.TIME_DESC) it.reversed() else it }
        }

    val orderedObjects = remember(visibleObjects, dateGroups) {
        if (dateGroups.isEmpty()) visibleObjects else dateGroups.flatMap { it.second }
    }

    val inSelection = selectionMode || selection.isNotEmpty()
    val hasActiveFilter = onlyCameraMarked || formatFilter != null || sortMode != GallerySortMode.TIME_ASC

    BackHandler(enabled = inSelection && !previewOpen) {
        onSelectionChange(emptySet(), false)
    }

    Box(Modifier.fillMaxSize().statusBarsPadding()) {
        Column(Modifier.fillMaxSize()) {
            // Spacious Top Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!onlyCameraMarked && folderPath.isNotEmpty()) {
                    LiquidGlassIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回上一级",
                        onClick = onGoUp,
                        size = 40.dp,
                    )
                    Spacer(Modifier.width(12.dp))
                }

                Column(modifier = Modifier.weight(1f)) {
                    if (!onlyCameraMarked && folderPath.isNotEmpty()) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "全部存储",
                                style = NikonsnapType.caption,
                                color = p.sky,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onGoRoot() }
                                    .padding(vertical = 1.dp),
                            )
                            folderPath.dropLast(1).forEach { folder ->
                                Text(" / ", style = NikonsnapType.caption, color = p.inkTertiary)
                                MixedText(
                                    text = folder.name,
                                    style = NikonsnapType.caption,
                                    color = p.inkSecondary,
                                )
                            }
                        }
                    } else {
                        val subtitle = buildString {
                            if (onlyCameraMarked) {
                                append("机内标记待传 · ${mediaTab.label}")
                            } else if (storages.isNotEmpty()) {
                                append("已识别 ${storages.size} 张存储卡")
                            } else {
                                append("相机相册")
                            }
                            if (visibleObjects.isNotEmpty()) {
                                append(" · ${visibleObjects.size} 项")
                            }
                        }
                        MixedText(
                            text = subtitle,
                            style = NikonsnapType.caption,
                            color = p.inkSecondary,
                            maxLines = 1,
                        )
                    }

                    val title = if (!onlyCameraMarked && folderPath.isNotEmpty()) {
                        folderPath.last().name
                    } else {
                        "相册"
                    }
                    MixedText(
                        text = title,
                        style = NikonsnapType.pageTitle,
                        color = p.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LiquidGlassIconButton(
                        icon = Icons.Rounded.Tune,
                        contentDescription = "筛选与排序",
                        onClick = { showFilterSheet = true },
                        size = 40.dp,
                        hasLiveDot = hasActiveFilter,
                    )
                    if (orderedObjects.isNotEmpty() && !inSelection) {
                        LiquidGlassIconButton(
                            icon = Icons.Rounded.Checklist,
                            contentDescription = "多选",
                            onClick = { onSelectionChange(selection, true) },
                            size = 40.dp,
                        )
                    }
                    LiquidGlassIconButton(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = "刷新",
                        onClick = {
                            if (onlyCameraMarked) onLoadTransferList() else onRefresh()
                        },
                        size = 40.dp,
                    )
                }
            }

            // Gliding Liquid Glass Photo / Video Top-Level Tab Separation
            if (connected) {
                val photoCount = activeObjects.count { !it.isVideo }
                val videoCount = activeObjects.count { it.isVideo }
                LiquidGlassSegmentedControl(
                    items = listOf(
                        GalleryMediaTab.PHOTO.label to photoCount.takeIf { it > 0 }?.toString(),
                        GalleryMediaTab.VIDEO.label to videoCount.takeIf { it > 0 }?.toString(),
                    ),
                    selectedIndex = mediaTab.ordinal,
                    onSelect = { idx ->
                        val nextTab = GalleryMediaTab.entries[idx]
                        if (nextTab != mediaTab) {
                            onFilterChange { it.copy(mediaTab = nextTab, formatFilter = null) }
                        }
                        onSelectionChange(emptySet(), false)
                    },
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }

            // Active Filter Indicator Pill Strip
            if (hasActiveFilter) {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .clip(CircleShape)
                        .background(Brush.verticalGradient(listOf(p.glassFillTop, p.glassFillBottom)))
                        .border(0.75.dp, Brush.verticalGradient(listOf(p.glassBorderTop, p.glassBorderBottom)), CircleShape)
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val activeDesc = buildList {
                        if (onlyCameraMarked) add("仅看机内标记")
                        formatFilter?.let { add(it) }
                        if (sortMode != GallerySortMode.TIME_ASC) add(sortMode.label)
                    }.joinToString(" · ")
                    MixedText(
                        text = "当前筛选 · $activeDesc",
                        style = NikonsnapType.caption,
                        color = p.ink,
                        maxLines = 1,
                    )
                    Text(
                        text = "重置",
                        style = NikonsnapType.caption,
                        color = p.sky,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable {
                                onFilterChange {
                                    it.copy(
                                        onlyCameraMarked = false,
                                        formatFilter = null,
                                        sortMode = GallerySortMode.TIME_ASC,
                                    )
                                }
                            }
                            .padding(horizontal = 6.dp),
                    )
                }
            }

            // AccessDenied banner for bodies restricting direct folder browsing
            if (!onlyCameraMarked && accessDeniedHint) {
                Spacer(Modifier.height(8.dp))
                LiquidGlassCard(
                    modifier = Modifier.padding(horizontal = 20.dp),
                    cornerRadius = 18.dp,
                    contentPadding = PaddingValues(14.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MixedText(
                            text = "相机限制直接读取目录，可在机内选择「发送至智能设备」后打开筛选中的「仅看机内标记」。",
                            style = NikonsnapType.caption,
                            color = p.inkSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        LiquidGlassSecondaryButton(
                            text = "仅看标记",
                            compact = true,
                            onClick = {
                                onFilterChange { it.copy(onlyCameraMarked = true, formatFilter = null) }
                            },
                        )
                    }
                }
            }

            Spacer(Modifier.height(6.dp))

            // Main Gallery Content / Contact Sheet Grid
            if (activeLoading && activeFolders.isEmpty() && activeObjects.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(bottom = 100.dp), contentAlignment = Alignment.Center) {
                    Text("正在读取存储卡内容…", style = NikonsnapType.body, color = p.inkSecondary)
                }
            } else if (onlyCameraMarked && transferQueueError != null) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(horizontal = 28.dp, vertical = 24.dp)
                        .padding(bottom = 96.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    LiquidGlassCard {
                        MixedText(
                            text = transferQueueError,
                            style = NikonsnapType.body,
                            color = p.inkSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            } else if (activeFolders.isEmpty() && visibleObjects.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 28.dp)
                        .padding(bottom = 100.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    LiquidGlassCard(cornerRadius = 24.dp) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            LiquidGlassPillBadge(
                                text = if (!connected) "等待连接相机" else "暂无${mediaTab.label}",
                            )
                            Spacer(Modifier.height(10.dp))
                            MixedText(
                                text = when {
                                    !connected -> "先前往「连接」页面配对你的尼康相机，即可高速浏览全卡照片与视频"
                                    onlyCameraMarked ->
                                        "机内标记列表中暂无${mediaTab.label}，在相机回放菜单选定后点击刷新即可"
                                    else -> "当前目录或筛选条件下没有可显示的${mediaTab.label}"
                                },
                                style = NikonsnapType.caption,
                                color = p.inkSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(
                        start = 4.dp,
                        end = 4.dp,
                        top = 4.dp,
                        bottom = if (inSelection) 180.dp else 114.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (!onlyCameraMarked) {
                        if (folderPath.isEmpty() && storages.isNotEmpty() && activeFolders.isNotEmpty()) {
                            val byStorage = activeFolders.groupBy { it.storageId }
                            storages.forEachIndexed { index, storage ->
                                val slotFolders = byStorage[storage.id] ?: return@forEachIndexed
                                item(key = "slot${storage.id}", span = { GridItemSpan(maxLineSpan) }) {
                                    StorageGlassCard(
                                        slot = index + 1,
                                        storage = storage,
                                        folders = slotFolders,
                                        onEnterFolder = onEnterFolder,
                                    )
                                }
                            }
                        } else if (activeFolders.isNotEmpty()) {
                            item(key = "subfolders-card", span = { GridItemSpan(maxLineSpan) }) {
                                LiquidGlassCard(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                    cornerRadius = 22.dp,
                                    contentPadding = PaddingValues(vertical = 6.dp, horizontal = 16.dp),
                                ) {
                                    activeFolders.forEachIndexed { idx, folder ->
                                        FolderListRow(
                                            folder = folder,
                                            onClick = { onEnterFolder(folder) },
                                        )
                                        if (idx < activeFolders.lastIndex) {
                                            GlassDivider()
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (dateGroups.isEmpty()) {
                        itemsIndexed(orderedObjects, key = { _, it -> "o${it.handle}" }) { idx, obj ->
                            ObjectGridItem(
                                session = session,
                                obj = obj,
                                selected = obj.handle in selection,
                                downloaded = obj.handle in downloadedHandles,
                                onClick = {
                                    if (inSelection) {
                                        haptics.dialDetent()
                                        onSelectionChange(toggleHandle(selection, obj.handle), selectionMode)
                                    } else {
                                        onOpenPreview(orderedObjects, idx)
                                    }
                                },
                                onLongClick = {
                                    haptics.mechanicalToggle()
                                    onSelectionChange(selection + obj.handle, true)
                                },
                            )
                        }
                    } else {
                        var runningOffset = 0
                        dateGroups.forEach { (date, groupItems) ->
                            val groupBase = runningOffset
                            runningOffset += groupItems.size
                            item(key = "d$date", span = { GridItemSpan(maxLineSpan) }) {
                                DateGroupHeader(date = date, count = groupItems.size)
                            }
                            itemsIndexed(groupItems, key = { _, it -> "o${it.handle}" }) { localIdx, obj ->
                                val globalIdx = groupBase + localIdx
                                ObjectGridItem(
                                    session = session,
                                    obj = obj,
                                    selected = obj.handle in selection,
                                    downloaded = obj.handle in downloadedHandles,
                                    onClick = {
                                        if (inSelection) {
                                            haptics.dialDetent()
                                            onSelectionChange(toggleHandle(selection, obj.handle), selectionMode)
                                        } else {
                                            onOpenPreview(orderedObjects, globalIdx)
                                        }
                                    },
                                    onLongClick = {
                                        haptics.mechanicalToggle()
                                        onSelectionChange(selection + obj.handle, true)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        // Contextual Liquid Glass Multi-Select Dock floating above Navigation Dock
        AnimatedVisibility(
            visible = inSelection && !previewOpen,
            enter = slideInVertically { it / 2 } + fadeIn(),
            exit = slideOutVertically { it / 2 } + fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 82.dp, start = 18.dp, end = 18.dp),
        ) {
            val allSelected = orderedObjects.isNotEmpty() && orderedObjects.all { it.handle in selection }
            Surface(
                shape = CircleShape,
                color = p.sheetSurface,
                border = BorderStroke(0.75.dp, Brush.verticalGradient(listOf(p.glassBorderTop, p.glassBorderBottom))),
                shadowElevation = 12.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IconButton(onClick = {
                        val nextSet = if (allSelected) emptySet() else orderedObjects.map { it.handle }.toSet()
                        onSelectionChange(nextSet, selectionMode)
                    }) {
                        Icon(
                            Icons.Rounded.SelectAll,
                            contentDescription = if (allSelected) "取消全选" else "全选",
                            tint = p.ink,
                        )
                    }
                    IconButton(onClick = {
                        onSelectionChange(emptySet(), false)
                    }) {
                        Icon(Icons.Rounded.Close, contentDescription = "退出多选", tint = p.inkSecondary)
                    }
                    Spacer(Modifier.width(4.dp))
                    LuminousGradientButton(
                        text = if (mediaTab == GalleryMediaTab.PHOTO) {
                            "下载照片 (${selection.size})"
                        } else {
                            "下载视频 (${selection.size})"
                        },
                        enabled = selection.isNotEmpty(),
                        icon = Icons.Rounded.Download,
                        warm = true,
                        onClick = {
                            val selected = orderedObjects.filter { it.handle in selection }
                            onDownloadSelected(selected)
                        },
                        modifier = Modifier.height(44.dp),
                    )
                }
            }
        }
    }

    // Liquid Glass Filter & Sort Bottom Sheet
    if (showFilterSheet) {
        ModalBottomSheet(
            onDismissRequest = { showFilterSheet = false },
            containerColor = p.sheetSurface,
            contentColor = p.ink,
            shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 26.dp),
            ) {
                Text("筛选与排序", style = NikonsnapType.sectionTitle, color = p.ink)
                Spacer(Modifier.height(14.dp))

                Text("来源范围", style = NikonsnapType.caption, color = p.inkSecondary)
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GlassFilterPill(
                        label = "当前目录",
                        selected = !onlyCameraMarked,
                        onClick = {
                            onFilterChange { it.copy(onlyCameraMarked = false, formatFilter = null) }
                            onSelectionChange(emptySet(), false)
                        },
                    )
                    GlassFilterPill(
                        label = "仅看机内标记",
                        selected = onlyCameraMarked,
                        onClick = {
                            onFilterChange { it.copy(onlyCameraMarked = true, formatFilter = null) }
                            onSelectionChange(emptySet(), false)
                        },
                    )
                }

                if (availableFormats.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    Text("${mediaTab.label}格式", style = NikonsnapType.caption, color = p.inkSecondary)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        GlassFilterPill(
                            label = "全部格式",
                            selected = formatFilter == null,
                            onClick = { onFilterChange { it.copy(formatFilter = null) } },
                        )
                        availableFormats.forEach { fmtLabel ->
                            GlassFilterPill(
                                label = fmtLabel,
                                selected = formatFilter == fmtLabel,
                                tabular = true,
                                onClick = {
                                    onFilterChange { cur ->
                                        cur.copy(formatFilter = if (cur.formatFilter == fmtLabel) null else fmtLabel)
                                    }
                                },
                            )
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                Text("排列顺序", style = NikonsnapType.caption, color = p.inkSecondary)
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GallerySortMode.entries.forEach { s ->
                        GlassFilterPill(
                            label = s.label,
                            selected = sortMode == s,
                            onClick = { onFilterChange { it.copy(sortMode = s) } },
                        )
                    }
                }

                Spacer(Modifier.height(22.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    LiquidGlassSecondaryButton(
                        text = "重置",
                        enabled = hasActiveFilter,
                        onClick = {
                            onFilterChange {
                                it.copy(
                                    onlyCameraMarked = false,
                                    formatFilter = null,
                                    sortMode = GallerySortMode.TIME_ASC,
                                )
                            }
                        },
                        modifier = Modifier.weight(0.8f),
                    )
                    LuminousGradientButton(
                        text = "应用筛选",
                        onClick = { showFilterSheet = false },
                        modifier = Modifier.weight(1.2f),
                    )
                }
            }
        }
    }
}

@Composable
private fun StorageGlassCard(
    slot: Int,
    storage: CameraStorage,
    folders: List<CameraFolder>,
    onEnterFolder: (CameraFolder) -> Unit,
) {
    val p = NikonsnapColors
    val usedBytes = (storage.maxBytes - storage.freeBytes).coerceAtLeast(0L)
    val usedFrac = if (storage.maxBytes > 0L) (usedBytes.toFloat() / storage.maxBytes).coerceIn(0f, 1f) else 0f
    val freeGbText = if (storage.maxBytes > 0L) {
        String.format(Locale.US, "余 %.0f GB / %s", storage.freeBytes / 1_000_000_000.0, storage.maxGb)
    } else {
        storage.volumeLabel
    }

    LiquidGlassCard(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
        cornerRadius = 24.dp,
        contentPadding = PaddingValues(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LiquidGlassPillBadge("SLOT $slot", glowing = true, warm = slot == 1, cameraAccent = true)
                MixedText(
                    text = storage.displayDescription(),
                    style = NikonsnapType.sectionTitle,
                    color = p.ink,
                )
            }
            MixedText(
                text = freeGbText,
                style = NikonsnapType.caption,
                cameraAccent = true,
                color = p.inkSecondary,
            )
        }

        Spacer(Modifier.height(10.dp))

        // Quiet hairline capacity progress bar + classic Nikon LCD scale ticks
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.5.dp)
                .clip(CircleShape)
                .background(p.hairline),
        ) {
            if (usedFrac > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(usedFrac)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(
                            if (slot == 1) p.goldStart
                            else p.inkSecondary.copy(alpha = 0.65f)
                        ),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        CameraLcdScaleTicks()

        Spacer(Modifier.height(10.dp))
        GlassDivider()

        folders.forEachIndexed { idx, folder ->
            FolderListRow(folder = folder, onClick = { onEnterFolder(folder) })
            if (idx < folders.lastIndex) {
                GlassDivider()
            }
        }
    }
}

@Composable
private fun FolderListRow(folder: CameraFolder, onClick: () -> Unit) {
    val p = NikonsnapColors
    val haptics = rememberCameraHaptics()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                haptics.mechanicalToggle()
                onClick()
            }
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(p.hairline)
                .border(0.75.dp, p.hairline, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Folder,
                contentDescription = null,
                tint = p.ink,
                modifier = Modifier.size(19.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        MixedText(
            text = folder.name,
            style = NikonsnapType.telemetryMedium,
            color = p.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = "进入文件夹",
            tint = p.inkTertiary,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun DateGroupHeader(date: String, count: Int) {
    val p = NikonsnapColors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        MixedText(
            text = date.replace(':', '-'),
            style = NikonsnapType.telemetrySmall,
            color = p.ink,
        )
        LiquidGlassPillBadge("$count 项")
    }
}

private fun toggleHandle(set: Set<Long>, handle: Long): Set<Long> =
    if (handle in set) set - handle else set + handle

internal fun extractDateGroupKey(captureDate: String): String {
    val trimmed = captureDate.trim()
    if (trimmed.isEmpty()) return "未知日期"
    if (trimmed.length >= 9 && trimmed[8] == 'T') {
        return "${trimmed.substring(0, 4)}-${trimmed.substring(4, 6)}-${trimmed.substring(6, 8)}"
    }
    return trimmed.take(10).replace(':', '-')
}

@Composable
private fun ObjectGridItem(
    session: CameraSession,
    obj: CameraObject,
    selected: Boolean,
    downloaded: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    GridItem(
        obj = obj,
        selected = selected,
        downloaded = downloaded,
        onClick = onClick,
        onLongClick = onLongClick,
    ) {
        CameraThumbnail(
            session = session,
            handle = obj.handle,
            preferHdr = obj.isHdrPhoto,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GridItem(
    obj: CameraObject,
    selected: Boolean,
    downloaded: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val p = NikonsnapColors
    val scale by animateFloatAsState(
        targetValue = if (selected) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 460f),
        label = "cell-scale",
    )
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(p.thumbPlaceholder)
            .border(
                width = if (selected) 2.dp else 0.dp,
                color = if (selected) p.goldStart else Color.Transparent,
                shape = shape,
            )
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        content()
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(5.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color.Black.copy(alpha = 0.58f))
                .padding(horizontal = 5.dp, vertical = 1.5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (obj.isVideo) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(12.dp),
                )
            }
            Text(
                text = obj.formatBadgeLabel,
                style = NikonsnapType.microStamp,
                color = Color.White,
            )
            if (obj.isHdrPhoto) {
                Text(
                    text = "HDR",
                    style = NikonsnapType.microStamp,
                    color = p.goldStart,
                )
            }
        }
        if (downloaded) {
            Icon(
                Icons.Rounded.CheckCircle,
                contentDescription = "已下载",
                tint = p.success,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .size(18.dp),
            )
        }
        if (selected) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(5.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(p.goldStart),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Check,
                    contentDescription = "已选择",
                    tint = p.onGold,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}
