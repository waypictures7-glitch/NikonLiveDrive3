package com.nikonlive.drive.data

import com.nikonlive.drive.model.CurvePoint
import com.nikonlive.drive.model.EditParams
import com.nikonlive.drive.model.LightroomRecipe
import java.io.InputStream
import kotlin.math.roundToInt

/**
 * Full Adobe Lightroom Camera Raw (crs:*) parser for .XMP and binary .DNG preset files.
 * Extracts:
 * - Basic (Exposure, Contrast, Highlights, Shadows, Whites, Blacks, Temp, Tint, Vibrance, Saturation)
 * - Presence (Texture, Clarity2012, Dehaze)
 * - Tone Curve (Parametric Highlights/Lights/Darks/Shadows + Point Curves RGB, Red, Green, Blue)
 * - Color Mixer / HSL (Hue, Saturation, Luminance across all 8 Lightroom color bands)
 * - Color Grading (Shadow/Midtone/Highlight/Global Hue/Sat/Lum + Blending & Balance + Legacy Split Toning)
 */
object LightroomPresetParser {

    private const val MAX_SCAN_BYTES = 16 * 1024 * 1024

    private val hslColorNames = listOf(
        "Red", "Orange", "Yellow", "Green", "Aqua", "Blue", "Purple", "Magenta"
    )

    fun parseFromStream(input: InputStream): EditParams? {
        val xmpBlock = extractXmpPacket(input) ?: return null
        return parseXmpString(xmpBlock)
    }

    fun extractXmpPacket(input: InputStream): String? {
        val buffer = ByteArray(64 * 1024)
        val sb = StringBuilder()
        var totalRead = 0
        var insideXmp = false

        while (totalRead < MAX_SCAN_BYTES) {
            val n = input.read(buffer)
            if (n <= 0) break
            totalRead += n
            val chunk = String(buffer, 0, n, Charsets.ISO_8859_1)

            if (!insideXmp) {
                val startIdx = chunk.indexOf("<x:xmpmeta")
                val rdfIdx = chunk.indexOf("<rdf:RDF")
                val found = when {
                    startIdx >= 0 -> startIdx
                    rdfIdx >= 0 -> rdfIdx
                    else -> -1
                }
                if (found >= 0) {
                    insideXmp = true
                    sb.append(chunk.substring(found))
                }
            } else {
                sb.append(chunk)
            }

            if (insideXmp) {
                val endXmp = sb.indexOf("</x:xmpmeta>")
                if (endXmp >= 0) {
                    return sb.substring(0, endXmp + "</x:xmpmeta>".length)
                }
                val endRdf = sb.indexOf("</rdf:RDF>")
                if (endRdf >= 0 && !sb.contains("<x:xmpmeta")) {
                    return sb.substring(0, endRdf + "</rdf:RDF>".length)
                }
                if (sb.length > 512 * 1024) break
            }
        }
        return if (sb.contains("crs:")) sb.toString() else null
    }

