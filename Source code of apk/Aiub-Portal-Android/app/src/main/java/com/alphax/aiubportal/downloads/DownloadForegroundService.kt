package com.alphax.aiubportal.downloads

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.alphax.aiubportal.MainActivity
import com.alphax.aiubportal.core.model.DownloadEntry
import com.alphax.aiubportal.core.model.DownloadPhase
import com.alphax.aiubportal.core.security.AppPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class DownloadForegroundService : Service() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var collectorStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_ABORT_TASK) {
            DownloadRepository.cancelTask(intent.getLongExtra("id", -1L))
            return START_NOT_STICKY
        }
        registerChannels(this)
        val initial = buildProgressNotification(DownloadRepository.entries.value)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(PROGRESS_NOTIFICATION_ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(PROGRESS_NOTIFICATION_ID, initial)
        }

        if (!collectorStarted) {
            collectorStarted = true
            uiScope.launch {
                DownloadRepository.entries.collectLatest { list ->
                    val running = list.any { it.phase == DownloadPhase.ACTIVE || it.phase == DownloadPhase.QUEUED }
                    if (running) {
                        notificationManager().notify(PROGRESS_NOTIFICATION_ID, buildProgressNotification(list))
                    } else {
                        notificationManager().cancel(PROGRESS_NOTIFICATION_ID)
                        stopSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun buildProgressNotification(list: List<DownloadEntry>): Notification {
        val active = list.filter { it.phase == DownloadPhase.ACTIVE || it.phase == DownloadPhase.QUEUED }
        val lead = active.firstOrNull()
        val header = if (active.size == 1) "Downloading ${lead?.title}" else "Downloading ${active.size} files"
        val received = active.sumOf { it.receivedBytes }
        val total = active.sumOf { it.totalSize }
        val percent = if (total > 0L) (received * 100L / total).toInt().coerceIn(0, 100) else 0

        val openFilesIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).putExtra("tab", "downloads"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ACTIVE)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(header)
            .setContentText(
                if (total > 0L) "$percent% · ${formatByteSize(received)} / ${formatByteSize(total)}"
                else formatByteSize(received)
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openFilesIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)

        if (total > 0L) builder.setProgress(100, percent, false) else builder.setProgress(0, 0, true)

        lead?.let { entry ->
            val cancelIntent = PendingIntent.getService(
                this,
                entry.id.toInt(),
                Intent(this, DownloadForegroundService::class.java)
                    .setAction(ACTION_ABORT_TASK)
                    .putExtra("id", entry.id),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelIntent)
        }
        return builder.build()
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    private fun notificationManager() =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    companion object {
        private const val CHANNEL_ACTIVE = "downloads_progress"
        private const val CHANNEL_COMPLETE = "downloads_done"
        private const val PROGRESS_NOTIFICATION_ID = 1001
        private const val ACTION_ABORT_TASK = "cancel_download"

        fun registerChannels(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ACTIVE, "Download progress", NotificationManager.IMPORTANCE_LOW)
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_COMPLETE, "Completed downloads", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }

        fun beginMonitoring(context: Context) {
            val intent = Intent(context, DownloadForegroundService::class.java)
            context.startForegroundService(intent)
        }

        fun syncIdleState(context: Context) {
            val anyRunning = DownloadRepository.entries.value.any {
                it.phase == DownloadPhase.ACTIVE || it.phase == DownloadPhase.QUEUED
            }
            if (!anyRunning) {
                context.stopService(Intent(context, DownloadForegroundService::class.java))
            }
        }

        fun showCompletionAlert(context: Context, entry: DownloadEntry) {
            if (!AppPreferences(context).downloadAlerts) return
            registerChannels(context)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val pending = DownloadRepository.buildOpenIntent(entry)?.let { viewIntent ->
                PendingIntent.getActivity(
                    context,
                    entry.id.toInt(),
                    viewIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }
            val notification = NotificationCompat.Builder(context, CHANNEL_COMPLETE)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Download complete")
                .setContentText(entry.title)
                .setAutoCancel(true)
                .setContentIntent(pending)
                .build()
            nm.notify(entry.id.toInt() + 2000, notification)
        }

        fun formatByteSize(bytes: Long): String = when {
            bytes >= 1_073_741_824L -> String.format("%.2f GB", bytes / 1_073_741_824.0)
            bytes >= 1_048_576L -> String.format("%.1f MB", bytes / 1_048_576.0)
            bytes >= 1024L -> String.format("%.0f KB", bytes / 1024.0)
            else -> "$bytes B"
        }
    }
}
