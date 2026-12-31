package com.drivepool.app.data.repository

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.drivepool.app.data.local.dao.AccountDao
import com.drivepool.app.data.local.dao.IndexedFileSummary
import com.drivepool.app.data.local.dao.TransferDao
import com.drivepool.app.data.local.dao.VirtualTreeDao
import com.drivepool.app.data.local.entity.AccountEntity
import com.drivepool.app.data.local.entity.FilePlacementEntity
import com.drivepool.app.data.local.entity.TransferDirection
import com.drivepool.app.data.local.entity.TransferJobEntity
import com.drivepool.app.data.local.entity.TransferState
import com.drivepool.app.data.local.entity.VirtualFileEntity
import com.drivepool.app.data.local.entity.VirtualFolderEntity
import com.drivepool.app.data.remote.AccountDriveClient
import com.drivepool.app.data.remote.DriveFileDto
import com.drivepool.app.domain.hash.ChecksumUtil
import com.drivepool.app.domain.model.AccountStatus
import com.drivepool.app.domain.model.AccountStorage
import com.drivepool.app.domain.model.PoolError
import com.drivepool.app.domain.model.VirtualNode
import com.drivepool.app.domain.model.formatBytes
import com.drivepool.app.domain.planner.AccountPicker
import com.drivepool.app.domain.planner.ChunkPlanner
import com.drivepool.app.domain.planner.RebalancePlanner
import com.drivepool.app.domain.planner.RedundancyPlanner
import com.drivepool.app.worker.TransferNotificationHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.OutputStream
import java.util.UUID

enum class FileTypeFilter(val label: String, val mimePrefix: String) {
    ALL("All", ""),
    IMAGES("Images", "image/"),
    VIDEOS("Videos", "video/"),
    AUDIO("Audio", "audio/"),
    PDF("PDF", "application/pdf"),
    TEXT("Text", "text/")
}

data class DuplicateGroup(
    val sha256Checksum: String,
    val fileSize: Long,
    val files: List<VirtualNode.FileItem>
) {
    val wastedBytes: Long
        get() = (files.size - 1).coerceAtLeast(0) * fileSize
}

/**
 * Coordinates the single virtual folder tree across all connected accounts,
 * account picking, chunk splitting, redundancy copies + failover, search,
 * duplicate detection, and smart rebalancing.
 */
