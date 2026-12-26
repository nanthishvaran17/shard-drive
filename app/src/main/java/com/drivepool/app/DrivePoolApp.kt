package com.drivepool.app

import android.app.Application
import androidx.work.WorkManager
import com.drivepool.app.data.auth.GoogleOAuthManager
import com.drivepool.app.data.auth.KeystoreTokenVault
import com.drivepool.app.data.local.BackupSettingsStore
import com.drivepool.app.data.local.DrivePoolDatabase
import com.drivepool.app.data.remote.AccountDriveClient
import com.drivepool.app.data.repository.AccountRepository
import com.drivepool.app.data.repository.StoragePoolRepository
import com.drivepool.app.domain.planner.AccountPicker
import com.drivepool.app.domain.planner.ChunkPlanner
import com.drivepool.app.worker.TransferNotificationHelper
import com.drivepool.app.worker.TransferScheduler

/**
 * Simple manual dependency container for the app.
 */
class DrivePoolApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        TransferNotificationHelper.ensureChannels(this)
        container = AppContainer(this)
        if (container.backupSettingsStore.settings.value.autoBackupEnabled && WorkManager.isInitialized()) {
            container.transferScheduler.syncPeriodicBackup(container.backupSettingsStore.settings.value)
        }
    }

    class AppContainer(app: Application) {
        val database: DrivePoolDatabase = DrivePoolDatabase.build(app)
        val backupSettingsStore = BackupSettingsStore(app)
        val tokenVault = KeystoreTokenVault(app)
        val oauthManager = GoogleOAuthManager(app, tokenVault)
        val driveClient = AccountDriveClient(oauthManager)
        val accountPicker = AccountPicker()
        val chunkPlanner = ChunkPlanner()

        val accountRepository = AccountRepository(
            accountDao = database.accountDao(),
            virtualTreeDao = database.virtualTreeDao(),
            oauthManager = oauthManager,
            tokenVault = tokenVault,
            driveClient = driveClient
        )

        val storagePoolRepository = StoragePoolRepository(
            context = app,
            accountDao = database.accountDao(),
            virtualTreeDao = database.virtualTreeDao(),
            transferDao = database.transferDao(),
            driveClient = driveClient,
            accountPicker = accountPicker,
            chunkPlanner = chunkPlanner
        )

        val transferScheduler = TransferScheduler(
            context = app,
            transferDao = database.transferDao(),
            poolRepository = storagePoolRepository
        )
    }
}
