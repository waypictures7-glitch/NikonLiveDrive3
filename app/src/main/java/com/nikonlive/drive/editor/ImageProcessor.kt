package com.nikonlive.drive.editor

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.caverock.androidsvg.SVG
import com.nikonlive.drive.model.EditParams
import com.nikonlive.drive.model.ExportSettings
import com.nikonlive.drive.model.WatermarkPosition
import com.nikonlive.drive.model.WatermarkType
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Lightweight, fast image processing engine:
 * - Real-time GPU ColorMatrix grading
 * - Smooth YCbCr skin-tone Face Brightening (0-100%)
 * - PNG / JPG / WebP / SVG Watermark with 0-100% scale, opacity, and 6 positions
 * - Lightroom-style export resize & JPEG compression
 * - Smartphone public gallery saver (Pictures/NikonLiveDrive) with configurable % scale
 */
object ImageProcessor {

    fun decodeSampledBitmap(path: String, maxDimension: Int = 1440): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null

        var sampleSize = 1
        while (max(opts.outWidth, opts.outHeight) / sampleSize > maxDimension) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(path, decodeOpts) ?: return null
        return applyExifOrientation(raw, path)
    }

    private fun applyExifOrientation(bitmap: Bitmap, path: String): Bitmap {
        val degrees = try {
            val exif = ExifInterface(path)
            when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } catch (_: Exception) {
            0f
        }
        if (degrees == 0f) return bitmap
        val matrix = Matrix().apply { postRotate(degrees) }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated != bitmap) bitmap.recycle()
        return rotated
    }

    fun buildColorMatrix(params: EditParams): ColorMatrix {
        val result = ColorMatrix()

        if (params.exposure != 0f) {
            val gain = 2.0.pow((params.exposure * 0.55).toDouble()).toFloat()
            val expMatrix = ColorMatrix(
                floatArrayOf(
                    gain, 0f, 0f, 0f, 0f,
                    0f, gain, 0f, 0f, 0f,
                    0f, 0f, gain, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            result.postConcat(expMatrix)
        }

        if (params.highlights != 0f || params.shadows != 0f) {
            val shadowLift = params.shadows * 0.35f
            val highlightScale = 1f + (params.highlights * 0.0022f)
            val toneMatrix = ColorMatrix(
                floatArrayOf(
                    highlightScale, 0f, 0f, 0f, shadowLift,
                    0f, highlightScale, 0f, 0f, shadowLift,
                    0f, 0f, highlightScale, 0f, shadowLift,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            result.postConcat(toneMatrix)
        }

        if (params.contrast != 0f) {
            val scale = 1f + (params.contrast / 100f) * 0.8f
            val translate = (-0.5f * scale + 0.5f) * 255f
            val contrastMatrix = ColorMatrix(
                floatArrayOf(
                    scale, 0f, 0f, 0f, translate,
                    0f, scale, 0f, 0f, translate,
                    0f, 0f, scale, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            result.postConcat(contrastMatrix)
        }

        if (params.saturation != 0f) {
            val satMatrix = ColorMatrix()
            satMatrix.setSaturation((1f + params.saturation / 100f).coerceIn(0f, 2f))
            result.postConcat(satMatrix)
        }

        if (params.temperature != 0f || params.tint != 0f) {
            val tempShift = params.temperature * 0.35f
            val tintShift = params.tint * 0.25f
            val wbMatrix = ColorMatrix(
                floatArrayOf(
                    1f, 0f, 0f, 0f, tempShift + tintShift * 0.4f,
                    0f, 1f, 0f, 0f, -tintShift * 0.6f,
                    0f, 0f, 1f, 0f, -tempShift + tintShift * 0.4f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            result.postConcat(wbMatrix)
        }

        return result
    }

    /**
     * Smooth YCbCr skin-tone luminance lift ("Cerahkan Wajah", intensity 0..100%).
     * Targets natural human skin chrominance (Cb 77..127, Cr 133..173) with feathered
     * edges so faces glow naturally while dresses, suits, and backgrounds stay intact.
     */
    fun applyFaceBrighten(source: Bitmap, intensityPercent: Float): Bitmap {
        val strength = (intensityPercent.coerceIn(0f, 100f)) / 100f
        if (strength <= 0.005f) return source

        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)

        val maxLift = strength * 36f
        val maxGain = 1f + strength * 0.20f

        for (i in pixels.indices) {
            val c = pixels[i]
            val a = (c ushr 24) and 0xFF
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF

            // Fast BT.601 YCbCr conversion
            val cb = 128f - 0.168736f * r - 0.331264f * g + 0.5f * b
            val cr = 128f + 0.5f * r - 0.418688f * g - 0.081312f * b

            // Soft feathered skin-tone probability weight [0..1]
            val cbWeight = smoothBand(cb, 77f, 127f, 12f)
            val crWeight = smoothBand(cr, 133f, 173f, 12f)
            val skinWeight = cbWeight * crWeight

            if (skinWeight > 0.01f) {
                val gain = 1f + (maxGain - 1f) * skinWeight
                val lift = maxLift * skinWeight
                // Protect highlights from clipping harshly
                val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                val highlightGuard = (1f - lum * 0.55f).coerceIn(0.25f, 1f)

                val nr = (r * gain + lift * highlightGuard).roundToInt().coerceIn(0, 255)
                val ng = (g * gain + lift * highlightGuard * 0.98f).roundToInt().coerceIn(0, 255)
                val nb = (b * gain + lift * highlightGuard * 0.95f).roundToInt().coerceIn(0, 255)
                pixels[i] = (a shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    private fun smoothBand(v: Float, minV: Float, maxV: Float, feather: Float): Float {
        return when {
            v < minV - feather || v > maxV + feather -> 0f
            v < minV -> (v - (minV - feather)) / feather
            v > maxV -> ((maxV + feather) - v) / feather
            else -> 1f
        }
    }

    /**
     * Saves a copy of a camera-downloaded photo into Smartphone public storage
     * (Pictures/NikonLiveDrive) scaled to the user's configured percentage (10..100%).
     */
    fun saveCopyToSmartphoneGallery(
        context: Context,
        sourceFile: File,
        displayName: String,
        scalePercent: Int
    ): Boolean {
        return try {
            val pct = scalePercent.coerceIn(10, 100)
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/NikonLiveDrive")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false

            resolver.openOutputStream(uri)?.use { out ->
                if (pct >= 100) {
                    FileInputStream(sourceFile).use { input -> input.copyTo(out) }
                } else {
                    val bmp = BitmapFactory.decodeFile(sourceFile.absolutePath)
                    if (bmp != null) {
                        val tw = (bmp.width * (pct / 100f)).roundToInt().coerceAtLeast(64)
                        val th = (bmp.height * (pct / 100f)).roundToInt().coerceAtLeast(64)
                        val scaled = Bitmap.createScaledBitmap(bmp, tw, th, true)
                        if (scaled != bmp) bmp.recycle()
                        scaled.compress(Bitmap.CompressFormat.JPEG, 90, out)
                        scaled.recycle()
                    } else {
                        FileInputStream(sourceFile).use { input -> input.copyTo(out) }
                    }
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun renderForExport(
        sourcePath: String,
        editParams: EditParams,
        exportSettings: ExportSettings,
        outputFile: File
    ): Boolean {
        val targetMax = if (exportSettings.maxLongEdgePx > 0) exportSettings.maxLongEdgePx else 4096
        var working = decodeSampledBitmap(sourcePath, maxDimension = targetMax * 2) ?: return false

        try {
            val totalAngle = (editParams.rotate90Steps * 90f) + editParams.tiltDegrees
            if (totalAngle != 0f) {
                val rotMatrix = Matrix().apply { postRotate(totalAngle) }
                val rotated = Bitmap.createBitmap(working, 0, 0, working.width, working.height, rotMatrix, true)
                if (rotated != working) {
                    working.recycle()
                    working = rotated
                }
            }

            val left = (editParams.cropLeft.coerceIn(0f, 0.95f) * working.width).roundToInt()
            val top = (editParams.cropTop.coerceIn(0f, 0.95f) * working.height).roundToInt()
            val right = (editParams.cropRight.coerceIn(0.05f, 1f) * working.width).roundToInt()
            val bottom = (editParams.cropBottom.coerceIn(0.05f, 1f) * working.height).roundToInt()
            val cropW = (right - left).coerceAtLeast(16)
            val cropH = (bottom - top).coerceAtLeast(16)

            if (left > 0 || top > 0 || cropW < working.width || cropH < working.height) {
                val cropped = Bitmap.createBitmap(working, left, top, cropW, cropH)
                if (cropped != working) {
                    working.recycle()
                    working = cropped
                }
            }

            val longEdge = max(working.width, working.height)
            val outW: Int
            val outH: Int
            if (exportSettings.maxLongEdgePx > 0 && longEdge > exportSettings.maxLongEdgePx) {
                val scale = exportSettings.maxLongEdgePx.toFloat() / longEdge.toFloat()
                outW = (working.width * scale).roundToInt().coerceAtLeast(1)
                outH = (working.height * scale).roundToInt().coerceAtLeast(1)
            } else {
                outW = working.width
                outH = working.height
            }

            var finalBitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val colorCanvas = Canvas(finalBitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(buildColorMatrix(editParams))
            }
            colorCanvas.drawBitmap(working, null, Rect(0, 0, outW, outH), paint)
            working.recycle()

            // Apply Full Adobe Lightroom Recipe (Presence, Tone Curve, HSL, Color Grading) + Face Brightening
            if (editParams.needsPixelPipeline()) {
                val graded = LightroomEngine.applyRecipeAndFace(finalBitmap, editParams)
                if (graded != finalBitmap) {
                    finalBitmap.recycle()
                    finalBitmap = graded
                }
            }

            // Apply Watermark (0..100% scale)
            if (exportSettings.watermarkEnabled && exportSettings.watermarkScalePercent > 0) {
                val wmCanvas = Canvas(finalBitmap)
                when (exportSettings.watermarkType) {
                    WatermarkType.IMAGE -> {
                        val drewImage = drawImageWatermark(wmCanvas, outW, outH, exportSettings)
                        if (!drewImage && exportSettings.watermarkText.isNotBlank()) {
                            drawTextWatermark(wmCanvas, outW, outH, exportSettings)
                        }
                    }
                    WatermarkType.TEXT -> {
                        if (exportSettings.watermarkText.isNotBlank()) {
                            drawTextWatermark(wmCanvas, outW, outH, exportSettings)
                        }
                    }
                }
            }

            outputFile.parentFile?.mkdirs()
            FileOutputStream(outputFile).use { fos ->
                finalBitmap.compress(
                    Bitmap.CompressFormat.JPEG,
                    exportSettings.jpegQuality.coerceIn(50, 100),
                    fos
                )
            }
            finalBitmap.recycle()
            return outputFile.exists() && outputFile.length() > 0L
        } catch (_: Exception) {
            if (!working.isRecycled) working.recycle()
            return false
        }
    }

    private fun drawImageWatermark(
        canvas: Canvas,
        photoW: Int,
        photoH: Int,
        settings: ExportSettings
    ): Boolean {
        val scalePercent = settings.watermarkScalePercent.coerceIn(0, 100)
        if (scalePercent == 0) return true
        val path = settings.watermarkImagePath
        if (path.isBlank()) return false
        val wmFile = File(path)
        if (!wmFile.exists() || wmFile.length() <= 0L) return false

        val scaleFraction = scalePercent / 100f
        val targetW = (photoW * scaleFraction).roundToInt().coerceIn(24, photoW)

        val wmBitmap: Bitmap = try {
            if (wmFile.name.endsWith(".svg", ignoreCase = true)) {
                renderSvgToBitmap(wmFile, targetW, photoH) ?: return false
            } else {
                val raw = BitmapFactory.decodeFile(wmFile.absolutePath) ?: return false
                val ratio = raw.height.toFloat() / raw.width.toFloat().coerceAtLeast(1f)
                var finalW = targetW
                var finalH = (targetW * ratio).roundToInt().coerceAtLeast(20)
                if (finalH > photoH) {
                    finalH = photoH
                    finalW = (finalH / ratio).roundToInt().coerceAtLeast(20)
                }
                val scaled = Bitmap.createScaledBitmap(raw, finalW, finalH, true)
                if (scaled != raw) raw.recycle()
                scaled
            }
        } catch (_: Exception) {
            return false
        }

        val wmW = wmBitmap.width.toFloat()
        val wmH = wmBitmap.height.toFloat()
        val margin = if (scalePercent >= 95) 0f else (min(photoW, photoH) * 0.03f).coerceAtLeast(12f)

        val x: Float
        val y: Float
        when (settings.watermarkPosition) {
            WatermarkPosition.BOTTOM_RIGHT -> {
                x = (photoW - wmW - margin).coerceAtLeast(0f)
                y = (photoH - wmH - margin).coerceAtLeast(0f)
            }
            WatermarkPosition.BOTTOM_LEFT -> {
                x = margin
                y = (photoH - wmH - margin).coerceAtLeast(0f)
            }
            WatermarkPosition.BOTTOM_CENTER -> {
                x = ((photoW - wmW) / 2f).coerceAtLeast(0f)
                y = (photoH - wmH - margin).coerceAtLeast(0f)
            }
            WatermarkPosition.TOP_RIGHT -> {
                x = (photoW - wmW - margin).coerceAtLeast(0f)
                y = margin
            }
            WatermarkPosition.TOP_LEFT -> {
                x = margin
                y = margin
            }
            WatermarkPosition.CENTER -> {
                x = ((photoW - wmW) / 2f).coerceAtLeast(0f)
                y = ((photoH - wmH) / 2f).coerceAtLeast(0f)
            }
        }

        val wmPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = settings.watermarkOpacity.coerceIn(25, 255)
        }
        canvas.drawBitmap(wmBitmap, x, y, wmPaint)
        wmBitmap.recycle()
        return true
    }

    private fun renderSvgToBitmap(svgFile: File, targetW: Int, maxH: Int): Bitmap? {
        val svg = FileInputStream(svgFile).use { SVG.getFromInputStream(it) }
        val viewBox = svg.documentViewBox
        val docW = svg.documentWidth.takeIf { it > 0f }
            ?: viewBox?.width()?.takeIf { it > 0f }
            ?: 512f
        val docH = svg.documentHeight.takeIf { it > 0f }
            ?: viewBox?.height()?.takeIf { it > 0f }
            ?: 512f
        var finalW = targetW
        var finalH = (targetW * (docH / docW)).roundToInt().coerceAtLeast(20)
        if (finalH > maxH) {
            finalH = maxH
            finalW = (finalH * (docW / docH)).roundToInt().coerceAtLeast(20)
        }
        svg.documentWidth = finalW.toFloat()
        svg.documentHeight = finalH.toFloat()
        val bmp = Bitmap.createBitmap(finalW, finalH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        svg.renderToCanvas(c)
        return bmp
    }

    private fun drawTextWatermark(
        canvas: Canvas,
        width: Int,
        height: Int,
        settings: ExportSettings
    ) {
        val scalePercent = settings.watermarkScalePercent.coerceIn(0, 100)
        if (scalePercent == 0) return
        val text = settings.watermarkText.trim()
        val sizeScale = scalePercent / 20f
        val textSize = (min(width, height) * 0.036f * sizeScale).coerceIn(16f, 240f)
        val margin = (min(width, height) * 0.035f).coerceAtLeast(16f)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            alpha = settings.watermarkOpacity.coerceIn(25, 255)
            this.textSize = textSize
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setShadowLayer(4f, 2f, 2f, Color.argb(160, 0, 0, 0))
        }

        val bounds = Rect()
        textPaint.getTextBounds(text, 0, text.length, bounds)
        val textW = bounds.width().toFloat()
        val textH = bounds.height().toFloat()

        val x: Float
        val y: Float
        when (settings.watermarkPosition) {
            WatermarkPosition.BOTTOM_RIGHT -> {
                x = (width - textW - margin).coerceAtLeast(margin)
                y = height - margin
            }
            WatermarkPosition.BOTTOM_LEFT -> {
                x = margin
                y = height - margin
            }
            WatermarkPosition.BOTTOM_CENTER -> {
                x = ((width - textW) / 2f).coerceAtLeast(margin)
                y = height - margin
            }
            WatermarkPosition.TOP_RIGHT -> {
                x = (width - textW - margin).coerceAtLeast(margin)
                y = margin + textH
            }
            WatermarkPosition.TOP_LEFT -> {
                x = margin
                y = margin + textH
            }
            WatermarkPosition.CENTER -> {
                x = ((width - textW) / 2f).coerceAtLeast(margin)
                y = (height + textH) / 2f
            }
        }
        canvas.drawText(text, x, y, textPaint)
    }
}
