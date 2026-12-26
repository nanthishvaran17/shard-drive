package com.drivepool.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "virtual_files",
    indices = [
        Index(value = ["folderId"]),
        Index(value = ["sha256Checksum"]),
        Index(value = ["name"])
    ]
)
data class VirtualFileEntity(
    @PrimaryKey val fileId: String,
    val folderId: String,
    val name: String,
    val virtualPath: String,
    val mimeType: String,
    val totalSize: Long,
    val sha256Checksum: String,
    val isChunked: Boolean = false,
    val redundancyCopies: Int = 1,
    val createdAt: Long,
    val updatedAt: Long
)
