package com.nikonlive.drive.model

enum class WatermarkPosition(val label: String) {
    BOTTOM_RIGHT("Kanan Bawah"),
    BOTTOM_LEFT("Kiri Bawah"),
    BOTTOM_CENTER("Tengah Bawah"),
    TOP_RIGHT("Kanan Atas"),
    TOP_LEFT("Kiri Atas"),
    CENTER("Tengah")
}

enum class WatermarkType(val label: String) {
    TEXT("Teks"),
    IMAGE("Gambar (.PNG / .JPG / .SVG)")
}

data class ExportSettings(
    val driveFolderUrl: String = "",
    val driveFolderId: String = "",
    val eventTitle: String = "Galeri Live Event",
    val renamePrefix: String = "EVENT_",
    val includeCameraModelInName: Boolean = false,
    val sequenceCounter: Int = 1,
    /**
     * Every captured photo always stays untouched on the Nikon camera SD card AND
     * automatically saves a lightweight resized JPEG copy to Smartphone (Pictures/NikonLiveDrive)
     * using this percentage scale (10%..100%, default 40% for fast mobile editing).
     */
    val smartphoneSaveScalePercent: Int = 40,
    val watermarkEnabled: Boolean = false,
    val watermarkType: WatermarkType = WatermarkType.TEXT,
    val watermarkText: String = "",
    val watermarkImagePath: String = "",
    val watermarkScalePercent: Int = 22,
    val watermarkOpacity: Int = 190,
    val watermarkPosition: WatermarkPosition = WatermarkPosition.BOTTOM_RIGHT,
    val maxLongEdgePx: Int = 2048,
    val jpegQuality: Int = 85
)
