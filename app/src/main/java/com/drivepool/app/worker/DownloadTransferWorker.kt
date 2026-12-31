package com.drivepool.app.worker

import android.content.Context
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.drivepool.app.DrivePoolApp
import com.drivepool.app.data.local.entity.TransferState
import com.drivepool.app.domain.model.PoolError

class DownloadTransferWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as DrivePoolApp
        val container = app.container

        val jobId = inputData.getString(KEY_JOB_ID) ?: return Result.failure()
        val fileId = inputData.getString(KEY_FILE_ID) ?: return Result.failure()
        val destUriStr = inputData.getString(KEY_DEST_URI) ?: return Result.failure()
        val fileName = inputData.getString(KEY_FILE_NAME) ?: "File"

        val notificationId = jobId.hashCode()
        runCatching {
            setForeground(
                TransferNotificationHelper.createProgressForegroundInfo(
                    context = applicationContext,
                    notificationId = notificationId,
                    title = "Downloading $fileName",
                    subtitle = "Starting...",
                    percent = 0,
                    indeterminate = true
                )
            )
        }

        val transferDao = container.database.transferDao()
        val job = transferDao.getById(jobId)
        if (job != null) {
            transferDao.upsert(job.copy(state = TransferState.RUNNING.name, updatedAt = System.currentTimeMillis()))
        }

        return try {
            var lastPct = -1
            val outStream = applicationContext.contentResolver.openOutputStream(Uri.parse(destUriStr))
                ?: error("Cannot open destination file for writing.")
            outStream.use { out ->
                container.storagePoolRepository.downloadToStream(fileId, out) { fraction ->
                    val pct = (fraction * 100f).toInt().coerceIn(0, 100)
                    if (pct != lastPct && (pct % 5 == 0 || pct == 100)) {
                        lastPct = pct
                        if (pct % 10 == 0 && job != null && job.totalBytes > 0L) {
                            val approxBytes = ((job.totalBytes * pct) / 100L).coerceAtMost(job.totalBytes)
                            transferDao.updateBytesTransferred(jobId, approxBytes, System.currentTimeMillis())
                        }
                        runCatching {
                            setForegroundAsync(
                                TransferNotificationHelper.createProgressForegroundInfo(
                                    context = applicationContext,
                                    notificationId = notificationId,
                                    title = "Downloading $fileName",
                                    subtitle = "$pct% complete",
                                    percent = pct,
                                    indeterminate = false
                                )
                            )
                        }
                    }
                }
            }

            transferDao.getById(jobId)?.let { latest ->
                transferDao.upsert(
                    latest.copy(
                        bytesTransferred = latest.totalBytes,
                        state = TransferState.COMPLETED.name,
                        errorMessage = null,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            TransferNotificationHelper.postCompletionNotification(
                context = applicationContext,
                notificationId = notificationId + 1,
                title = "Download complete",
                message = "$fileName saved to your phone."
            )
            Result.success()
        } catch (err: PoolError.Offline) {
            transferDao.getById(jobId)?.let { latest ->
                transferDao.upsert(
                    latest.copy(
                        state = TransferState.PAUSED_RETRY.name,
                        errorMessage = err.message,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            Result.retry()
        } catch (err: PoolError.TransientRateLimit) {
            transferDao.getById(jobId)?.let { latest ->
                transferDao.upsert(
                    latest.copy(
                        state = TransferState.PAUSED_RETRY.name,
                        errorMessage = err.message,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            Result.retry()
        } catch (err: Exception) {
            transferDao.getById(jobId)?.let { latest ->
                transferDao.upsert(
                    latest.copy(
                        state = TransferState.FAILED.name,
                        errorMessage = err.message ?: "Download failed",
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            TransferNotificationHelper.postCompletionNotification(
                context = applicationContext,
                notificationId = notificationId + 1,
                title = "Download failed: $fileName",
                message = err.message ?: "Unknown download error"
            )
            Result.failure(workDataOf("error" to (err.message ?: "Download failed")))
        }
    }

    companion object {
        const val KEY_JOB_ID = "job_id"
        const val KEY_FILE_ID = "file_id"
        const val KEY_DEST_URI = "dest_uri"
        const val KEY_FILE_NAME = "file_name"
    }
}
