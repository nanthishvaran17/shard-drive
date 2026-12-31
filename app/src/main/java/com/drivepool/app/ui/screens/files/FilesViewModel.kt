package com.drivepool.app.ui.screens.files

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.drivepool.app.data.local.entity.TransferDirection
import com.drivepool.app.data.local.entity.TransferState
import com.drivepool.app.data.local.entity.VirtualFolderEntity
import com.drivepool.app.data.repository.AccountRepository
import com.drivepool.app.data.repository.FileTypeFilter
import com.drivepool.app.data.repository.StoragePoolRepository
import com.drivepool.app.domain.model.PoolSummary
import com.drivepool.app.domain.model.VirtualNode
import com.drivepool.app.worker.TransferScheduler
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

enum class SortOrder(val label: String) {
    NAME_ASC("Name (A–Z)"),
    NEWEST("Newest"),
    LARGEST("Largest")
}

data class FilesUiState(
    val currentFolderId: String = VirtualFolderEntity.ROOT_FOLDER_ID,
    val breadcrumbs: List<VirtualFolderEntity> = emptyList(),
    val nodes: List<VirtualNode> = emptyList(),
    val allFolders: List<VirtualNode.Folder> = emptyList(),
    val poolSummary: PoolSummary = PoolSummary(0, 0, 0L, 0L, 0L),
    val searchQuery: String = "",
    val typeFilter: FileTypeFilter = FileTypeFilter.ALL,
    val sortOrder: SortOrder = SortOrder.NAME_ASC,
    val searchResults: List<VirtualNode.FileItem> = emptyList(),
    val transferProgress: Float? = null,
    val transferLabel: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null
) {
    val isSearchActive: Boolean
        get() = searchQuery.isNotBlank() || typeFilter != FileTypeFilter.ALL
}

