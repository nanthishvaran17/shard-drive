package com.drivepool.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.drivepool.app.domain.model.AccountStatus

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val accountId: String,
    val email: String,
    val displayName: String,
    val totalBytes: Long,
    val usedBytes: Long,
    val freeBytes: Long,
    val status: String = AccountStatus.ACTIVE.name,
    val drivePoolFolderId: String? = null,
    val lastSyncedAt: Long = System.currentTimeMillis(),
    val lastErrorMessage: String? = null
)