class StoragePoolRepository(
    private val context: Context,
    private val accountDao: AccountDao,
    private val virtualTreeDao: VirtualTreeDao,
    private val transferDao: TransferDao,
    private val driveClient: AccountDriveClient,
    private val accountPicker: AccountPicker = AccountPicker(),
    private val chunkPlanner: ChunkPlanner = ChunkPlanner(),
    private val redundancyPlanner: RedundancyPlanner = RedundancyPlanner(),
    private val rebalancePlanner: RebalancePlanner = RebalancePlanner()
) {
    private val manifestJson = Json { prettyPrint = true }
    private val lenientJson = Json { ignoreUnknownKeys = true }

    @Serializable
    data class ChunkManifestEntry(
        val chunkIndex: Int,
        val accountEmail: String,
        val driveFileId: String,
        val remoteFileName: String,
        val byteLength: Long,
        val sha256: String
    )

    @Serializable
    data class SplitFileManifest(
        val originalFileName: String,
        val mimeType: String,
        val totalSize: Long,
        val fullSha256: String,
        val chunks: List<ChunkManifestEntry>
    )

    @Serializable
    data class PortableFolderBackup(
        val folderId: String,
        val parentId: String,
        val name: String,
        val virtualPath: String,
        val createdAt: Long,
        val updatedAt: Long
    )

    @Serializable
    data class PortablePlacementBackup(
        val accountId: String,
        val driveFileId: String,
        val chunkIndex: Int,
        val chunkSize: Long,
        val chunkChecksum: String,
        val copyIndex: Int
    )

    @Serializable
    data class PortableFileBackup(
        val fileId: String,
        val folderId: String,
        val name: String,
        val virtualPath: String,
        val mimeType: String,
        val totalSize: Long,
        val sha256Checksum: String,
        val isChunked: Boolean,
        val redundancyCopies: Int,
        val createdAt: Long,
        val updatedAt: Long,
        val placements: List<PortablePlacementBackup>
    )

    @Serializable
    data class PoolIndexBackup(
        val schemaVersion: Int = 1,
        val exportedAt: Long = System.currentTimeMillis(),
        val folders: List<PortableFolderBackup>,
        val files: List<PortableFileBackup>
    )

    @Serializable
    data class PlannedChunkCheckpoint(
        val chunkIndex: Int,
        val accountId: String,
        val accountEmail: String,
        val offsetBytes: Long,
        val lengthBytes: Long
    )

    @Serializable
    data class CompletedChunkCheckpoint(
        val chunkIndex: Int,
        val accountId: String,
        val accountEmail: String,
        val driveFileId: String,
        val remoteFileName: String,
        val chunkSize: Long,
        val chunkChecksum: String
    )

    @Serializable
    data class ResumableUploadCheckpoint(
        val virtualFileId: String,
        val plannedChunks: List<PlannedChunkCheckpoint>,
        val completedChunks: List<CompletedChunkCheckpoint> = emptyList()
    )

    suspend fun exportPoolIndexJson(): String = withContext(Dispatchers.IO) {
        val folders = virtualTreeDao.getAllFolders().map {
            PortableFolderBackup(
                folderId = it.folderId,
                parentId = it.parentId,
                name = it.name,
                virtualPath = it.virtualPath,
                createdAt = it.createdAt,
                updatedAt = it.updatedAt
            )
        }
        val placementsByFile = virtualTreeDao.getAllPlacements().groupBy { it.fileId }
        val files = virtualTreeDao.getAllFiles().map { file ->
            PortableFileBackup(
                fileId = file.fileId,
                folderId = file.folderId,
                name = file.name,
                virtualPath = file.virtualPath,
                mimeType = file.mimeType,
                totalSize = file.totalSize,
                sha256Checksum = file.sha256Checksum,
                isChunked = file.isChunked,
                redundancyCopies = file.redundancyCopies,
                createdAt = file.createdAt,
                updatedAt = file.updatedAt,
                placements = placementsByFile[file.fileId].orEmpty().map { p ->
                    PortablePlacementBackup(
                        accountId = p.accountId,
                        driveFileId = p.driveFileId,
                        chunkIndex = p.chunkIndex,
                        chunkSize = p.chunkSize,
                        chunkChecksum = p.chunkChecksum,
                        copyIndex = p.copyIndex
                    )
                }
            )
        }
        manifestJson.encodeToString(PoolIndexBackup(folders = folders, files = files))
    }

    suspend fun importPoolIndexJson(jsonText: String): Int = withContext(Dispatchers.IO) {
        val parser = Json { ignoreUnknownKeys = true }
        val backup = parser.decodeFromString<PoolIndexBackup>(jsonText)
        for (folder in backup.folders) {
            virtualTreeDao.upsertFolder(
                VirtualFolderEntity(
                    folderId = folder.folderId,
                    parentId = folder.parentId,
                    name = folder.name,
                    virtualPath = folder.virtualPath,
                    createdAt = folder.createdAt,
                    updatedAt = folder.updatedAt
                )
            )
        }
        var importedFiles = 0
        for (file in backup.files) {
            val entity = VirtualFileEntity(
                fileId = file.fileId,
                folderId = file.folderId,
                name = file.name,
                virtualPath = file.virtualPath,
                mimeType = file.mimeType,
                totalSize = file.totalSize,
                sha256Checksum = file.sha256Checksum,
                isChunked = file.isChunked,
                redundancyCopies = file.redundancyCopies,
                createdAt = file.createdAt,
                updatedAt = file.updatedAt
            )
            val existingPlacements = virtualTreeDao.getPlacementsForFile(file.fileId)
            if (existingPlacements.isEmpty()) {
                val placements = file.placements.map { p ->
                    FilePlacementEntity(
                        fileId = file.fileId,
                        accountId = p.accountId,
                        driveFileId = p.driveFileId,
                        chunkIndex = p.chunkIndex,
                        chunkSize = p.chunkSize,
                        chunkChecksum = p.chunkChecksum,
                        copyIndex = p.copyIndex
                    )
                }
                virtualTreeDao.insertFileWithPlacements(entity, placements)
            } else {
                virtualTreeDao.upsertFile(entity)
            }
            importedFiles++
        }
        importedFiles
    }

    fun observeFolderContents(folderId: String): Flow<List<VirtualNode>> {
        val foldersFlow = virtualTreeDao.observeChildFolders(folderId)
        val filesFlow = virtualTreeDao.observeFilesInFolder(folderId)
        return combine(foldersFlow, filesFlow) { folders, files ->
            val folderNodes = folders.map {
                VirtualNode.Folder(
                    id = it.folderId,
                    name = it.name,
                    parentId = it.parentId,
                    virtualPath = it.virtualPath,
                    updatedAt = it.updatedAt
                )
            }
            val fileNodes = files.map { it.toDomain() }
            folderNodes + fileNodes
        }
    }

    fun searchFiles(query: String, typeFilter: FileTypeFilter): Flow<List<VirtualNode.FileItem>> =
        virtualTreeDao.searchFiles(query.trim(), typeFilter.mimePrefix)
            .map { list -> list.map { it.toDomain() } }

    fun observeDuplicateGroups(): Flow<List<DuplicateGroup>> =
        virtualTreeDao.observeDuplicateFiles().map { rows ->
            rows.map { it.toDomain() }
                .groupBy { it.sha256Checksum }
                .mapNotNull { (hash, files) ->
                    if (files.size > 1) {
                        DuplicateGroup(
                            sha256Checksum = hash,
                            fileSize = files.first().totalSize,
                            files = files
                        )
                    } else {
                        null
                    }
                }
                .sortedByDescending { it.wastedBytes }
        }

    fun observeAllFolders(): Flow<List<VirtualNode.Folder>> =
        virtualTreeDao.observeAllFolders().map { list ->
            list.map {
                VirtualNode.Folder(
                    id = it.folderId,
                    name = it.name,
                    parentId = it.parentId,
                    virtualPath = it.virtualPath,
                    updatedAt = it.updatedAt
                )
            }
        }

    fun observeTransfers(): Flow<List<TransferJobEntity>> =
        transferDao.observeAll()

    suspend fun getFolder(folderId: String): VirtualFolderEntity? =
        virtualTreeDao.getFolderById(folderId)

    suspend fun getBreadcrumbs(folderId: String): List<VirtualFolderEntity> {
        val trail = mutableListOf<VirtualFolderEntity>()
        var currentId = folderId
        val visited = mutableSetOf<String>()
        while (currentId.isNotBlank() && visited.add(currentId)) {
            val folder = virtualTreeDao.getFolderById(currentId) ?: break
            trail.add(folder)
            if (folder.folderId == VirtualFolderEntity.ROOT_FOLDER_ID) break
            currentId = folder.parentId
        }
        return trail.reversed()
    }

    suspend fun ensureVirtualPath(segments: List<String>): VirtualFolderEntity {
        var current = virtualTreeDao.getFolderById(VirtualFolderEntity.ROOT_FOLDER_ID)
            ?: error("Root folder missing.")
        for (raw in segments) {
            val clean = raw.trim().replace("/", "_")
            if (clean.isEmpty()) continue
            val existing = virtualTreeDao.getChildFolders(current.folderId)
                .firstOrNull { it.name.equals(clean, ignoreCase = true) }
            current = existing ?: createFolder(current.folderId, clean)
        }
        return current
    }

    suspend fun createFolder(parentFolderId: String, name: String): VirtualFolderEntity {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Folder name cannot be empty." }
        require('/' !in trimmed) { "Folder name cannot contain '/'." }

        val parent = virtualTreeDao.getFolderById(parentFolderId)
            ?: error("Parent folder not found.")
        val now = System.currentTimeMillis()
        val path = buildChildPath(parent.virtualPath, trimmed)
        val folder = VirtualFolderEntity(
            folderId = UUID.randomUUID().toString(),
            parentId = parentFolderId,
            name = trimmed,
            virtualPath = path,
            createdAt = now,
            updatedAt = now
        )
        virtualTreeDao.upsertFolder(folder)
        return folder
    }

    suspend fun renameFolder(folderId: String, newName: String) {
        if (folderId == VirtualFolderEntity.ROOT_FOLDER_ID) {
            throw IllegalArgumentException("Root folder cannot be renamed.")
        }
        val trimmed = newName.trim()
        require(trimmed.isNotEmpty()) { "Folder name cannot be empty." }
        require('/' !in trimmed) { "Folder name cannot contain '/'." }

        val folder = virtualTreeDao.getFolderById(folderId) ?: return
        val parent = virtualTreeDao.getFolderById(folder.parentId)
        val oldPrefix = folder.virtualPath
        val newPath = buildChildPath(parent?.virtualPath ?: "/", trimmed)
        val now = System.currentTimeMillis()

        virtualTreeDao.renameFolder(folderId, trimmed, newPath, now)
        updateDescendantPaths(folderId, oldPrefix, newPath, now)
    }

    suspend fun moveFolder(folderId: String, targetParentId: String) {
        if (folderId == VirtualFolderEntity.ROOT_FOLDER_ID) {
            throw IllegalArgumentException("Root folder cannot be moved.")
        }
        if (folderId == targetParentId) {
            throw IllegalArgumentException("Cannot move a folder into itself.")
        }
        val folder = virtualTreeDao.getFolderById(folderId) ?: return
        val targetParent = virtualTreeDao.getFolderById(targetParentId)
            ?: error("Destination folder not found.")

        if (targetParent.virtualPath == folder.virtualPath ||
            targetParent.virtualPath.startsWith(folder.virtualPath.trimEnd('/') + "/")
        ) {
            throw IllegalArgumentException("Cannot move a folder into one of its subfolders.")
        }

        val oldPrefix = folder.virtualPath
        val newPath = buildChildPath(targetParent.virtualPath, folder.name)
        val now = System.currentTimeMillis()

        virtualTreeDao.moveFolder(folderId, targetParentId, newPath, now)
        updateDescendantPaths(folderId, oldPrefix, newPath, now)
    }

    suspend fun renameFile(fileId: String, newName: String) {
        val trimmed = newName.trim()
        require(trimmed.isNotEmpty()) { "File name cannot be empty." }
        require('/' !in trimmed) { "File name cannot contain '/'." }

        val file = virtualTreeDao.getFileById(fileId) ?: return
        val placements = virtualTreeDao.getPlacementsForFile(fileId)
        val now = System.currentTimeMillis()
        val copy0Count = placements.count { it.copyIndex == 0 }.coerceAtLeast(1)

        for (placement in placements) {
            val account = accountDao.getById(placement.accountId) ?: continue
            val remoteName = if (file.isChunked) {
                "$trimmed.part${placement.chunkIndex + 1}of$copy0Count"
            } else {
                trimmed
            }
            try {
                driveClient.renameFile(account.accountId, account.email, placement.driveFileId, remoteName)
            } catch (err: PoolError.AccountSignedOut) {
                accountDao.updateStatus(account.accountId, AccountStatus.NEEDS_REAUTH.name, err.message, now)
                // If file has redundant copies on other accounts, don't fail completely unless copy 0 failed and no others exist
                if (placements.size == 1) throw err
            } catch (err: PoolError.Offline) {
                accountDao.updateStatus(account.accountId, AccountStatus.OFFLINE.name, err.message, now)
                if (placements.size == 1) throw err
            }
        }

        val parent = virtualTreeDao.getFolderById(file.folderId)
        val newPath = buildChildPath(parent?.virtualPath ?: "/", trimmed)
        virtualTreeDao.renameFile(fileId, trimmed, newPath, now)
    }

    suspend fun moveFile(fileId: String, targetFolderId: String) {
        val file = virtualTreeDao.getFileById(fileId) ?: return
        val targetFolder = virtualTreeDao.getFolderById(targetFolderId)
            ?: error("Destination folder not found.")
        val newPath = buildChildPath(targetFolder.virtualPath, file.name)
        virtualTreeDao.moveFile(fileId, targetFolderId, newPath, System.currentTimeMillis())
    }

    fun inspectUri(uri: Uri): UriMetadata = readUriMetadata(context.contentResolver, uri)

    /**
     * Uploads a local Android content URI:
     * - If [desiredRedundancyCopies] > 1 and the file fits on single accounts, uploads up to 2 or 3
     *   copies onto distinct Google accounts.
     * - Otherwise uses [ChunkPlanner] for single-account or multi-account split upload.
     * - Triggers an 85%+ low-space alert notification if the pool crosses 85% full.
     */
    suspend fun uploadFromUri(
        targetFolderId: String,
        sourceUri: Uri,
        existingJobId: String? = null,
        desiredRedundancyCopies: Int = 1,
        onProgress: suspend (bytesUploaded: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): VirtualFileEntity = withContext(Dispatchers.IO) {
        val parentFolder = virtualTreeDao.getFolderById(targetFolderId)
            ?: error("Target folder does not exist.")

        val meta = readUriMetadata(context.contentResolver, sourceUri)
        val jobId = existingJobId ?: UUID.randomUUID().toString()
        val existingJob = transferDao.getById(jobId)

        val safeTempSuffix = meta.displayName.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(60)
        val tempFile = File.createTempFile("upload_", "_$safeTempSuffix", context.cacheDir)
        try {
            if (meta.mimeType.startsWith("application/vnd.google-apps.")) {
                error("Google Docs/Sheets/Slides virtual files cannot be uploaded directly. Export/save a local .docx or .pdf copy first.")
            }
            val copiedStream = runCatching {
                context.contentResolver.openInputStream(sourceUri)?.use { input ->
                    tempFile.outputStream().use { out -> input.copyTo(out) }
                    true
                } ?: false
            }.getOrElse { err ->
                error("Unable to read selected file (${err.message ?: "permission denied or virtual file"}). Save a local copy and retry.")
            }
            if (!copiedStream) {
                error("Unable to read selected file from device.")
            }

            val fileSize = tempFile.length()
            val fullSha256 = ChecksumUtil.sha256Hex(tempFile)
            val accountEntities = accountDao.getAll()
            val domainAccounts = accountEntities.map { it.toDomain() }

            val restoredCheckpoint = existingJob?.checkpointJson?.let { raw ->
                runCatching { Json.decodeFromString<ResumableUploadCheckpoint>(raw) }.getOrNull()
            }

            val baseChunks: List<ChunkPlanner.ChunkAssignment> = if (restoredCheckpoint != null) {
                restoredCheckpoint.plannedChunks.map {
                    ChunkPlanner.ChunkAssignment(
                        chunkIndex = it.chunkIndex,
                        accountId = it.accountId,
                        accountEmail = it.accountEmail,
                        offsetBytes = it.offsetBytes,
                        lengthBytes = it.lengthBytes
                    )
                }
            } else {
                val plan = chunkPlanner.planUpload(domainAccounts, fileSize)
                when (plan) {
                    is ChunkPlanner.PlanResult.SingleAccount -> listOf(
                        ChunkPlanner.ChunkAssignment(
                            chunkIndex = 0,
                            accountId = plan.account.accountId,
                            accountEmail = plan.account.email,
                            offsetBytes = 0L,
                            lengthBytes = fileSize
                        )
                    )
                    is ChunkPlanner.PlanResult.MultiAccountSplit -> plan.chunks
                    ChunkPlanner.PlanResult.NoConnectedAccounts -> throw PoolError.NoConnectedAccounts()
                    is ChunkPlanner.PlanResult.NoActiveAccounts -> {
                        val needsReauth = plan.unavailableAccounts.firstOrNull { it.status == AccountStatus.NEEDS_REAUTH }
                        if (needsReauth != null) {
                            throw PoolError.AccountSignedOut(needsReauth.accountId, needsReauth.email)
                        }
                        val offline = plan.unavailableAccounts.firstOrNull { it.status == AccountStatus.OFFLINE }
                        if (offline != null) {
                            throw PoolError.Offline(offline.email)
                        }
                        throw PoolError.PoolFull(fileSize, 0L)
                    }
                    is ChunkPlanner.PlanResult.InsufficientPoolSpace ->
                        throw PoolError.InsufficientPoolSpace(fileSize, plan.totalAvailableBytes)
                }
            }

            val isChunked = baseChunks.size > 1
            val targetCopies = if (!isChunked && desiredRedundancyCopies > 1) {
                when (val redPlan = redundancyPlanner.pickAccountsForCopies(domainAccounts, fileSize, desiredRedundancyCopies)) {
                    is RedundancyPlanner.PlanResult.Selected -> redPlan.accounts
                    RedundancyPlanner.PlanResult.NoEligibleAccounts -> emptyList()
                }
            } else {
                emptyList()
            }

            val virtualFileId = restoredCheckpoint?.virtualFileId ?: UUID.randomUUID().toString()
            val completedCheckpoints = restoredCheckpoint?.completedChunks?.toMutableList() ?: mutableListOf()
            val completedIndices = completedCheckpoints.map { it.chunkIndex }.toMutableSet()

            fun encodeCheckpoint(): String = manifestJson.encodeToString(
                ResumableUploadCheckpoint(
                    virtualFileId = virtualFileId,
                    plannedChunks = baseChunks.map {
                        PlannedChunkCheckpoint(
                            chunkIndex = it.chunkIndex,
                            accountId = it.accountId,
                            accountEmail = it.accountEmail,
                            offsetBytes = it.offsetBytes,
                            lengthBytes = it.lengthBytes
                        )
                    },
                    completedChunks = completedCheckpoints
                )
            )

            val nowStart = System.currentTimeMillis()
            var currentCheckpointJson = encodeCheckpoint()
            var completedPrefixBytes = completedCheckpoints.sumOf { it.chunkSize }

            transferDao.upsert(
                TransferJobEntity(
                    jobId = jobId,
                    direction = TransferDirection.UPLOAD.name,
                    fileName = meta.displayName,
                    sourceUri = sourceUri.toString(),
                    targetFolderId = targetFolderId,
                    targetFileId = virtualFileId,
                    totalBytes = fileSize,
                    bytesTransferred = completedPrefixBytes,
                    currentChunkIndex = existingJob?.currentChunkIndex ?: 0,
                    totalChunks = baseChunks.size,
                    activeSessionUri = existingJob?.activeSessionUri,
                    activeAccountId = existingJob?.activeAccountId,
                    checkpointJson = currentCheckpointJson,
                    state = TransferState.RUNNING.name,
                    attemptCount = (existingJob?.attemptCount ?: 0) + 1,
                    createdAt = existingJob?.createdAt ?: nowStart,
                    updatedAt = nowStart
                )
            )

            val placements = completedCheckpoints.map { done ->
                FilePlacementEntity(
                    fileId = virtualFileId,
                    accountId = done.accountId,
                    driveFileId = done.driveFileId,
                    chunkIndex = done.chunkIndex,
                    chunkSize = done.chunkSize,
                    chunkChecksum = done.chunkChecksum,
                    copyIndex = 0
                )
            }.toMutableList()

            val manifestEntries = completedCheckpoints.map { done ->
                ChunkManifestEntry(
                    chunkIndex = done.chunkIndex,
                    accountEmail = done.accountEmail,
                    driveFileId = done.driveFileId,
                    remoteFileName = done.remoteFileName,
                    byteLength = done.chunkSize,
                    sha256 = done.chunkChecksum
                )
            }.toMutableList()

            // Primary upload (copyIndex = 0), skipping chunks already committed before any retry
            for (chunk in baseChunks) {
                if (chunk.chunkIndex in completedIndices) continue

                val accountEntity = accountDao.getById(chunk.accountId)
                    ?: throw PoolError.AccountSignedOut(chunk.accountId, chunk.accountEmail)

                val driveFolderId = ensureDrivePoolFolderWithErrorHandling(
                    accountEntity, jobId, completedPrefixBytes, chunk.chunkIndex, currentCheckpointJson
                )

                val remoteName = if (isChunked) {
                    "${meta.displayName}.part${chunk.chunkIndex + 1}of${baseChunks.size}"
                } else {
                    meta.displayName
                }
                val chunkMime = if (isChunked) "application/octet-stream" else meta.mimeType
                val chunkSha = if (isChunked) {
                    ChecksumUtil.sha256Hex(tempFile, chunk.offsetBytes, chunk.lengthBytes)
                } else {
                    fullSha256
                }

                val resumeSession = if (
                    existingJob?.currentChunkIndex == chunk.chunkIndex &&
                    existingJob.activeAccountId == accountEntity.accountId
                ) {
                    existingJob.activeSessionUri
                } else {
                    null
                }

                val uploaded = try {
                    driveClient.uploadByteRangeResumable(
                        accountId = accountEntity.accountId,
                        accountEmail = accountEntity.email,
                        parentDriveFolderId = driveFolderId,
                        localFile = tempFile,
                        fileOffset = chunk.offsetBytes,
                        byteLength = chunk.lengthBytes,
                        remoteFileName = remoteName,
                        mimeType = chunkMime,
                        existingSessionUri = resumeSession,
                        onSessionCreated = { sessionUri ->
                            transferDao.updateProgress(
                                jobId = jobId,
                                bytesTransferred = completedPrefixBytes,
                                chunkIndex = chunk.chunkIndex,
                                sessionUri = sessionUri,
                                accountId = accountEntity.accountId,
                                checkpointJson = currentCheckpointJson,
                                state = TransferState.RUNNING.name,
                                errorMessage = null,
                                updatedAt = System.currentTimeMillis()
                            )
                        },
                        onProgress = { uploadedInChunk, _ ->
                            val totalUploaded = (completedPrefixBytes + uploadedInChunk).coerceAtMost(fileSize)
                            onProgress(totalUploaded, fileSize)
                        }
                    )
                } catch (err: PoolError) {
                    markAccountError(accountEntity.accountId, err)
                    val latestJob = transferDao.getById(jobId)
                    markTransferError(
                        jobId = jobId,
                        bytesTransferred = completedPrefixBytes,
                        chunkIndex = chunk.chunkIndex,
                        sessionUri = latestJob?.activeSessionUri,
                        accountId = accountEntity.accountId,
                        checkpointJson = currentCheckpointJson,
                        err = err
                    )
                    throw err
                }

                completedPrefixBytes += chunk.lengthBytes
                val nowChunk = System.currentTimeMillis()

                placements += FilePlacementEntity(
                    fileId = virtualFileId,
                    accountId = accountEntity.accountId,
                    driveFileId = uploaded.id,
                    chunkIndex = chunk.chunkIndex,
                    chunkSize = chunk.lengthBytes,
                    chunkChecksum = chunkSha,
                    copyIndex = 0
                )

                manifestEntries += ChunkManifestEntry(
                    chunkIndex = chunk.chunkIndex,
                    accountEmail = accountEntity.email,
                    driveFileId = uploaded.id,
                    remoteFileName = remoteName,
                    byteLength = chunk.lengthBytes,
                    sha256 = chunkSha
                )

                completedCheckpoints += CompletedChunkCheckpoint(
                    chunkIndex = chunk.chunkIndex,
                    accountId = accountEntity.accountId,
                    accountEmail = accountEntity.email,
                    driveFileId = uploaded.id,
                    remoteFileName = remoteName,
                    chunkSize = chunk.lengthBytes,
                    chunkChecksum = chunkSha
                )
                completedIndices += chunk.chunkIndex
                currentCheckpointJson = encodeCheckpoint()

                updateAccountUsageAfterUpload(accountEntity, chunk.lengthBytes, nowChunk)

                transferDao.updateProgress(
                    jobId = jobId,
                    bytesTransferred = completedPrefixBytes,
                    chunkIndex = chunk.chunkIndex + 1,
                    sessionUri = null,
                    accountId = accountEntity.accountId,
                    checkpointJson = currentCheckpointJson,
                    state = TransferState.RUNNING.name,
                    errorMessage = null,
                    updatedAt = nowChunk
                )
            }

            // Optional Phase 3 Redundancy copies (copyIndex = 1, 2) onto distinct accounts
            var actualCopies = 1
            if (!isChunked && targetCopies.size > 1) {
                val primaryAccountId = baseChunks.first().accountId
                val extraAccounts = targetCopies.filter { it.accountId != primaryAccountId }
                for (extraAcc in extraAccounts) {
                    val entity = accountDao.getById(extraAcc.accountId) ?: continue
                    runCatching {
                        val folderId = driveClient.ensureDrivePoolFolder(
                            entity.accountId, entity.email, entity.drivePoolFolderId
                        ).also { id ->
                            if (entity.drivePoolFolderId != id) {
                                accountDao.updateDrivePoolFolderId(entity.accountId, id)
                            }
                        }
                        val copyDto = driveClient.uploadFile(
                            accountId = entity.accountId,
                            accountEmail = entity.email,
                            parentDriveFolderId = folderId,
                            localFile = tempFile,
                            remoteFileName = meta.displayName,
                            mimeType = meta.mimeType
                        )
                        placements += FilePlacementEntity(
                            fileId = virtualFileId,
                            accountId = entity.accountId,
                            driveFileId = copyDto.id,
                            chunkIndex = 0,
                            chunkSize = fileSize,
                            chunkChecksum = fullSha256,
                            copyIndex = actualCopies
                        )
                        updateAccountUsageAfterUpload(entity, fileSize, System.currentTimeMillis())
                        actualCopies++
                    }
                }
            }

            if (isChunked && baseChunks.isNotEmpty()) {
                val primaryAcc = accountDao.getById(baseChunks.first().accountId)
                val primaryFolder = primaryAcc?.drivePoolFolderId
                if (primaryAcc != null && !primaryFolder.isNullOrBlank()) {
                    val manifest = SplitFileManifest(
                        originalFileName = meta.displayName,
                        mimeType = meta.mimeType,
                        totalSize = fileSize,
                        fullSha256 = fullSha256,
                        chunks = manifestEntries
                    )
                    runCatching {
                        driveClient.uploadSmallTextFile(
                            accountId = primaryAcc.accountId,
                            accountEmail = primaryAcc.email,
                            parentDriveFolderId = primaryFolder,
                            remoteFileName = "${meta.displayName}.drivepool-manifest.json",
                            mimeType = "application/json",
                            content = manifestJson.encodeToString(manifest)
                        )
                    }
                }
            }

            val nowEnd = System.currentTimeMillis()
            val virtualPath = buildChildPath(parentFolder.virtualPath, meta.displayName)
            val fileEntity = VirtualFileEntity(
                fileId = virtualFileId,
                folderId = targetFolderId,
                name = meta.displayName,
                virtualPath = virtualPath,
                mimeType = meta.mimeType,
                totalSize = fileSize,
                sha256Checksum = fullSha256,
                isChunked = isChunked,
                redundancyCopies = actualCopies,
                createdAt = nowEnd,
                updatedAt = nowEnd
            )
            virtualTreeDao.insertFileWithPlacements(fileEntity, placements)

            transferDao.updateProgress(
                jobId = jobId,
                bytesTransferred = fileSize,
                chunkIndex = baseChunks.size,
                sessionUri = null,
                accountId = null,
                checkpointJson = null,
                state = TransferState.COMPLETED.name,
                errorMessage = null,
                updatedAt = nowEnd
            )

            checkAndNotifyLowSpaceAlert()
            onProgress(fileSize, fileSize)
            fileEntity
        } finally {
            tempFile.delete()
        }
    }

    /**
     * Adds redundant copies of an existing unchunked file up to [targetCopies] (2 or 3)
     * across distinct active accounts.
     */
    suspend fun addRedundancyCopies(fileId: String, targetCopies: Int): Int = withContext(Dispatchers.IO) {
        val clamped = targetCopies.coerceIn(1, 3)
        val file = virtualTreeDao.getFileById(fileId) ?: error("File not found.")
        if (file.isChunked) {
            throw IllegalStateException("Redundancy copies are supported for non-split files.")
        }
        val existingPlacements = virtualTreeDao.getPlacementsForFile(fileId)
        if (existingPlacements.size >= clamped) return@withContext existingPlacements.size

        val existingAccountIds = existingPlacements.map { it.accountId }.toSet()
        val domainAccounts = accountDao.getAll().map { it.toDomain() }
        val needed = clamped - existingPlacements.size

        val plan = redundancyPlanner.pickAccountsForCopies(
            accounts = domainAccounts,
            fileSizeBytes = file.totalSize,
            desiredCopies = needed,
            excludedAccountIds = existingAccountIds
        )
        val targets = when (plan) {
            is RedundancyPlanner.PlanResult.Selected -> plan.accounts
            RedundancyPlanner.PlanResult.NoEligibleAccounts ->
                throw PoolError.PoolFull(file.totalSize, 0L)
        }

        val localCopy = downloadToCache(fileId)
        var currentCopies = existingPlacements.size
        val newPlacements = mutableListOf<FilePlacementEntity>()

        for (target in targets) {
            val entity = accountDao.getById(target.accountId) ?: continue
            val driveFolderId = driveClient.ensureDrivePoolFolder(
                entity.accountId, entity.email, entity.drivePoolFolderId
            ).also { id ->
                if (entity.drivePoolFolderId != id) {
                    accountDao.updateDrivePoolFolderId(entity.accountId, id)
                }
            }
            val uploaded = driveClient.uploadFile(
                accountId = entity.accountId,
                accountEmail = entity.email,
                parentDriveFolderId = driveFolderId,
                localFile = localCopy,
                remoteFileName = file.name,
                mimeType = file.mimeType
            )
            newPlacements += FilePlacementEntity(
                fileId = file.fileId,
                accountId = entity.accountId,
                driveFileId = uploaded.id,
                chunkIndex = 0,
                chunkSize = file.totalSize,
                chunkChecksum = file.sha256Checksum,
                copyIndex = currentCopies
            )
            updateAccountUsageAfterUpload(entity, file.totalSize, System.currentTimeMillis())
            currentCopies++
        }

        if (newPlacements.isNotEmpty()) {
            virtualTreeDao.insertPlacements(newPlacements)
            virtualTreeDao.updateRedundancyCopies(fileId, currentCopies, System.currentTimeMillis())
        }
        currentCopies
    }

    /**
     * Rebalances single-copy, non-chunked files from fuller accounts to emptier accounts safely:
     * upload to destination -> update Room placement -> delete old Drive copy.
     */
    suspend fun rebalancePool(): Int = withContext(Dispatchers.IO) {
        val domainAccounts = accountDao.getAll().map { it.toDomain() }
        val candidates = virtualTreeDao.getRebalanceCandidateFiles().mapNotNull { summary ->
            val owner = summary.ownerAccountId ?: return@mapNotNull null
            RebalancePlanner.MovableFile(
                fileId = summary.file.fileId,
                fileName = summary.file.name,
                sizeBytes = summary.file.totalSize,
                ownerAccountId = owner
            )
        }

        val moves = rebalancePlanner.planMoves(domainAccounts, candidates)
        var movedCount = 0

        for (move in moves) {
            val fromAcc = accountDao.getById(move.fromAccountId) ?: continue
            val toAcc = accountDao.getById(move.toAccountId) ?: continue
            val placements = virtualTreeDao.getPlacementsForFile(move.fileId)
            val sourcePlacement = placements.firstOrNull {
                it.accountId == fromAcc.accountId && it.copyIndex == 0 && it.chunkIndex == 0
            } ?: continue
            val file = virtualTreeDao.getFileById(move.fileId) ?: continue

            val tempFile = File.createTempFile("rebalance_", "_${file.name}", context.cacheDir)
            try {
                tempFile.outputStream().use { out ->
                    driveClient.downloadFile(fromAcc.accountId, fromAcc.email, sourcePlacement.driveFileId, out)
                }
                if (file.sha256Checksum.isNotBlank()) {
                    val hash = ChecksumUtil.sha256Hex(tempFile)
                    if (!hash.equals(file.sha256Checksum, ignoreCase = true)) {
                        continue
                    }
                }

                val toFolderId = driveClient.ensureDrivePoolFolder(
                    toAcc.accountId, toAcc.email, toAcc.drivePoolFolderId
                ).also { id ->
                    if (toAcc.drivePoolFolderId != id) {
                        accountDao.updateDrivePoolFolderId(toAcc.accountId, id)
                    }
                }

                val uploaded = driveClient.uploadFile(
                    accountId = toAcc.accountId,
                    accountEmail = toAcc.email,
                    parentDriveFolderId = toFolderId,
                    localFile = tempFile,
                    remoteFileName = file.name,
                    mimeType = file.mimeType
                )

                // Point local index to the new Drive file BEFORE deleting the old copy
                virtualTreeDao.reassignPlacement(sourcePlacement.id, toAcc.accountId, uploaded.id)

                val now = System.currentTimeMillis()
                updateAccountUsageAfterUpload(toAcc, file.totalSize, now)

                // Delete old copy on source account and restore source free quota
                runCatching {
                    driveClient.deleteFileConfirmed(fromAcc.accountId, fromAcc.email, sourcePlacement.driveFileId)
                    val refreshedFrom = accountDao.getById(fromAcc.accountId) ?: fromAcc
                    accountDao.upsert(
                        refreshedFrom.copy(
                            usedBytes = (refreshedFrom.usedBytes - file.totalSize).coerceAtLeast(0L),
                            freeBytes = (refreshedFrom.freeBytes + file.totalSize).coerceAtMost(refreshedFrom.totalBytes),
                            status = AccountStatus.ACTIVE.name,
                            lastSyncedAt = now
                        )
                    )
                }
                movedCount++
            } catch (err: PoolError) {
                markAccountError(fromAcc.accountId, err)
            } finally {
                tempFile.delete()
            }
        }
        movedCount
    }

    /**
     * Downloads a file from whichever account(s) hold it.
     * Supports automatic failover across redundancy copies (`copyIndex = 0, 1, 2`) if one account
     * is offline or signed out, and sequential chunk reassembly for split files.
     */
    suspend fun downloadToCache(
        fileId: String,
        onProgress: suspend (Float) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        val file = virtualTreeDao.getFileById(fileId) ?: error("File not found in index.")
        val allPlacements = virtualTreeDao.getPlacementsForFile(fileId)
        if (allPlacements.isEmpty()) error("No Drive placement found for ${file.name}.")

        val downloadsDir = File(context.cacheDir, "downloads").apply { mkdirs() }
        val safeName = file.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val destFile = File(downloadsDir, "${file.fileId}_$safeName")

        val copyGroups = allPlacements.groupBy { it.copyIndex }.toSortedMap()
        var lastError: Exception? = null

        for ((_, copyPlacements) in copyGroups) {
            val orderedChunks = copyPlacements.sortedBy { it.chunkIndex }
            val totalBytes = file.totalSize.coerceAtLeast(1L)
            var downloadedSoFar = 0L

            try {
                destFile.outputStream().use { joinedOut ->
                    for (placement in orderedChunks) {
                        val account = accountDao.getById(placement.accountId)
                            ?: throw PoolError.AccountSignedOut(placement.accountId, "Removed account")

                        val chunkTemp = File.createTempFile("chunk_${placement.chunkIndex}_", ".part", context.cacheDir)
                        try {
                            chunkTemp.outputStream().use { chunkOut ->
                                driveClient.downloadFile(
                                    accountId = account.accountId,
                                    accountEmail = account.email,
                                    driveFileId = placement.driveFileId,
                                    outputStream = chunkOut
                                ) { readInChunk, _ ->
                                    val aggregate = (downloadedSoFar + readInChunk).coerceAtMost(totalBytes)
                                    onProgress((aggregate.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                                }
                            }
                            if (placement.chunkChecksum.isNotBlank()) {
                                val actualChunkHash = ChecksumUtil.sha256Hex(chunkTemp)
                                if (!actualChunkHash.equals(placement.chunkChecksum, ignoreCase = true)) {
                                    throw PoolError.ChecksumMismatch("${file.name} (part ${placement.chunkIndex + 1})")
                                }
                            }
                            chunkTemp.inputStream().use { input -> input.copyTo(joinedOut) }
                            downloadedSoFar += placement.chunkSize
                        } finally {
                            chunkTemp.delete()
                        }
                    }
                    joinedOut.flush()
                }

                if (file.sha256Checksum.isNotBlank()) {
                    val actualFullHash = ChecksumUtil.sha256Hex(destFile)
                    if (!actualFullHash.equals(file.sha256Checksum, ignoreCase = true)) {
                        throw PoolError.ChecksumMismatch(file.name)
                    }
                }

                onProgress(1f)
                return@withContext destFile
            } catch (err: PoolError) {
                destFile.delete()
                if (err !is PoolError.ChecksumMismatch && orderedChunks.size == 1) {
                    markAccountError(orderedChunks.first().accountId, err)
                }
                lastError = err
            } catch (err: Exception) {
                destFile.delete()
                lastError = err
            }
        }

        throw lastError ?: IllegalStateException("Unable to download ${file.name}.")
    }

    suspend fun downloadToStream(
        fileId: String,
        outputStream: OutputStream,
        onProgress: suspend (Float) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val cached = downloadToCache(fileId, onProgress)
        cached.inputStream().use { input -> input.copyTo(outputStream) }
    }

    /**
     * Discovers files already stored in Google Drive (inside `DrivePool/` or opened with this app)
     * across all connected accounts and imports any missing ones into the local Room index.
     */
    suspend fun syncFilesFromConnectedDrives(): Int = withContext(Dispatchers.IO) {
        val accounts = accountDao.getAll()
        var importedTotal = 0
        for (account in accounts) {
            if (account.status == AccountStatus.NEEDS_REAUTH.name) continue
            try {
                val remoteFiles = driveClient.listAllVisibleFiles(account.accountId, account.email)
                importedTotal += importDiscoveredDriveFiles(account, remoteFiles)
            } catch (err: PoolError) {
                markAccountError(account.accountId, err)
            }
        }
        importedTotal
    }

    /**
     * Imports a list of remote [DriveFileDto] entries for [account] into the local Room index,
     * skipping already-indexed files, Google Docs virtual types, and raw split-chunk parts.
     */
    suspend fun importDiscoveredDriveFiles(
        account: AccountEntity,
        remoteFiles: List<DriveFileDto>
    ): Int {
        val now = System.currentTimeMillis()
        var imported = 0
        val chunkPartPattern = Regex(""".+\.part\d+of\d+$""")

        // First reconstruct any split-file manifests if all chunk accounts are connected
        val manifests = remoteFiles.filter {
            (it.name ?: "").endsWith(".drivepool-manifest.json", ignoreCase = true)
        }
        val accountsByEmail = accountDao.getAll().associateBy { it.email.lowercase() }

        for (manifestDto in manifests) {
            val alreadyIndexed = virtualTreeDao.getPlacementByDriveFileId(account.accountId, manifestDto.id)
            if (alreadyIndexed != null) continue
            runCatching {
                val baos = java.io.ByteArrayOutputStream()
                driveClient.downloadFile(account.accountId, account.email, manifestDto.id, baos)
                val manifest = lenientJson
                    .decodeFromString<SplitFileManifest>(baos.toString(Charsets.UTF_8.name()))
                val firstChunk = manifest.chunks.firstOrNull() ?: return@runCatching
                val firstAcc = accountsByEmail[firstChunk.accountEmail.lowercase()] ?: return@runCatching
                if (virtualTreeDao.getPlacementByDriveFileId(firstAcc.accountId, firstChunk.driveFileId) != null) {
                    return@runCatching
                }
                val chunkPlacements = manifest.chunks.mapNotNull { entry ->
                    val chunkAcc = accountsByEmail[entry.accountEmail.lowercase()] ?: return@mapNotNull null
                    entry to chunkAcc
                }
                if (chunkPlacements.size != manifest.chunks.size) return@runCatching

                val virtualFileId = UUID.randomUUID().toString()
                val fileEntity = VirtualFileEntity(
                    fileId = virtualFileId,
                    folderId = VirtualFolderEntity.ROOT_FOLDER_ID,
                    name = manifest.originalFileName,
                    virtualPath = "/${manifest.originalFileName}",
                    mimeType = manifest.mimeType,
                    totalSize = manifest.totalSize,
                    sha256Checksum = manifest.fullSha256,
                    isChunked = true,
                    redundancyCopies = 1,
                    createdAt = now,
                    updatedAt = now
                )
                val placements = chunkPlacements.map { (entry, acc) ->
                    FilePlacementEntity(
                        fileId = virtualFileId,
                        accountId = acc.accountId,
                        driveFileId = entry.driveFileId,
                        chunkIndex = entry.chunkIndex,
                        chunkSize = entry.byteLength,
                        chunkChecksum = entry.sha256,
                        copyIndex = 0
                    )
                }
                virtualTreeDao.insertFileWithPlacements(fileEntity, placements)
                imported++
            }
        }

        for (dto in remoteFiles) {
            val fileName = dto.name?.takeIf { it.isNotBlank() } ?: continue
            val mime = dto.mimeType ?: "application/octet-stream"
            if (mime.startsWith("application/vnd.google-apps.")) continue
            if (fileName.endsWith(".drivepool-manifest.json", ignoreCase = true)) continue
            if (chunkPartPattern.matches(fileName)) continue

            if (virtualTreeDao.getPlacementByDriveFileId(account.accountId, dto.id) != null) {
                continue
            }

            val sizeBytes = dto.size?.toLongOrNull() ?: 0L
            val sha = dto.sha256Checksum.orEmpty()
            val virtualFileId = UUID.randomUUID().toString()
            val fileEntity = VirtualFileEntity(
                fileId = virtualFileId,
                folderId = VirtualFolderEntity.ROOT_FOLDER_ID,
                name = fileName,
                virtualPath = "/$fileName",
                mimeType = mime,
                totalSize = sizeBytes,
                sha256Checksum = sha,
                isChunked = false,
                redundancyCopies = 1,
                createdAt = now,
                updatedAt = now
            )
            val placement = FilePlacementEntity(
                fileId = virtualFileId,
                accountId = account.accountId,
                driveFileId = dto.id,
                chunkIndex = 0,
                chunkSize = sizeBytes,
                chunkChecksum = sha,
                copyIndex = 0
            )
            virtualTreeDao.insertFileWithPlacements(fileEntity, listOf(placement))
            imported++
        }
        return imported
    }

    /**
     * Deletes a file (and all of its chunks/copies) from Google Drive and the local index.
     * Caller MUST have obtained explicit user confirmation in the UI before calling this method.
     */
    suspend fun deleteFileConfirmed(fileId: String, confirmedByUser: Boolean) {
        require(confirmedByUser) { "Refusing to delete Drive file without explicit user confirmation." }
        val file = virtualTreeDao.getFileById(fileId) ?: return
        val placements = virtualTreeDao.getPlacementsForFile(fileId)
        val now = System.currentTimeMillis()

        for (placement in placements) {
            val account = accountDao.getById(placement.accountId) ?: continue
            try {
                driveClient.deleteFileConfirmed(account.accountId, account.email, placement.driveFileId)
                val restoredFree = (account.freeBytes + placement.chunkSize).coerceAtMost(account.totalBytes)
                val reducedUsed = (account.usedBytes - placement.chunkSize).coerceAtLeast(0L)
                accountDao.upsert(
                    account.copy(
                        usedBytes = reducedUsed,
                        freeBytes = restoredFree,
                        status = AccountStatus.ACTIVE.name,
                        lastSyncedAt = now,
                        lastErrorMessage = null
                    )
                )
            } catch (err: PoolError) {
                markAccountError(account.accountId, err)
                throw err
            }
        }
        virtualTreeDao.deleteFileById(file.fileId)
    }

    suspend fun deleteFolderConfirmed(folderId: String, confirmedByUser: Boolean) {
        require(confirmedByUser) { "Refusing to delete folder without explicit user confirmation." }
        if (folderId == VirtualFolderEntity.ROOT_FOLDER_ID) {
            throw IllegalArgumentException("Root folder cannot be deleted.")
        }
        val childFolders = virtualTreeDao.getChildFolders(folderId)
        for (child in childFolders) {
            deleteFolderConfirmed(child.folderId, confirmedByUser = true)
        }
        val files = virtualTreeDao.getFilesInFolder(folderId)
        for (file in files) {
            deleteFileConfirmed(file.fileId, confirmedByUser = true)
        }
        virtualTreeDao.deleteFolderById(folderId)
    }

    private suspend fun ensureDrivePoolFolderWithErrorHandling(
        accountEntity: AccountEntity,
        jobId: String,
        completedPrefixBytes: Long,
        chunkIndex: Int,
        checkpointJson: String?
    ): String {
        return try {
            driveClient.ensureDrivePoolFolder(
                accountId = accountEntity.accountId,
                accountEmail = accountEntity.email,
                existingFolderId = accountEntity.drivePoolFolderId
            ).also { folderId ->
                if (accountEntity.drivePoolFolderId != folderId) {
                    accountDao.updateDrivePoolFolderId(accountEntity.accountId, folderId)
                }
            }
        } catch (err: PoolError) {
            markAccountError(accountEntity.accountId, err)
            markTransferError(jobId, completedPrefixBytes, chunkIndex, null, accountEntity.accountId, checkpointJson, err)
            throw err
        }
    }

    private suspend fun updateAccountUsageAfterUpload(
        accountEntity: AccountEntity,
        addedBytes: Long,
        timestamp: Long
    ) {
        val current = accountDao.getById(accountEntity.accountId) ?: accountEntity
        val newUsed = current.usedBytes + addedBytes
        val newFree = (current.freeBytes - addedBytes).coerceAtLeast(0L)
        accountDao.upsert(
            current.copy(
                usedBytes = newUsed,
                freeBytes = newFree,
                status = if (newFree == 0L) AccountStatus.QUOTA_FULL.name else AccountStatus.ACTIVE.name,
                lastSyncedAt = timestamp,
                lastErrorMessage = null
            )
        )
    }

    private suspend fun checkAndNotifyLowSpaceAlert() {
        val accounts = accountDao.getAll()
        if (accounts.isEmpty()) return
        val total = accounts.sumOf { it.totalBytes }
        val used = accounts.sumOf { it.usedBytes }
        val free = accounts.sumOf { it.freeBytes }
        if (total > 0L && used.toFloat() / total.toFloat() >= 0.85f) {
            val pct = ((used.toFloat() / total.toFloat()) * 100f).toInt()
            TransferNotificationHelper.postLowSpaceAlert(context, pct, formatBytes(free))
        }
    }

    private suspend fun updateDescendantPaths(
        folderId: String,
        oldPrefix: String,
        newPrefix: String,
        now: Long
    ) {
        val childFiles = virtualTreeDao.getFilesInFolder(folderId)
        for (file in childFiles) {
            val updatedPath = buildChildPath(newPrefix, file.name)
            virtualTreeDao.renameFile(file.fileId, file.name, updatedPath, now)
        }
        val childFolders = virtualTreeDao.getChildFolders(folderId)
        for (child in childFolders) {
            val childNewPath = child.virtualPath.replaceFirst(oldPrefix, newPrefix)
            virtualTreeDao.renameFolder(child.folderId, child.name, childNewPath, now)
            updateDescendantPaths(child.folderId, oldPrefix, newPrefix, now)
        }
    }

    private suspend fun markAccountError(accountId: String, err: PoolError) {
        val now = System.currentTimeMillis()
        when (err) {
            is PoolError.AccountSignedOut ->
                accountDao.updateStatus(accountId, AccountStatus.NEEDS_REAUTH.name, err.message, now)
            is PoolError.Offline ->
                accountDao.updateStatus(accountId, AccountStatus.OFFLINE.name, err.message, now)
            is PoolError.PoolFull ->
                accountDao.updateStatus(accountId, AccountStatus.QUOTA_FULL.name, err.message, now)
            else -> Unit
        }
    }

    private suspend fun markTransferError(
        jobId: String,
        bytesTransferred: Long,
        chunkIndex: Int,
        sessionUri: String?,
        accountId: String?,
        checkpointJson: String?,
        err: PoolError
    ) {
        val nextState = when (err) {
            is PoolError.Offline, is PoolError.TransientRateLimit -> TransferState.PAUSED_RETRY
            else -> TransferState.FAILED
        }
        transferDao.updateProgress(
            jobId = jobId,
            bytesTransferred = bytesTransferred,
            chunkIndex = chunkIndex,
            sessionUri = sessionUri,
            accountId = accountId,
            checkpointJson = checkpointJson,
            state = nextState.name,
            errorMessage = err.message,
            updatedAt = System.currentTimeMillis()
        )
    }

    private fun buildChildPath(parentPath: String, childName: String): String {
        val base = parentPath.trimEnd('/')
        return if (base.isEmpty()) "/$childName" else "$base/$childName"
    }

    data class UriMetadata(val displayName: String, val mimeType: String, val sizeBytes: Long)

    private fun readUriMetadata(resolver: ContentResolver, uri: Uri): UriMetadata {
        var name: String? = null
        var size = 0L
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0) name = cursor.getString(nameIdx)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                    }
                }
        } else if (uri.scheme == ContentResolver.SCHEME_FILE) {
            uri.path?.let { path ->
                val f = File(path)
                if (f.exists()) {
                    name = f.name
                    size = f.length()
                }
            }
        }
        val pathFallback = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        val resolvedName = name?.takeIf { it.isNotBlank() }
            ?: pathFallback
            ?: "file_${System.currentTimeMillis()}"
        val resolvedMime = resolver.getType(uri)
            ?: MimeTypeMap.getFileExtensionFromUrl(resolvedName)
                ?.lowercase()
                ?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
            ?: "application/octet-stream"
        return UriMetadata(resolvedName, resolvedMime, size)
    }

    private fun AccountEntity.toDomain(): AccountStorage =
        AccountStorage(
            accountId = accountId,
            email = email,
            displayName = displayName,
            totalBytes = totalBytes,
            usedBytes = usedBytes,
            freeBytes = freeBytes,
            status = runCatching { AccountStatus.valueOf(status) }.getOrDefault(AccountStatus.ACTIVE),
            lastSyncedAt = lastSyncedAt,
            lastErrorMessage = lastErrorMessage
        )

    private fun IndexedFileSummary.toDomain(): VirtualNode.FileItem =
        VirtualNode.FileItem(
            id = file.fileId,
            name = file.name,
            parentId = file.folderId,
            virtualPath = file.virtualPath,
            mimeType = file.mimeType,
            totalSize = file.totalSize,
            sha256Checksum = file.sha256Checksum,
            isChunked = file.isChunked,
            chunkCount = chunkCount.coerceAtLeast(1),
            redundancyCopies = file.redundancyCopies,
            ownerAccountId = ownerAccountId,
            ownerAccountEmail = ownerEmail,
            ownerAccountStatus = ownerStatus?.let {
                runCatching { AccountStatus.valueOf(it) }.getOrNull()
            },
            updatedAt = file.updatedAt
        )
}
