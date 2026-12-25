package com.nikonlive.drive.model

enum class WatermarkType(val label: String) {
    TEXT("Teks"),
    IMAGE("Gambar (PNG / JPG / SVG)")
}

enum class WatermarkPosition(val label: String) {
    BOTTOM_RIGHT("Kanan Bawah"),
    BOTTOM_LEFT("Kiri Bawah"),
    BOTTOM_CENTER("Tengah Bawah"),
    TOP_RIGHT("Kanan Atas"),
    TOP_LEFT("Kiri Atas"),
    CENTER("Tengah")
}

/**
 * DigiCamControl-style storage target for photos shot on connected Nikon camera:
 * - CAMERA_ONLY: Keeps photo on camera SD card only (app uses temporary preview cache, not saved to HP Gallery).
 * - SMARTPHONE_ONLY: Downloads & saves photo to HP Gallery (Pictures/NikonLiveDrive), then removes copy from camera SD card if supported.
 * - BOTH: Keeps photo on camera SD card AND saves copy to HP Gallery.
 */
enum class StorageSourceMode(val label: String) {
    CAMERA_ONLY("Kamera Only (Simpan di SD Kamera saja)"),
    SMARTPHONE_ONLY("Smartphone Only (Pindah ke HP saja)"),
    BOTH("Keduanya (SD Kamera + Simpan ke HP)")
}

data class ExportSettings(
    val driveFolderUrl: String = "",
    val driveFolderId: String = "",
    val eventTitle: String = "Galeri Live Event",
    val renamePrefix: String = "EVENT_",
    val includeCameraModelInName: Boolean = true,
    val storageSourceMode: StorageSourceMode = StorageSourceMode.BOTH,
    val smartphoneSaveScalePercent: Int = 100, // 10..100 (% size saved to Smartphone Pictures)
    val watermarkEnabled: Boolean = true,
    val watermarkType: WatermarkType = WatermarkType.TEXT,
    val watermarkText: String = "© NikonLive",
    val watermarkImagePath: String = "",
    val watermarkScalePercent: Int = 20,       // 0..100 (% of photo width)
    val watermarkOpacity: Int = 190,           // 25..255 (10%..100%)
    val watermarkPosition: WatermarkPosition = WatermarkPosition.BOTTOM_RIGHT,
    val maxLongEdgePx: Int = 2048,             // 0 = original, 2560, 2048, 1600
    val jpegQuality: Int = 85,                 // 50..100
    val sequenceCounter: Int = 1
) {
    fun buildOutputFilename(cameraModel: String?, sequenceNumber: Int): String {
        val cleanPrefix = renamePrefix.trim().ifEmpty { "PHOTO_" }
            .replace(Regex("[^A-Za-z0-9_-]"), "_")
        val seq = sequenceNumber.toString().padStart(4, '0')
        val camPart = if (includeCameraModelInName && !cameraModel.isNullOrBlank()) {
            val cleanCam = cameraModel
                .replace("Nikon", "", ignoreCase = true)
                .trim()
                .replace(Regex("[^A-Za-z0-9]+"), "")
            if (cleanCam.isNotEmpty()) "${cleanCam}_" else ""
        } else {
            ""
        }
        return "${cleanPrefix}${camPart}${seq}.jpg"
    }
}
