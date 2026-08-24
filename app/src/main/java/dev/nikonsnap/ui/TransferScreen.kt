package dev.nikonsnap.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.nikonsnap.data.TransferJob
import java.util.Locale

/**
 * Transfer screen: the main view shows ONLY tasks that are still in
 * progress (queued/downloading/paused/failed). Finished tasks move to the
 * history, reachable via the round history FAB at the bottom-right.
 * Colours: in-progress = theme yellow, done = green.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransferScreen(
    transfers: List<TransferJob>,
    onRetry: (Long) -> Unit,
    onCancel: (Long) -> Unit,
) {
    val active = transfers.filter { it.status != TransferJob.STATUS_DONE }
    val history = transfers.filter { it.status == TransferJob.STATUS_DONE }
    var showHistory by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        if (active.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "没有正在进行的任务\n在「相册」中选中照片即可下载",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(active, key = { it.id }) { job ->
                    TransferRow(job, onRetry, onCancel)
                }
            }
        }

        if (history.isNotEmpty()) {
            FloatingActionButton(
                onClick = { showHistory = true },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(20.dp),
                containerColor = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Icon(
                    Icons.Default.History,
                    contentDescription = "传输历史（${history.size}）",
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }

    if (showHistory) {
        ModalBottomSheet(onDismissRequest = { showHistory = false }) {
            Text(
                "传输历史（${history.size}）",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            LazyColumn(
                Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(history, key = { it.id }) { job ->
                    HistoryRow(job)
                }
            }
        }
    }
}

@Composable
private fun TransferRow(
    job: TransferJob,
    onRetry: (Long) -> Unit,
    onCancel: (Long) -> Unit,
) {
    val progress = if (job.totalBytes > 0) (job.transferredBytes.toFloat() / job.totalBytes).coerceIn(0f, 1f) else 0f
    val statusColor = when (job.status) {
        TransferJob.STATUS_FAILED -> MaterialTheme.colorScheme.error
        TransferJob.STATUS_PAUSED -> Color.Gray
        else -> MaterialTheme.colorScheme.primary // queued / downloading: yellow
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                job.filename,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            if (job.status == TransferJob.STATUS_FAILED) {
                IconButton(onClick = { onRetry(job.id) }) {
                    Icon(Icons.Default.Refresh, contentDescription = "重试", tint = statusColor)
                }
            }
            if (job.status != TransferJob.STATUS_DONE) {
                IconButton(onClick = { onCancel(job.id) }) {
                    Icon(Icons.Default.Close, contentDescription = "取消", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        LinearProgressIndicator(
            progress = { progress },
            color = statusColor,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.size(4.dp))
        Text(
            text = buildString {
                append(TransferJob.statusName(job.status))
                append("  ·  ")
                append(formatBytes(job.transferredBytes))
                append(" / ")
                append(formatBytes(job.totalBytes))
                if (job.status == TransferJob.STATUS_DOWNLOADING && progress > 0.02f) {
                    append("  ·  ")
                    append((progress * 100).toInt())
                    append("%")
                }
            },
            style = MaterialTheme.typography.labelSmall,
            color = statusColor,
        )
    }
}

@Composable
private fun HistoryRow(job: TransferJob) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.Default.CheckCircle,
            contentDescription = null,
            tint = Color(0xFF4CAF50),
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.size(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                job.filename,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
            )
            Text(
                text = "${formatBytes(job.totalBytes)} · ${formatTimestamp(job.finishedAt)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.US, "%.2f GB", bytes.toDouble() / (1L shl 30))
    bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes.toDouble() / (1L shl 20))
    bytes >= 1L shl 10 -> String.format(Locale.US, "%.0f KB", bytes.toDouble() / (1L shl 10))
    else -> "$bytes B"
}

private fun formatTimestamp(ms: Long): String {
    if (ms <= 0) return "-"
    val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    return sdf.format(java.util.Date(ms))
}
