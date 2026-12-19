package com.nikonlive.drive.drive

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.gson.Gson
import com.nikonlive.drive.NikonLiveApp
import com.nikonlive.drive.R
import com.nikonlive.drive.data.SettingsRepository
import com.nikonlive.drive.editor.ImageProcessor
import com.nikonlive.drive.model.EditParams
import java.io.File

/**
 * Background worker that renders the edited photo (crop, tilt, color, watermark,
 * Lightroom-style resize/compress) and uploads it to Google Drive while the user
 * immediately continues editing the next photo.
 */
class PhotoUploadWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    private val gson = Gson()

    override suspend fun doWork(): Result {
        val photoId = inputData.getString(KEY_PHOTO_ID) ?: return Result.failure()
        val sourcePath = inputData.getString(KEY_SOURCE_PATH) ?: return Result.failure()
        val cameraModel = inputData.getString(KEY_CAMERA_MODEL)
        val editJson = inputData.getString(KEY_EDIT_PARAMS_JSON)

        val editParams = try {
            if (editJson.isNullOrBlank()) EditParams() else gson.fromJson(editJson, EditParams::class.java)
        } catch (_: Exception) {
            EditParams()
        }

        val settingsRepo = SettingsRepository(applicationContext)
        val settings = settingsRepo.load()
        val folderId = DriveLinkParser.extractFolderId(settings.driveFolderUrl)
            ?: settings.driveFolderId

        val seq = settingsRepo.nextSequenceNumber()
        val outputFileName = settings.buildOutputFilename(cameraModel, seq)

        val exportDir = File(applicationContext.cacheDir, "exports").apply { mkdirs() }
        val exportFile = File(exportDir, outputFileName)

        val rendered = ImageProcessor.renderForExport(
            sourcePath = sourcePath,
            editParams = editParams,
            exportSettings = settings,
            outputFile = exportFile
        )
        if (!rendered) {
            return Result.failure(workDataOf(KEY_ERROR to "Gagal merender foto"))
        }

        val driveClient = GoogleDriveClient(applicationContext)
        val uploadResult = driveClient.uploadJpegToFolder(
            file = exportFile,
            fileName = outputFileName,
            folderId = folderId
        )

        exportFile.delete()

        return if (uploadResult.isSuccess) {
            showCompactSuccessNotification(outputFileName)
            Result.success(
                workDataOf(
                    KEY_PHOTO_ID to photoId,
                    KEY_UPLOADED_NAME to outputFileName
                )
            )
        } else {
            val errMsg = uploadResult.exceptionOrNull()?.message ?: "Upload gagal"
            if (runAttemptCount < 3 && !errMsg.contains("Belum login")) {
                Result.retry()
            } else {
                Result.failure(workDataOf(KEY_PHOTO_ID to photoId, KEY_ERROR to errMsg))
            }
        }
    }

    private fun showCompactSuccessNotification(fileName: String) {
        if (ActivityCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val notification = NotificationCompat.Builder(applicationContext, NikonLiveApp.CHANNEL_UPLOAD_DONE)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Foto masuk ke Drive")
            .setContentText(fileName)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(applicationContext)
            .notify(fileName.hashCode(), notification)
    }

    companion object {
        const val KEY_PHOTO_ID = "photo_id"
        const val KEY_SOURCE_PATH = "source_path"
        const val KEY_CAMERA_MODEL = "camera_model"
        const val KEY_EDIT_PARAMS_JSON = "edit_params_json"
        const val KEY_UPLOADED_NAME = "uploaded_name"
        const val KEY_ERROR = "error"
    }
}
