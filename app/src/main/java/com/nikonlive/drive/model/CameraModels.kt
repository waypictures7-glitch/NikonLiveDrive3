package com.nikonlive.drive.model

data class NikonCameraInfo(
    val vendorId: Int,
    val productId: Int,
    val modelName: String,
    val series: String,
    val serialNumber: String? = null
) {
    fun displayLabel(): String = "$modelName ($series)"
}
