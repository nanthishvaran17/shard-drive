package com.drivepool.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.drivepool.app.data.local.entity.BackedUpMediaEntity
import com.drivepool.app.data.local.entity.BackupFolderEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface BackupDao {
    @Query("SELECT * FROM backup_folders ORDER BY displayName COLLATE NOCASE ASC")
    fun observeBackupFolders(): Flow<List<BackupFolderEntity>>

    @Query("SELECT * FROM backup_folders WHERE enabled = 1")
    suspend fun getEnabledBackupFolders(): List<BackupFolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBackupFolder(folder: BackupFolderEntity)

    @Query("UPDATE backup_folders SET enabled = :enabled WHERE treeUri = :treeUri")
    suspend fun setFolderEnabled(treeUri: String, enabled: Boolean)

    @Query("UPDATE backup_folders SET lastScanAt = :timestamp WHERE treeUri = :treeUri")
    suspend fun updateLastScanAt(treeUri: String, timestamp: Long)

    @Query("DELETE FROM backup_folders WHERE treeUri = :treeUri")
    suspend fun deleteBackupFolder(treeUri: String)

    @Query("SELECT * FROM backed_up_media WHERE documentUri = :documentUri")
    suspend fun getBackedUpMedia(documentUri: String): BackedUpMediaEntity?

    @Query("SELECT COUNT(*) FROM backed_up_media")
    fun observeBackedUpCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBackedUpMedia(media: BackedUpMediaEntity)
}
