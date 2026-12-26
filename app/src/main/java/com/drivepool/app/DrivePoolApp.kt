package com.drivepool.app

import android.app.Application
import androidx.work.WorkManager
import com.drivepool.app.data.auth.AppLockManager
import com.drivepool.app.data.auth.GoogleOAuthManager
import com.drivepool.app.data.auth.KeystoreTokenVault
import com.drivepool.app.data.local.BackupSettingsStore
import com.drivepool.app.data.local.DrivePoolDatabase
import com.drivepool.app.data.remote.AccountDriveClient
import com.drivepool.app.data.repository.AccountRepository
import com.drivepool.app.data.repository.StoragePoolRepository
import com.drivepool.app.domain.planner.AccountPicker
import com.drivepool.app.domain.planner.ChunkPlanner
import com.drivepool.app.domain.planner.RebalancePlanner
import com.drivepool.app.domain.planner.RedundancyPlanner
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
        if (WorkManager.isInitialized()) {
            if (container.backupSettingsStore.settings.value.autoBackupEnabled) {
                container.transferScheduler.syncPeriodicBackup(container.backupSettingsStore.settings.value)
            }
            if (container.appLockManager.settings.value.autoRebalanceEnabled) {
                container.transferScheduler.syncPeriodicRebalance(true)
            }
        }
    }

    class AppContainer(app: Application) {
        val database: DrivePoolDatabase = DrivePoolDatabase.build(app)
        val backupSettingsStore = BackupSettingsStore(app)
        val appLockManager = AppLockManager(app)
        val tokenVault = KeystoreTokenVault(app)
        val oauthManager = GoogleOAuthManager(app, tokenVault)
        val driveClient = AccountDriveClient(oauthManager)
        val accountPicker = AccountPicker()
        val chunkPlanner = ChunkPlanner()
        val redundancyPlanner = RedundancyPlanner()
        val rebalancePlanner = RebalancePlanner()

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
            chunkPlanner = chunkPlanner,
            redundancyPlanner = redundancyPlanner,
            rebalancePlanner = rebalancePlanner
        )

        val transferScheduler = TransferScheduler(
            context = app,
            transferDao = database.transferDao(),
            poolRepository = storagePoolRepository
        )
    }
}
