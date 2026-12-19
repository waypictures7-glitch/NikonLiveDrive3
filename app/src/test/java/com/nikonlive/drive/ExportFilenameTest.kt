package com.nikonlive.drive

import com.nikonlive.drive.model.ExportSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class ExportFilenameTest {

    @Test
    fun formatsFilenameWithCameraModelAndSequence() {
        val settings = ExportSettings(
            renamePrefix = "WEDDING_",
            includeCameraModelInName = true
        )
        assertEquals("WEDDING_Z6II_0007.jpg", settings.buildOutputFilename("Nikon Z6 II", 7))
    }

    @Test
    fun formatsFilenameWithoutCameraModel() {
        val settings = ExportSettings(
            renamePrefix = "EVENT-",
            includeCameraModelInName = false
        )
        assertEquals("EVENT-0042.jpg", settings.buildOutputFilename("Nikon D750", 42))
    }
}
