package com.drivepool.app.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ForegroundInfo

object TransferNotificationHelper {
    private const val CHANNEL_TRANSFERS = "drivepool_transfers"
    private const val CHANNEL_ALERTS = "drivepool_alerts"

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val transferChannel = NotificationChannel(
            CHANNEL_TRANSFERS,
            "File Transfers & Backup",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows progress for DrivePool uploads, downloads, and photo backup."
        }
        val alertChannel = NotificationChannel(
            CHANNEL_ALERTS,
            "Transfer Status",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Alerts when uploads, downloads, or backups finish or need attention."
        }
        manager.createNotificationChannel(transferChannel)
        manager.createNotificationChannel(alertChannel)
    }

    fun createProgressForegroundInfo(
        context: Context,
        notificationId: Int,
        title: String,
        subtitle: String,
        percent: Int,
        indeterminate: Boolean = false
    ): ForegroundInfo {
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_TRANSFERS)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent.coerceIn(0, 100), indeterminate)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                notificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    fun postCompletionNotification(
        context: Context,
        notificationId: Int,
        title: String,
        message: String
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        ensureChannels(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle(title)
            .setContentText(message)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(notificationId, notification)
    }

    fun postLowSpaceAlert(
        context: Context,
        usedPercent: Int,
        freeFormatted: String
    ) {
        postCompletionNotification(
            context = context,
            notificationId = LOW_SPACE_NOTIFICATION_ID,
            title = "DrivePool storage is $usedPercent% full",
            message = "Only $freeFormatted free across your pool. Add another Google account or review duplicates."
        )
    }

    private const val LOW_SPACE_NOTIFICATION_ID = 42999
}
