package com.drivepool.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.drivepool.app.data.local.dao.AccountDao
import com.drivepool.app.data.local.dao.BackupDao
import com.drivepool.app.data.local.dao.TransferDao
import com.drivepool.app.data.local.dao.VirtualTreeDao
import com.drivepool.app.data.local.entity.AccountEntity
import com.drivepool.app.data.local.entity.BackedUpMediaEntity
import com.drivepool.app.data.local.entity.BackupFolderEntity
import com.drivepool.app.data.local.entity.FilePlacementEntity
import com.drivepool.app.data.local.entity.TransferJobEntity
import com.drivepool.app.data.local.entity.VirtualFileEntity
import com.drivepool.app.data.local.entity.VirtualFolderEntity

@Database(
    entities = [
        AccountEntity::class,
        VirtualFolderEntity::class,
        VirtualFileEntity::class,
        FilePlacementEntity::class,
        BackupFolderEntity::class,
        BackedUpMediaEntity::class,
        TransferJobEntity::class
    ],
    version = 3,
    exportSchema = true
)
abstract class DrivePoolDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun virtualTreeDao(): VirtualTreeDao
    abstract fun backupDao(): BackupDao
    abstract fun transferDao(): TransferDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `backup_folders` (
                        `treeUri` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `enabled` INTEGER NOT NULL,
                        `lastScanAt` INTEGER NOT NULL,
                        PRIMARY KEY(`treeUri`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `backed_up_media` (
                        `documentUri` TEXT NOT NULL,
                        `folderTreeUri` TEXT NOT NULL,
                        `virtualFileId` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `lastModified` INTEGER NOT NULL,
                        `sha256Checksum` TEXT NOT NULL,
                        `backedUpAt` INTEGER NOT NULL,
                        PRIMARY KEY(`documentUri`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_backed_up_media_folderTreeUri` ON `backed_up_media` (`folderTreeUri`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_backed_up_media_sha256Checksum` ON `backed_up_media` (`sha256Checksum`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transfer_jobs` (
                        `jobId` TEXT NOT NULL,
                        `direction` TEXT NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `sourceUri` TEXT NOT NULL,
                        `targetFolderId` TEXT NOT NULL,
                        `targetFileId` TEXT,
                        `totalBytes` INTEGER NOT NULL,
                        `bytesTransferred` INTEGER NOT NULL,
                        `currentChunkIndex` INTEGER NOT NULL,
                        `totalChunks` INTEGER NOT NULL,
                        `activeSessionUri` TEXT,
                        `activeAccountId` TEXT,
                        `state` TEXT NOT NULL,
                        `attemptCount` INTEGER NOT NULL,
                        `errorMessage` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`jobId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transfer_jobs_state` ON `transfer_jobs` (`state`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_transfer_jobs_createdAt` ON `transfer_jobs` (`createdAt`)")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `transfer_jobs` ADD COLUMN `checkpointJson` TEXT")
            }
        }

        fun build(context: Context): DrivePoolDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                DrivePoolDatabase::class.java,
                "drivepool_index.db"
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .addCallback(RootFolderCallback())
                .build()

        fun ensureRootSeeded(db: SupportSQLiteDatabase) {
            val now = System.currentTimeMillis()
            db.execSQL(
                """
                INSERT OR IGNORE INTO virtual_folders (folderId, parentId, name, virtualPath, createdAt, updatedAt)
                VALUES ('${VirtualFolderEntity.ROOT_FOLDER_ID}', '', 'My Pool', '/', $now, $now)
                """.trimIndent()
            )
        }
    }

    private class RootFolderCallback : Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) {
            super.onCreate(db)
            ensureRootSeeded(db)
        }

        override fun onOpen(db: SupportSQLiteDatabase) {
            super.onOpen(db)
            ensureRootSeeded(db)
        }
    }
}
