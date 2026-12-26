package com.drivepool.app.ui.screens.transfers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.drivepool.app.data.local.dao.TransferDao
import com.drivepool.app.data.local.entity.TransferJobEntity
import com.drivepool.app.worker.TransferScheduler
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class TransfersViewModel(
    private val transferDao: TransferDao,
    private val transferScheduler: TransferScheduler
) : ViewModel() {

    val jobs: StateFlow<List<TransferJobEntity>> = transferDao.observeAll()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    fun retryJob(job: TransferJobEntity) {
        viewModelScope.launch {
            transferScheduler.retryJob(job)
        }
    }

    fun clearCompleted() {
        viewModelScope.launch {
            transferDao.clearCompleted()
        }
    }

    class Factory(
        private val transferDao: TransferDao,
        private val transferScheduler: TransferScheduler
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            TransfersViewModel(transferDao, transferScheduler) as T
    }
}
