package com.nikonlive.drive

import com.nikonlive.drive.data.LightroomPresetParser
import com.nikonlive.drive.model.ExportSettings
import com.nikonlive.drive.model.StorageSourceMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.ByteArrayInputStream

class LightroomPresetParserTest {

    @Test
    fun parsesLightroomXmpFromSimulatedDngBinary() {
        val fakeDngBytes = (
            "II*\u0000FAKE_BINARY_DNG_HEADER" +
            """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">""" +
            """<rdf:Description crs:Exposure2012="+0.45" crs:Contrast2012="+18" crs:Highlights2012="-20" """ +
            """crs:Shadows2012="+30" crs:Saturation="-10" crs:IncrementalTemperature="+12" crs:IncrementalTint="+4" />""" +
            """</rdf:RDF></x:xmpmeta>TRAILING_RAW_BYTES"""
        ).toByteArray(Charsets.ISO_8859_1)

        val parsed = LightroomPresetParser.parseFromStream(ByteArrayInputStream(fakeDngBytes))
        assertNotNull(parsed)
        assertEquals(0.45f, parsed!!.exposure, 0.01f)
        assertEquals(18f, parsed.contrast, 0.01f)
        assertEquals(-20f, parsed.highlights, 0.01f)
        assertEquals(30f, parsed.shadows, 0.01f)
        assertEquals(-10f, parsed.saturation, 0.01f)
        assertEquals(12f, parsed.temperature, 0.01f)
        assertEquals(4f, parsed.tint, 0.01f)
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
