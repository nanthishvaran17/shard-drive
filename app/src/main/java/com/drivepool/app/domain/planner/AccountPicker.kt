package com.drivepool.app.domain.planner

import com.drivepool.app.domain.model.AccountStatus
import com.drivepool.app.domain.model.AccountStorage

/**
 * Pure Kotlin account selection strategy for Phase 1.
 * Picks the active connected Google account with the most free space that can hold the file.
 */
class AccountPicker(
    private val safetyBufferBytes: Long = DEFAULT_SAFETY_BUFFER_BYTES
) {

    sealed interface PickResult {
        data class Selected(val account: AccountStorage) : PickResult
        data object NoConnectedAccounts : PickResult
        data class NoActiveAccounts(val unavailableAccounts: List<AccountStorage>) : PickResult
        data class InsufficientSpace(
            val requiredBytes: Long,
            val maxAccountFreeBytes: Long
        ) : PickResult
    }

    fun pickBestAccount(
        accounts: List<AccountStorage>,
        fileSizeBytes: Long,
        excludedAccountIds: Set<String> = emptySet()
    ): PickResult {
        require(fileSizeBytes >= 0L) { "fileSizeBytes must be non-negative" }

        if (accounts.isEmpty()) {
            return PickResult.NoConnectedAccounts
        }

        val candidates = accounts.filter {
            it.status == AccountStatus.ACTIVE && it.accountId !in excludedAccountIds
        }

        if (candidates.isEmpty()) {
            return PickResult.NoActiveAccounts(accounts)
        }

        val neededWithBuffer = fileSizeBytes + safetyBufferBytes
        val eligible = candidates.filter { it.freeBytes >= neededWithBuffer }

        if (eligible.isEmpty()) {
            val maxFree = candidates.maxOf { it.freeBytes }
            return PickResult.InsufficientSpace(
                requiredBytes = fileSizeBytes,
                maxAccountFreeBytes = maxFree
            )
        }

        val best = eligible.maxWith(
            compareBy<AccountStorage> { it.freeBytes }
                .thenByDescending { it.accountId }
        )
        return PickResult.Selected(best)
    }

    companion object {
        const val DEFAULT_SAFETY_BUFFER_BYTES = 5L * 1024L * 1024L // 5 MB safety margin
    }
}
