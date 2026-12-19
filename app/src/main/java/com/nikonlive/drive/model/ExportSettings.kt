package com.nikonlive.drive.model

enum class WatermarkPosition(val label: String) {
    BOTTOM_RIGHT("Kanan Bawah"),
    BOTTOM_LEFT("Kiri Bawah"),
    BOTTOM_CENTER("Tengah Bawah"),
    TOP_RIGHT("Kanan Atas"),
    TOP_LEFT("Kiri Atas")
}

data class ExportSettings(
    val driveFolderUrl: String = "",
    val driveFolderId: String = "",
    val eventTitle: String = "Galeri Live Event",
    val renamePrefix: String = "EVENT_",
    val includeCameraModelInName: Boolean = true,
    val watermarkEnabled: Boolean = true,
    val watermarkText: String = "© NikonLive",
    val watermarkOpacity: Int = 180, // 0..255
    val watermarkPosition: WatermarkPosition = WatermarkPosition.BOTTOM_RIGHT,
    val maxLongEdgePx: Int = 2048, // 0 = original, 2560, 2048, 1600
    val jpegQuality: Int = 85,     // 50..100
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
