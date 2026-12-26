package com.drivepool.app.domain.planner

import com.drivepool.app.domain.model.AccountStatus
import com.drivepool.app.domain.model.AccountStorage
import com.drivepool.app.domain.model.PoolSummary
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class Phase3PlannersTest {

    private val redundancyPlanner = RedundancyPlanner(safetyBufferBytes = 100L)
    private val rebalancePlanner = RebalancePlanner(
        minSpreadRatio = 0.15,
        safetyBufferBytes = 100L
    )

    @Test
    fun `redundancy planner selects distinct active accounts up to requested copies`() {
        val accounts = listOf(
            account("a1", total = 15_000L, free = 12_000L),
            account("a2", total = 15_000L, free = 9_000L),
            account("a3", total = 15_000L, free = 7_000L),
            account("offline", total = 15_000L, free = 14_000L, status = AccountStatus.OFFLINE)
        )

        val result = redundancyPlanner.pickAccountsForCopies(
            accounts = accounts,
            fileSizeBytes = 2_000L,
            desiredCopies = 3
        )

        assertThat(result).isInstanceOf(RedundancyPlanner.PlanResult.Selected::class.java)
        val selected = (result as RedundancyPlanner.PlanResult.Selected).accounts
        assertThat(selected.map { it.accountId }).containsExactly("a1", "a2", "a3").inOrder()
    }

    @Test
    fun `rebalance planner moves files from fuller account to emptier account when spread exceeds 15 percent`() {
        // a1: 90% full (13,500 used / 1,500 free)
        // a2: 10% full (1,500 used / 13,500 free)
        val accounts = listOf(
            account("a1", total = 15_000L, free = 1_500L),
            account("a2", total = 15_000L, free = 13_500L)
        )
        val movable = listOf(
            RebalancePlanner.MovableFile("f1", "video.mp4", 4_000L, "a1"),
            RebalancePlanner.MovableFile("f2", "photo.jpg", 2_000L, "a1")
        )

        val moves = rebalancePlanner.planMoves(accounts, movable)

        assertThat(moves).isNotEmpty()
        assertThat(moves.first().fileId).isEqualTo("f1")
        assertThat(moves.first().fromAccountId).isEqualTo("a1")
        assertThat(moves.first().toAccountId).isEqualTo("a2")
    }

    @Test
    fun `rebalance planner does nothing when accounts are already evenly balanced`() {
        val accounts = listOf(
            account("a1", total = 15_000L, free = 7_500L),
            account("a2", total = 15_000L, free = 7_000L)
        )
        val movable = listOf(
            RebalancePlanner.MovableFile("f1", "doc.pdf", 2_000L, "a1")
        )

        val moves = rebalancePlanner.planMoves(accounts, movable)
        assertThat(moves).isEmpty()
    }

    @Test
    fun `pool summary triggers low space alert at or above 85 percent full`() {
        val below = PoolSummary(
            accountCount = 3,
            activeAccountCount = 3,
            totalBytes = 45_000L,
            usedBytes = 38_000L, // 84.4%
            freeBytes = 7_000L
        )
        val above = PoolSummary(
            accountCount = 3,
            activeAccountCount = 3,
            totalBytes = 45_000L,
            usedBytes = 38_250L, // 85.0%
            freeBytes = 6_750L
        )

        assertThat(below.isLowSpaceAlert).isFalse()
        assertThat(above.isLowSpaceAlert).isTrue()
    }

    private fun account(
        id: String,
        total: Long,
        free: Long,
        status: AccountStatus = AccountStatus.ACTIVE
    ) = AccountStorage(
        accountId = id,
        email = "$id@gmail.com",
        displayName = id,
        totalBytes = total,
        usedBytes = (total - free).coerceAtLeast(0L),
        freeBytes = free,
        status = status,
        lastSyncedAt = 0L
    )
}
