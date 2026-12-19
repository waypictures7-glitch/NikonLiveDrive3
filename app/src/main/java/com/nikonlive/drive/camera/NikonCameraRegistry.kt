package com.nikonlive.drive.camera

import com.nikonlive.drive.model.NikonCameraInfo

/**
 * Registry of Nikon USB Vendor ID (0x04B0) and known Product IDs from classic
 * DSLRs (D40/D70/D90/D3000-series) up to the newest Z-series mirrorless bodies.
 * Unlisted or future Nikon models are dynamically resolved via PTP DeviceInfo
 * or USB productName string.
 */
object NikonCameraRegistry {

    const val NIKON_VENDOR_ID = 0x04B0 // 1200

    private val knownModels: Map<Int, Pair<String, String>> = mapOf(
        // Classic & Entry-Level DSLRs
        0x0406 to ("Nikon D70" to "DSLR Classic"),
        0x040E to ("Nikon D70s" to "DSLR Classic"),
        0x040A to ("Nikon D50" to "DSLR Classic"),
        0x0410 to ("Nikon D200" to "DSLR Pro"),
        0x0412 to ("Nikon D80" to "DSLR Classic"),
        0x0414 to ("Nikon D40" to "DSLR Entry"),
        0x0416 to ("Nikon D40X" to "DSLR Entry"),
        0x0418 to ("Nikon D60" to "DSLR Entry"),
        0x041A to ("Nikon D300" to "DSLR Pro"),
        0x041C to ("Nikon D3" to "DSLR Flagship"),
        0x0420 to ("Nikon D3X" to "DSLR Flagship"),
        0x0421 to ("Nikon D90" to "DSLR Classic"),
        0x0422 to ("Nikon D700" to "DSLR Full-Frame"),
        0x0423 to ("Nikon D5000" to "DSLR DX"),
        0x0424 to ("Nikon D3000" to "DSLR DX"),
        0x0425 to ("Nikon D300S" to "DSLR Pro DX"),
        0x0426 to ("Nikon D3S" to "DSLR Flagship"),
        0x0427 to ("Nikon D3100" to "DSLR DX"),
        0x0428 to ("Nikon D7000" to "DSLR DX"),
        0x0429 to ("Nikon D5100" to "DSLR DX"),
        0x042A to ("Nikon D800" to "DSLR Full-Frame"),
        0x042B to ("Nikon D4" to "DSLR Flagship"),
        0x042C to ("Nikon D3200" to "DSLR DX"),
        0x042D to ("Nikon D600" to "DSLR Full-Frame"),
        0x042E to ("Nikon D800E" to "DSLR Full-Frame"),
        0x042F to ("Nikon D5200" to "DSLR DX"),
        0x0430 to ("Nikon D7100" to "DSLR DX"),
        0x0431 to ("Nikon D5300" to "DSLR DX"),
        0x0432 to ("Nikon Df" to "DSLR Full-Frame"),
        0x0433 to ("Nikon D3300" to "DSLR DX"),
        0x0434 to ("Nikon D610" to "DSLR Full-Frame"),
        0x0435 to ("Nikon D4S" to "DSLR Flagship"),
        0x0436 to ("Nikon D810" to "DSLR Full-Frame"),
        0x0437 to ("Nikon D750" to "DSLR Full-Frame"),
        0x0438 to ("Nikon D5500" to "DSLR DX"),
        0x0439 to ("Nikon D7200" to "DSLR DX"),
        0x043A to ("Nikon D5" to "DSLR Flagship"),
        0x043B to ("Nikon D500" to "DSLR Pro DX"),
        0x043C to ("Nikon D3400" to "DSLR DX"),
        0x043D to ("Nikon D5600" to "DSLR DX"),
        0x043E to ("Nikon D7500" to "DSLR DX"),
        0x043F to ("Nikon D850" to "DSLR Full-Frame"),
        0x0440 to ("Nikon D3500" to "DSLR DX"),
        0x0447 to ("Nikon D780" to "DSLR Full-Frame"),
        0x0448 to ("Nikon D6" to "DSLR Flagship"),

        // Nikon Z-Series Mirrorless (Gen 1 to Latest)
        0x0442 to ("Nikon Z7" to "Z-Series Mirrorless"),
        0x0443 to ("Nikon Z6" to "Z-Series Mirrorless"),
        0x0444 to ("Nikon Z50" to "Z-Series DX Mirrorless"),
        0x0449 to ("Nikon Z5" to "Z-Series Mirrorless"),
        0x044A to ("Nikon Z6 II" to "Z-Series Mirrorless"),
        0x044B to ("Nikon Z7 II" to "Z-Series Mirrorless"),
        0x044C to ("Nikon Zfc" to "Z-Series DX Mirrorless"),
        0x044D to ("Nikon Z9" to "Z-Series Flagship"),
        0x044E to ("Nikon Z30" to "Z-Series DX Mirrorless"),
        0x044F to ("Nikon Z8" to "Z-Series Pro Mirrorless"),
        0x0450 to ("Nikon Zf" to "Z-Series Full-Frame"),
        0x0451 to ("Nikon Z6 III" to "Z-Series Mirrorless"),
        0x0452 to ("Nikon Z50 II" to "Z-Series DX Mirrorless")
    )

    fun isNikonDevice(vendorId: Int): Boolean = vendorId == NIKON_VENDOR_ID

    fun resolveCamera(
        vendorId: Int,
        productId: Int,
        mtpModelName: String? = null,
        usbProductName: String? = null,
        serialNumber: String? = null
    ): NikonCameraInfo {
        val registryHit = knownModels[productId]
        val resolvedName = when {
            !mtpModelName.isNullOrBlank() -> normalizeNikonName(mtpModelName)
            registryHit != null -> registryHit.first
            !usbProductName.isNullOrBlank() -> normalizeNikonName(usbProductName)
            else -> "Nikon Camera (PID 0x${productId.toString(16).uppercase()})"
        }
        val series = registryHit?.second ?: inferSeriesFromName(resolvedName)
        return NikonCameraInfo(
            vendorId = vendorId,
            productId = productId,
            modelName = resolvedName,
            series = series,
            serialNumber = serialNumber
        )
    }

    fun normalizeNikonName(raw: String): String {
        val trimmed = raw.trim().replace("NIKON DSC ", "Nikon ", ignoreCase = true)
            .replace("NIKON ", "Nikon ", ignoreCase = true)
        return if (trimmed.startsWith("Nikon", ignoreCase = true)) trimmed else "Nikon $trimmed"
    }

    fun inferSeriesFromName(modelName: String): String {
        val upper = modelName.uppercase()
        return when {
            Regex("\\bZ\\s?[0-9F]").containsMatchIn(upper) -> "Z-Series Mirrorless"
            Regex("\\bD[0-9]").containsMatchIn(upper) -> "DSLR Series"
            else -> "Nikon PTP/MTP"
        }
    }
}
