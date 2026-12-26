package com.drivepool.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "backup_folders")
data class BackupFolderEntity(
    @PrimaryKey val treeUri: String,
    val displayName: String,
    val enabled: Boolean = true,
    val lastScanAt: Long = 0L
)
