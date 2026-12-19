package com.nikonlive.drive

import com.nikonlive.drive.camera.NikonCameraRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NikonCameraRegistryTest {

    @Test
    fun detectsNikonVendorId() {
        assertTrue(NikonCameraRegistry.isNikonDevice(0x04B0))
        assertFalse(NikonCameraRegistry.isNikonDevice(0x04A9)) // Canon
    }

    @Test
    fun resolvesClassicDslrAndNewestZSeries() {
        val d90 = NikonCameraRegistry.resolveCamera(0x04B0, 0x0421)
        assertEquals("Nikon D90", d90.modelName)
        assertEquals("DSLR Classic", d90.series)

        val z8 = NikonCameraRegistry.resolveCamera(0x04B0, 0x044F)
        assertEquals("Nikon Z8", z8.modelName)
        assertEquals("Z-Series Pro Mirrorless", z8.series)
    }

    @Test
    fun dynamicallyResolvesFutureNikonViaMtpModelName() {
        val futureCam = NikonCameraRegistry.resolveCamera(
            vendorId = 0x04B0,
            productId = 0x0499,
            mtpModelName = "NIKON DSC Z9 II"
        )
        assertEquals("Nikon Z9 II", futureCam.modelName)
        assertEquals("Z-Series Mirrorless", futureCam.series)
    }
}
