package com.nikonlive.drive

import com.nikonlive.drive.data.LightroomPresetParser
import com.nikonlive.drive.editor.LightroomEngine
import com.nikonlive.drive.model.CurvePoint
import com.nikonlive.drive.model.ExportSettings
import com.nikonlive.drive.model.StorageSourceMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class LightroomPresetParserTest {

    @Test
    fun parsesFullLightroomXmpPresenceToneCurveHslAndColorGrading() {
        val fullXmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
             <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
              <rdf:Description
               crs:Exposure2012="+0.35"
               crs:Contrast2012="+14"
               crs:Highlights2012="-25"
               crs:Shadows2012="+30"
               crs:Whites2012="+12"
               crs:Blacks2012="-15"
               crs:Texture="+10"
               crs:Clarity2012="+18"
               crs:Dehaze="+8"
               crs:Vibrance="+20"
               crs:Saturation="-6"
               crs:ParametricShadows="-10"
               crs:ParametricHighlights="+12"
               crs:HueAdjustmentOrange="-8"
               crs:SaturationAdjustmentGreen="-35"
               crs:LuminanceAdjustmentOrange="+18"
               crs:ColorGradeShadowHue="215"
               crs:ColorGradeShadowSat="14"
               crs:ColorGradeHighlightHue="42"
               crs:ColorGradeHighlightSat="12"
               crs:ColorGradeBlending="65"
               crs:ColorGradeBalance="-10">
               <crs:ToneCurvePV2012>
                <rdf:Seq>
                 <rdf:li>0, 14</rdf:li>
                 <rdf:li>64, 58</rdf:li>
                 <rdf:li>192, 204</rdf:li>
                 <rdf:li>255, 248</rdf:li>
                </rdf:Seq>
               </crs:ToneCurvePV2012>
              </rdf:Description>
             </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent().toByteArray(Charsets.ISO_8859_1)

        val parsed = LightroomPresetParser.parseFromStream(ByteArrayInputStream(fullXmp))
        assertNotNull(parsed)
        val recipe = parsed!!.lrRecipe
        assertNotNull(recipe)

        assertEquals(0.35f, parsed.exposure, 0.01f)
        assertEquals(12f, recipe!!.whites, 0.01f)
        assertEquals(-15f, recipe.blacks, 0.01f)
        assertEquals(10f, recipe.texture, 0.01f)
        assertEquals(18f, recipe.clarity, 0.01f)
        assertEquals(8f, recipe.dehaze, 0.01f)
        assertEquals(20f, recipe.vibrance, 0.01f)
        assertEquals(4, recipe.safeToneCurveRgb().size)
        assertEquals(14f, recipe.safeToneCurveRgb()[0].y, 0.01f)
        assertEquals(-8f, recipe.safeHslHue()[1], 0.01f)   // Orange Hue
        assertEquals(-35f, recipe.safeHslSat()[3], 0.01f)  // Green Sat
        assertEquals(18f, recipe.safeHslLum()[1], 0.01f)   // Orange Lum
        assertEquals(215f, recipe.gradeShadowHue, 0.01f)
        assertEquals(14f, recipe.gradeShadowSat, 0.01f)
        assertEquals(65f, recipe.gradeBlending, 0.01f)
        assertTrue(parsed.needsPixelPipeline())
    }

    @Test
    fun monotoneSplineLutRespectsCurveEndpointsWithoutOvershoot() {
        val lut = LightroomEngine.buildMonotoneSplineLut(
            listOf(CurvePoint(0f, 15f), CurvePoint(128f, 140f), CurvePoint(255f, 245f))
        )
        assertEquals(256, lut.size)
        assertEquals(15, lut[0])
        assertEquals(140, lut[128])
        assertEquals(245, lut[255])
        // Monotonicity check
        for (i in 1..255) {
            assertTrue(lut[i] >= lut[i - 1])
        }
    }

    @Test
    fun supportsFullWatermarkRangeAndStorageModes() {
        val settings = ExportSettings(
            watermarkScalePercent = 100,
            storageSourceMode = StorageSourceMode.SMARTPHONE_ONLY,
            smartphoneSaveScalePercent = 50
        )
        assertEquals(100, settings.watermarkScalePercent)
        assertEquals(StorageSourceMode.SMARTPHONE_ONLY, settings.storageSourceMode)
        assertEquals(50, settings.smartphoneSaveScalePercent)
    }
}
