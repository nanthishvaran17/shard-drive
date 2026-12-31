package com.drivepool.app.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.drivepool.app.DrivePoolApp
import com.drivepool.app.domain.model.PoolError

/**
 * Background worker that rebalances files between connected accounts to keep fill ratios even.
 */
class RebalanceWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as DrivePoolApp
        val container = app.container

        runCatching {
            setForeground(
                TransferNotificationHelper.createProgressForegroundInfo(
                    context = applicationContext,
                    notificationId = REBALANCE_NOTIFICATION_ID,
                    title = "Rebalancing DrivePool",
                    subtitle = "Checking account fill levels...",
                    percent = 0,
                    indeterminate = true
                )
            )
        }

        return try {
            val movedCount = container.storagePoolRepository.rebalancePool()
            if (movedCount > 0) {
                TransferNotificationHelper.postCompletionNotification(
                    context = applicationContext,
                    notificationId = REBALANCE_NOTIFICATION_ID + 1,
                    title = "Smart Rebalance Complete",
                    message = "Moved $movedCount file(s) to balance storage evenly across accounts."
                )
            }
            Result.success()
        } catch (err: PoolError.Offline) {
            Result.retry()
        } catch (err: PoolError.TransientRateLimit) {
            Result.retry()
        } catch (_: Exception) {
            Result.failure()
        }
    }

    companion object {
        private const val REBALANCE_NOTIFICATION_ID = 42500
    }
}
