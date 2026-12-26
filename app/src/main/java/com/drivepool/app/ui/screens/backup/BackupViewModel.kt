package com.drivepool.app.ui.screens.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.drivepool.app.data.local.BackupSettings
import com.drivepool.app.data.local.BackupSettingsStore
import com.drivepool.app.data.local.dao.BackupDao
import com.drivepool.app.data.local.entity.BackupFolderEntity
import com.drivepool.app.worker.TransferScheduler
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class BackupUiState(
    val settings: BackupSettings = BackupSettings(),
    val folders: List<BackupFolderEntity> = emptyList(),
    val backedUpCount: Int = 0
)

class BackupViewModel(
    private val appContext: Context,
    private val backupDao: BackupDao,
    private val settingsStore: BackupSettingsStore,
    private val transferScheduler: TransferScheduler
) : ViewModel() {

    val uiState: StateFlow<BackupUiState> = combine(
        settingsStore.settings,
        backupDao.observeBackupFolders(),
        backupDao.observeBackedUpCount()
    ) { settings, folders, count ->
        BackupUiState(
            settings = settings,
            folders = folders,
            backedUpCount = count
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = BackupUiState()
    )

    fun setAutoBackupEnabled(enabled: Boolean) {
        settingsStore.update { it.copy(autoBackupEnabled = enabled) }
        transferScheduler.syncPeriodicBackup(settingsStore.settings.value)
    }

    fun setWifiOnly(wifiOnly: Boolean) {
        settingsStore.update { it.copy(wifiOnly = wifiOnly) }
        transferScheduler.syncPeriodicBackup(settingsStore.settings.value)
    }

    fun setChargingOnly(chargingOnly: Boolean) {
        settingsStore.update { it.copy(chargingOnly = chargingOnly) }
        transferScheduler.syncPeriodicBackup(settingsStore.settings.value)
    }

    fun addFolder(treeUri: Uri) {
        viewModelScope.launch {
            runCatching {
                appContext.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val doc = DocumentFile.fromTreeUri(appContext, treeUri)
            val name = doc?.name?.takeIf { it.isNotBlank() } ?: treeUri.lastPathSegment ?: "Folder"
            backupDao.upsertBackupFolder(
                BackupFolderEntity(
                    treeUri = treeUri.toString(),
                    displayName = name,
                    enabled = true,
                    lastScanAt = 0L
                )
            )
            if (settingsStore.settings.value.autoBackupEnabled) {
                transferScheduler.runBackupNow(settingsStore.settings.value)
            }
        }
    }

    fun toggleFolder(treeUri: String, enabled: Boolean) {
        viewModelScope.launch {
            backupDao.setFolderEnabled(treeUri, enabled)
        }
    }

    fun removeFolder(treeUri: String) {
        viewModelScope.launch {
            backupDao.deleteBackupFolder(treeUri)
        }
    }

    fun runBackupNow() {
        transferScheduler.runBackupNow(settingsStore.settings.value)
    }

    class Factory(
        private val appContext: Context,
        private val backupDao: BackupDao,
        private val settingsStore: BackupSettingsStore,
        private val transferScheduler: TransferScheduler
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            BackupViewModel(appContext, backupDao, settingsStore, transferScheduler) as T
    }
}
