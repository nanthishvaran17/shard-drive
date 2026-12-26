package com.drivepool.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "virtual_folders",
    indices = [
        Index(value = ["parentId"]),
        Index(value = ["virtualPath"], unique = true)
    ]
)
data class VirtualFolderEntity(
    @PrimaryKey val folderId: String,
    val parentId: String,
    val name: String,
    val virtualPath: String,
    val createdAt: Long,
    val updatedAt: Long
) {
    companion object {
        const val ROOT_FOLDER_ID = "root"
    }
}
