package com.drivepool.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.drivepool.app.data.local.entity.TransferJobEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TransferDao {
    @Query("SELECT * FROM transfer_jobs ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<TransferJobEntity>>

    @Query("SELECT * FROM transfer_jobs WHERE jobId = :jobId")
    suspend fun getById(jobId: String): TransferJobEntity?

    @Query(
        """
        SELECT * FROM transfer_jobs
        WHERE sourceUri = :sourceUri
          AND direction = 'UPLOAD'
          AND state IN ('QUEUED', 'RUNNING', 'PAUSED_RETRY')
        LIMIT 1
        """
    )
    suspend fun getActiveUploadBySourceUri(sourceUri: String): TransferJobEntity?

    @Query("UPDATE transfer_jobs SET bytesTransferred = :bytesTransferred, updatedAt = :updatedAt WHERE jobId = :jobId")
    suspend fun updateBytesTransferred(jobId: String, bytesTransferred: Long, updatedAt: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(job: TransferJobEntity)

    @Query(
        """
        UPDATE transfer_jobs
        SET bytesTransferred = :bytesTransferred,
            currentChunkIndex = :chunkIndex,
            activeSessionUri = :sessionUri,
            activeAccountId = :accountId,
            checkpointJson = :checkpointJson,
            state = :state,
            errorMessage = :errorMessage,
            updatedAt = :updatedAt
        WHERE jobId = :jobId
        """
    )
    suspend fun updateProgress(
        jobId: String,
        bytesTransferred: Long,
        chunkIndex: Int,
        sessionUri: String?,
        accountId: String?,
        checkpointJson: String?,
        state: String,
        errorMessage: String?,
        updatedAt: Long
    )

    @Query("DELETE FROM transfer_jobs WHERE state = 'COMPLETED'")
    suspend fun clearCompleted()

    @Query("DELETE FROM transfer_jobs WHERE jobId = :jobId")
    suspend fun deleteById(jobId: String)
}
