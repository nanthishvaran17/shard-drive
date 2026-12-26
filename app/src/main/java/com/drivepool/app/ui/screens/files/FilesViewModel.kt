package com.drivepool.app.ui.screens.files

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.drivepool.app.data.local.entity.VirtualFolderEntity
import com.drivepool.app.data.repository.AccountRepository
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

data class FilesUiState(
    val currentFolderId: String = VirtualFolderEntity.ROOT_FOLDER_ID,
    val breadcrumbs: List<VirtualFolderEntity> = emptyList(),
    val nodes: List<VirtualNode> = emptyList(),
    val allFolders: List<VirtualNode.Folder> = emptyList(),
    val poolSummary: PoolSummary = PoolSummary(0, 0, 0L, 0L, 0L),
    val transferProgress: Float? = null,
    val transferLabel: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class FilesViewModel(
    private val poolRepository: StoragePoolRepository,
    accountRepository: AccountRepository,
    private val transferScheduler: TransferScheduler
) : ViewModel() {

    private val currentFolderId = MutableStateFlow(VirtualFolderEntity.ROOT_FOLDER_ID)
    private val breadcrumbs = MutableStateFlow<List<VirtualFolderEntity>>(emptyList())
    private val transferProgress = MutableStateFlow<Float?>(null)
    private val transferLabel = MutableStateFlow<String?>(null)
    private val statusMessage = MutableStateFlow<String?>(null)
    private val errorMessage = MutableStateFlow<String?>(null)

    private val nodesFlow = currentFolderId.flatMapLatest { folderId ->
        breadcrumbs.value = poolRepository.getBreadcrumbs(folderId)
        poolRepository.observeFolderContents(folderId)
    }

    val uiState: StateFlow<FilesUiState> = combine(
        currentFolderId,
        breadcrumbs,
        nodesFlow,
        poolRepository.observeAllFolders(),
        accountRepository.observePoolSummary(),
        transferProgress,
        transferLabel,
        statusMessage,
        errorMessage
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        FilesUiState(
            currentFolderId = values[0] as String,
            breadcrumbs = values[1] as List<VirtualFolderEntity>,
            nodes = values[2] as List<VirtualNode>,
            allFolders = values[3] as List<VirtualNode.Folder>,
            poolSummary = values[4] as PoolSummary,
            transferProgress = values[5] as Float?,
            transferLabel = values[6] as String?,
            statusMessage = values[7] as String?,
            errorMessage = values[8] as String?
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = FilesUiState()
    )

    fun openFolder(folderId: String) {
        currentFolderId.value = folderId
    }

    fun navigateUp(): Boolean {
        val trail = breadcrumbs.value
        if (trail.size <= 1) return false
        currentFolderId.value = trail[trail.size - 2].folderId
        return true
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
                transferScheduler.enqueueUpload(
                    sourceUri = uri,
                    targetFolderId = currentFolderId.value
                )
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
