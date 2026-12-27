package com.drivepool.app.ui.screens.accounts

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.drivepool.app.data.repository.AccountRepository
import com.drivepool.app.data.repository.StoragePoolRepository
import com.drivepool.app.domain.model.AccountStorage
import com.drivepool.app.domain.model.PoolSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AccountsUiState(
    val accounts: List<AccountStorage> = emptyList(),
    val summary: PoolSummary = PoolSummary(0, 0, 0L, 0L, 0L),
    val isOAuthConfigured: Boolean = true,
    val isBusy: Boolean = false,
    val errorMessage: String? = null
)

class AccountsViewModel(
    private val accountRepository: AccountRepository,
    private val poolRepository: StoragePoolRepository
) : ViewModel() {

    private val isBusy = MutableStateFlow(false)
    private val errorMessage = MutableStateFlow<String?>(null)

    val uiState: StateFlow<AccountsUiState> = combine(
        accountRepository.observeAccounts(),
        accountRepository.observePoolSummary(),
        isBusy,
        errorMessage
    ) { accounts, summary, busy, error ->
        AccountsUiState(
            accounts = accounts,
            summary = summary,
            isOAuthConfigured = accountRepository.isOAuthConfigured(),
            isBusy = busy,
            errorMessage = error
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AccountsUiState(isOAuthConfigured = accountRepository.isOAuthConfigured())
    )

    fun createSignInIntent(loginHintEmail: String? = null): Intent? {
        return try {
            accountRepository.createSignInIntent(loginHintEmail)
        } catch (err: Exception) {
            errorMessage.value = err.message ?: "Unable to start Google sign-in."
            null
        }
    }

    fun handleSignInResult(resultIntent: Intent?) {
        if (resultIntent == null) {
            errorMessage.value = "Google sign-in was cancelled."
            return
        }
        viewModelScope.launch {
            isBusy.value = true
            errorMessage.value = null
            try {
                accountRepository.completeSignIn(resultIntent)
                runCatching { poolRepository.syncFilesFromConnectedDrives() }
            } catch (err: Exception) {
                errorMessage.value = err.message ?: "Failed to connect Google account."
            } finally {
                isBusy.value = false
            }
        }
    }

    fun refreshQuotas() {
        viewModelScope.launch {
            isBusy.value = true
            errorMessage.value = null
            try {
                accountRepository.refreshAllAccounts()
                runCatching { poolRepository.syncFilesFromConnectedDrives() }
            } catch (err: Exception) {
                errorMessage.value = err.message ?: "Failed to refresh account quotas."
            } finally {
                isBusy.value = false
            }
        }
    }

    fun removeAccount(accountId: String) {
        viewModelScope.launch {
            isBusy.value = true
            try {
                accountRepository.removeAccount(accountId)
            } finally {
                isBusy.value = false
            }
        }
    }

    fun dismissError() {
        errorMessage.value = null
    }

    fun reportError(message: String) {
        errorMessage.value = message
    }

    class Factory(
        private val accountRepository: AccountRepository,
        private val poolRepository: StoragePoolRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            AccountsViewModel(accountRepository, poolRepository) as T
    }
}
