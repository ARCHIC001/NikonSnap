package dev.nikonsnap.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.nikonsnap.data.TransferJob
import java.util.Locale

/** Download queue: progress, speed, pause/resume and cancel. */
@Composable
fun TransferScreen(
    transfers: List<TransferJob>,
    onRetry: (Long) -> Unit,
    onCancel: (Long) -> Unit,
) {
    if (transfers.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                "暂无传输任务\n在「相册」中选中照片即可下载",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(transfers, key = { it.id }) { job ->
            TransferRow(job, onRetry, onCancel)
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
                    Icon(Icons.Default.Refresh, contentDescription = "重试", tint = MaterialTheme.colorScheme.primary)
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
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.US, "%.2f GB", bytes.toDouble() / (1L shl 30))
    bytes >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", bytes.toDouble() / (1L shl 20))
    bytes >= 1L shl 10 -> String.format(Locale.US, "%.0f KB", bytes.toDouble() / (1L shl 10))
    else -> "$bytes B"
}
