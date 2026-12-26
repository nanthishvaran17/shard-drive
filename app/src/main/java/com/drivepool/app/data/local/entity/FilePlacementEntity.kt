package com.drivepool.app.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "file_placements",
    foreignKeys = [
        ForeignKey(
            entity = VirtualFileEntity::class,
            parentColumns = ["fileId"],
            childColumns = ["fileId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["fileId"]),
        Index(value = ["accountId"]),
        Index(value = ["driveFileId"])
    ]
)
data class FilePlacementEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val fileId: String,
    val accountId: String,
    val driveFileId: String,
    val chunkIndex: Int = 0,
    val chunkSize: Long,
    val chunkChecksum: String,
    val copyIndex: Int = 0
)
