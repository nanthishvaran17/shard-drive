package com.drivepool.app.data.local

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.drivepool.app.data.auth.GoogleOAuthManager
import com.drivepool.app.data.auth.KeystoreTokenVault
import com.drivepool.app.data.local.entity.AccountEntity
import com.drivepool.app.data.local.entity.BackupFolderEntity
import com.drivepool.app.data.local.entity.FilePlacementEntity
import com.drivepool.app.data.local.entity.TransferDirection
import com.drivepool.app.data.local.entity.TransferJobEntity
import com.drivepool.app.data.local.entity.TransferState
import com.drivepool.app.data.local.entity.VirtualFileEntity
import com.drivepool.app.data.local.entity.VirtualFolderEntity
import com.drivepool.app.data.remote.AccountDriveClient
import com.drivepool.app.data.remote.DriveFileDto
import com.drivepool.app.data.repository.StoragePoolRepository
import com.drivepool.app.domain.model.AccountStatus
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class VirtualTreeIndexTest {

    private lateinit var db: DrivePoolDatabase
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, DrivePoolDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(sqliteDb: SupportSQLiteDatabase) {
                    DrivePoolDatabase.ensureRootSeeded(sqliteDb)
                }
            })
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `root folder is seeded automatically`() = runTest {
        val root = db.virtualTreeDao().getFolderById(VirtualFolderEntity.ROOT_FOLDER_ID)
        assertThat(root).isNotNull()
        assertThat(root!!.virtualPath).isEqualTo("/")
    }

    @Test
    fun `inserting file with placement joins account metadata in query`() = runTest {
        val account = AccountEntity(
            accountId = "acc-1",
            email = "alice@gmail.com",
            displayName = "Alice",
            totalBytes = 15_000L,
            usedBytes = 1_000L,
            freeBytes = 14_000L,
            status = AccountStatus.ACTIVE.name
        )
        db.accountDao().upsert(account)

        val file = VirtualFileEntity(
            fileId = "file-1",
            folderId = VirtualFolderEntity.ROOT_FOLDER_ID,
            name = "vacation.jpg",
            virtualPath = "/vacation.jpg",
            mimeType = "image/jpeg",
            totalSize = 2_048L,
            sha256Checksum = "abc123",
            createdAt = 1L,
            updatedAt = 1L
        )
        val placement = FilePlacementEntity(
            fileId = "file-1",
            accountId = "acc-1",
            driveFileId = "drive-xyz",
            chunkIndex = 0,
            chunkSize = 2_048L,
            chunkChecksum = "abc123",
            copyIndex = 0
        )
        db.virtualTreeDao().insertFileWithPlacements(file, listOf(placement))

        val items = db.virtualTreeDao().observeFilesInFolder(VirtualFolderEntity.ROOT_FOLDER_ID).first()
        assertThat(items).hasSize(1)
        assertThat(items[0].file.name).isEqualTo("vacation.jpg")
        assertThat(items[0].ownerEmail).isEqualTo("alice@gmail.com")
        assertThat(items[0].ownerStatus).isEqualTo(AccountStatus.ACTIVE.name)
    }

    @Test
    fun `deleting file cascades to placements and removing account cleans its indexed files`() = runTest {
        db.accountDao().upsert(
            AccountEntity("acc-1", "a@gmail.com", "A", 100L, 10L, 90L)
        )
        db.virtualTreeDao().insertFileWithPlacements(
            VirtualFileEntity("f1", VirtualFolderEntity.ROOT_FOLDER_ID, "doc.pdf", "/doc.pdf", "application/pdf", 10L, "h1", createdAt = 1L, updatedAt = 1L),
            listOf(FilePlacementEntity(fileId = "f1", accountId = "acc-1", driveFileId = "d1", chunkSize = 10L, chunkChecksum = "h1"))
        )

        db.virtualTreeDao().unlinkAccountFromIndex("acc-1")
        db.accountDao().deleteById("acc-1")

        assertThat(db.virtualTreeDao().getFileById("f1")).isNull()
        assertThat(db.virtualTreeDao().getPlacementsForFile("f1")).isEmpty()
    }

    @Test
    fun `virtual folder rename and move updates paths and blocks moving into descendant`() = runTest {
        val oauth = GoogleOAuthManager(context, KeystoreTokenVault(context))
        val repo = StoragePoolRepository(
            context = context,
            accountDao = db.accountDao(),
            virtualTreeDao = db.virtualTreeDao(),
            transferDao = db.transferDao(),
            driveClient = AccountDriveClient(oauth)
        )
        oauth.dispose()

        val parent = repo.createFolder(VirtualFolderEntity.ROOT_FOLDER_ID, "Photos")
        val child = repo.createFolder(parent.folderId, "2026")
        val archive = repo.createFolder(VirtualFolderEntity.ROOT_FOLDER_ID, "Archive")

        repo.renameFolder(parent.folderId, "Pictures")
        val renamedChild = db.virtualTreeDao().getFolderById(child.folderId)!!
        assertThat(renamedChild.virtualPath).isEqualTo("/Pictures/2026")

        // Moving a folder into its own subfolder must throw
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                repo.moveFolder(parent.folderId, child.folderId)
            }
        }

        // Moving into Archive updates both parent and descendant paths
        repo.moveFolder(parent.folderId, archive.folderId)
        val movedChild = db.virtualTreeDao().getFolderById(child.folderId)!!
        assertThat(movedChild.virtualPath).isEqualTo("/Archive/Pictures/2026")
    }

    @Test
    fun `backup folders and resumable transfer jobs persist in local database`() = runTest {
        db.backupDao().upsertBackupFolder(
            BackupFolderEntity(treeUri = "content://tree/DCIM", displayName = "Camera", enabled = true)
        )
        val enabledFolders = db.backupDao().getEnabledBackupFolders()
        assertThat(enabledFolders).hasSize(1)
        assertThat(enabledFolders[0].displayName).isEqualTo("Camera")

        db.transferDao().upsert(
            TransferJobEntity(
                jobId = "job-1",
                direction = TransferDirection.UPLOAD.name,
                fileName = "movie.mkv",
                sourceUri = "content://media/1",
                targetFolderId = VirtualFolderEntity.ROOT_FOLDER_ID,
                totalBytes = 10_000L,
                bytesTransferred = 4_000L,
                currentChunkIndex = 1,
                totalChunks = 2,
                activeSessionUri = "https://www.googleapis.com/upload/session/abc",
                state = TransferState.PAUSED_RETRY.name
            )
        )

        val job = db.transferDao().getById("job-1")!!
        assertThat(job.activeSessionUri).isEqualTo("https://www.googleapis.com/upload/session/abc")
        assertThat(job.bytesTransferred).isEqualTo(4_000L)
        assertThat(job.totalChunks).isEqualTo(2)

        db.transferDao().updateProgress(
            jobId = "job-1",
            bytesTransferred = 6_000L,
            chunkIndex = 1,
            sessionUri = "https://www.googleapis.com/upload/session/def",
            accountId = "acc-2",
            checkpointJson = "{\"virtualFileId\":\"vf-1\"}",
            state = TransferState.PAUSED_RETRY.name,
            errorMessage = "Network dropped",
            updatedAt = 999L
        )
        val updatedJob = db.transferDao().getById("job-1")!!
        assertThat(updatedJob.checkpointJson).isEqualTo("{\"virtualFileId\":\"vf-1\"}")
        assertThat(updatedJob.activeAccountId).isEqualTo("acc-2")

        // Active upload lookup prevents duplicate backup queuing while upload is in-flight
        val activeLookup = db.transferDao().getActiveUploadBySourceUri("content://media/1")
        assertThat(activeLookup?.jobId).isEqualTo("job-1")

        db.transferDao().updateBytesTransferred("job-1", 8_500L, 1234L)
        assertThat(db.transferDao().getById("job-1")?.bytesTransferred).isEqualTo(8_500L)
    }

    @Test
    fun `search finds files by name and mime type and duplicate query groups matching checksums`() = runTest {
        db.accountDao().upsert(AccountEntity("acc-1", "a@gmail.com", "A", 1000L, 100L, 900L))
        db.accountDao().upsert(AccountEntity("acc-2", "b@gmail.com", "B", 1000L, 100L, 900L))

        db.virtualTreeDao().insertFileWithPlacements(
            VirtualFileEntity("f1", VirtualFolderEntity.ROOT_FOLDER_ID, "trip.jpg", "/trip.jpg", "image/jpeg", 500L, "dup-hash", createdAt = 1L, updatedAt = 10L),
            listOf(FilePlacementEntity(fileId = "f1", accountId = "acc-1", driveFileId = "d1", chunkSize = 500L, chunkChecksum = "dup-hash"))
        )
        db.virtualTreeDao().insertFileWithPlacements(
            VirtualFileEntity("f2", VirtualFolderEntity.ROOT_FOLDER_ID, "trip_copy.jpg", "/trip_copy.jpg", "image/jpeg", 500L, "dup-hash", createdAt = 2L, updatedAt = 20L),
            listOf(FilePlacementEntity(fileId = "f2", accountId = "acc-2", driveFileId = "d2", chunkSize = 500L, chunkChecksum = "dup-hash"))
        )
        db.virtualTreeDao().insertFileWithPlacements(
            VirtualFileEntity("f3", VirtualFolderEntity.ROOT_FOLDER_ID, "notes.pdf", "/notes.pdf", "application/pdf", 300L, "unique-hash", createdAt = 3L, updatedAt = 30L),
            listOf(FilePlacementEntity(fileId = "f3", accountId = "acc-1", driveFileId = "d3", chunkSize = 300L, chunkChecksum = "unique-hash"))
        )

        val imageSearch = db.virtualTreeDao().searchFiles("trip", "image/").first()
        assertThat(imageSearch.map { it.file.fileId }).containsExactly("f2", "f1").inOrder()

        val pdfSearch = db.virtualTreeDao().searchFiles("", "application/pdf").first()
        assertThat(pdfSearch.map { it.file.fileId }).containsExactly("f3")

        val duplicates = db.virtualTreeDao().observeDuplicateFiles().first()
        assertThat(duplicates.map { it.file.fileId }).containsExactly("f1", "f2").inOrder()
    }

    @Test
    fun `unlinking one account preserves redundant file copies on surviving accounts`() = runTest {
        db.accountDao().upsert(AccountEntity("acc-1", "a@gmail.com", "A", 1000L, 100L, 900L))
        db.accountDao().upsert(AccountEntity("acc-2", "b@gmail.com", "B", 1000L, 100L, 900L))

        db.virtualTreeDao().insertFileWithPlacements(
            VirtualFileEntity(
                fileId = "important-1",
                folderId = VirtualFolderEntity.ROOT_FOLDER_ID,
                name = "passport.pdf",
                virtualPath = "/passport.pdf",
                mimeType = "application/pdf",
                totalSize = 200L,
                sha256Checksum = "hash-p",
                redundancyCopies = 2,
                createdAt = 1L,
                updatedAt = 1L
            ),
            listOf(
                FilePlacementEntity(fileId = "important-1", accountId = "acc-1", driveFileId = "d1", chunkSize = 200L, chunkChecksum = "hash-p", copyIndex = 0),
                FilePlacementEntity(fileId = "important-1", accountId = "acc-2", driveFileId = "d2", chunkSize = 200L, chunkChecksum = "hash-p", copyIndex = 1)
            )
        )

        db.virtualTreeDao().unlinkAccountFromIndex("acc-1")

        val survivingFile = db.virtualTreeDao().getFileById("important-1")
        assertThat(survivingFile).isNotNull()
        assertThat(survivingFile!!.redundancyCopies).isEqualTo(1)

        val survivingPlacements = db.virtualTreeDao().getPlacementsForFile("important-1")
        assertThat(survivingPlacements).hasSize(1)
        assertThat(survivingPlacements[0].accountId).isEqualTo("acc-2")
        assertThat(survivingPlacements[0].copyIndex).isEqualTo(0)
    }

    @Test
    fun `portable pool index export and import restores folders, files, and placements`() = runTest {
        val oauth = GoogleOAuthManager(context, KeystoreTokenVault(context))
        val repo = StoragePoolRepository(
            context = context,
            accountDao = db.accountDao(),
            virtualTreeDao = db.virtualTreeDao(),
            transferDao = db.transferDao(),
            driveClient = AccountDriveClient(oauth)
        )
        oauth.dispose()

        db.accountDao().upsert(AccountEntity("acc-1", "a@gmail.com", "A", 1000L, 100L, 900L))
        val docsFolder = repo.createFolder(VirtualFolderEntity.ROOT_FOLDER_ID, "Docs")
        db.virtualTreeDao().insertFileWithPlacements(
            VirtualFileEntity("f-exp", docsFolder.folderId, "tax.pdf", "/Docs/tax.pdf", "application/pdf", 512L, "h-tax", createdAt = 1L, updatedAt = 1L),
            listOf(FilePlacementEntity(fileId = "f-exp", accountId = "acc-1", driveFileId = "drive-tax", chunkSize = 512L, chunkChecksum = "h-tax"))
        )

        val exportedJson = repo.exportPoolIndexJson()

        // Wipe and re-import into clean tables
        db.virtualTreeDao().deleteFileById("f-exp")
        db.virtualTreeDao().deleteFolderById(docsFolder.folderId)
        assertThat(db.virtualTreeDao().getFileById("f-exp")).isNull()

        val restoredCount = repo.importPoolIndexJson(exportedJson)
        assertThat(restoredCount).isEqualTo(1)
        assertThat(db.virtualTreeDao().getFolderById(docsFolder.folderId)?.virtualPath).isEqualTo("/Docs")
        assertThat(db.virtualTreeDao().getFileById("f-exp")?.name).isEqualTo("tax.pdf")
        assertThat(db.virtualTreeDao().getPlacementsForFile("f-exp").first().driveFileId).isEqualTo("drive-tax")
    }

    @Test
    fun `importing discovered Drive files indexes visible files and skips duplicates and raw parts`() = runTest {
        val oauth = GoogleOAuthManager(context, KeystoreTokenVault(context))
        val repo = StoragePoolRepository(
            context = context,
            accountDao = db.accountDao(),
            virtualTreeDao = db.virtualTreeDao(),
            transferDao = db.transferDao(),
            driveClient = AccountDriveClient(oauth)
        )
        oauth.dispose()

        val account = AccountEntity("acc-1", "a@gmail.com", "A", 15_000L, 1_000L, 14_000L)
        db.accountDao().upsert(account)

        val remote = listOf(
            DriveFileDto(id = "drv-1", name = "vacation.jpg", mimeType = "image/jpeg", size = "2048", sha256Checksum = "sha-vac"),
            DriveFileDto(id = "drv-gdoc", name = "My Doc", mimeType = "application/vnd.google-apps.document", size = "0"),
            DriveFileDto(id = "drv-part", name = "movie.mkv.part1of2", mimeType = "application/octet-stream", size = "4096")
        )

        val firstImport = repo.importDiscoveredDriveFiles(account, remote)
        assertThat(firstImport).isEqualTo(1)

        // Running sync again must not create duplicates
        val secondImport = repo.importDiscoveredDriveFiles(account, remote)
        assertThat(secondImport).isEqualTo(0)

        val indexed = db.virtualTreeDao().getFilesInFolder(VirtualFolderEntity.ROOT_FOLDER_ID)
        assertThat(indexed.map { it.name }).containsExactly("vacation.jpg")
    }
}
