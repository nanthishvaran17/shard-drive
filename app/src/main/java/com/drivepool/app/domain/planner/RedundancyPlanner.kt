package com.drivepool.app.domain.planner

import com.drivepool.app.domain.model.AccountStatus
import com.drivepool.app.domain.model.AccountStorage

/**
 * Selects up to `desiredCopies` (1, 2, or 3) distinct active Google accounts
 * to hold redundant copies of an important file.
 */
class RedundancyPlanner(
    private val safetyBufferBytes: Long = AccountPicker.DEFAULT_SAFETY_BUFFER_BYTES
) {
    sealed interface PlanResult {
        data class Selected(
            val accounts: List<AccountStorage>,
            val requestedCopies: Int
        ) : PlanResult

        data object NoEligibleAccounts : PlanResult
    }

    fun pickAccountsForCopies(
        accounts: List<AccountStorage>,
        fileSizeBytes: Long,
        desiredCopies: Int,
        excludedAccountIds: Set<String> = emptySet()
    ): PlanResult {
        val clampedCopies = desiredCopies.coerceIn(1, 3)
        val eligible = accounts
            .filter {
                it.status == AccountStatus.ACTIVE &&
                    it.accountId !in excludedAccountIds &&
                    it.freeBytes >= fileSizeBytes + safetyBufferBytes
            }
            .sortedWith(compareByDescending<AccountStorage> { it.freeBytes }.thenBy { it.accountId })

        if (eligible.isEmpty()) {
            return PlanResult.NoEligibleAccounts
        }

        return PlanResult.Selected(
            accounts = eligible.take(clampedCopies),
            requestedCopies = clampedCopies
        )
    }
}