@OptIn(ExperimentalCoroutinesApi::class)
class FilesViewModel(
    private val poolRepository: StoragePoolRepository,
    accountRepository: AccountRepository,
    private val transferScheduler: TransferScheduler
) : ViewModel() {

    private val currentFolderId = MutableStateFlow(VirtualFolderEntity.ROOT_FOLDER_ID)
    private val breadcrumbs = MutableStateFlow<List<VirtualFolderEntity>>(emptyList())
    private val searchQuery = MutableStateFlow("")
    private val typeFilter = MutableStateFlow(FileTypeFilter.ALL)
    private val sortOrder = MutableStateFlow(SortOrder.NAME_ASC)
    private val transferProgress = MutableStateFlow<Float?>(null)
    private val transferLabel = MutableStateFlow<String?>(null)
    private val statusMessage = MutableStateFlow<String?>(null)
    private val errorMessage = MutableStateFlow<String?>(null)
    private val trackedUploadJobIds = MutableStateFlow<Set<String>>(emptySet())

    init {
        viewModelScope.launch {
            poolRepository.observeTransfers().collect { jobs ->
                val tracked = trackedUploadJobIds.value
                if (tracked.isEmpty()) return@collect

                val trackedJobs = jobs.filter {
                    it.jobId in tracked && it.direction == TransferDirection.UPLOAD.name
                }
                val active = trackedJobs.firstOrNull {
                    it.state == TransferState.QUEUED.name || it.state == TransferState.RUNNING.name
                }
                if (active != null) {
                    val pct = if (active.totalBytes > 0L) {
                        (active.bytesTransferred.toFloat() / active.totalBytes.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    transferProgress.value = pct
                    transferLabel.value = "Uploading ${active.fileName}..."
                } else if (trackedJobs.isNotEmpty()) {
                    transferProgress.value = null
                    transferLabel.value = null
                }

                val finishedIds = mutableSetOf<String>()
                for (job in trackedJobs) {
                    when (job.state) {
                        TransferState.COMPLETED.name -> {
                            finishedIds += job.jobId
                            statusMessage.value = "Added \"${job.fileName}\" to folder."
                        }
                        TransferState.FAILED.name, TransferState.PAUSED_RETRY.name -> {
                            finishedIds += job.jobId
                            errorMessage.value = job.errorMessage ?: "Upload failed for ${job.fileName}."
                        }
                    }
                }
                if (finishedIds.isNotEmpty()) {
                    trackedUploadJobIds.value = tracked - finishedIds
                }
            }
        }
    }

    private val nodesFlow = currentFolderId.flatMapLatest { folderId ->
        breadcrumbs.value = poolRepository.getBreadcrumbs(folderId)
        poolRepository.observeFolderContents(folderId)
    }

    private val searchFlow = combine(searchQuery, typeFilter) { q, filter -> q to filter }
        .flatMapLatest { (q, filter) ->
            poolRepository.searchFiles(q, filter)
        }

    private data class BrowserSnapshot(
        val currentFolderId: String,
        val breadcrumbs: List<VirtualFolderEntity>,
        val nodes: List<VirtualNode>,
        val allFolders: List<VirtualNode.Folder>,
        val poolSummary: PoolSummary
    )

    private data class FilterSnapshot(
        val query: String,
        val typeFilter: FileTypeFilter,
        val sortOrder: SortOrder,
        val searchResults: List<VirtualNode.FileItem>
    )

    private data class TransferUiSnapshot(
        val progress: Float?,
        val label: String?,
        val statusMessage: String?,
        val errorMessage: String?
    )

    private val browserFlow = combine(
        currentFolderId,
        breadcrumbs,
        nodesFlow,
        poolRepository.observeAllFolders(),
        accountRepository.observePoolSummary()
    ) { folderId, crumbs, nodes, folders, summary ->
        BrowserSnapshot(folderId, crumbs, nodes, folders, summary)
    }

    private val filterFlow = combine(
        searchQuery,
        typeFilter,
        sortOrder,
        searchFlow
    ) { q, filter, order, results ->
        FilterSnapshot(q, filter, order, results)
    }

    private val transferUiFlow = combine(
        transferProgress,
        transferLabel,
        statusMessage,
        errorMessage
    ) { progress, label, status, error ->
        TransferUiSnapshot(progress, label, status, error)
    }

    val uiState: StateFlow<FilesUiState> = combine(
        browserFlow,
        filterFlow,
        transferUiFlow
    ) { browser, filter, transfer ->
        FilesUiState(
            currentFolderId = browser.currentFolderId,
            breadcrumbs = browser.breadcrumbs,
            nodes = sortNodes(browser.nodes, filter.sortOrder),
            allFolders = browser.allFolders,
            poolSummary = browser.poolSummary,
            searchQuery = filter.query,
            typeFilter = filter.typeFilter,
            sortOrder = filter.sortOrder,
            searchResults = sortFiles(filter.searchResults, filter.sortOrder),
            transferProgress = transfer.progress,
            transferLabel = transfer.label,
            statusMessage = transfer.statusMessage,
            errorMessage = transfer.errorMessage
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = FilesUiState()
    )

    private fun sortNodes(nodes: List<VirtualNode>, order: SortOrder): List<VirtualNode> {
        val folders = nodes.filterIsInstance<VirtualNode.Folder>()
        val files = sortFiles(nodes.filterIsInstance<VirtualNode.FileItem>(), order)
        val sortedFolders = when (order) {
            SortOrder.NEWEST -> folders.sortedByDescending { it.updatedAt }
            else -> folders.sortedBy { it.name.lowercase() }
        }
        return sortedFolders + files
    }

    private fun sortFiles(files: List<VirtualNode.FileItem>, order: SortOrder): List<VirtualNode.FileItem> =
        when (order) {
            SortOrder.NAME_ASC -> files.sortedBy { it.name.lowercase() }
            SortOrder.NEWEST -> files.sortedByDescending { it.updatedAt }
            SortOrder.LARGEST -> files.sortedByDescending { it.totalSize }
        }

    fun setSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun setTypeFilter(filter: FileTypeFilter) {
        typeFilter.value = filter
    }

    fun setSortOrder(order: SortOrder) {
        sortOrder.value = order
    }

    fun openFolder(folderId: String) {
        currentFolderId.value = folderId
    }

    fun navigateUp(): Boolean {
        if (uiState.value.isSearchActive) {
            searchQuery.value = ""
            typeFilter.value = FileTypeFilter.ALL
            return true
        }
        val trail = breadcrumbs.value
        if (trail.size <= 1) return false
        currentFolderId.value = trail[trail.size - 2].folderId
        return true
    }

    fun syncFromDrive() {
        viewModelScope.launch {
            errorMessage.value = null
            transferLabel.value = "Syncing Drive files from connected accounts..."
            transferProgress.value = 0.4f
            try {
                val count = poolRepository.syncFilesFromConnectedDrives()
                statusMessage.value = if (count > 0) {
                    "Synced $count new file(s) from Google Drive."
                } else {
                    "DrivePool is up to date with all visible Drive files."
                }
            } catch (err: Exception) {
                errorMessage.value = err.message ?: "Unable to sync files from Google Drive."
            } finally {
                transferProgress.value = null
                transferLabel.value = null
            }
        }
    }

    fun prepareFileForAction(file: VirtualNode.FileItem, onReady: (File) -> Unit) {
        viewModelScope.launch {
            errorMessage.value = null
            transferLabel.value = "Fetching ${file.name}..."
            transferProgress.value = 0f
            try {
                val localFile = poolRepository.downloadToCache(file.id) { p ->
                    transferProgress.value = p
                }
                onReady(localFile)
            } catch (err: Exception) {
                errorMessage.value = err.message ?: "Unable to fetch ${file.name}."
            } finally {
                transferProgress.value = null
                transferLabel.value = null
            }
        }
    }

    fun createFolder(name: String) {
        viewModelScope.launch {
            errorMessage.value = null
            try {
                poolRepository.createFolder(currentFolderId.value, name)
            } catch (err: Exception) {
                errorMessage.value = err.message ?: "Unable to create folder."
            }
        }
    }

    fun uploadFile(uri: Uri) {
        viewModelScope.launch {
            errorMessage.value = null
            try {
                val jobId = transferScheduler.enqueueUpload(
                    sourceUri = uri,
                    targetFolderId = currentFolderId.value
                )
                trackedUploadJobIds.value = trackedUploadJobIds.value + jobId
                statusMessage.value = "Upload started in background. See notification or Transfers tab."
            } catch (err: Exception) {
                errorMessage.value = err.message ?: "Unable to queue upload."
            }
        }
    }

    fun downloadFileToUri(file: VirtualNode.FileItem, destUri: Uri) {
        viewModelScope.launch {
            errorMessage.value = null
            try {
                transferScheduler.enqueueDownload(
                    fileId = file.id,
                    fileName = file.name,
                    fileSize = file.totalSize,
                    destUri = destUri
                )
                statusMessage.value = "Download started in background. See notification or Transfers tab."
            } catch (err: Exception) {
                errorMessage.value = err.message ?: "Unable to queue download."
            }
        }
    }

    fun setFileRedundancy(file: VirtualNode.FileItem, copies: Int) {
        viewModelScope.launch {
            errorMessage.value = null
            transferLabel.value = "Replicating ${file.name} ($copies copies)..."
            transferProgress.value = 0.5f
            try {
                val actual = poolRepository.addRedundancyCopies(file.id, copies)
                statusMessage.value = "${file.name} now has $actual copy/copies across accounts."
            } catch (err: Exception) {
                errorMessage.value = err.message ?: "Unable to add redundancy copies."
            } finally {
                transferProgress.value = null
                transferLabel.value = null
            }
        }
    }

    fun renameNode(node: VirtualNode, newName: String) {
        viewModelScope.launch {
            errorMessage.value = null
            try {
                when (node) {
                    is VirtualNode.Folder -> poolRepository.renameFolder(node.id, newName)
                    is VirtualNode.FileItem -> poolRepository.renameFile(node.id, newName)
                }
            } catch (err: Exception) {
                errorMessage.value = err.message ?: "Rename failed."
            }
        }
    }

    fun moveNode(node: VirtualNode, targetFolderId: String) {
        viewModelScope.launch {
            errorMessage.value = null
            try {
                when (node) {
                    is VirtualNode.Folder -> poolRepository.moveFolder(node.id, targetFolderId)
                    is VirtualNode.FileItem -> poolRepository.moveFile(node.id, targetFolderId)
                }
            } catch (err: Exception) {
                errorMessage.value = err.message ?: "Move failed."
            }
        }
    }

    /**
     * Only invoked after the user confirms deletion in ConfirmDeleteDialog.
     */
    fun deleteNodeConfirmed(node: VirtualNode) {
        viewModelScope.launch {
            errorMessage.value = null
            transferLabel.value = "Deleting ${node.name}..."
            transferProgress.value = 0.5f
            try {
                when (node) {
                    is VirtualNode.Folder ->
                        poolRepository.deleteFolderConfirmed(node.id, confirmedByUser = true)
                    is VirtualNode.FileItem ->
                        poolRepository.deleteFileConfirmed(node.id, confirmedByUser = true)
                }
            } catch (err: Exception) {
                errorMessage.value = err.message ?: "Delete failed."
            } finally {
                transferProgress.value = null
                transferLabel.value = null
            }
        }
    }

    fun dismissStatus() {
        statusMessage.value = null
    }

    fun dismissError() {
        errorMessage.value = null
    }

    fun reportError(message: String) {
        errorMessage.value = message
    }

    class Factory(
        private val poolRepository: StoragePoolRepository,
        private val accountRepository: AccountRepository,
        private val transferScheduler: TransferScheduler
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            FilesViewModel(poolRepository, accountRepository, transferScheduler) as T
    }
}
