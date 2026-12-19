package com.nikonlive.drive.model

enum class UploadStatus(val badgeText: String) {
    NEW("Baru"),
    EDITED("Edit"),
    QUEUED("Antre"),
    UPLOADING("Kirim…"),
    UPLOADED("OK"),
    FAILED("Gagal")
}

data class PhotoItem(
    val id: String,
    val localPath: String,
    val originalName: String,
    val cameraModel: String?,
    val capturedAtMillis: Long,
    var editParams: EditParams = EditParams(),
    var uploadStatus: UploadStatus = UploadStatus.NEW,
    var uploadedFileName: String? = null
)
