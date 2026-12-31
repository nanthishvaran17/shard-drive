package com.drivepool.app.worker

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.drivepool.app.DrivePoolApp
import java.util.ArrayDeque

/**
 * Scans user-selected phone folders for new photos & videos and enqueues resumable uploads.
 */
class PhotoBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as DrivePoolApp
        val container = app.container
        val backupDao = container.database.backupDao()
        val folders = backupDao.getEnabledBackupFolders()
        if (folders.isEmpty()) return Result.success()

        runCatching {
            setForeground(
                TransferNotificationHelper.createProgressForegroundInfo(
                    context = applicationContext,
                    notificationId = BACKUP_SCAN_NOTIFICATION_ID,
                    title = "Scanning folders for backup",
                    subtitle = "Checking ${folders.size} folder(s)...",
                    percent = 0,
                    indeterminate = true
                )
            )
        }

        var queuedCount = 0
        val settings = container.backupSettingsStore.settings.value

        for (folder in folders) {
            val treeUri = Uri.parse(folder.treeUri)
            val rootDoc = DocumentFile.fromTreeUri(applicationContext, treeUri) ?: continue
            val targetVirtualFolder = container.storagePoolRepository.ensureVirtualPath(
                listOf("Photo Backup", folder.displayName)
            )

            val queue = ArrayDeque<DocumentFile>()
            queue.add(rootDoc)
            while (queue.isNotEmpty()) {
                val current = queue.removeFirst()
                for (child in current.listFiles()) {
                    if (child.isDirectory) {
                        queue.add(child)
                        continue
                    }
                    val mime = child.type.orEmpty()
                    if (!mime.startsWith("image/") && !mime.startsWith("video/")) continue

                    val docUriStr = child.uri.toString()
                    val existing = backupDao.getBackedUpMedia(docUriStr)
                    val modified = child.lastModified()
                    val size = child.length()
                    if (existing != null && existing.sizeBytes == size && existing.lastModified == modified) {
                        continue
                    }
                    if (container.database.transferDao().getActiveUploadBySourceUri(docUriStr) != null) {
                        continue
                    }

                    container.transferScheduler.enqueueUpload(
                        sourceUri = child.uri,
                        targetFolderId = targetVirtualFolder.folderId,
                        wifiOnly = settings.wifiOnly,
                        chargingOnly = settings.chargingOnly,
                        backupTreeUri = folder.treeUri,
                        lastModified = modified
                    )
                    queuedCount++
                }
            }
            backupDao.updateLastScanAt(folder.treeUri, System.currentTimeMillis())
        }

        if (queuedCount > 0) {
            TransferNotificationHelper.postCompletionNotification(
                context = applicationContext,
                notificationId = BACKUP_SCAN_NOTIFICATION_ID + 1,
                title = "Photo & Video Backup",
                message = "Queued $queuedCount new media file(s) for upload."
            )
        }
        return Result.success()
    }

    companion object {
        private const val BACKUP_SCAN_NOTIFICATION_ID = 42001
    }
}
