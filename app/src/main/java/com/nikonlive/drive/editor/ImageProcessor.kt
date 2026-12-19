package com.nikonlive.drive.editor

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
import androidx.exifinterface.media.ExifInterface
import com.nikonlive.drive.model.EditParams
import com.nikonlive.drive.model.ExportSettings
import com.nikonlive.drive.model.WatermarkPosition
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Lightweight, fast image processing engine for real-time preview ColorMatrix
 * and high-quality background export (crop, straighten, color grading, watermark,
 * Lightroom-style resize & JPEG compression).
 */
object ImageProcessor {

    /**
     * Decodes a memory-safe downsampled bitmap for smooth 60fps preview editing.
     */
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

    /**
     * Builds a composite Android ColorMatrix from standard Lightroom-like controls
     * so live preview runs instantaneously on the GPU without re-allocating bitmaps.
     */
    fun buildColorMatrix(params: EditParams): ColorMatrix {
        val result = ColorMatrix()

        // 1. Exposure (EV gain: 2^(ev * 0.55))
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

        // 2. Highlights & Shadows (fast tone-curve approximation via offset + subtle scale)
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

        // 3. Contrast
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

        // 4. Saturation
        if (params.saturation != 0f) {
            val satMatrix = ColorMatrix()
            satMatrix.setSaturation((1f + params.saturation / 100f).coerceIn(0f, 2f))
            result.postConcat(satMatrix)
        }

        // 5. White Balance Temperature (Warm/Cool) & Tint (Green/Magenta)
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
     * Full export pipeline executed in background WorkManager:
     * 1. Decode with optimal resolution target (Lightroom Mobile style)
     * 2. Apply rotation + straighten (tilt)
     * 3. Apply crop rectangle
     * 4. Apply ColorMatrix grading
     * 5. Resize to maxLongEdgePx
     * 6. Draw Watermark (if enabled)
     * 7. Compress to JPEG with chosen quality
     */
    fun renderForExport(
        sourcePath: String,
        editParams: EditParams,
        exportSettings: ExportSettings,
        outputFile: File
    ): Boolean {
        val targetMax = if (exportSettings.maxLongEdgePx > 0) exportSettings.maxLongEdgePx else 4096
        var working = decodeSampledBitmap(sourcePath, maxDimension = targetMax * 2) ?: return false

        try {
            // 1. Apply 90-degree rotation + tilt straighten
            val totalAngle = (editParams.rotate90Steps * 90f) + editParams.tiltDegrees
            if (totalAngle != 0f) {
                val rotMatrix = Matrix().apply { postRotate(totalAngle) }
                val rotated = Bitmap.createBitmap(working, 0, 0, working.width, working.height, rotMatrix, true)
                if (rotated != working) {
                    working.recycle()
                    working = rotated
                }
            }

            // 2. Apply normalized crop rectangle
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

            // 3. Resize to Lightroom-style long-edge limit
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

            val finalBitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(finalBitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(buildColorMatrix(editParams))
            }
            canvas.drawBitmap(working, null, Rect(0, 0, outW, outH), paint)
            working.recycle()

            // 4. Watermark overlay
            if (exportSettings.watermarkEnabled && exportSettings.watermarkText.isNotBlank()) {
                drawTextWatermark(canvas, outW, outH, exportSettings)
            }

            // 5. Compress to JPEG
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

    private fun drawTextWatermark(
        canvas: Canvas,
        width: Int,
        height: Int,
        settings: ExportSettings
    ) {
        val text = settings.watermarkText.trim()
        val textSize = (min(width, height) * 0.036f).coerceIn(20f, 96f)
        val margin = textSize * 0.9f

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            alpha = settings.watermarkOpacity.coerceIn(40, 255)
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
                x = width - textW - margin
                y = height - margin
            }
            WatermarkPosition.BOTTOM_LEFT -> {
                x = margin
                y = height - margin
            }
            WatermarkPosition.BOTTOM_CENTER -> {
                x = (width - textW) / 2f
                y = height - margin
            }
            WatermarkPosition.TOP_RIGHT -> {
                x = width - textW - margin
                y = margin + textH
            }
            WatermarkPosition.TOP_LEFT -> {
                x = margin
                y = margin + textH
            }
        }
        canvas.drawText(text, x, y, textPaint)
    }
}
