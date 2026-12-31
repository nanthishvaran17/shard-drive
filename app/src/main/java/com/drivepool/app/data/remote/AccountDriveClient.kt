package com.drivepool.app.data.remote

import com.drivepool.app.data.auth.GoogleOAuthManager
import com.drivepool.app.domain.model.PoolError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import okio.BufferedSink
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

/**
 * Wraps Drive API v3 calls with per-account token refreshing, slice-based resumable uploads,
 * and clear error mapping (offline, signed-out/expired token, quota full, rate limit).
 */
class AccountDriveClient(
    private val oauthManager: GoogleOAuthManager,
    baseUrl: String = "https://www.googleapis.com/",
    private val tokenProvider: (suspend (String) -> String?)? = null
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .addInterceptor(
            HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.BASIC
            }
        )
        .build()

    private val api: DriveApiService = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(okHttp)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaTypeOrNull()!!))
        .build()
        .create(DriveApiService::class.java)

    data class QuotaSnapshot(
        val email: String?,
        val displayName: String?,
        val totalBytes: Long,
        val usedBytes: Long,
        val freeBytes: Long
    )

    suspend fun fetchQuota(accountId: String, accountEmail: String): QuotaSnapshot =
        executeAuthenticated(accountId, accountEmail) { bearer ->
            val response = api.getAbout(bearer)
            val body = unwrapOrThrow(response, accountId, accountEmail)
            val quota = body.storageQuota
                ?: throw PoolError.DriveApiError(200, "Missing storageQuota in Drive response.")
            val limit = quota.limit?.toLongOrNull() ?: DEFAULT_FREE_QUOTA_BYTES
            val usage = quota.usage?.toLongOrNull() ?: 0L
            val free = (limit - usage).coerceAtLeast(0L)
            QuotaSnapshot(
                email = body.user?.emailAddress,
                displayName = body.user?.displayName,
                totalBytes = limit,
                usedBytes = usage,
                freeBytes = free
            )
        }

    /**
     * Ensures a visible `DrivePool` folder exists in the account's Google Drive root so that
     * uploaded files remain organized and directly readable if the user uninstalls the app.
     */
    suspend fun ensureDrivePoolFolder(
        accountId: String,
        accountEmail: String,
        existingFolderId: String?
    ): String = executeAuthenticated(accountId, accountEmail) { bearer ->
        if (!existingFolderId.isNullOrBlank()) {
            val checkResp = api.getFileMetadata(bearer, existingFolderId)
            if (checkResp.isSuccessful && checkResp.body()?.trashed != true) {
                return@executeAuthenticated existingFolderId
            }
            if (checkResp.code() == 401) {
                throw PoolError.AccountSignedOut(accountId, accountEmail)
            }
        }
        val query =
            "name = '$DRIVE_POOL_FOLDER_NAME' and mimeType = '$FOLDER_MIME_TYPE' and trashed = false"
        val search = unwrapOrThrow(api.listFiles(bearer, query), accountId, accountEmail)
        val found = search.files.firstOrNull()
        if (found != null) {
            return@executeAuthenticated found.id
        }
        val created = unwrapOrThrow(
            api.createMetadataOnly(
                bearer,
                DriveCreateMetadataRequest(
                    name = DRIVE_POOL_FOLDER_NAME,
                    mimeType = FOLDER_MIME_TYPE
                )
            ),
            accountId,
            accountEmail
        )
        created.id
    }

    /**
     * Lists all non-trashed files visible to the app in this account's Google Drive
     * (all files inside `DrivePool/` and any files opened/created via `drive.file` scope).
     */
    suspend fun listAllVisibleFiles(
        accountId: String,
        accountEmail: String
    ): List<DriveFileDto> = executeAuthenticated(accountId, accountEmail) { bearer ->
        val collected = mutableListOf<DriveFileDto>()
        var pageToken: String? = null
        val query = "trashed = false and mimeType != '$FOLDER_MIME_TYPE'"
        do {
            val resp = unwrapOrThrow(
                api.listFiles(
                    bearerToken = bearer,
                    query = query,
                    pageSize = 100,
                    pageToken = pageToken
                ),
                accountId,
                accountEmail
            )
            collected += resp.files
            pageToken = resp.nextPageToken
        } while (!pageToken.isNullOrBlank())
        collected
    }

    suspend fun uploadFile(
        accountId: String,
        accountEmail: String,
        parentDriveFolderId: String,
        localFile: File,
        remoteFileName: String,
        mimeType: String,
        existingSessionUri: String? = null,
        onSessionCreated: suspend (String) -> Unit = {},
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): DriveFileDto = uploadByteRangeResumable(
        accountId = accountId,
        accountEmail = accountEmail,
        parentDriveFolderId = parentDriveFolderId,
        localFile = localFile,
        fileOffset = 0L,
        byteLength = localFile.length(),
        remoteFileName = remoteFileName,
        mimeType = mimeType,
        existingSessionUri = existingSessionUri,
        onSessionCreated = onSessionCreated,
        onProgress = onProgress
    )

    /**
     * Uploads a byte range `[fileOffset, fileOffset + byteLength)` from [localFile] using Google Drive's
     * resumable upload protocol in 2 MB slices. If [existingSessionUri] is supplied, queries Drive
     * for the upload status (308 Resume Incomplete) and resumes from the last committed byte.
     */
    suspend fun uploadByteRangeResumable(
        accountId: String,
        accountEmail: String,
        parentDriveFolderId: String,
        localFile: File,
        fileOffset: Long,
        byteLength: Long,
        remoteFileName: String,
        mimeType: String,
        existingSessionUri: String? = null,
        onSessionCreated: suspend (String) -> Unit = {},
        onProgress: suspend (bytesUploadedInChunk: Long, totalChunkBytes: Long) -> Unit = { _, _ -> }
    ): DriveFileDto = withContext(Dispatchers.IO) {
        executeAuthenticated(accountId, accountEmail) { bearer ->
            var sessionUri = existingSessionUri
            var uploadedInChunk = 0L

            // Probe existing resumable session if resuming after interruption
            if (!sessionUri.isNullOrBlank() && byteLength > 0L) {
                val probeResp = api.queryResumableStatus(
                    sessionUri = sessionUri,
                    contentRange = "bytes */$byteLength",
                    emptyBody = ByteArray(0).toRequestBody(null)
                )
                when {
                    probeResp.isSuccessful -> {
                        onProgress(byteLength, byteLength)
                        return@executeAuthenticated probeResp.body()
                            ?: throw PoolError.DriveApiError(probeResp.code(), "Empty Drive response.")
                    }
                    probeResp.code() == 308 -> {
                        val rangeHeader = probeResp.headers()["Range"]
                        uploadedInChunk = parseCommittedBytes(rangeHeader)
                        onProgress(uploadedInChunk, byteLength)
                    }
                    probeResp.code() == 404 || probeResp.code() == 410 -> {
                        // Resumable session expired; start a new one
                        sessionUri = null
                    }
                    else -> throw mapHttpError(probeResp, accountId, accountEmail, byteLength)
                }
            }

            if (byteLength == 0L) {
                val created = unwrapOrThrow(
                    api.createMetadataOnly(
                        bearer,
                        DriveCreateMetadataRequest(
                            name = remoteFileName,
                            mimeType = mimeType,
                            parents = listOf(parentDriveFolderId)
                        )
                    ),
                    accountId,
                    accountEmail,
                    byteLength
                )
                onProgress(0L, 0L)
                return@executeAuthenticated created
            }

            if (sessionUri.isNullOrBlank()) {
                val startResp = api.startResumableUpload(
                    bearerToken = bearer,
                    contentType = mimeType,
                    contentLength = byteLength,
                    metadata = DriveCreateMetadataRequest(
                        name = remoteFileName,
                        mimeType = mimeType,
                        parents = listOf(parentDriveFolderId)
                    )
                )
                if (!startResp.isSuccessful) {
                    throw mapHttpError(startResp, accountId, accountEmail, byteLength)
                }
                sessionUri = startResp.headers()["Location"]
                    ?: throw PoolError.DriveApiError(startResp.code(), "Missing resumable upload Location header.")
                onSessionCreated(sessionUri)
            }

            // Upload in 2 MB slices (multiple of 256 KB as required by Google Drive resumable API)
            while (uploadedInChunk < byteLength) {
                val sliceLength = minOf(RESUMABLE_SLICE_BYTES, byteLength - uploadedInChunk)
                val sliceStartInFile = fileOffset + uploadedInChunk
                val rangeEnd = uploadedInChunk + sliceLength - 1

                val sliceBody = object : RequestBody() {
                    override fun contentType() = mimeType.toMediaTypeOrNull()
                    override fun contentLength() = sliceLength
                    override fun writeTo(sink: BufferedSink) {
                        RandomAccessFile(localFile, "r").use { raf ->
                            raf.seek(sliceStartInFile)
                            val buffer = ByteArray(UPLOAD_BUFFER_BYTES.toInt())
                            var remaining = sliceLength
                            while (remaining > 0L) {
                                val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                                val read = raf.read(buffer, 0, toRead)
                                if (read <= 0) break
                                sink.write(buffer, 0, read)
                                remaining -= read
                            }
                        }
                    }
                }

                val resp = api.uploadToResumableSession(
                    sessionUri = sessionUri,
                    contentRange = "bytes $uploadedInChunk-$rangeEnd/$byteLength",
                    fileBody = sliceBody
                )

                when {
                    resp.isSuccessful -> {
                        onProgress(byteLength, byteLength)
                        return@executeAuthenticated resp.body()
                            ?: throw PoolError.DriveApiError(resp.code(), "Empty response body from Drive API.")
                    }
                    resp.code() == 308 -> {
                        val committed = parseCommittedBytes(resp.headers()["Range"])
                        uploadedInChunk = if (committed > uploadedInChunk) committed else (uploadedInChunk + sliceLength)
                        onProgress(uploadedInChunk, byteLength)
                    }
                    else -> throw mapHttpError(resp, accountId, accountEmail, byteLength)
                }
            }

            throw PoolError.DriveApiError(500, "Resumable upload ended without completion response.")
        }
    }

    suspend fun uploadSmallTextFile(
        accountId: String,
        accountEmail: String,
        parentDriveFolderId: String,
        remoteFileName: String,
        mimeType: String,
        content: String
    ): DriveFileDto = withContext(Dispatchers.IO) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        executeAuthenticated(accountId, accountEmail) { bearer ->
            val startResp = api.startResumableUpload(
                bearerToken = bearer,
                contentType = mimeType,
                contentLength = bytes.size.toLong(),
                metadata = DriveCreateMetadataRequest(
                    name = remoteFileName,
                    mimeType = mimeType,
                    parents = listOf(parentDriveFolderId)
                )
            )
            if (!startResp.isSuccessful) {
                throw mapHttpError(startResp, accountId, accountEmail, bytes.size.toLong())
            }
            val sessionUri = startResp.headers()["Location"]
                ?: throw PoolError.DriveApiError(startResp.code(), "Missing resumable upload Location header.")
            val body = bytes.toRequestBody(mimeType.toMediaTypeOrNull())
            val resp = api.uploadToResumableSession(
                sessionUri = sessionUri,
                contentRange = "bytes 0-${bytes.size - 1}/${bytes.size}",
                fileBody = body
            )
            unwrapOrThrow(resp, accountId, accountEmail, bytes.size.toLong())
        }
    }

    suspend fun renameFile(
        accountId: String,
        accountEmail: String,
        driveFileId: String,
        newName: String
    ) {
        executeAuthenticated(accountId, accountEmail) { bearer ->
            val resp = api.renameFile(bearer, driveFileId, DriveRenameRequest(newName))
            unwrapOrThrow(resp, accountId, accountEmail)
        }
    }

    suspend fun downloadFile(
        accountId: String,
        accountEmail: String,
        driveFileId: String,
        outputStream: OutputStream,
        onProgress: suspend (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ) = withContext(Dispatchers.IO) {
        executeAuthenticated(accountId, accountEmail) { bearer ->
            val resp = api.downloadFile(bearer, driveFileId)
            val body = unwrapOrThrow(resp, accountId, accountEmail)
            val total = body.contentLength()
            body.byteStream().use { input ->
                val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                var copied = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count == -1) break
                    outputStream.write(buffer, 0, count)
                    copied += count
                    onProgress(copied, total)
                }
                outputStream.flush()
            }
        }
    }

    /**
     * Deletes a file from Google Drive. Callers MUST obtain explicit user confirmation first.
     */
    suspend fun deleteFileConfirmed(
        accountId: String,
        accountEmail: String,
        driveFileId: String
    ) {
        executeAuthenticated(accountId, accountEmail) { bearer ->
            val resp = api.deleteFile(bearer, driveFileId)
            if (resp.code() == 404) return@executeAuthenticated // Already absent on Drive
            if (!resp.isSuccessful) {
                throw mapHttpError(resp, accountId, accountEmail)
            }
        }
    }

    private suspend fun <T> executeAuthenticated(
        accountId: String,
        accountEmail: String,
        block: suspend (bearerToken: String) -> T
    ): T {
        val token = tokenProvider?.invoke(accountId) ?: oauthManager.refreshAccessToken(accountId)
            ?: throw PoolError.AccountSignedOut(accountId, accountEmail)
        return try {
            block("Bearer $token")
        } catch (e: PoolError) {
            throw e
        } catch (e: IOException) {
            throw PoolError.Offline(accountEmail)
        }
    }

    private fun <T> unwrapOrThrow(
        response: Response<T>,
        accountId: String,
        accountEmail: String,
        requestedBytes: Long = 0L
    ): T {
        if (response.isSuccessful) {
            return response.body()
                ?: throw PoolError.DriveApiError(response.code(), "Empty response body from Drive API.")
        }
        throw mapHttpError(response, accountId, accountEmail, requestedBytes)
    }

    private fun mapHttpError(
        response: Response<*>,
        accountId: String,
        accountEmail: String,
        requestedBytes: Long = 0L
    ): PoolError {
        val code = response.code()
        val errorBody = response.errorBody()?.string().orEmpty()
        return when {
            code == 401 -> PoolError.AccountSignedOut(accountId, accountEmail)
            code == 403 && errorBody.contains("storageQuotaExceeded", ignoreCase = true) ->
                PoolError.PoolFull(fileSize = requestedBytes, maxAccountFreeBytes = 0L)
            code == 429 || code in 500..599 ||
                errorBody.contains("rateLimitExceeded", ignoreCase = true) ||
                errorBody.contains("userRateLimitExceeded", ignoreCase = true) ->
                PoolError.TransientRateLimit(errorBody.ifBlank { response.message() })
            else -> PoolError.DriveApiError(code, errorBody.ifBlank { response.message() })
        }
    }

    private fun parseCommittedBytes(rangeHeader: String?): Long {
        if (rangeHeader.isNullOrBlank()) return 0L
        // Format: "bytes=0-1048575"
        val endPart = rangeHeader.substringAfter("-", "").trim()
        val lastByte = endPart.toLongOrNull() ?: return 0L
        return (lastByte + 1L).coerceAtLeast(0L)
    }

    companion object {
        private const val DRIVE_POOL_FOLDER_NAME = "DrivePool"
        private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
        private const val DEFAULT_FREE_QUOTA_BYTES = 15L * 1024L * 1024L * 1024L
        private const val RESUMABLE_SLICE_BYTES = 2L * 1024L * 1024L // 2 MB (multiple of 256 KB)
        private const val UPLOAD_BUFFER_BYTES = 64L * 1024L
        private const val DOWNLOAD_BUFFER_BYTES = 64 * 1024
    }
}
