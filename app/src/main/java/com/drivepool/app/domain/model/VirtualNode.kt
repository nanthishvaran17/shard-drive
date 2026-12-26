package com.drivepool.app.domain.model

/**
 * Unified virtual filesystem node shown in the single folder tree.
 */
sealed interface VirtualNode {
    val id: String
    val name: String
    val parentId: String
    val updatedAt: Long

    data class Folder(
        override val id: String,
        override val name: String,
        override val parentId: String,
        val virtualPath: String,
        override val updatedAt: Long
    ) : VirtualNode

    data class FileItem(
        override val id: String,
        override val name: String,
        override val parentId: String,
        val virtualPath: String,
        val mimeType: String,
        val totalSize: Long,
        val sha256Checksum: String,
        val isChunked: Boolean,
        val chunkCount: Int,
        val redundancyCopies: Int,
        val ownerAccountId: String?,
        val ownerAccountEmail: String?,
        val ownerAccountStatus: AccountStatus?,
        override val updatedAt: Long
    ) : VirtualNode
}