    fun parseXmpString(xmp: String): EditParams {
        // 1. Basic Panel
        val exposure = readAttrOrTag(xmp, "Exposure2012")
            ?: readAttrOrTag(xmp, "Exposure") ?: 0f
        val contrast = readAttrOrTag(xmp, "Contrast2012")
            ?: readAttrOrTag(xmp, "Contrast") ?: 0f
        val highlights = readAttrOrTag(xmp, "Highlights2012") ?: 0f
        val shadows = readAttrOrTag(xmp, "Shadows2012") ?: 0f
        val whites = readAttrOrTag(xmp, "Whites2012") ?: 0f
        val blacks = readAttrOrTag(xmp, "Blacks2012") ?: 0f
        val saturation = readAttrOrTag(xmp, "Saturation") ?: 0f
        val vibrance = readAttrOrTag(xmp, "Vibrance") ?: 0f

        val incTemp = readAttrOrTag(xmp, "IncrementalTemperature")
        val absTemp = readAttrOrTag(xmp, "Temperature")
        val mappedTemp = when {
            incTemp != null -> incTemp.coerceIn(-100f, 100f)
            absTemp != null && absTemp > 1000f -> ((absTemp - 5500f) / 45f).coerceIn(-100f, 100f)
            absTemp != null -> absTemp.coerceIn(-100f, 100f)
            else -> 0f
        }

        val incTint = readAttrOrTag(xmp, "IncrementalTint")
        val absTint = readAttrOrTag(xmp, "Tint")
        val mappedTint = (incTint ?: absTint ?: 0f).coerceIn(-100f, 100f)

        // 2. Presence
        val texture = (readAttrOrTag(xmp, "Texture") ?: 0f).coerceIn(-100f, 100f)
        val clarity = (readAttrOrTag(xmp, "Clarity2012") ?: readAttrOrTag(xmp, "Clarity") ?: 0f).coerceIn(-100f, 100f)
        val dehaze = (readAttrOrTag(xmp, "Dehaze") ?: 0f).coerceIn(-100f, 100f)

        // 3. Tone Curve (Parametric + Point Curves)
        val paramHighlights = (readAttrOrTag(xmp, "ParametricHighlights") ?: 0f).coerceIn(-100f, 100f)
        val paramLights = (readAttrOrTag(xmp, "ParametricLights") ?: 0f).coerceIn(-100f, 100f)
        val paramDarks = (readAttrOrTag(xmp, "ParametricDarks") ?: 0f).coerceIn(-100f, 100f)
        val paramShadows = (readAttrOrTag(xmp, "ParametricShadows") ?: 0f).coerceIn(-100f, 100f)

        val curveRgb = readCurvePoints(xmp, "ToneCurvePV2012")
            .ifEmpty { readCurvePoints(xmp, "ToneCurve") }
        val curveRed = readCurvePoints(xmp, "ToneCurvePV2012Red")
        val curveGreen = readCurvePoints(xmp, "ToneCurvePV2012Green")
        val curveBlue = readCurvePoints(xmp, "ToneCurvePV2012Blue")

        // 4. Color Mixer (HSL — 8 color bands)
        val hslHue = hslColorNames.map { (readAttrOrTag(xmp, "HueAdjustment$it") ?: 0f).coerceIn(-100f, 100f) }
        val hslSat = hslColorNames.map { (readAttrOrTag(xmp, "SaturationAdjustment$it") ?: 0f).coerceIn(-100f, 100f) }
        val hslLum = hslColorNames.map { (readAttrOrTag(xmp, "LuminanceAdjustment$it") ?: 0f).coerceIn(-100f, 100f) }

        // 5. Color Grading (with legacy SplitToning fallback)
        val shadowHue = (readAttrOrTag(xmp, "ColorGradeShadowHue")
            ?: readAttrOrTag(xmp, "SplitToningShadowHue") ?: 0f).coerceIn(0f, 360f)
        val shadowSat = (readAttrOrTag(xmp, "ColorGradeShadowSat")
            ?: readAttrOrTag(xmp, "SplitToningShadowSaturation") ?: 0f).coerceIn(0f, 100f)
        val shadowLum = (readAttrOrTag(xmp, "ColorGradeShadowLum") ?: 0f).coerceIn(-100f, 100f)

        val midHue = (readAttrOrTag(xmp, "ColorGradeMidtoneHue") ?: 0f).coerceIn(0f, 360f)
        val midSat = (readAttrOrTag(xmp, "ColorGradeMidtoneSat") ?: 0f).coerceIn(0f, 100f)
        val midLum = (readAttrOrTag(xmp, "ColorGradeMidtoneLum") ?: 0f).coerceIn(-100f, 100f)

        val highHue = (readAttrOrTag(xmp, "ColorGradeHighlightHue")
            ?: readAttrOrTag(xmp, "SplitToningHighlightHue") ?: 0f).coerceIn(0f, 360f)
        val highSat = (readAttrOrTag(xmp, "ColorGradeHighlightSat")
            ?: readAttrOrTag(xmp, "SplitToningHighlightSaturation") ?: 0f).coerceIn(0f, 100f)
        val highLum = (readAttrOrTag(xmp, "ColorGradeHighlightLum") ?: 0f).coerceIn(-100f, 100f)

        val globalHue = (readAttrOrTag(xmp, "ColorGradeGlobalHue") ?: 0f).coerceIn(0f, 360f)
        val globalSat = (readAttrOrTag(xmp, "ColorGradeGlobalSat") ?: 0f).coerceIn(0f, 100f)
        val globalLum = (readAttrOrTag(xmp, "ColorGradeGlobalLum") ?: 0f).coerceIn(-100f, 100f)

        val blending = (readAttrOrTag(xmp, "ColorGradeBlending") ?: 50f).coerceIn(0f, 100f)
        val balance = (readAttrOrTag(xmp, "ColorGradeBalance")
            ?: readAttrOrTag(xmp, "SplitToningBalance") ?: 0f).coerceIn(-100f, 100f)

        val recipe = LightroomRecipe(
            whites = whites.coerceIn(-100f, 100f),
            blacks = blacks.coerceIn(-100f, 100f),
            vibrance = vibrance.coerceIn(-100f, 100f),
            texture = texture,
            clarity = clarity,
            dehaze = dehaze,
            parametricHighlights = paramHighlights,
            parametricLights = paramLights,
            parametricDarks = paramDarks,
            parametricShadows = paramShadows,
            toneCurveRgb = curveRgb,
            toneCurveRed = curveRed,
            toneCurveGreen = curveGreen,
            toneCurveBlue = curveBlue,
            hslHue = hslHue,
            hslSat = hslSat,
            hslLum = hslLum,
            gradeShadowHue = shadowHue,
            gradeShadowSat = shadowSat,
            gradeShadowLum = shadowLum,
            gradeMidtoneHue = midHue,
            gradeMidtoneSat = midSat,
            gradeMidtoneLum = midLum,
            gradeHighlightHue = highHue,
            gradeHighlightSat = highSat,
            gradeHighlightLum = highLum,
            gradeGlobalHue = globalHue,
            gradeGlobalSat = globalSat,
            gradeGlobalLum = globalLum,
            gradeBlending = blending,
            gradeBalance = balance
        )

        return EditParams(
            exposure = exposure.coerceIn(-2.0f, 2.0f),
            contrast = contrast.coerceIn(-100f, 100f),
            highlights = highlights.coerceIn(-100f, 100f).roundToInt().toFloat(),
            shadows = shadows.coerceIn(-100f, 100f).roundToInt().toFloat(),
            saturation = saturation.coerceIn(-100f, 100f).roundToInt().toFloat(),
            temperature = mappedTemp.roundToInt().toFloat(),
            tint = mappedTint.roundToInt().toFloat(),
            lrRecipe = if (recipe.isActive()) recipe else null
        )
    }

