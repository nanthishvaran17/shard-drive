package com.drivepool.app.data.local.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.drivepool.app.data.local.entity.FilePlacementEntity
import com.drivepool.app.data.local.entity.VirtualFileEntity
import com.drivepool.app.data.local.entity.VirtualFolderEntity
import kotlinx.coroutines.flow.Flow

data class IndexedFileSummary(
    @Embedded val file: VirtualFileEntity,
    val ownerAccountId: String?,
    val ownerEmail: String?,
    val ownerStatus: String?,
    val chunkCount: Int
)

@Dao
interface VirtualTreeDao {

    // --- Folders ---

    @Query("SELECT * FROM virtual_folders WHERE folderId = :folderId")
    suspend fun getFolderById(folderId: String): VirtualFolderEntity?

    @Query("SELECT * FROM virtual_folders WHERE parentId = :parentId ORDER BY name COLLATE NOCASE ASC")
    fun observeChildFolders(parentId: String): Flow<List<VirtualFolderEntity>>

    @Query("SELECT * FROM virtual_folders WHERE parentId = :parentId ORDER BY name COLLATE NOCASE ASC")
    suspend fun getChildFolders(parentId: String): List<VirtualFolderEntity>

    @Query("SELECT * FROM virtual_folders ORDER BY virtualPath COLLATE NOCASE ASC")
    suspend fun getAllFolders(): List<VirtualFolderEntity>

    @Query("SELECT * FROM virtual_folders ORDER BY virtualPath COLLATE NOCASE ASC")
    fun observeAllFolders(): Flow<List<VirtualFolderEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFolder(folder: VirtualFolderEntity)

    @Query("UPDATE virtual_folders SET name = :newName, virtualPath = :newPath, updatedAt = :updatedAt WHERE folderId = :folderId")
    suspend fun renameFolder(folderId: String, newName: String, newPath: String, updatedAt: Long)

    @Query("UPDATE virtual_folders SET parentId = :newParentId, virtualPath = :newPath, updatedAt = :updatedAt WHERE folderId = :folderId")
    suspend fun moveFolder(folderId: String, newParentId: String, newPath: String, updatedAt: Long)

    @Query("DELETE FROM virtual_folders WHERE folderId = :folderId")
    suspend fun deleteFolderById(folderId: String)

    // --- Files ---

    @Query(
        """
        SELECT f.*,
               p.accountId AS ownerAccountId,
               a.email AS ownerEmail,
               a.status AS ownerStatus,
               (SELECT COUNT(*) FROM file_placements fp WHERE fp.fileId = f.fileId AND fp.copyIndex = 0) AS chunkCount
        FROM virtual_files f
        LEFT JOIN file_placements p ON f.fileId = p.fileId AND p.chunkIndex = 0 AND p.copyIndex = 0
        LEFT JOIN accounts a ON p.accountId = a.accountId
        WHERE f.folderId = :folderId
        ORDER BY f.name COLLATE NOCASE ASC
        """
    )
    fun observeFilesInFolder(folderId: String): Flow<List<IndexedFileSummary>>

    @Query("SELECT * FROM virtual_files WHERE folderId = :folderId ORDER BY name COLLATE NOCASE ASC")
    suspend fun getFilesInFolder(folderId: String): List<VirtualFileEntity>

    @Query("SELECT * FROM virtual_files WHERE fileId = :fileId")
    suspend fun getFileById(fileId: String): VirtualFileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFile(file: VirtualFileEntity)

    @Query("UPDATE virtual_files SET name = :newName, virtualPath = :newPath, updatedAt = :updatedAt WHERE fileId = :fileId")
    suspend fun renameFile(fileId: String, newName: String, newPath: String, updatedAt: Long)

    @Query("UPDATE virtual_files SET folderId = :newFolderId, virtualPath = :newPath, updatedAt = :updatedAt WHERE fileId = :fileId")
    suspend fun moveFile(fileId: String, newFolderId: String, newPath: String, updatedAt: Long)

    @Query("DELETE FROM virtual_files WHERE fileId = :fileId")
    suspend fun deleteFileById(fileId: String)

    // --- Placements ---

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlacements(placements: List<FilePlacementEntity>)

    @Query("SELECT * FROM file_placements WHERE fileId = :fileId ORDER BY copyIndex ASC, chunkIndex ASC")
    suspend fun getPlacementsForFile(fileId: String): List<FilePlacementEntity>

    @Query("SELECT * FROM file_placements WHERE accountId = :accountId")
    suspend fun getPlacementsForAccount(accountId: String): List<FilePlacementEntity>

    @Query("DELETE FROM virtual_files WHERE fileId IN (SELECT DISTINCT fileId FROM file_placements WHERE accountId = :accountId)")
    suspend fun deleteFilesOwnedOnlyByAccount(accountId: String)

    @Transaction
    suspend fun insertFileWithPlacements(file: VirtualFileEntity, placements: List<FilePlacementEntity>) {
        upsertFile(file)
        insertPlacements(placements)
    }
}
