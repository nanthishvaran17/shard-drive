package com.drivepool.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.drivepool.app.data.local.entity.AccountEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts ORDER BY freeBytes DESC")
    fun observeAll(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts ORDER BY freeBytes DESC")
    suspend fun getAll(): List<AccountEntity>

    @Query("SELECT * FROM accounts WHERE accountId = :accountId")
    suspend fun getById(accountId: String): AccountEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(account: AccountEntity)

    @Query(
        "UPDATE accounts SET status = :status, lastErrorMessage = :errorMessage, lastSyncedAt = :syncedAt WHERE accountId = :accountId"
    )
    suspend fun updateStatus(accountId: String, status: String, errorMessage: String?, syncedAt: Long)

    @Query("UPDATE accounts SET drivePoolFolderId = :folderId WHERE accountId = :accountId")
    suspend fun updateDrivePoolFolderId(accountId: String, folderId: String)

    @Query("DELETE FROM accounts WHERE accountId = :accountId")
    suspend fun deleteById(accountId: String)
}
