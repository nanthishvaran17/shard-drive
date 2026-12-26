package com.drivepool.app.domain.planner

import com.drivepool.app.domain.model.AccountStatus
import com.drivepool.app.domain.model.AccountStorage
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AccountPickerTest {

    private val picker = AccountPicker(safetyBufferBytes = 100L)

    @Test
    fun `returns NoConnectedAccounts when list is empty`() {
        val result = picker.pickBestAccount(emptyList(), fileSizeBytes = 1024L)
        assertThat(result).isEqualTo(AccountPicker.PickResult.NoConnectedAccounts)
    }

    @Test
    fun `picks active account with the most free space`() {
        val accounts = listOf(
            account("a1", freeBytes = 5_000L),
            account("a2", freeBytes = 12_000L),
            account("a3", freeBytes = 8_000L)
        )

        val result = picker.pickBestAccount(accounts, fileSizeBytes = 2_000L)

        assertThat(result).isInstanceOf(AccountPicker.PickResult.Selected::class.java)
        val selected = (result as AccountPicker.PickResult.Selected).account
        assertThat(selected.accountId).isEqualTo("a2")
    }

    @Test
    fun `skips offline signed out and full accounts`() {
        val accounts = listOf(
            account("offline", freeBytes = 15_000L, status = AccountStatus.OFFLINE),
            account("reauth", freeBytes = 14_000L, status = AccountStatus.NEEDS_REAUTH),
            account("full", freeBytes = 0L, status = AccountStatus.QUOTA_FULL),
            account("active", freeBytes = 3_000L, status = AccountStatus.ACTIVE)
        )

        val result = picker.pickBestAccount(accounts, fileSizeBytes = 1_000L)

        val selected = (result as AccountPicker.PickResult.Selected).account
        assertThat(selected.accountId).isEqualTo("active")
    }

    @Test
    fun `returns NoActiveAccounts when all accounts are unavailable`() {
        val accounts = listOf(
            account("a1", freeBytes = 10_000L, status = AccountStatus.OFFLINE),
            account("a2", freeBytes = 10_000L, status = AccountStatus.NEEDS_REAUTH)
        )

        val result = picker.pickBestAccount(accounts, fileSizeBytes = 1_000L)

        assertThat(result).isInstanceOf(AccountPicker.PickResult.NoActiveAccounts::class.java)
    }

    @Test
    fun `respects safety buffer and returns InsufficientSpace when too tight`() {
        val accounts = listOf(
            account("a1", freeBytes = 1_050L) // Needs 1000 + 100 buffer = 1100
        )

        val result = picker.pickBestAccount(accounts, fileSizeBytes = 1_000L)

        assertThat(result).isEqualTo(
            AccountPicker.PickResult.InsufficientSpace(
                requiredBytes = 1_000L,
                maxAccountFreeBytes = 1_050L
            )
        )
    }

    @Test
    fun `respects excludedAccountIds`() {
        val accounts = listOf(
            account("a1", freeBytes = 15_000L),
            account("a2", freeBytes = 5_000L)
        )

        val result = picker.pickBestAccount(
            accounts = accounts,
            fileSizeBytes = 1_000L,
            excludedAccountIds = setOf("a1")
        )

        val selected = (result as AccountPicker.PickResult.Selected).account
        assertThat(selected.accountId).isEqualTo("a2")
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
