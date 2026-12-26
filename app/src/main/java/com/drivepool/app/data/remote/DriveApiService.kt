package com.drivepool.app.data.remote

import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming
import retrofit2.http.Url

interface DriveApiService {

    @GET("drive/v3/about")
    suspend fun getAbout(
        @Header("Authorization") bearerToken: String,
        @Query("fields") fields: String = "storageQuota,user"
    ): Response<DriveAboutResponse>

    @GET("drive/v3/files")
    suspend fun listFiles(
        @Header("Authorization") bearerToken: String,
        @Query("q") query: String,
        @Query("fields") fields: String = "nextPageToken,files(id,name,mimeType,size,sha256Checksum,modifiedTime,parents)",
        @Query("spaces") spaces: String = "drive",
        @Query("pageSize") pageSize: Int = 100,
        @Query("pageToken") pageToken: String? = null
    ): Response<DriveFileListResponse>

    @GET("drive/v3/files/{fileId}")
    suspend fun getFileMetadata(
        @Header("Authorization") bearerToken: String,
        @Path("fileId") fileId: String,
        @Query("fields") fields: String = "id,name,mimeType,trashed"
    ): Response<DriveFileDto>

    @POST("drive/v3/files")
    suspend fun createMetadataOnly(
        @Header("Authorization") bearerToken: String,
        @Body body: DriveCreateMetadataRequest,
        @Query("fields") fields: String = "id,name,mimeType,size"
    ): Response<DriveFileDto>

    @POST("https://www.googleapis.com/upload/drive/v3/files")
    suspend fun startResumableUpload(
        @Header("Authorization") bearerToken: String,
        @Header("X-Upload-Content-Type") contentType: String,
        @Header("X-Upload-Content-Length") contentLength: Long,
        @Body metadata: DriveCreateMetadataRequest,
        @Query("uploadType") uploadType: String = "resumable",
        @Query("fields") fields: String = "id,name,mimeType,size"
    ): Response<ResponseBody>

    @PUT
    suspend fun uploadToResumableSession(
        @Url sessionUri: String,
        @Header("Content-Range") contentRange: String,
        @Body fileBody: RequestBody
    ): Response<DriveFileDto>

    @PUT
    suspend fun queryResumableStatus(
        @Url sessionUri: String,
        @Header("Content-Range") contentRange: String,
        @Body emptyBody: RequestBody
    ): Response<DriveFileDto>

    @PATCH("drive/v3/files/{fileId}")
    suspend fun renameFile(
        @Header("Authorization") bearerToken: String,
        @Path("fileId") fileId: String,
        @Body body: DriveRenameRequest,
        @Query("fields") fields: String = "id,name"
    ): Response<DriveFileDto>

    @Streaming
    @GET("drive/v3/files/{fileId}")
    suspend fun downloadFile(
        @Header("Authorization") bearerToken: String,
        @Path("fileId") fileId: String,
        @Query("alt") alt: String = "media"
    ): Response<ResponseBody>

    @DELETE("drive/v3/files/{fileId}")
    suspend fun deleteFile(
        @Header("Authorization") bearerToken: String,
        @Path("fileId") fileId: String
    ): Response<ResponseBody>
}
