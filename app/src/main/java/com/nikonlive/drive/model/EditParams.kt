package com.nikonlive.drive.model

data class CurvePoint(
    val x: Float, // 0..255
    val y: Float  // 0..255
)

/**
 * Full Adobe Lightroom Camera Raw (crs:*) hidden recipe applied automatically
 * when a .XMP or .DNG preset is imported and selected.
 */
data class LightroomRecipe(
    // Extended Basic
    val whites: Float = 0f,                  // -100..+100
    val blacks: Float = 0f,                  // -100..+100
    val vibrance: Float = 0f,                // -100..+100

    // Presence
    val texture: Float = 0f,                 // -100..+100
    val clarity: Float = 0f,                 // -100..+100
    val dehaze: Float = 0f,                  // -100..+100

    // Parametric Tone Curve
    val parametricHighlights: Float = 0f,    // -100..+100
    val parametricLights: Float = 0f,        // -100..+100
    val parametricDarks: Float = 0f,         // -100..+100
    val parametricShadows: Float = 0f,       // -100..+100

    // Point Tone Curves (Master RGB + per-channel R, G, B)
    val toneCurveRgb: List<CurvePoint> = emptyList(),
    val toneCurveRed: List<CurvePoint> = emptyList(),
    val toneCurveGreen: List<CurvePoint> = emptyList(),
    val toneCurveBlue: List<CurvePoint> = emptyList(),

    // Color Mixer (HSL) — 8 standard Lightroom bands:
    // [0]=Red, [1]=Orange, [2]=Yellow, [3]=Green, [4]=Aqua, [5]=Blue, [6]=Purple, [7]=Magenta
    val hslHue: List<Float> = listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
    val hslSat: List<Float> = listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
    val hslLum: List<Float> = listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),

    // Color Grading (3-Way Wheels + Global + Blending & Balance)
    val gradeShadowHue: Float = 0f,          // 0..360
    val gradeShadowSat: Float = 0f,          // 0..100
    val gradeShadowLum: Float = 0f,          // -100..+100
    val gradeMidtoneHue: Float = 0f,         // 0..360
    val gradeMidtoneSat: Float = 0f,         // 0..100
    val gradeMidtoneLum: Float = 0f,         // -100..+100
    val gradeHighlightHue: Float = 0f,       // 0..360
    val gradeHighlightSat: Float = 0f,       // 0..100
    val gradeHighlightLum: Float = 0f,       // -100..+100
    val gradeGlobalHue: Float = 0f,          // 0..360
    val gradeGlobalSat: Float = 0f,          // 0..100
    val gradeGlobalLum: Float = 0f,          // -100..+100
    val gradeBlending: Float = 50f,          // 0..100
    val gradeBalance: Float = 0f             // -100..+100
) {
    fun hasHslAdjustments(): Boolean =
        hslHue.any { it != 0f } || hslSat.any { it != 0f } || hslLum.any { it != 0f }

    fun hasColorGrading(): Boolean =
        gradeShadowSat > 0f || gradeMidtoneSat > 0f || gradeHighlightSat > 0f || gradeGlobalSat > 0f ||
            gradeShadowLum != 0f || gradeMidtoneLum != 0f || gradeHighlightLum != 0f || gradeGlobalLum != 0f

    fun hasPresence(): Boolean =
        texture != 0f || clarity != 0f || dehaze != 0f

    fun hasToneCurves(): Boolean =
        parametricHighlights != 0f || parametricLights != 0f ||
            parametricDarks != 0f || parametricShadows != 0f ||
            toneCurveRgb.size >= 2 || toneCurveRed.size >= 2 ||
            toneCurveGreen.size >= 2 || toneCurveBlue.size >= 2

    fun isActive(): Boolean =
        whites != 0f || blacks != 0f || vibrance != 0f ||
            hasPresence() || hasToneCurves() || hasHslAdjustments() || hasColorGrading()
}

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
    val aspectRatioLabel: String = "Bebas",
    val lrRecipe: LightroomRecipe? = null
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
            cropBottom == 1f &&
            (lrRecipe == null || !lrRecipe.isActive())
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
            faceBrighten = faceBrighten,
            lrRecipe = lrRecipe
        )
    }

    fun needsPixelPipeline(): Boolean =
        faceBrighten > 0.5f || (lrRecipe != null && lrRecipe.isActive())
}

data class EditPreset(
    val id: String,
    val name: String,
    val params: EditParams,
    val isBuiltIn: Boolean = false
)
