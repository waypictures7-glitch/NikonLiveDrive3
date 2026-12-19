package com.nikonlive.drive

import com.nikonlive.drive.model.EditParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditParamsPresetTest {

    @Test
    fun copiesColorOnlyWithoutOverwritingPhotoCropAndTilt() {
        val preset = EditParams(
            exposure = 0.4f,
            contrast = 15f,
            saturation = 10f,
            temperature = 20f,
            tiltDegrees = 5f,
            cropLeft = 0.2f
        )
        val newPhoto = EditParams(tiltDegrees = -2f, cropLeft = 0f, cropRight = 1f)
        val applied = preset.copyColorOnlyTo(newPhoto)

        assertEquals(0.4f, applied.exposure, 0.001f)
        assertEquals(15f, applied.contrast, 0.001f)
        assertEquals(-2f, applied.tiltDegrees, 0.001f)
        assertEquals(0f, applied.cropLeft, 0.001f)
        assertFalse(applied.isDefault())
        assertTrue(EditParams().isDefault())
    }
}
