package com.drivepool.app.worker

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.drivepool.app.data.local.BackupSettings
import com.drivepool.app.data.local.dao.TransferDao
import com.drivepool.app.data.local.entity.TransferDirection
import com.drivepool.app.data.local.entity.TransferJobEntity
import com.drivepool.app.data.local.entity.TransferState
import com.drivepool.app.data.repository.StoragePoolRepository
import java.util.UUID
import java.util.concurrent.TimeUnit

class TransferScheduler(
    context: Context,
    private val transferDao: TransferDao,
    private val poolRepository: StoragePoolRepository
) {
    private val appContext = context.applicationContext
    private val workManager: WorkManager by lazy { WorkManager.getInstance(appContext) }

    suspend fun enqueueUpload(
        sourceUri: Uri,
        targetFolderId: String,
        wifiOnly: Boolean = false,
        chargingOnly: Boolean = false,
        backupTreeUri: String? = null,
        lastModified: Long = 0L,
        existingJobId: String? = null
    ): String {
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                sourceUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val meta = poolRepository.inspectUri(sourceUri)
        val jobId = existingJobId ?: UUID.randomUUID().toString()
        val existing = transferDao.getById(jobId)
        val now = System.currentTimeMillis()

        transferDao.upsert(
            TransferJobEntity(
                jobId = jobId,
                direction = TransferDirection.UPLOAD.name,
                fileName = meta.displayName,
                sourceUri = sourceUri.toString(),
                targetFolderId = targetFolderId,
                totalBytes = existing?.totalBytes ?: meta.sizeBytes,
                bytesTransferred = existing?.bytesTransferred ?: 0L,
                currentChunkIndex = existing?.currentChunkIndex ?: 0,
                totalChunks = existing?.totalChunks ?: 1,
                activeSessionUri = existing?.activeSessionUri,
                activeAccountId = existing?.activeAccountId,
                checkpointJson = existing?.checkpointJson,
                state = TransferState.QUEUED.name,
                attemptCount = existing?.attemptCount ?: 0,
                errorMessage = null,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now
            )
        )

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresCharging(chargingOnly)
            .build()

        val requestBuilder = OneTimeWorkRequestBuilder<UploadTransferWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInputData(
                workDataOf(
                    UploadTransferWorker.KEY_JOB_ID to jobId,
                    UploadTransferWorker.KEY_SOURCE_URI to sourceUri.toString(),
                    UploadTransferWorker.KEY_TARGET_FOLDER_ID to targetFolderId,
                    UploadTransferWorker.KEY_FILE_NAME to meta.displayName,
                    UploadTransferWorker.KEY_BACKUP_TREE_URI to backupTreeUri,
                    UploadTransferWorker.KEY_LAST_MODIFIED to lastModified
                )
            )
        if (!wifiOnly && !chargingOnly) {
            requestBuilder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }

        workManager.enqueueUniqueWork(
            "upload_$jobId",
            ExistingWorkPolicy.REPLACE,
            requestBuilder.build()
        )
        return jobId
    }

    suspend fun enqueueDownload(
        fileId: String,
        fileName: String,
        fileSize: Long,
        destUri: Uri
    ): String {
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                destUri,
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val jobId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        transferDao.upsert(
            TransferJobEntity(
                jobId = jobId,
                direction = TransferDirection.DOWNLOAD.name,
                fileName = fileName,
                sourceUri = destUri.toString(),
                targetFolderId = "",
                targetFileId = fileId,
                totalBytes = fileSize,
                state = TransferState.QUEUED.name,
                createdAt = now,
                updatedAt = now
            )
        )

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<DownloadTransferWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInputData(
                workDataOf(
                    DownloadTransferWorker.KEY_JOB_ID to jobId,
                    DownloadTransferWorker.KEY_FILE_ID to fileId,
                    DownloadTransferWorker.KEY_DEST_URI to destUri.toString(),
                    DownloadTransferWorker.KEY_FILE_NAME to fileName
                )
            )
            .build()

        workManager.enqueueUniqueWork(
            "download_$jobId",
            ExistingWorkPolicy.REPLACE,
            request
        )
        return jobId
    }

    suspend fun retryJob(job: TransferJobEntity) {
        if (job.direction == TransferDirection.UPLOAD.name) {
            enqueueUpload(
                sourceUri = Uri.parse(job.sourceUri),
                targetFolderId = job.targetFolderId,
                existingJobId = job.jobId
            )
        } else if (job.targetFileId != null) {
            enqueueDownload(
                fileId = job.targetFileId,
                fileName = job.fileName,
                fileSize = job.totalBytes,
                destUri = Uri.parse(job.sourceUri)
            )
        }
    }

    fun syncPeriodicBackup(settings: BackupSettings) {
        if (!settings.autoBackupEnabled) {
            workManager.cancelUniqueWork(PERIODIC_BACKUP_WORK)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresCharging(settings.chargingOnly)
            .build()

        val periodic = PeriodicWorkRequestBuilder<PhotoBackupWorker>(1, TimeUnit.HOURS)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

        workManager.enqueueUniquePeriodicWork(
            PERIODIC_BACKUP_WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            periodic
        )
    }

    fun runBackupNow(settings: BackupSettings) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (settings.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresCharging(settings.chargingOnly)
            .build()

        val oneTime = OneTimeWorkRequestBuilder<PhotoBackupWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

        workManager.enqueueUniqueWork(
            IMMEDIATE_BACKUP_WORK,
            ExistingWorkPolicy.REPLACE,
            oneTime
        )
    }

    fun syncPeriodicRebalance(enabled: Boolean) {
        if (!enabled) {
            workManager.cancelUniqueWork(PERIODIC_REBALANCE_WORK)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresCharging(true)
            .build()
        val periodic = PeriodicWorkRequestBuilder<RebalanceWorker>(12, TimeUnit.HOURS)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        workManager.enqueueUniquePeriodicWork(
            PERIODIC_REBALANCE_WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            periodic
        )
    }

    fun runRebalanceNow() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val oneTime = OneTimeWorkRequestBuilder<RebalanceWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        workManager.enqueueUniqueWork(
            IMMEDIATE_REBALANCE_WORK,
            ExistingWorkPolicy.REPLACE,
            oneTime
        )
    }

    companion object {
        private const val PERIODIC_BACKUP_WORK = "drivepool_periodic_backup"
        private const val IMMEDIATE_BACKUP_WORK = "drivepool_immediate_backup"
        private const val PERIODIC_REBALANCE_WORK = "drivepool_periodic_rebalance"
        private const val IMMEDIATE_REBALANCE_WORK = "drivepool_immediate_rebalance"
    }
}
