package com.drivepool.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class TransferDirection {
    UPLOAD,
    DOWNLOAD
}

enum class TransferState {
    QUEUED,
    RUNNING,
    PAUSED_RETRY,
    COMPLETED,
    FAILED
}

@Entity(
    tableName = "transfer_jobs",
    indices = [
        Index(value = ["state"]),
        Index(value = ["createdAt"])
    ]
)
data class TransferJobEntity(
    @PrimaryKey val jobId: String,
    val direction: String,
    val fileName: String,
    val sourceUri: String,
    val targetFolderId: String,
    val targetFileId: String? = null,
    val totalBytes: Long,
    val bytesTransferred: Long = 0L,
    val currentChunkIndex: Int = 0,
    val totalChunks: Int = 1,
    val activeSessionUri: String? = null,
    val activeAccountId: String? = null,
    val checkpointJson: String? = null,
    val state: String = TransferState.QUEUED.name,
    val attemptCount: Int = 0,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)
