package com.drivepool.app.domain.planner

import com.drivepool.app.domain.model.AccountStatus
import com.drivepool.app.domain.model.AccountStorage

/**
 * Pure Kotlin planner that decides whether a file fits on one account or must be split
 * into byte-range chunks across multiple connected accounts.
 */
class ChunkPlanner(
    private val safetyBufferBytes: Long = AccountPicker.DEFAULT_SAFETY_BUFFER_BYTES,
    private val minChunkBytes: Long = DEFAULT_MIN_CHUNK_BYTES
) {
    data class ChunkAssignment(
        val chunkIndex: Int,
        val accountId: String,
        val accountEmail: String,
        val offsetBytes: Long,
        val lengthBytes: Long
    )

    sealed interface PlanResult {
        data class SingleAccount(val account: AccountStorage) : PlanResult
        data class MultiAccountSplit(val chunks: List<ChunkAssignment>) : PlanResult
        data object NoConnectedAccounts : PlanResult
        data class NoActiveAccounts(val unavailableAccounts: List<AccountStorage>) : PlanResult
        data class InsufficientPoolSpace(
            val requiredBytes: Long,
            val totalAvailableBytes: Long
        ) : PlanResult
    }

    fun planUpload(
        accounts: List<AccountStorage>,
        fileSizeBytes: Long,
        excludedAccountIds: Set<String> = emptySet()
    ): PlanResult {
        require(fileSizeBytes >= 0L) { "fileSizeBytes must be non-negative" }

        if (accounts.isEmpty()) return PlanResult.NoConnectedAccounts

        val active = accounts
            .filter { it.status == AccountStatus.ACTIVE && it.accountId !in excludedAccountIds }
            .sortedWith(compareByDescending<AccountStorage> { it.freeBytes }.thenBy { it.accountId })

        if (active.isEmpty()) return PlanResult.NoActiveAccounts(accounts)

        // Prefer single-account upload whenever one account can hold the full file + safety buffer.
        val singleFit = active.firstOrNull { it.freeBytes >= fileSizeBytes + safetyBufferBytes }
        if (singleFit != null) {
            return PlanResult.SingleAccount(singleFit)
        }

        // Otherwise, split across active accounts sorted by largest usable free space first.
        val usableAccounts = active.mapNotNull { acc ->
            val usable = (acc.freeBytes - safetyBufferBytes).coerceAtLeast(0L)
            if (usable >= minChunkBytes || (fileSizeBytes < minChunkBytes && usable >= fileSizeBytes)) {
                acc to usable
            } else {
                null
            }
        }

        val totalUsable = usableAccounts.sumOf { it.second }
        if (totalUsable < fileSizeBytes) {
            return PlanResult.InsufficientPoolSpace(
                requiredBytes = fileSizeBytes,
                totalAvailableBytes = totalUsable
            )
        }

        val chunks = mutableListOf<ChunkAssignment>()
        var offset = 0L
        var remaining = fileSizeBytes
        var chunkIdx = 0

        for ((acc, usable) in usableAccounts) {
            if (remaining <= 0L) break
            val chunkLen = minOf(usable, remaining)
            chunks += ChunkAssignment(
                chunkIndex = chunkIdx++,
                accountId = acc.accountId,
                accountEmail = acc.email,
                offsetBytes = offset,
                lengthBytes = chunkLen
            )
            offset += chunkLen
            remaining -= chunkLen
        }

        return if (remaining > 0L) {
            PlanResult.InsufficientPoolSpace(fileSizeBytes, totalUsable)
        } else {
            PlanResult.MultiAccountSplit(chunks)
        }
    }

    companion object {
        const val DEFAULT_MIN_CHUNK_BYTES = 1L * 1024L * 1024L // 1 MB
    }
}
