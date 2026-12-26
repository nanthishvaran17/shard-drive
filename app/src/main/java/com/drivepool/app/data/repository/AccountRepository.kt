package com.drivepool.app.data.repository

import android.content.Intent
import com.drivepool.app.data.auth.GoogleOAuthManager
import com.drivepool.app.data.auth.KeystoreTokenVault
import com.drivepool.app.data.local.dao.AccountDao
import com.drivepool.app.data.local.dao.VirtualTreeDao
import com.drivepool.app.data.local.entity.AccountEntity
import com.drivepool.app.data.remote.AccountDriveClient
import com.drivepool.app.domain.model.AccountStatus
import com.drivepool.app.domain.model.AccountStorage
import com.drivepool.app.domain.model.PoolError
import com.drivepool.app.domain.model.PoolSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class AccountRepository(
    private val accountDao: AccountDao,
    private val virtualTreeDao: VirtualTreeDao,
    private val oauthManager: GoogleOAuthManager,
    private val tokenVault: KeystoreTokenVault,
    private val driveClient: AccountDriveClient
) {
    fun observeAccounts(): Flow<List<AccountStorage>> =
        accountDao.observeAll().map { entities -> entities.map { it.toDomain() } }

    fun observePoolSummary(): Flow<PoolSummary> =
        observeAccounts().map { accounts ->
            PoolSummary(
                accountCount = accounts.size,
                activeAccountCount = accounts.count { it.status == AccountStatus.ACTIVE },
                totalBytes = accounts.sumOf { it.totalBytes },
                usedBytes = accounts.sumOf { it.usedBytes },
                freeBytes = accounts.sumOf { it.freeBytes }
            )
        }

    fun isOAuthConfigured(): Boolean = oauthManager.isOAuthConfigured()

    fun createSignInIntent(loginHintEmail: String? = null): Intent {
        if (!oauthManager.isOAuthConfigured()) {
            throw PoolError.OAuthNotConfigured()
        }
        return oauthManager.createSignInIntent(loginHintEmail)
    }

    /**
     * Completes sign-in for a new or re-authenticated Google account, reads its quota from Drive,
     * ensures the visible `DrivePool` folder exists, and saves the account in Room.
     */
    suspend fun completeSignIn(resultIntent: Intent): AccountStorage {
        val identity = oauthManager.handleAuthResult(resultIntent)
        val existing = accountDao.getById(identity.accountId)

        val quota = driveClient.fetchQuota(identity.accountId, identity.email)
        val drivePoolFolderId = driveClient.ensureDrivePoolFolder(
            accountId = identity.accountId,
            accountEmail = identity.email,
            existingFolderId = existing?.drivePoolFolderId
        )

        val status = if (quota.freeBytes <= 0L) AccountStatus.QUOTA_FULL else AccountStatus.ACTIVE
        val entity = AccountEntity(
            accountId = identity.accountId,
            email = quota.email ?: identity.email,
            displayName = quota.displayName ?: identity.displayName,
            totalBytes = quota.totalBytes,
            usedBytes = quota.usedBytes,
            freeBytes = quota.freeBytes,
            status = status.name,
            drivePoolFolderId = drivePoolFolderId,
            lastSyncedAt = System.currentTimeMillis(),
            lastErrorMessage = null
        )
        accountDao.upsert(entity)
        return entity.toDomain()
    }

    suspend fun refreshAllAccounts(): List<AccountStorage> {
        val entities = accountDao.getAll()
        val updated = mutableListOf<AccountStorage>()
        for (entity in entities) {
            updated += refreshSingleAccount(entity)
        }
        return updated
    }

    suspend fun refreshSingleAccount(entity: AccountEntity): AccountStorage {
        return try {
            val quota = driveClient.fetchQuota(entity.accountId, entity.email)
            val status = if (quota.freeBytes <= 0L) AccountStatus.QUOTA_FULL else AccountStatus.ACTIVE
            val refreshed = entity.copy(
                email = quota.email ?: entity.email,
                displayName = quota.displayName ?: entity.displayName,
                totalBytes = quota.totalBytes,
                usedBytes = quota.usedBytes,
                freeBytes = quota.freeBytes,
                status = status.name,
                lastSyncedAt = System.currentTimeMillis(),
                lastErrorMessage = null
            )
            accountDao.upsert(refreshed)
            refreshed.toDomain()
        } catch (err: PoolError.AccountSignedOut) {
            val marked = entity.copy(
                status = AccountStatus.NEEDS_REAUTH.name,
                lastSyncedAt = System.currentTimeMillis(),
                lastErrorMessage = err.message
            )
            accountDao.upsert(marked)
            marked.toDomain()
        } catch (err: PoolError.Offline) {
            val marked = entity.copy(
                status = AccountStatus.OFFLINE.name,
                lastSyncedAt = System.currentTimeMillis(),
                lastErrorMessage = err.message
            )
            accountDao.upsert(marked)
            marked.toDomain()
        } catch (err: Exception) {
            val marked = entity.copy(
                lastSyncedAt = System.currentTimeMillis(),
                lastErrorMessage = err.message
            )
            accountDao.upsert(marked)
            marked.toDomain()
        }
    }

    /**
     * Unlinks an account from the local pool and wipes its encrypted tokens.
     * Does NOT delete the user's files in Google Drive.
     */
    suspend fun removeAccount(accountId: String) {
        tokenVault.removeTokens(accountId)
        virtualTreeDao.deleteFilesOwnedOnlyByAccount(accountId)
        accountDao.deleteById(accountId)
    }

    private fun AccountEntity.toDomain(): AccountStorage =
        AccountStorage(
            accountId = accountId,
            email = email,
            displayName = displayName,
            totalBytes = totalBytes,
            usedBytes = usedBytes,
            freeBytes = freeBytes,
            status = runCatching { AccountStatus.valueOf(status) }.getOrDefault(AccountStatus.ACTIVE),
            lastSyncedAt = lastSyncedAt,
            lastErrorMessage = lastErrorMessage
        )
}
