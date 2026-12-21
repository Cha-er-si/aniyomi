package eu.kanade.domain.sync

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notificationBuilder

/**
 * Displays progress, completion, and error notifications for cloud sync operations.
 */
class CloudSyncNotifier(
    private val context: Context,
) {
    private val notificationManager = NotificationManagerCompat.from(context)

    fun showProgress(
        message: String,
        progress: Int = 0,
        max: Int = 100,
        indeterminate: Boolean = false,
    ) {
        val notification = context.notificationBuilder(Notifications.CHANNEL_CLOUD_SYNC_PROGRESS) {
            setSmallIcon(R.drawable.ic_ani)
            setContentTitle("Cloud Sync")
            setContentText(message)
            setOngoing(true)
            setOnlyAlertOnce(true)
            setProgress(max, progress, indeterminate)
            priority = NotificationCompat.PRIORITY_LOW
        }.build()

        notifySafely(Notifications.ID_CLOUD_SYNC_PROGRESS, notification)
    }

    fun showComplete(summary: String) {
        context.cancelNotification(Notifications.ID_CLOUD_SYNC_PROGRESS)
        val notification = context.notificationBuilder(Notifications.CHANNEL_CLOUD_SYNC_COMPLETE) {
            setSmallIcon(R.drawable.ic_ani)
            setContentTitle("Cloud sync complete")
            setContentText(summary)
            setStyle(NotificationCompat.BigTextStyle().bigText(summary))
            setAutoCancel(true)
            priority = NotificationCompat.PRIORITY_DEFAULT
        }.build()

        notifySafely(Notifications.ID_CLOUD_SYNC_COMPLETE, notification)
    }

    fun showError(message: String) {
        context.cancelNotification(Notifications.ID_CLOUD_SYNC_PROGRESS)
        val notification = context.notificationBuilder(Notifications.CHANNEL_CLOUD_SYNC_COMPLETE) {
            setSmallIcon(R.drawable.ic_ani)
            setContentTitle("Cloud sync failed")
            setContentText(message)
            setStyle(NotificationCompat.BigTextStyle().bigText(message))
            setAutoCancel(true)
            priority = NotificationCompat.PRIORITY_DEFAULT
        }.build()

        notifySafely(Notifications.ID_CLOUD_SYNC_COMPLETE, notification)
    }

    private fun notifySafely(id: Int, notification: android.app.Notification) {
        if (!notificationManager.areNotificationsEnabled()) return
        runCatching {
            notificationManager.notify(id, notification)
        }
    }
}
