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

data class ExportSettings(
    val driveFolderUrl: String = "",
    val driveFolderId: String = "",
    val eventTitle: String = "Galeri Live Event",
    val renamePrefix: String = "EVENT_",
    val includeCameraModelInName: Boolean = true,
    /**
     * Every captured photo always stays untouched on the Nikon camera SD card AND
     * automatically saves a lightweight resized JPEG copy to Smartphone (Pictures/NikonLiveDrive)
     * using this percentage scale (10%..100%, default 40% for fast mobile editing).
     */
    val smartphoneSaveScalePercent: Int = 40,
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
