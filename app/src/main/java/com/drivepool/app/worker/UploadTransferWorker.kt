package com.drivepool.app.worker

import android.content.Context
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.drivepool.app.DrivePoolApp
import com.drivepool.app.data.local.entity.BackedUpMediaEntity
import com.drivepool.app.data.local.entity.TransferState
import com.drivepool.app.domain.model.PoolError
import com.drivepool.app.domain.model.formatBytes

class UploadTransferWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as DrivePoolApp
        val container = app.container

        val jobId = inputData.getString(KEY_JOB_ID) ?: return Result.failure()
        val sourceUriStr = inputData.getString(KEY_SOURCE_URI) ?: return Result.failure()
        val targetFolderId = inputData.getString(KEY_TARGET_FOLDER_ID) ?: return Result.failure()
        val fileName = inputData.getString(KEY_FILE_NAME) ?: "File"
        val backupTreeUri = inputData.getString(KEY_BACKUP_TREE_URI)
        val lastModified = inputData.getLong(KEY_LAST_MODIFIED, 0L)

        val notificationId = jobId.hashCode()
        runCatching {
            setForeground(
                TransferNotificationHelper.createProgressForegroundInfo(
                    context = applicationContext,
                    notificationId = notificationId,
                    title = "Uploading $fileName",
                    subtitle = "Preparing...",
                    percent = 0,
                    indeterminate = true
                )
            )
        }

        val transferDao = container.database.transferDao()
        return try {
            var lastReportedPct = -1
            val defaultRedundancy = container.appLockManager.settings.value.defaultRedundancyCopies
            val uploaded = container.storagePoolRepository.uploadFromUri(
                targetFolderId = targetFolderId,
                sourceUri = Uri.parse(sourceUriStr),
                existingJobId = jobId,
                desiredRedundancyCopies = defaultRedundancy
            ) { written, total ->
                val pct = if (total > 0L) ((written * 100L) / total).toInt().coerceIn(0, 100) else 0
                if (pct != lastReportedPct && (pct % 5 == 0 || pct == 100)) {
                    lastReportedPct = pct
                    setProgressAsync(workDataOf(KEY_PROGRESS_PERCENT to pct))
                    if (pct % 10 == 0 || pct == 100) {
                        transferDao.updateBytesTransferred(jobId, written, System.currentTimeMillis())
                    }
                    runCatching {
                        setForegroundAsync(
                            TransferNotificationHelper.createProgressForegroundInfo(
                                context = applicationContext,
                                notificationId = notificationId,
                                title = "Uploading $fileName",
                                subtitle = "${formatBytes(written)} / ${formatBytes(total)} ($pct%)",
                                percent = pct,
                                indeterminate = false
                            )
                        )
                    }
                }
            }

            if (!backupTreeUri.isNullOrBlank()) {
                container.database.backupDao().upsertBackedUpMedia(
                    BackedUpMediaEntity(
                        documentUri = sourceUriStr,
                        folderTreeUri = backupTreeUri,
                        virtualFileId = uploaded.fileId,
                        displayName = uploaded.name,
                        sizeBytes = uploaded.totalSize,
                        lastModified = lastModified,
                        sha256Checksum = uploaded.sha256Checksum,
                        backedUpAt = System.currentTimeMillis()
                    )
                )
            }

            TransferNotificationHelper.postCompletionNotification(
                context = applicationContext,
                notificationId = notificationId + 1,
                title = "Upload complete",
                message = "${uploaded.name} (${formatBytes(uploaded.totalSize)}) saved to DrivePool."
            )
            Result.success()
        } catch (err: PoolError.Offline) {
            markRetry(container, jobId, err.message)
            Result.retry()
        } catch (err: PoolError.TransientRateLimit) {
            markRetry(container, jobId, err.message)
            Result.retry()
        } catch (err: Exception) {
            val existing = container.database.transferDao().getById(jobId)
            if (existing != null) {
                container.database.transferDao().upsert(
                    existing.copy(
                        state = TransferState.FAILED.name,
                        errorMessage = err.message ?: "Upload failed",
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            TransferNotificationHelper.postCompletionNotification(
                context = applicationContext,
                notificationId = notificationId + 1,
                title = "Upload failed: $fileName",
                message = err.message ?: "Unknown upload error"
            )
            Result.failure(workDataOf(KEY_ERROR to (err.message ?: "Upload failed")))
        }
    }

    private suspend fun markRetry(
        container: DrivePoolApp.AppContainer,
        jobId: String,
        message: String?
    ) {
        val existing = container.database.transferDao().getById(jobId) ?: return
        container.database.transferDao().upsert(
            existing.copy(
                state = TransferState.PAUSED_RETRY.name,
                errorMessage = message ?: "Waiting to retry...",
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    companion object {
        const val KEY_JOB_ID = "job_id"
        const val KEY_SOURCE_URI = "source_uri"
        const val KEY_TARGET_FOLDER_ID = "target_folder_id"
        const val KEY_FILE_NAME = "file_name"
        const val KEY_BACKUP_TREE_URI = "backup_tree_uri"
        const val KEY_LAST_MODIFIED = "last_modified"
        const val KEY_PROGRESS_PERCENT = "progress_percent"
        const val KEY_ERROR = "error"
    }
}
