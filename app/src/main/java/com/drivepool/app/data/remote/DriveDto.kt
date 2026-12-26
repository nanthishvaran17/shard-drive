package com.drivepool.app.data.remote

import kotlinx.serialization.Serializable

@Serializable
data class DriveAboutResponse(
    val user: DriveUserDto? = null,
    val storageQuota: DriveStorageQuotaDto? = null
)

@Serializable
data class DriveUserDto(
    val displayName: String? = null,
    val emailAddress: String? = null
)

@Serializable
data class DriveStorageQuotaDto(
    val limit: String? = null,
    val usage: String? = null,
    val usageInDrive: String? = null,
    val usageInDriveTrash: String? = null
)

@Serializable
data class DriveFileListResponse(
    val nextPageToken: String? = null,
    val files: List<DriveFileDto> = emptyList()
)

@Serializable
data class DriveFileDto(
    val id: String,
    val name: String? = null,
    val mimeType: String? = null,
    val size: String? = null,
    val sha256Checksum: String? = null,
    val modifiedTime: String? = null,
    val parents: List<String>? = null,
    val trashed: Boolean? = null
)

@Serializable
data class DriveCreateMetadataRequest(
    val name: String,
    val mimeType: String? = null,
    val parents: List<String>? = null
)

@Serializable
data class DriveRenameRequest(
    val name: String
)
