package com.nikonlive.drive.model

data class CurvePoint(
    val x: Float = 0f,
    val y: Float = 0f
)

/**
 * Full Adobe Lightroom Camera Raw (crs:*) hidden recipe applied automatically
 * when a .XMP or .DNG preset is imported and selected.
 * All list fields are nullable for 100% Gson safety when loading presets saved by earlier versions.
 */
data class LightroomRecipe(
    val whites: Float = 0f,
    val blacks: Float = 0f,
    val vibrance: Float = 0f,

    val texture: Float = 0f,
    val clarity: Float = 0f,
    val dehaze: Float = 0f,

    val parametricHighlights: Float = 0f,
    val parametricLights: Float = 0f,
    val parametricDarks: Float = 0f,
    val parametricShadows: Float = 0f,

    val toneCurveRgb: List<CurvePoint>? = emptyList(),
    val toneCurveRed: List<CurvePoint>? = emptyList(),
    val toneCurveGreen: List<CurvePoint>? = emptyList(),
    val toneCurveBlue: List<CurvePoint>? = emptyList(),

    val hslHue: List<Float>? = listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
    val hslSat: List<Float>? = listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
    val hslLum: List<Float>? = listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),

    val gradeShadowHue: Float = 0f,
    val gradeShadowSat: Float = 0f,
    val gradeShadowLum: Float = 0f,
    val gradeMidtoneHue: Float = 0f,
    val gradeMidtoneSat: Float = 0f,
    val gradeMidtoneLum: Float = 0f,
    val gradeHighlightHue: Float = 0f,
    val gradeHighlightSat: Float = 0f,
    val gradeHighlightLum: Float = 0f,
    val gradeGlobalHue: Float = 0f,
    val gradeGlobalSat: Float = 0f,
    val gradeGlobalLum: Float = 0f,
    val gradeBlending: Float = 50f,
    val gradeBalance: Float = 0f
) {
    fun safeToneCurveRgb(): List<CurvePoint> = toneCurveRgb ?: emptyList()
    fun safeToneCurveRed(): List<CurvePoint> = toneCurveRed ?: emptyList()
    fun safeToneCurveGreen(): List<CurvePoint> = toneCurveGreen ?: emptyList()
    fun safeToneCurveBlue(): List<CurvePoint> = toneCurveBlue ?: emptyList()
    fun safeHslHue(): List<Float> = hslHue ?: emptyList()
    fun safeHslSat(): List<Float> = hslSat ?: emptyList()
    fun safeHslLum(): List<Float> = hslLum ?: emptyList()

    fun hasHslAdjustments(): Boolean =
        safeHslHue().any { it != 0f } || safeHslSat().any { it != 0f } || safeHslLum().any { it != 0f }

    fun hasColorGrading(): Boolean =
        gradeShadowSat > 0f || gradeMidtoneSat > 0f || gradeHighlightSat > 0f || gradeGlobalSat > 0f ||
            gradeShadowLum != 0f || gradeMidtoneLum != 0f || gradeHighlightLum != 0f || gradeGlobalLum != 0f

    fun hasPresence(): Boolean =
        texture != 0f || clarity != 0f || dehaze != 0f

    fun hasToneCurves(): Boolean =
        parametricHighlights != 0f || parametricLights != 0f ||
            parametricDarks != 0f || parametricShadows != 0f ||
            safeToneCurveRgb().size >= 2 || safeToneCurveRed().size >= 2 ||
            safeToneCurveGreen().size >= 2 || safeToneCurveBlue().size >= 2

    fun isActive(): Boolean =
        whites != 0f || blacks != 0f || vibrance != 0f ||
            hasPresence() || hasToneCurves() || hasHslAdjustments() || hasColorGrading()
}

data class EditParams(
    val exposure: Float = 0f,
    val contrast: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val saturation: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val faceBrighten: Float = 0f,
    val tiltDegrees: Float = 0f,
    val rotate90Steps: Int = 0,
    val cropLeft: Float = 0f,
    val cropTop: Float = 0f,
    val cropRight: Float = 1f,
    val cropBottom: Float = 1f,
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
