package com.vyomyn.ai.core.common

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FormatUtils {
    fun formatDurationUs(durationUs: Long): String {
        val totalSeconds = (durationUs.coerceAtLeast(0L) / 1_000_000L)
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatPreciseTimeUs(timeUs: Long): String {
        val clamped = timeUs.coerceAtLeast(0L)
        val totalSeconds = clamped / 1_000_000L
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        val tenths = (clamped % 1_000_000L) / 100_000L
        return String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, tenths)
    }

    fun formatDateMs(timestampMs: Long): String {
        val sdf = SimpleDateFormat("dd MMM yyyy", Locale.US)
        return sdf.format(Date(timestampMs))
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
            mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
            else -> String.format(Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
        }
    }

    /**
     * Shares an exported video via FileProvider and returns a typed Result so UI can display
     * a truthful error notice if no share target or file exists (Audit X5).
     */
    fun shareExportedVideo(context: Context, filePath: String, title: String): Result<Unit> {
        val file = File(filePath)
        if (!file.exists() || !file.canRead() || file.length() <= 0L) {
            return Result.failure(IllegalStateException("Exported file is missing or unreadable."))
        }
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TITLE, title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(intent, "Share $title").apply {
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(chooser)
        }
    }
}
