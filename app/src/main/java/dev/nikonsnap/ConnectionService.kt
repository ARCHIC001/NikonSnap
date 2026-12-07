package dev.nikonsnap

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * Foreground service keeping the process (and therefore the camera PTP
 * session) alive while the app is in the background, so switching apps never
 * drops the connection. The notification also makes the active connection
 * (or hotspot loss) visible in the status bar.
 */
class ConnectionService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_STATUS_TEXT) ?: DEFAULT_STATUS_TEXT
        val notification = buildNotification(text)
        startForeground(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        return START_STICKY
    }

    private fun buildNotification(statusText: String): Notification {
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID, "相机连接", NotificationManager.IMPORTANCE_LOW,
        )
        manager.createNotificationChannel(channel)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("NikonSnap")
            .setContentText(statusText)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "camera_connection"
        private const val NOTIFICATION_ID = 1001
        private const val EXTRA_STATUS_TEXT = "status_text"
        private const val DEFAULT_STATUS_TEXT = "正在保持与相机的连接"

        fun start(context: Context, statusText: String = DEFAULT_STATUS_TEXT) {
            try {
                val intent = Intent(context, ConnectionService::class.java).apply {
                    putExtra(EXTRA_STATUS_TEXT, statusText)
                }
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, ConnectionService::class.java))
            } catch (_: Exception) {
            }
        }
    }
}
