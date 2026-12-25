package com.nikonlive.drive.data

import com.nikonlive.drive.model.EditParams
import java.io.InputStream
import kotlin.math.roundToInt

/**
 * Parses Adobe Lightroom Camera Raw Settings (crs:*) directly from .XMP or binary .DNG
 * preset files so photographer Lightroom presets preserve their color grading accurately.
 */
object LightroomPresetParser {

    private const val MAX_SCAN_BYTES = 16 * 1024 * 1024 // Scan up to 16 MB for XMP packet inside DNG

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
                if (sb.length > 512 * 1024) break // XMP packet shouldn't exceed 512 KB
            }
        }
        return if (sb.contains("crs:")) sb.toString() else null
    }

    fun parseXmpString(xmp: String): EditParams {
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

        // Lightroom DNG stores absolute Kelvin (e.g. 5500) OR IncrementalTemperature (-100..+100)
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

        // Blend Whites into Highlights and Blacks into Shadows subtly, and Vibrance into Saturation
        val combinedHighlights = (highlights + whites * 0.35f).coerceIn(-100f, 100f)
        val combinedShadows = (shadows + blacks * 0.35f).coerceIn(-100f, 100f)
        val combinedSaturation = (saturation + vibrance * 0.45f).coerceIn(-100f, 100f)

        return EditParams(
            exposure = exposure.coerceIn(-2.0f, 2.0f),
            contrast = contrast.coerceIn(-100f, 100f),
            highlights = combinedHighlights.roundToInt().toFloat(),
            shadows = combinedShadows.roundToInt().toFloat(),
            saturation = combinedSaturation.roundToInt().toFloat(),
            temperature = mappedTemp.roundToInt().toFloat(),
            tint = mappedTint.roundToInt().toFloat()
        )
    }

    private fun readAttrOrTag(xmp: String, key: String): Float? {
        val attrRegex = Regex("""crs:$key\s*=\s*"([+-]?\d+(?:\.\d+)?)"""")
        attrRegex.find(xmp)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.let { return it }

        val tagRegex = Regex("""<crs:$key>\s*([+-]?\d+(?:\.\d+)?)\s*</crs:$key>""")
        tagRegex.find(xmp)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.let { return it }

        return null
    }
}
