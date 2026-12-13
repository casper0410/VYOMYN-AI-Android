package com.vyomyn.ai.processing.service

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
import com.vyomyn.ai.R
import com.vyomyn.ai.VyomynApplication

/**
 * Foreground service keeping user-initiated local video exports alive when navigating away
 * or backgrounding, using FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING on API 35+,
 * exposing live progress + working Cancel notification action, and honoring system timeouts.
 */
class ExportForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "vyomyn_export_channel"
        const val NOTIFICATION_ID = 4102
        const val ACTION_UPDATE_PROGRESS = "com.vyomyn.ai.action.EXPORT_UPDATE"
        const val ACTION_CANCEL_EXPORT = "com.vyomyn.ai.action.EXPORT_CANCEL"
        const val ACTION_STOP = "com.vyomyn.ai.action.EXPORT_STOP"

        const val EXTRA_JOB_ID = "extra_job_id"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_PROGRESS = "extra_progress"
        const val EXTRA_STATUS = "extra_status"
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL_EXPORT -> {
                (application as? VyomynApplication)?.container?.exportCoordinator?.cancelActiveExport()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_PROGRESS -> {
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "VYOMYN AI Export"
                val progress = intent.getIntExtra(EXTRA_PROGRESS, 0).coerceIn(0, 100)
                val status = intent.getStringExtra(EXTRA_STATUS) ?: "Exporting video..."
                val notification = buildNotification(title, progress, status)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ mediaProcessing timeout safeguard: gracefully cancel and preserve project
        (application as? VyomynApplication)?.container?.exportCoordinator?.cancelActiveExport()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.export_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = getString(R.string.export_channel_desc)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(title: String, progress: Int, status: String): Notification {
        val cancelIntent = Intent(this, ExportForegroundService::class.java).apply {
            action = ACTION_CANCEL_EXPORT
        }
        val cancelPending = PendingIntent.getService(
            this,
            101,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("Exporting $title")
            .setContentText(status)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress, progress <= 1)
            .addAction(0, getString(R.string.action_cancel), cancelPending)
            .build()
    }
}
