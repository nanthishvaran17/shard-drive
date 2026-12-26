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
import com.drivepool.app.domain.hash.ChecksumUtil
import com.drivepool.app.domain.model.AccountStatus
import com.drivepool.app.domain.model.AccountStorage
import com.drivepool.app.domain.model.PoolError
import com.drivepool.app.domain.model.VirtualNode
import com.drivepool.app.domain.planner.AccountPicker
import com.drivepool.app.domain.planner.ChunkPlanner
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

/**
 * Coordinates the single virtual folder tree across all connected accounts,
 * automatic account picking and chunk splitting on upload, resumable transfer tracking,
 * and transparent chunk reassembly on download.
 */
class StoragePoolRepository(
    private val context: Context,
    private val accountDao: AccountDao,
    private val virtualTreeDao: VirtualTreeDao,
    private val transferDao: TransferDao,
    private val driveClient: AccountDriveClient,
    private val accountPicker: AccountPicker = AccountPicker(),
    private val chunkPlanner: ChunkPlanner = ChunkPlanner()
) {
    private val manifestJson = Json { prettyPrint = true }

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

        // Single-account files are renamed in Drive too; chunked parts keep part suffixes updated
        for (placement in placements) {
            val account = accountDao.getById(placement.accountId) ?: continue
            val remoteName = if (file.isChunked) {
                "$trimmed.part${placement.chunkIndex + 1}of${placements.size}"
            } else {
                trimmed
            }
            try {
                driveClient.renameFile(account.accountId, account.email, placement.driveFileId, remoteName)
            } catch (err: PoolError.AccountSignedOut) {
                accountDao.updateStatus(account.accountId, AccountStatus.NEEDS_REAUTH.name, err.message, now)
                throw err
            } catch (err: PoolError.Offline) {
                accountDao.updateStatus(account.accountId, AccountStatus.OFFLINE.name, err.message, now)
                throw err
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

    /**
     * Reads URI metadata (displayName, mimeType, size) without copying the full file yet.
     */
    fun inspectUri(uri: Uri): UriMetadata = readUriMetadata(context.contentResolver, uri)

    /**
     * Uploads a local Android content URI using [ChunkPlanner]:
     * - Single-account upload when one account can hold the full file.
     * - Multi-account chunked split upload when the file exceeds any single account's free space.
     * Persists resumable session URIs and progress in [transferDao].
     */
    suspend fun uploadFromUri(
        targetFolderId: String,
        sourceUri: Uri,
        existingJobId: String? = null,
        onProgress: (bytesUploaded: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): VirtualFileEntity = withContext(Dispatchers.IO) {
        val parentFolder = virtualTreeDao.getFolderById(targetFolderId)
            ?: error("Target folder does not exist.")

        val meta = readUriMetadata(context.contentResolver, sourceUri)
        val jobId = existingJobId ?: UUID.randomUUID().toString()
        val existingJob = transferDao.getById(jobId)

        val tempFile = File.createTempFile("upload_", "_${meta.displayName}", context.cacheDir)
        try {
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                tempFile.outputStream().use { out -> input.copyTo(out) }
            } ?: error("Unable to read selected file from device.")

            val fileSize = tempFile.length()
            val fullSha256 = ChecksumUtil.sha256Hex(tempFile)
            val accountEntities = accountDao.getAll()
            val domainAccounts = accountEntities.map { it.toDomain() }

            val plan = chunkPlanner.planUpload(domainAccounts, fileSize)
            val chunks: List<ChunkPlanner.ChunkAssignment> = when (plan) {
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

            val isChunked = chunks.size > 1
            val nowStart = System.currentTimeMillis()
            transferDao.upsert(
                TransferJobEntity(
                    jobId = jobId,
                    direction = TransferDirection.UPLOAD.name,
                    fileName = meta.displayName,
                    sourceUri = sourceUri.toString(),
                    targetFolderId = targetFolderId,
                    totalBytes = fileSize,
                    bytesTransferred = existingJob?.bytesTransferred ?: 0L,
                    currentChunkIndex = existingJob?.currentChunkIndex ?: 0,
                    totalChunks = chunks.size,
                    activeSessionUri = existingJob?.activeSessionUri,
                    activeAccountId = existingJob?.activeAccountId,
                    state = TransferState.RUNNING.name,
                    attemptCount = (existingJob?.attemptCount ?: 0) + 1,
                    createdAt = existingJob?.createdAt ?: nowStart,
                    updatedAt = nowStart
                )
            )

            val virtualFileId = UUID.randomUUID().toString()
            val placements = mutableListOf<FilePlacementEntity>()
            val manifestEntries = mutableListOf<ChunkManifestEntry>()
            var completedPrefixBytes = 0L

            for (chunk in chunks) {
                val accountEntity = accountDao.getById(chunk.accountId)
                    ?: throw PoolError.AccountSignedOut(chunk.accountId, chunk.accountEmail)

                val driveFolderId = try {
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
                    markTransferError(jobId, completedPrefixBytes, chunk.chunkIndex, null, accountEntity.accountId, err)
                    throw err
                }

                val remoteName = if (isChunked) {
                    "${meta.displayName}.part${chunk.chunkIndex + 1}of${chunks.size}"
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
                            kotlinx.coroutines.runBlocking {
                                transferDao.updateProgress(
                                    jobId = jobId,
                                    bytesTransferred = completedPrefixBytes,
                                    chunkIndex = chunk.chunkIndex,
                                    sessionUri = sessionUri,
                                    accountId = accountEntity.accountId,
                                    state = TransferState.RUNNING.name,
                                    errorMessage = null,
                                    updatedAt = System.currentTimeMillis()
                                )
                            }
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

                // Update account quota estimate immediately
                val newUsed = accountEntity.usedBytes + chunk.lengthBytes
                val newFree = (accountEntity.freeBytes - chunk.lengthBytes).coerceAtLeast(0L)
                accountDao.upsert(
                    accountEntity.copy(
                        usedBytes = newUsed,
                        freeBytes = newFree,
                        status = if (newFree == 0L) AccountStatus.QUOTA_FULL.name else AccountStatus.ACTIVE.name,
                        lastSyncedAt = nowChunk,
                        lastErrorMessage = null
                    )
                )

                transferDao.updateProgress(
                    jobId = jobId,
                    bytesTransferred = completedPrefixBytes,
                    chunkIndex = chunk.chunkIndex + 1,
                    sessionUri = null,
                    accountId = accountEntity.accountId,
                    state = TransferState.RUNNING.name,
                    errorMessage = null,
                    updatedAt = nowChunk
                )
            }

            // Store a human-readable recovery manifest in Drive when a file is split across accounts
            if (isChunked && chunks.isNotEmpty()) {
                val primaryAcc = accountDao.getById(chunks.first().accountId)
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
                redundancyCopies = 1,
                createdAt = nowEnd,
                updatedAt = nowEnd
            )
            virtualTreeDao.insertFileWithPlacements(fileEntity, placements)

            transferDao.updateProgress(
                jobId = jobId,
                bytesTransferred = fileSize,
                chunkIndex = chunks.size,
                sessionUri = null,
                accountId = null,
                state = TransferState.COMPLETED.name,
                errorMessage = null,
                updatedAt = nowEnd
            )
            onProgress(fileSize, fileSize)
            fileEntity
        } finally {
            tempFile.delete()
        }
    }

    /**
     * Downloads a file from whichever account(s) hold it. If the file was split into chunks across
     * multiple accounts, downloads each chunk in order, verifies chunk checksums, and joins them.
     */
    suspend fun downloadToCache(
        fileId: String,
        onProgress: (Float) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        val file = virtualTreeDao.getFileById(fileId) ?: error("File not found in index.")
        val placements = virtualTreeDao.getPlacementsForFile(fileId)
            .filter { it.copyIndex == 0 }
            .sortedBy { it.chunkIndex }
        if (placements.isEmpty()) error("No Drive placement found for ${file.name}.")

        val downloadsDir = File(context.cacheDir, "downloads").apply { mkdirs() }
        val safeName = file.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val destFile = File(downloadsDir, "${file.fileId}_$safeName")

        val totalBytes = file.totalSize.coerceAtLeast(1L)
        var downloadedSoFar = 0L

        try {
            destFile.outputStream().use { joinedOut ->
                for (placement in placements) {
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
            destFile
        } catch (err: PoolError) {
            destFile.delete()
            // Do not blindly mark a specific account if checksum mismatch happened locally
            if (err !is PoolError.ChecksumMismatch && placements.size == 1) {
                markAccountError(placements.first().accountId, err)
            }
            throw err
        } catch (err: Exception) {
            destFile.delete()
            throw err
        }
    }

    suspend fun downloadToStream(
        fileId: String,
        outputStream: OutputStream,
        onProgress: (Float) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val cached = downloadToCache(fileId, onProgress)
        cached.inputStream().use { input -> input.copyTo(outputStream) }
    }

    /**
     * Deletes a file (and all of its chunks) from Google Drive and the local index.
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
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) name = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        val resolvedName = name?.takeIf { it.isNotBlank() } ?: "file_${System.currentTimeMillis()}"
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
            ownerAccountId = ownerAccountId,
            ownerAccountEmail = ownerEmail,
            ownerAccountStatus = ownerStatus?.let {
                runCatching { AccountStatus.valueOf(it) }.getOrNull()
            },
            updatedAt = file.updatedAt
        )
}
