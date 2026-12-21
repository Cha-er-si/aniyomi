package eu.kanade.domain.sync

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import eu.kanade.domain.auth.model.AuthState
import eu.kanade.domain.auth.repository.AuthRepository
import eu.kanade.domain.sync.interactor.CloudSyncManager
import eu.kanade.domain.sync.service.SyncPreferences
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.TimeUnit

/**
 * Periodic WorkManager job for automatic cloud sync, modeled after [eu.kanade.tachiyomi.data.backup.create.BackupCreateJob].
 */
class CloudSyncJob(
    private val context: Context,
    workerParams: WorkerParameters,
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        val authRepository = Injekt.get<AuthRepository>()
        if (authRepository.state.value !is AuthState.SignedIn) {
            return Result.success()
        }

        val syncPreferences = Injekt.get<SyncPreferences>()
        if (syncPreferences.syncInterval().get() <= 0) {
            return Result.success()
        }

        setForegroundSafely()

        val cloudSyncManager = Injekt.get<CloudSyncManager>()
        val result = cloudSyncManager.syncNow()

        return if (result.isSuccess) {
            Result.success()
        } else {
            val error = result.exceptionOrNull()
            logcat(LogPriority.ERROR, error) { "Automatic cloud sync failed" }
            val message = error?.message.orEmpty()
            if (message.contains("Session expired", ignoreCase = true) ||
                message.contains("Sign in", ignoreCase = true)
            ) {
                Result.failure()
            } else {
                Result.retry()
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = context.notificationBuilder(Notifications.CHANNEL_CLOUD_SYNC_PROGRESS) {
            setSmallIcon(R.drawable.ic_ani)
            setContentTitle("Cloud Sync")
            setContentText("Syncing library and history...")
            setOngoing(true)
            setOnlyAlertOnce(true)
            setProgress(100, 0, true)
            priority = NotificationCompat.PRIORITY_LOW
        }.build()

        return ForegroundInfo(
            Notifications.ID_CLOUD_SYNC_PROGRESS,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    companion object {
        private const val TAG_AUTO = "CloudSyncAuto"

        fun setupTask(context: Context, prefInterval: Int? = null) {
            val syncPreferences = Injekt.get<SyncPreferences>()
            val authRepository = Injekt.get<AuthRepository>()
            val interval = prefInterval ?: syncPreferences.syncInterval().get()

            if (interval > 0 && authRepository.state.value is AuthState.SignedIn) {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build()

                val request = PeriodicWorkRequestBuilder<CloudSyncJob>(
                    interval.toLong(),
                    TimeUnit.HOURS,
                    10,
                    TimeUnit.MINUTES,
                )
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.MINUTES)
                    .addTag(TAG_AUTO)
                    .setConstraints(constraints)
                    .build()

                context.workManager.enqueueUniquePeriodicWork(
                    TAG_AUTO,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request,
                )
            } else {
                cancelTask(context)
            }
        }

        fun cancelTask(context: Context) {
            context.workManager.cancelUniqueWork(TAG_AUTO)
        }
    }
}
