package com.drivepool.app.domain.planner

import com.drivepool.app.domain.model.AccountStatus
import com.drivepool.app.domain.model.AccountStorage

/**
 * Pure Kotlin planner that computes file moves between connected accounts to keep
 * their fill ratios balanced across the pool.
 */
class RebalancePlanner(
    private val minSpreadRatio: Double = DEFAULT_MIN_SPREAD_RATIO,
    private val safetyBufferBytes: Long = AccountPicker.DEFAULT_SAFETY_BUFFER_BYTES
) {
    data class MovableFile(
        val fileId: String,
        val fileName: String,
        val sizeBytes: Long,
        val ownerAccountId: String
    )

    data class RebalanceMove(
        val fileId: String,
        val fileName: String,
        val fromAccountId: String,
        val toAccountId: String,
        val sizeBytes: Long
    )

    fun planMoves(
        accounts: List<AccountStorage>,
        movableFiles: List<MovableFile>,
        maxMoves: Int = 10
    ): List<RebalanceMove> {
        val active = accounts.filter { it.status == AccountStatus.ACTIVE && it.totalBytes > 0L }
        if (active.size < 2) return emptyList()

        val simAccounts = active.associate {
            it.accountId to MutableAccountState(
                accountId = it.accountId,
                totalBytes = it.totalBytes,
                usedBytes = it.usedBytes,
                freeBytes = it.freeBytes
            )
        }.toMutableMap()

        val remainingFiles = movableFiles
            .filter { it.sizeBytes > 0L && it.ownerAccountId in simAccounts }
            .sortedByDescending { it.sizeBytes }
            .toMutableList()

        val moves = mutableListOf<RebalanceMove>()

        while (moves.size < maxMoves) {
            val states = simAccounts.values.toList()
            val fullest = states.maxBy { it.usedRatio }
            val emptiest = states.minBy { it.usedRatio }

            val currentSpread = fullest.usedRatio - emptiest.usedRatio
            if (currentSpread < minSpreadRatio) break

            // Pick the largest movable file on the fullest account that fits in emptiest and strictly reduces spread
            val candidate = remainingFiles.firstOrNull { file ->
                file.ownerAccountId == fullest.accountId &&
                    emptiest.freeBytes >= file.sizeBytes + safetyBufferBytes &&
                    wouldImproveBalance(fullest, emptiest, file.sizeBytes)
            } ?: break

            moves += RebalanceMove(
                fileId = candidate.fileId,
                fileName = candidate.fileName,
                fromAccountId = fullest.accountId,
                toAccountId = emptiest.accountId,
                sizeBytes = candidate.sizeBytes
            )

            fullest.usedBytes = (fullest.usedBytes - candidate.sizeBytes).coerceAtLeast(0L)
            fullest.freeBytes += candidate.sizeBytes
            emptiest.usedBytes += candidate.sizeBytes
            emptiest.freeBytes = (emptiest.freeBytes - candidate.sizeBytes).coerceAtLeast(0L)
            remainingFiles.remove(candidate)
        }

        return moves
    }

    private fun wouldImproveBalance(
        from: MutableAccountState,
        to: MutableAccountState,
        fileSize: Long
    ): Boolean {
        val beforeSpread = from.usedRatio - to.usedRatio
        val afterFromRatio = (from.usedBytes - fileSize).coerceAtLeast(0L).toDouble() / from.totalBytes.toDouble()
        val afterToRatio = (to.usedBytes + fileSize).toDouble() / to.totalBytes.toDouble()
        val afterSpread = kotlin.math.abs(afterFromRatio - afterToRatio)
        return afterSpread < beforeSpread - 0.01
    }

    private class MutableAccountState(
        val accountId: String,
        val totalBytes: Long,
        var usedBytes: Long,
        var freeBytes: Long
    ) {
        val usedRatio: Double
            get() = usedBytes.toDouble() / totalBytes.toDouble()
    }

    companion object {
        const val DEFAULT_MIN_SPREAD_RATIO = 0.15 // Trigger rebalance if accounts differ by >= 15%
    }
}
