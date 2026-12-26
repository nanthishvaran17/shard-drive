package com.drivepool.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "backed_up_media",
    indices = [
        Index(value = ["folderTreeUri"]),
        Index(value = ["sha256Checksum"])
    ]
)
data class BackedUpMediaEntity(
    @PrimaryKey val documentUri: String,
    val folderTreeUri: String,
    val virtualFileId: String,
    val displayName: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val sha256Checksum: String,
    val backedUpAt: Long
)
