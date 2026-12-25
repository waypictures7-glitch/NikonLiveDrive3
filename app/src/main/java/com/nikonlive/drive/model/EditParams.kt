package com.nikonlive.drive.model

data class EditParams(
    val exposure: Float = 0f,        // -2.0f .. +2.0f
    val contrast: Float = 0f,        // -100f .. +100f
    val highlights: Float = 0f,      // -100f .. +100f
    val shadows: Float = 0f,         // -100f .. +100f
    val saturation: Float = 0f,      // -100f .. +100f
    val temperature: Float = 0f,     // -100f .. +100f
    val tint: Float = 0f,            // -100f .. +100f
    val faceBrighten: Float = 0f,    // 0f .. 100f (Cerahkan Wajah)
    val tiltDegrees: Float = 0f,     // -45f .. +45f
    val rotate90Steps: Int = 0,      // 0, 1, 2, 3 (x90 deg)
    val cropLeft: Float = 0f,        // normalized 0..1
    val cropTop: Float = 0f,         // normalized 0..1
    val cropRight: Float = 1f,       // normalized 0..1
    val cropBottom: Float = 1f,      // normalized 0..1
    val aspectRatioLabel: String = "Bebas"
) {
    fun isDefault(): Boolean {
        return exposure == 0f &&
            contrast == 0f &&
            highlights == 0f &&
            shadows == 0f &&
            saturation == 0f &&
            temperature == 0f &&
            tint == 0f &&
            faceBrighten == 0f &&
            tiltDegrees == 0f &&
            rotate90Steps == 0 &&
            cropLeft == 0f &&
            cropTop == 0f &&
            cropRight == 1f &&
            cropBottom == 1f
    }

    fun copyColorOnlyTo(target: EditParams): EditParams {
        return target.copy(
            exposure = exposure,
            contrast = contrast,
            highlights = highlights,
            shadows = shadows,
            saturation = saturation,
            temperature = temperature,
            tint = tint,
            faceBrighten = faceBrighten
        )
    }
}

data class EditPreset(
    val id: String,
    val name: String,
    val params: EditParams,
    val isBuiltIn: Boolean = false
)