    private fun readAttrOrTag(xmp: String, key: String): Float? {
        val attrRegex = Regex("""crs:$key\s*=\s*"([+-]?\d+(?:\.\d+)?)"""")
        attrRegex.find(xmp)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.let { return it }

        val tagRegex = Regex("""<crs:$key>\s*([+-]?\d+(?:\.\d+)?)\s*</crs:$key>""")
        tagRegex.find(xmp)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.let { return it }

        return null
    }

    private fun readCurvePoints(xmp: String, tagName: String): List<CurvePoint> {
        val blockRegex = Regex("""<crs:$tagName>([\s\S]*?)</crs:$tagName>""")
        val block = blockRegex.find(xmp)?.groupValues?.getOrNull(1) ?: return emptyList()
        val liRegex = Regex("""<rdf:li>\s*([0-9.]+)\s*,\s*([0-9.]+)\s*</rdf:li>""")
        val pts = liRegex.findAll(block).mapNotNull { m ->
            val x = m.groupValues[1].toFloatOrNull()
            val y = m.groupValues[2].toFloatOrNull()
            if (x != null && y != null) CurvePoint(x.coerceIn(0f, 255f), y.coerceIn(0f, 255f)) else null
        }.sortedBy { it.x }.toList()

        // Skip identity linear curve [(0,0), (255,255)]
        if (pts.size == 2 && pts[0].x == 0f && pts[0].y == 0f && pts[1].x == 255f && pts[1].y == 255f) {
            return emptyList()
        }
        return pts
    }
}
