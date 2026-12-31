package com.drivepool.app

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.drivepool.app.data.auth.AppLockManager
import com.drivepool.app.data.auth.GoogleOAuthManager
import com.drivepool.app.data.auth.KeystoreTokenVault
import com.drivepool.app.data.local.DrivePoolDatabase
import com.drivepool.app.data.local.entity.AccountEntity
import com.drivepool.app.data.local.entity.VirtualFolderEntity
import com.drivepool.app.data.remote.AccountDriveClient
import com.drivepool.app.data.repository.AccountRepository
import com.drivepool.app.data.repository.StoragePoolRepository
import com.drivepool.app.domain.model.AccountStatus
import com.drivepool.app.domain.model.PoolError
import com.drivepool.app.domain.planner.AccountPicker
import com.drivepool.app.domain.planner.ChunkPlanner
import com.drivepool.app.domain.planner.RebalancePlanner
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DrivePoolEndToEndTest {

    private lateinit var context: Context
    private lateinit var db: DrivePoolDatabase
    private lateinit var server: MockWebServer
    private lateinit var oauthManager: GoogleOAuthManager
    private lateinit var tokenVault: KeystoreTokenVault
    private lateinit var driveClient: AccountDriveClient
    private lateinit var accountRepo: AccountRepository
    private lateinit var poolRepo: StoragePoolRepository

    private val storedDriveBytes = ConcurrentHashMap<String, ByteArray>()
    private val driveFileNames = ConcurrentHashMap<String, String>()
    private var nextDriveFileSeq = 1
    private var force401ForToken: String? = null
    private var forceRateLimitOnce = false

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

        server = MockWebServer()
        server.dispatcher = createDriveDispatcher()
        server.start(InetAddress.getByName("127.0.0.1"), 0)

        tokenVault = KeystoreTokenVault(context)
        oauthManager = GoogleOAuthManager(context, tokenVault)
        driveClient = AccountDriveClient(
            oauthManager = oauthManager,
            baseUrl = server.url("/").toString(),
            tokenProvider = { accountId -> "token-$accountId" }
        )
        accountRepo = AccountRepository(
            accountDao = db.accountDao(),
            virtualTreeDao = db.virtualTreeDao(),
            oauthManager = oauthManager,
            tokenVault = tokenVault,
            driveClient = driveClient
        )
        poolRepo = StoragePoolRepository(
            context = context,
            accountDao = db.accountDao(),
            virtualTreeDao = db.virtualTreeDao(),
            transferDao = db.transferDao(),
            driveClient = driveClient,
            accountPicker = AccountPicker(safetyBufferBytes = 100L),
            chunkPlanner = ChunkPlanner(safetyBufferBytes = 100L, minChunkBytes = 500L),
            rebalancePlanner = RebalancePlanner(minSpreadRatio = 0.15, safetyBufferBytes = 100L)
        )
    }

    @After
    fun tearDown() {
        oauthManager.dispose()
        server.shutdown()
        db.close()
    }

    @Test
    fun `full single-file upload, folder ops, rename, download, FileProvider open, and confirmed delete`() = runTest {
        db.accountDao().upsert(AccountEntity("acc-1", "one@gmail.com", "User One", 15_000L, 5_000L, 10_000L))
        db.accountDao().upsert(AccountEntity("acc-2", "two@gmail.com", "User Two", 15_000L, 1_000L, 14_000L))

        val workFolder = poolRepo.createFolder(VirtualFolderEntity.ROOT_FOLDER_ID, "Work")
        val subFolder = poolRepo.createFolder(workFolder.folderId, "Invoices")

        // Create a real local file and upload via Uri.fromFile(...)
        val payload = "DrivePool End-to-End PDF Content!".repeat(40).toByteArray()
        val localSource = File(context.cacheDir, "invoice_2026.pdf").apply { writeBytes(payload) }

        val uploaded = poolRepo.uploadFromUri(subFolder.folderId, Uri.fromFile(localSource))
        assertThat(uploaded.name).isEqualTo("invoice_2026.pdf")
        assertThat(uploaded.isChunked).isFalse()

        // AccountPicker must have chosen acc-2 (14,000 free > 10,000 free)
        val placements = db.virtualTreeDao().getPlacementsForFile(uploaded.fileId)
        assertThat(placements).hasSize(1)
        assertThat(placements[0].accountId).isEqualTo("acc-2")

        // Rename file on Drive & Room
        poolRepo.renameFile(uploaded.fileId, "invoice_final.pdf")
        assertThat(db.virtualTreeDao().getFileById(uploaded.fileId)?.name).isEqualTo("invoice_final.pdf")
        assertThat(driveFileNames[placements[0].driveFileId]).isEqualTo("invoice_final.pdf")

        // Move file to Work root
        poolRepo.moveFile(uploaded.fileId, workFolder.folderId)
        assertThat(db.virtualTreeDao().getFileById(uploaded.fileId)?.virtualPath).isEqualTo("/Work/invoice_final.pdf")

        // Download & verify exact bytes + file sits inside FileProvider's configured downloads/ cache directory
        val cached = poolRepo.downloadToCache(uploaded.fileId)
        assertThat(cached.readBytes()).isEqualTo(payload)
        assertThat(cached.parentFile?.name).isEqualTo("downloads")
        val xmlParser = context.resources.getXml(R.xml.file_paths)
        val xmlTags = mutableListOf<String>()
        while (xmlParser.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (xmlParser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && xmlParser.name == "cache-path") {
                xmlTags += xmlParser.getAttributeValue(null, "path").orEmpty()
            }
        }
        assertThat(xmlTags).contains("downloads/")

        // Unconfirmed delete must be rejected
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking {
                poolRepo.deleteFileConfirmed(uploaded.fileId, confirmedByUser = false)
            }
        }
        assertThat(storedDriveBytes.containsKey(placements[0].driveFileId)).isTrue()

        // Confirmed delete removes from Drive & Room and restores quota
        poolRepo.deleteFileConfirmed(uploaded.fileId, confirmedByUser = true)
        assertThat(db.virtualTreeDao().getFileById(uploaded.fileId)).isNull()
        assertThat(storedDriveBytes.containsKey(placements[0].driveFileId)).isFalse()
    }

    @Test
    fun `multi-account chunk split upload, manifest creation, download reassembly, and 308 resume`() = runTest {
        // File size = 3,000 bytes; acc-1 has 2,000 free (usable 1,900), acc-2 has 1,500 free (usable 1,400)
        db.accountDao().upsert(AccountEntity("acc-1", "a1@gmail.com", "A1", 10_000L, 8_000L, 2_000L))
        db.accountDao().upsert(AccountEntity("acc-2", "a2@gmail.com", "A2", 10_000L, 8_500L, 1_500L))

        val largePayload = ByteArray(3_000) { idx -> (idx % 251).toByte() }
        val localSource = File(context.cacheDir, "big_archive.bin").apply { writeBytes(largePayload) }

        val uploaded = poolRepo.uploadFromUri(VirtualFolderEntity.ROOT_FOLDER_ID, Uri.fromFile(localSource))
        assertThat(uploaded.isChunked).isTrue()
        assertThat(uploaded.totalSize).isEqualTo(3_000L)

        val placements = db.virtualTreeDao().getPlacementsForFile(uploaded.fileId)
        assertThat(placements).hasSize(2)
        assertThat(placements[0].accountId).isEqualTo("acc-1")
        assertThat(placements[0].chunkSize).isEqualTo(1_900L)
        assertThat(placements[1].accountId).isEqualTo("acc-2")
        assertThat(placements[1].chunkSize).isEqualTo(1_100L)

        // Download joins chunks across both accounts and verifies SHA-256
        val streamOut = ByteArrayOutputStream()
        poolRepo.downloadToStream(uploaded.fileId, streamOut)
        assertThat(streamOut.toByteArray()).isEqualTo(largePayload)

        // Verify 308 Resume Incomplete slice continuation directly on AccountDriveClient
        val folderId = driveClient.ensureDrivePoolFolder("acc-1", "a1@gmail.com", null)
        val partialSession = server.url("/upload/resumable/resumed_session_1").toString()
        storedDriveBytes["resumed_session_1"] = largePayload.copyOfRange(0, 1_000)
        val resumedDto = driveClient.uploadByteRangeResumable(
            accountId = "acc-1",
            accountEmail = "a1@gmail.com",
            parentDriveFolderId = folderId,
            localFile = localSource,
            fileOffset = 0L,
            byteLength = largePayload.size.toLong(),
            remoteFileName = "resumed_test.bin",
            mimeType = "application/octet-stream",
            existingSessionUri = partialSession
        )
        assertThat(storedDriveBytes[resumedDto.id]).isEqualTo(largePayload)
    }

    @Test
    fun `account refresh, 401 signed-out isolation, 429 rate-limit error, Drive sync, and rebalance`() = runTest {
        db.accountDao().upsert(AccountEntity("acc-1", "a1@gmail.com", "A1", 15_000L, 14_000L, 1_000L))
        db.accountDao().upsert(AccountEntity("acc-2", "a2@gmail.com", "A2", 15_000L, 1_000L, 14_000L))

        // Refresh acc-2 via MockWebServer about.get
        val refreshed = accountRepo.refreshAllAccounts()
        assertThat(refreshed).hasSize(2)
        assertThat(refreshed.first { it.accountId == "acc-2" }.status).isEqualTo(AccountStatus.ACTIVE)

        // Simulate acc-1 token revocation (HTTP 401) -> marks NEEDS_REAUTH without breaking acc-2
        force401ForToken = "token-acc-1"
        val after401 = accountRepo.refreshAllAccounts()
        assertThat(after401.first { it.accountId == "acc-1" }.status).isEqualTo(AccountStatus.NEEDS_REAUTH)
        assertThat(after401.first { it.accountId == "acc-2" }.status).isEqualTo(AccountStatus.ACTIVE)
        force401ForToken = null

        // Sync pre-existing Drive files from MockWebServer into Room
        storedDriveBytes["existing-drive-99"] = "hello-sync".toByteArray()
        driveFileNames["existing-drive-99"] = "SyncedNote.txt"
        val syncedCount = poolRepo.syncFilesFromConnectedDrives()
        assertThat(syncedCount).isAtLeast(1)
        val syncedFiles = poolRepo.searchFiles("SyncedNote", com.drivepool.app.data.repository.FileTypeFilter.ALL).first()
        assertThat(syncedFiles).hasSize(1)

        // Upload a 4,000-byte file onto acc-1 (making acc-1 ~93% full vs acc-2 ~7% full) and rebalance
        db.accountDao().upsert(AccountEntity("acc-1", "a1@gmail.com", "A1", 15_000L, 10_000L, 5_000L))
        db.accountDao().upsert(AccountEntity("acc-2", "a2@gmail.com", "A2", 15_000L, 1_000L, 14_000L))
        val file4k = File(context.cacheDir, "heavy.dat").apply { writeBytes(ByteArray(4_000) { 7 }) }
        // Upload picks acc-2 (more free), so let's force-place a large file on acc-1 for rebalance test:
        db.accountDao().upsert(AccountEntity("acc-1", "a1@gmail.com", "A1", 15_000L, 2_000L, 13_000L))
        db.accountDao().upsert(AccountEntity("acc-2", "a2@gmail.com", "A2", 15_000L, 14_000L, 1_000L))
        val uploadedTo1 = poolRepo.uploadFromUri(VirtualFolderEntity.ROOT_FOLDER_ID, Uri.fromFile(file4k))
        // Now flip quotas to simulate acc-1 becoming nearly full and acc-2 nearly empty
        db.accountDao().upsert(AccountEntity("acc-1", "a1@gmail.com", "A1", 15_000L, 14_000L, 1_000L))
        db.accountDao().upsert(AccountEntity("acc-2", "a2@gmail.com", "A2", 15_000L, 1_000L, 14_000L))

        val moved = poolRepo.rebalancePool()
        assertThat(moved).isAtLeast(1)
        val rebalancedPlacements = db.virtualTreeDao().getPlacementsForFile(uploadedTo1.fileId)
        assertThat(rebalancedPlacements[0].accountId).isEqualTo("acc-2")

        // Verify 0-byte empty file upload succeeds cleanly via metadata creation
        val emptyFile = File(context.cacheDir, "empty_note.txt").apply { writeBytes(ByteArray(0)) }
        val uploadedEmpty = poolRepo.uploadFromUri(VirtualFolderEntity.ROOT_FOLDER_ID, Uri.fromFile(emptyFile))
        assertThat(uploadedEmpty.name).isEqualTo("empty_note.txt")
        assertThat(uploadedEmpty.totalSize).isEqualTo(0L)

        // Verify 429 maps to TransientRateLimit
        forceRateLimitOnce = true
        assertThrows(PoolError.TransientRateLimit::class.java) {
            kotlinx.coroutines.runBlocking {
                driveClient.fetchQuota("acc-2", "a2@gmail.com")
            }
        }
    }

    @Test
    fun `app lock PIN hashing and unlock state transitions work reliably`() {
        val testPrefs = context.getSharedPreferences("test_lock_prefs", Context.MODE_PRIVATE)
        val lock = AppLockManager(context, prefsOverride = testPrefs)
        lock.clearPin()
        assertThat(lock.isLocked.value).isFalse()

        lock.setPin("2580")
        assertThat(lock.settings.value.appLockEnabled).isTrue()
        lock.lockIfEnabled()
        assertThat(lock.isLocked.value).isTrue()

        assertThat(lock.verifyPin("0000")).isFalse()
        assertThat(lock.isLocked.value).isTrue()

        assertThat(lock.verifyPin("2580")).isTrue()
        assertThat(lock.isLocked.value).isFalse()
        lock.clearPin()
    }

    private fun createDriveDispatcher(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.requestUrl?.encodedPath ?: "/"
            val auth = request.getHeader("Authorization").orEmpty()
            val token = auth.removePrefix("Bearer ").trim()

            if (force401ForToken != null && token == force401ForToken) {
                return MockResponse().setResponseCode(401).setBody("""{"error":{"code":401,"message":"Invalid Credentials"}}""")
            }
            if (forceRateLimitOnce) {
                forceRateLimitOnce = false
                return MockResponse().setResponseCode(429).setBody("""{"error":{"code":429,"message":"rateLimitExceeded"}}""")
            }

            return when {
                request.method == "GET" && path == "/drive/v3/about" -> {
                    MockResponse().setResponseCode(200).setBody(
                        """{"user":{"displayName":"Test User","emailAddress":"test@gmail.com"},"storageQuota":{"limit":"15000","usage":"1000"}}"""
                    )
                }

                request.method == "GET" && path == "/drive/v3/files" -> {
                    val q = request.requestUrl?.queryParameter("q").orEmpty()
                    if (q.contains("name = 'DrivePool'")) {
                        MockResponse().setResponseCode(200).setBody("""{"files":[{"id":"folder-drivepool","name":"DrivePool","mimeType":"application/vnd.google-apps.folder"}]}""")
                    } else {
                        val entries = storedDriveBytes.keys.map { id ->
                            val name = driveFileNames[id] ?: "$id.bin"
                            val size = storedDriveBytes[id]?.size ?: 0
                            """{"id":"$id","name":"$name","mimeType":"text/plain","size":"$size"}"""
                        }.joinToString(",")
                        MockResponse().setResponseCode(200).setBody("""{"files":[$entries]}""")
                    }
                }

                request.method == "GET" && path.startsWith("/drive/v3/files/") -> {
                    val fileId = path.substringAfterLast("/")
                    val alt = request.requestUrl?.queryParameter("alt")
                    if (alt == "media") {
                        val bytes = storedDriveBytes[fileId]
                            ?: return MockResponse().setResponseCode(404)
                        MockResponse().setResponseCode(200).setBody(Buffer().write(bytes))
                    } else {
                        MockResponse().setResponseCode(200).setBody("""{"id":"$fileId","trashed":false}""")
                    }
                }

                request.method == "POST" && path == "/drive/v3/files" -> {
                    val bodyText = request.body.readUtf8()
                    val nameMatch = Regex(""""name"\s*:\s*"([^"]+)"""").find(bodyText)
                    val remoteName = nameMatch?.groupValues?.get(1) ?: "DrivePool"
                    if (remoteName == "DrivePool") {
                        MockResponse().setResponseCode(200).setBody("""{"id":"folder-drivepool","name":"DrivePool","mimeType":"application/vnd.google-apps.folder"}""")
                    } else {
                        val id = "drv_${nextDriveFileSeq++}"
                        driveFileNames[id] = remoteName
                        storedDriveBytes[id] = ByteArray(0)
                        MockResponse().setResponseCode(200).setBody("""{"id":"$id","name":"$remoteName","size":"0"}""")
                    }
                }

                request.method == "POST" && path == "/upload/drive/v3/files" -> {
                    val bodyText = request.body.readUtf8()
                    val nameMatch = Regex(""""name"\s*:\s*"([^"]+)"""").find(bodyText)
                    val remoteName = nameMatch?.groupValues?.get(1) ?: "upload_${nextDriveFileSeq}"
                    val id = "drv_${nextDriveFileSeq++}"
                    driveFileNames[id] = remoteName
                    val location = server.url("/upload/resumable/$id").toString()
                    MockResponse().setResponseCode(200).addHeader("Location", location)
                }

                request.method == "PUT" && path.startsWith("/upload/resumable/") -> {
                    val id = path.substringAfterLast("/")
                    val contentRange = request.getHeader("Content-Range").orEmpty()
                    if (contentRange.startsWith("bytes */")) {
                        val existing = storedDriveBytes[id]?.size ?: 0
                        return if (existing > 0) {
                            MockResponse().setResponseCode(308).addHeader("Range", "bytes=0-${existing - 1}")
                        } else {
                            MockResponse().setResponseCode(308)
                        }
                    }
                    val chunkBytes = request.body.readByteArray()
                    val total = contentRange.substringAfter("/").toIntOrNull() ?: chunkBytes.size
                    val rangePart = contentRange.removePrefix("bytes ").substringBefore("/")
                    val start = rangePart.substringBefore("-").toIntOrNull() ?: 0
                    val existing = storedDriveBytes[id] ?: ByteArray(0)
                    val combined = ByteArray(maxOf(existing.size, start + chunkBytes.size))
                    System.arraycopy(existing, 0, combined, 0, existing.size)
                    System.arraycopy(chunkBytes, 0, combined, start, chunkBytes.size)
                    storedDriveBytes[id] = combined

                    if (combined.size >= total) {
                        val name = driveFileNames[id] ?: "$id.bin"
                        MockResponse().setResponseCode(200).setBody("""{"id":"$id","name":"$name","size":"${combined.size}"}""")
                    } else {
                        MockResponse().setResponseCode(308).addHeader("Range", "bytes=0-${combined.size - 1}")
                    }
                }

                request.method == "PATCH" && path.startsWith("/drive/v3/files/") -> {
                    val id = path.substringAfterLast("/")
                    val bodyText = request.body.readUtf8()
                    val newName = Regex(""""name"\s*:\s*"([^"]+)"""").find(bodyText)?.groupValues?.get(1) ?: "renamed"
                    driveFileNames[id] = newName
                    MockResponse().setResponseCode(200).setBody("""{"id":"$id","name":"$newName"}""")
                }

                request.method == "DELETE" && path.startsWith("/drive/v3/files/") -> {
                    val id = path.substringAfterLast("/")
                    storedDriveBytes.remove(id)
                    driveFileNames.remove(id)
                    MockResponse().setResponseCode(204)
                }

                else -> MockResponse().setResponseCode(404)
            }
        }
    }
}
