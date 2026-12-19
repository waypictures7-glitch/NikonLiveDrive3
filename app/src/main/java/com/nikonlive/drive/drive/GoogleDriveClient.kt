package com.nikonlive.drive.drive

import android.content.Context
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.gson.Gson
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Ultra-lightweight Google Drive REST API v3 multipart uploader using OkHttp3.
 * Avoids heavy google-api-client transitive dependencies and uploads directly
 * into the user's configured Google Drive folder.
 */
class GoogleDriveClient(private val context: Context) {

    private val gson = Gson()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun uploadJpegToFolder(
        file: File,
        fileName: String,
        folderId: String
    ): Result<String> {
        val account = GoogleSignIn.getLastSignedInAccount(context)?.account
            ?: return Result.failure(IllegalStateException("Belum login akun Google Drive"))

        val accessToken = try {
            GoogleAuthUtil.getToken(context, account, DRIVE_SCOPE)
        } catch (e: Exception) {
            return Result.failure(IllegalStateException("Gagal mengambil token Google: ${e.message}"))
        }

        val metadataMap = mutableMapOf<String, Any>(
            "name" to fileName,
            "mimeType" to "image/jpeg"
        )
        if (folderId.isNotBlank()) {
            metadataMap["parents"] = listOf(folderId)
        }
        val metadataJson = gson.toJson(metadataMap)

        val multipartBody = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(metadataJson.toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .addPart(file.asRequestBody("image/jpeg".toMediaType()))
            .build()

        val request = Request.Builder()
            .url("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id,name")
            .addHeader("Authorization", "Bearer $accessToken")
            .post(multipartBody)
            .build()

        return try {
            httpClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    Result.success(bodyStr)
                } else {
                    Result.failure(RuntimeException("Drive HTTP ${response.code}: $bodyStr"))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        const val DRIVE_SCOPE = "oauth2:https://www.googleapis.com/auth/drive"
    }
}
