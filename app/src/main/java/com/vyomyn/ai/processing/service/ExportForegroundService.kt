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
 * Foreground service keeping user-initiated local video exports alive (D5):
 * - Uses FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING on Android 15+ (API 35+)
 * - Uses FOREGROUND_SERVICE_TYPE_DATA_SYNC on Android 14 (API 34)
 * - Calls startForeground once on ACTION_START and updates subsequent progress via NotificationManager.notify
 * - Handles onTimeout cleanly by cancelling the specific active job
 */
class ExportForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "vyomyn_export_channel"
        const val COMPLETE_CHANNEL_ID = "vyomyn_export_complete_channel"
        const val NOTIFICATION_ID = 4102
        const val COMPLETE_NOTIFICATION_ID = 4103

        const val ACTION_START = "com.vyomyn.ai.action.EXPORT_START"
        const val ACTION_UPDATE_PROGRESS = "com.vyomyn.ai.action.EXPORT_UPDATE"
        const val ACTION_CANCEL_EXPORT = "com.vyomyn.ai.action.EXPORT_CANCEL"
        const val ACTION_STOP = "com.vyomyn.ai.action.EXPORT_STOP"

        const val EXTRA_JOB_ID = "extra_job_id"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_PROGRESS = "extra_progress"
        const val EXTRA_STATUS = "extra_status"

        fun updateProgressNotification(
            context: Context,
            jobId: String,
            title: String,
            progress: Int,
            status: String
        ) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            ensureChannels(context, nm)
            nm.notify(NOTIFICATION_ID, buildProgressNotification(context, jobId, title, progress, status))
        }

        fun postCompletionNotification(
            context: Context,
            title: String,
            message: String
        ) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            ensureChannels(context, nm)
            val notification = NotificationCompat.Builder(context, COMPLETE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle("Export Complete: $title")
                .setContentText(message)
                .setAutoCancel(true)
                .build()
            nm.notify(COMPLETE_NOTIFICATION_ID, notification)
        }

        private fun ensureChannels(context: Context, nm: NotificationManager) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.export_channel_name),
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = context.getString(R.string.export_channel_desc)
                    }
                    nm.createNotificationChannel(channel)
                }
                if (nm.getNotificationChannel(COMPLETE_CHANNEL_ID) == null) {
                    val completeChannel = NotificationChannel(
                        COMPLETE_CHANNEL_ID,
                        "Export Completion Alerts",
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply {
                        description = "Optional alerts when a local video export completes"
                    }
                    nm.createNotificationChannel(completeChannel)
                }
            }
        }

        private fun buildProgressNotification(
            context: Context,
            jobId: String,
            title: String,
            progress: Int,
            status: String
        ): Notification {
            val cancelIntent = Intent(context, ExportForegroundService::class.java).apply {
                action = ACTION_CANCEL_EXPORT
                putExtra(EXTRA_JOB_ID, jobId)
            }
            val cancelPending = PendingIntent.getService(
                context,
                jobId.hashCode(),
                cancelIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle("Exporting $title")
                .setContentText(status)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, progress.coerceIn(0, 100), progress <= 1)
                .addAction(0, context.getString(R.string.action_cancel), cancelPending)
                .build()
        }
    }

    private var activeJobId: String? = null
    private var isForegroundActive = false

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (nm != null) ensureChannels(this, nm)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL_EXPORT -> {
                val jobId = intent.getStringExtra(EXTRA_JOB_ID) ?: activeJobId
                if (!jobId.isNullOrBlank()) {
                    (application as? VyomynApplication)?.container?.exportCoordinator?.cancelJob(
                        jobId = jobId,
                        reason = com.vyomyn.ai.media.export.ExportCancelReason.USER_CANCEL
                    )
                }
                stopSelfCleanly()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopSelfCleanly()
                return START_NOT_STICKY
            }
            ACTION_START, ACTION_UPDATE_PROGRESS -> {
                val jobId = intent.getStringExtra(EXTRA_JOB_ID) ?: activeJobId.orEmpty()
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "VYOMYN Studio Export"
                val progress = intent.getIntExtra(EXTRA_PROGRESS, 0).coerceIn(0, 100)
                val status = intent.getStringExtra(EXTRA_STATUS) ?: "Exporting video..."
                activeJobId = jobId
                val notification = buildProgressNotification(this, jobId, title, progress, status)
                if (!isForegroundActive) {
                    enterForeground(notification)
                    isForegroundActive = true
                } else {
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    nm?.notify(NOTIFICATION_ID, notification)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun enterForeground(notification: Notification) {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM -> {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                )
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            }
            else -> {
                startForeground(NOTIFICATION_ID, notification)
            }
        }
    }

    private fun stopSelfCleanly() {
        isForegroundActive = false
        activeJobId = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        val jobId = activeJobId
        if (!jobId.isNullOrBlank()) {
            (application as? VyomynApplication)?.container?.exportCoordinator?.cancelJob(
                jobId = jobId,
                reason = com.vyomyn.ai.media.export.ExportCancelReason.SYSTEM_FGS_TIMEOUT
            )
        }
        stopSelfCleanly()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
