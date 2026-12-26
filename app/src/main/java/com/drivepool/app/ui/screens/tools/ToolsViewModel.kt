package com.drivepool.app.ui.screens.tools

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.drivepool.app.data.auth.AppLockManager
import com.drivepool.app.data.auth.SecuritySettings
import com.drivepool.app.data.repository.DuplicateGroup
import com.drivepool.app.data.repository.StoragePoolRepository
import com.drivepool.app.domain.model.VirtualNode
import com.drivepool.app.worker.TransferScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.InputStream
import java.io.OutputStream

data class ToolsUiState(
    val security: SecuritySettings = SecuritySettings(),
    val duplicateGroups: List<DuplicateGroup> = emptyList(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val isBusy: Boolean = false
)

class ToolsViewModel(
    private val poolRepository: StoragePoolRepository,
    private val appLockManager: AppLockManager,
    private val transferScheduler: TransferScheduler
) : ViewModel() {

    private val statusMessage = MutableStateFlow<String?>(null)
    private val errorMessage = MutableStateFlow<String?>(null)
    private val isBusy = MutableStateFlow(false)

    val uiState: StateFlow<ToolsUiState> = combine(
        appLockManager.settings,
        poolRepository.observeDuplicateGroups(),
        statusMessage,
        errorMessage,
        isBusy
    ) { security, duplicates, status, error, busy ->
        ToolsUiState(
            security = security,
            duplicateGroups = duplicates,
            statusMessage = status,
            errorMessage = error,
            isBusy = busy
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ToolsUiState()
    )

    fun setDefaultRedundancy(copies: Int) {
        appLockManager.setDefaultRedundancyCopies(copies)
        statusMessage.value = "New uploads will keep $copies copy/copies."
    }

    fun setAutoRebalance(enabled: Boolean) {
        appLockManager.setAutoRebalanceEnabled(enabled)
        transferScheduler.syncPeriodicRebalance(enabled)
    }

    fun runRebalanceNow() {
        transferScheduler.runRebalanceNow()
        statusMessage.value = "Smart rebalance scheduled in background."
    }

    /**
     * Deletes user-selected duplicate files ONLY after explicit confirmation in the review screen.
     */
    fun deleteDuplicatesConfirmed(files: List<VirtualNode.FileItem>) {
        viewModelScope.launch {
            isBusy.value = true
            errorMessage.value = null
            var deleted = 0
            try {
                for (file in files) {
                    poolRepository.deleteFileConfirmed(file.id, confirmedByUser = true)
                    deleted++
                }
                statusMessage.value = "Removed $deleted duplicate file(s) from Drive."
            } catch (err: Exception) {
                errorMessage.value = err.message ?: "Failed while deleting duplicates."
            } finally {
                isBusy.value = false
            }
        }
    }

    fun setPin(pin: String) {
        try {
            appLockManager.setPin(pin)
            statusMessage.value = "App lock PIN saved and enabled."
        } catch (err: Exception) {
            errorMessage.value = err.message
        }
    }

    fun setAppLockEnabled(enabled: Boolean) {
        if (enabled && !appLockManager.settings.value.hasPinConfigured) {
            errorMessage.value = "Set a 4–6 digit PIN first before enabling App Lock."
            return
        }
        appLockManager.setAppLockEnabled(enabled)
    }

    fun setBiometricEnabled(enabled: Boolean) {
        appLockManager.setBiometricEnabled(enabled)
    }

    fun lockNow() {
        appLockManager.lockIfEnabled()
    }

    fun clearPin() {
        appLockManager.clearPin()
        statusMessage.value = "PIN removed and App Lock disabled."
    }

    fun exportIndexToStream(outputStream: OutputStream) {
        viewModelScope.launch {
            isBusy.value = true
            errorMessage.value = null
            try {
                val json = poolRepository.exportPoolIndexJson()
                outputStream.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                    out.flush()
                }
                statusMessage.value = "Exported portable Pool Index backup."
            } catch (err: Exception) {
                errorMessage.value = err.message ?: "Failed to export Pool Index."
            } finally {
                isBusy.value = false
            }
        }
    }

    fun importIndexFromStream(inputStream: InputStream) {
        viewModelScope.launch {
            isBusy.value = true
            errorMessage.value = null
            try {
                val text = inputStream.use { it.bufferedReader(Charsets.UTF_8).readText() }
                val count = poolRepository.importPoolIndexJson(text)
                statusMessage.value = "Restored $count indexed file(s) and virtual folders."
            } catch (err: Exception) {
                errorMessage.value = err.message ?: "Failed to import Pool Index."
            } finally {
                isBusy.value = false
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
        private val appLockManager: AppLockManager,
        private val transferScheduler: TransferScheduler
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            ToolsViewModel(poolRepository, appLockManager, transferScheduler) as T
    }
}
