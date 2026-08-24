package dev.nikonsnap.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.nikonsnap.camera.SessionState

/** Landing screen: current Wi-Fi, camera session status, guided actions. */
@Composable
fun ConnectScreen(
    wifiSsid: String?,
    onWifi: Boolean,
    onCameraNetwork: Boolean,
    sessionState: SessionState,
    battery: Int?,
    connecting: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onReconnect: () -> Unit,
    onOpenWifiSettings: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(32.dp))
        Icon(
            Icons.Default.CameraAlt,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(64.dp),
        )
        Spacer(Modifier.height(8.dp))
        Text("Nikonsnap", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(
            "尼康 Z 系列 Wi-Fi 图传",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(32.dp))

        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
        ) {
            Column(Modifier.padding(16.dp)) {
                StatusLine(
                    label = "Wi-Fi",
                    detail = wifiDetail(wifiSsid, onWifi),
                    icon = { Icon(Icons.Default.Wifi, null, Modifier.size(20.dp)) },
                )
                Spacer(Modifier.height(8.dp))
                StatusLine(
                    label = "相机",
                    detail = sessionDetail(sessionState, onCameraNetwork),
                    icon = { Icon(Icons.Default.CameraAlt, null, Modifier.size(20.dp)) },
                )
                if (battery != null) {
                    Spacer(Modifier.height(8.dp))
                    StatusLine(
                        label = "电量",
                        detail = "$battery%",
                        icon = { Icon(Icons.Default.BatteryFull, null, Modifier.size(20.dp)) },
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))

        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
            ),
        ) {
            Column(Modifier.padding(12.dp)) {
                Text(
                    "⚠️ 连接相机热点后，系统会弹出「此网络无法访问互联网」提示——请务必选择「保持连接 / 仍然连接」，否则几秒后手机会自动切回其他 Wi-Fi。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        when {
            connecting -> {
                CircularProgressIndicator()
                Spacer(Modifier.height(8.dp))
                Text("正在连接相机…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            sessionState is SessionState.Connected -> {
                Button(onClick = onDisconnect, modifier = Modifier.fillMaxWidth()) {
                    Text("断开连接")
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "已连接 ${sessionState.model}，点击「相册」浏览并下载照片",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            sessionState is SessionState.Reconnecting -> {
                CircularProgressIndicator()
                Spacer(Modifier.height(8.dp))
                Text("连接中断，第 ${sessionState.attempt} 次重连…")
            }
            onCameraNetwork -> {
                // On the camera hotspot but session not up yet
                Button(onClick = onConnect, modifier = Modifier.fillMaxWidth()) {
                    Text("连接相机")
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "已连接到相机热点，点击上方按钮建立连接",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> {
                OutlinedButton(onClick = onOpenWifiSettings, modifier = Modifier.fillMaxWidth()) {
                    Text("打开系统 Wi-Fi 设置")
                }
                Spacer(Modifier.height(8.dp))
                Button(onClick = onConnect, modifier = Modifier.fillMaxWidth()) {
                    Text("连接相机")
                }
                if (sessionState is SessionState.Error) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onReconnect, modifier = Modifier.fillMaxWidth()) {
                        Text("重新连接上次相机")
                    }
                }
            }
        }

        Spacer(Modifier.height(32.dp))

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text("连接步骤", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text("1. 相机：MENU → 网络菜单 → 连接至智能设备 → Wi-Fi 连接（AP mode）→ 建立 Wi-Fi 连接")
                Spacer(Modifier.height(4.dp))
                Text("2. 相机屏幕将显示 SSID 与密码")
                Spacer(Modifier.height(4.dp))
                Text("3. 手机：系统 Wi-Fi 设置 → 选择相机 SSID → 输入密码")
                Spacer(Modifier.height(4.dp))
                Text("4. 尽快回到本应用（相机热点会超时自动关闭），自动或手动连接")
                Spacer(Modifier.height(12.dp))
                Text("连接失败排查", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text("• 相机热点约 1 分钟无连接会自动关闭 → 在相机上重新「建立 Wi-Fi 连接」")
                Spacer(Modifier.height(4.dp))
                Text("• 手机可能自动切回有网 Wi-Fi → 重连相机热点，提示「无互联网」时选择保持连接")
                Spacer(Modifier.height(4.dp))
                Text("• 确保 SnapBridge 等其他相机 App 已退出（相机同时只允许一个客户端）")
                Spacer(Modifier.height(8.dp))
                Text(
                    "提示：连接相机热点期间手机无法访问互联网，属正常现象。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StatusLine(
    label: String,
    detail: String,
    icon: @Composable () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        icon()
        Spacer(Modifier.size(8.dp))
        Text("$label：", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        Text(detail, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun wifiDetail(ssid: String?, onWifi: Boolean): String = when {
    ssid != null -> ssid
    onWifi -> "已连接 Wi-Fi（系统未提供 SSID）"
    else -> "未连接 Wi-Fi"
}

private fun sessionDetail(state: SessionState, onCameraNetwork: Boolean): String = when (state) {
    SessionState.Disconnected -> if (onCameraNetwork) "等待手动连接" else "未连接"
    SessionState.Discovering -> "正在查找相机…"
    SessionState.Connecting -> "正在建立会话…"
    is SessionState.Connected -> "${state.model} ${state.serial.takeLast(4)}"
    is SessionState.Reconnecting -> "重连中（${state.attempt}）"
    // On the camera hotspot but no session yet (e.g. a silent background
    // attempt failed): wait for the user to tap. Elsewhere, show the error.
    is SessionState.Error -> if (onCameraNetwork) "等待手动连接" else state.message
}
