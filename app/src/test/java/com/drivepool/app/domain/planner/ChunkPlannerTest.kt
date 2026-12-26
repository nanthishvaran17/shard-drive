package com.drivepool.app.domain.planner

import com.drivepool.app.domain.model.AccountStatus
import com.drivepool.app.domain.model.AccountStorage
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ChunkPlannerTest {

    private val planner = ChunkPlanner(
        safetyBufferBytes = 100L,
        minChunkBytes = 500L
    )

    @Test
    fun `returns SingleAccount when one active account fits file plus buffer`() {
        val accounts = listOf(
            account("a1", freeBytes = 3_000L),
            account("a2", freeBytes = 10_000L)
        )

        val result = planner.planUpload(accounts, fileSizeBytes = 5_000L)

        assertThat(result).isInstanceOf(ChunkPlanner.PlanResult.SingleAccount::class.java)
        val chosen = (result as ChunkPlanner.PlanResult.SingleAccount).account
        assertThat(chosen.accountId).isEqualTo("a2")
    }

    @Test
    fun `splits file across multiple active accounts in descending free space order`() {
        // Each usable = free - 100: a1=4900, a2=3900, a3=2900 (total 11700)
        val accounts = listOf(
            account("a2", freeBytes = 4_000L),
            account("a3", freeBytes = 3_000L),
            account("a1", freeBytes = 5_000L)
        )

        val result = planner.planUpload(accounts, fileSizeBytes = 10_000L)

        assertThat(result).isInstanceOf(ChunkPlanner.PlanResult.MultiAccountSplit::class.java)
        val chunks = (result as ChunkPlanner.PlanResult.MultiAccountSplit).chunks
        assertThat(chunks).hasSize(3)

        assertThat(chunks[0].accountId).isEqualTo("a1")
        assertThat(chunks[0].offsetBytes).isEqualTo(0L)
        assertThat(chunks[0].lengthBytes).isEqualTo(4_900L)

        assertThat(chunks[1].accountId).isEqualTo("a2")
        assertThat(chunks[1].offsetBytes).isEqualTo(4_900L)
        assertThat(chunks[1].lengthBytes).isEqualTo(3_900L)

        assertThat(chunks[2].accountId).isEqualTo("a3")
        assertThat(chunks[2].offsetBytes).isEqualTo(8_800L)
        assertThat(chunks[2].lengthBytes).isEqualTo(1_200L)

        assertThat(chunks.sumOf { it.lengthBytes }).isEqualTo(10_000L)
    }

    @Test
    fun `ignores offline signed out and accounts below min chunk threshold`() {
        val accounts = listOf(
            account("offline", freeBytes = 10_000L, status = AccountStatus.OFFLINE),
            account("reauth", freeBytes = 10_000L, status = AccountStatus.NEEDS_REAUTH),
            account("tiny", freeBytes = 300L, status = AccountStatus.ACTIVE), // usable=200 < minChunk 500
            account("a1", freeBytes = 2_100L, status = AccountStatus.ACTIVE), // usable=2000
            account("a2", freeBytes = 2_100L, status = AccountStatus.ACTIVE)  // usable=2000
        )

        val result = planner.planUpload(accounts, fileSizeBytes = 3_500L)

        val chunks = (result as ChunkPlanner.PlanResult.MultiAccountSplit).chunks
        assertThat(chunks.map { it.accountId }).containsExactly("a1", "a2").inOrder()
        assertThat(chunks.sumOf { it.lengthBytes }).isEqualTo(3_500L)
    }

    @Test
    fun `returns InsufficientPoolSpace when combined usable space is too small`() {
        val accounts = listOf(
            account("a1", freeBytes = 2_000L), // usable 1900
            account("a2", freeBytes = 2_000L)  // usable 1900
        )

        val result = planner.planUpload(accounts, fileSizeBytes = 4_000L)

        assertThat(result).isEqualTo(
            ChunkPlanner.PlanResult.InsufficientPoolSpace(
                requiredBytes = 4_000L,
                totalAvailableBytes = 3_800L
            )
        )
    }

    @Test
    fun `returns NoConnectedAccounts or NoActiveAccounts appropriately`() {
        assertThat(planner.planUpload(emptyList(), 1_000L))
            .isEqualTo(ChunkPlanner.PlanResult.NoConnectedAccounts)

        val onlyOffline = listOf(account("a1", 5_000L, AccountStatus.OFFLINE))
        assertThat(planner.planUpload(onlyOffline, 1_000L))
            .isInstanceOf(ChunkPlanner.PlanResult.NoActiveAccounts::class.java)
    }

    private fun account(
        id: String,
        freeBytes: Long,
        status: AccountStatus = AccountStatus.ACTIVE
    ) = AccountStorage(
        accountId = id,
        email = "$id@gmail.com",
        displayName = id,
        totalBytes = 15_000L,
        usedBytes = (15_000L - freeBytes).coerceAtLeast(0L),
        freeBytes = freeBytes,
        status = status,
        lastSyncedAt = 0L
    )
}
