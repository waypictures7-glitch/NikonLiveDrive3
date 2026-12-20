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
 * Lightweight, fast image processing engine for real-time preview ColorMatrix
 * and high-quality background export (crop, straighten, color grading, text/PNG/JPG/SVG
 * watermark, Lightroom-style resize & JPEG compression).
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

            val finalBitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(finalBitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(buildColorMatrix(editParams))
            }
            canvas.drawBitmap(working, null, Rect(0, 0, outW, outH), paint)
            working.recycle()

            if (exportSettings.watermarkEnabled) {
                when (exportSettings.watermarkType) {
                    WatermarkType.IMAGE -> {
                        val drewImage = drawImageWatermark(canvas, outW, outH, exportSettings)
                        if (!drewImage && exportSettings.watermarkText.isNotBlank()) {
                            drawTextWatermark(canvas, outW, outH, exportSettings)
                        }
                    }
                    WatermarkType.TEXT -> {
                        if (exportSettings.watermarkText.isNotBlank()) {
                            drawTextWatermark(canvas, outW, outH, exportSettings)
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
        val path = settings.watermarkImagePath
        if (path.isBlank()) return false
        val wmFile = File(path)
        if (!wmFile.exists() || wmFile.length() <= 0L) return false

        val scaleFraction = settings.watermarkScalePercent.coerceIn(5, 60) / 100f
        val targetW = (photoW * scaleFraction).roundToInt().coerceAtLeast(32)

        val wmBitmap: Bitmap = try {
            if (wmFile.name.endsWith(".svg", ignoreCase = true)) {
                renderSvgToBitmap(wmFile, targetW) ?: return false
            } else {
                val raw = BitmapFactory.decodeFile(wmFile.absolutePath) ?: return false
                val ratio = raw.height.toFloat() / raw.width.toFloat().coerceAtLeast(1f)
                val targetH = (targetW * ratio).roundToInt().coerceAtLeast(24)
                val scaled = Bitmap.createScaledBitmap(raw, targetW, targetH, true)
                if (scaled != raw) raw.recycle()
                scaled
            }
        } catch (_: Exception) {
            return false
        }

        val wmW = wmBitmap.width.toFloat()
        val wmH = wmBitmap.height.toFloat()
        val margin = (min(photoW, photoH) * 0.035f).coerceAtLeast(16f)

        val x: Float
        val y: Float
        when (settings.watermarkPosition) {
            WatermarkPosition.BOTTOM_RIGHT -> {
                x = photoW - wmW - margin
                y = photoH - wmH - margin
            }
            WatermarkPosition.BOTTOM_LEFT -> {
                x = margin
                y = photoH - wmH - margin
            }
            WatermarkPosition.BOTTOM_CENTER -> {
                x = (photoW - wmW) / 2f
                y = photoH - wmH - margin
            }
            WatermarkPosition.TOP_RIGHT -> {
                x = photoW - wmW - margin
                y = margin
            }
            WatermarkPosition.TOP_LEFT -> {
                x = margin
                y = margin
            }
            WatermarkPosition.CENTER -> {
                x = (photoW - wmW) / 2f
                y = (photoH - wmH) / 2f
            }
        }

        val wmPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            alpha = settings.watermarkOpacity.coerceIn(25, 255)
        }
        canvas.drawBitmap(wmBitmap, x, y, wmPaint)
        wmBitmap.recycle()
        return true
    }

    private fun renderSvgToBitmap(svgFile: File, targetW: Int): Bitmap? {
        val svg = FileInputStream(svgFile).use { SVG.getFromInputStream(it) }
        val viewBox = svg.documentViewBox
        val docW = svg.documentWidth.takeIf { it > 0f }
            ?: viewBox?.width()?.takeIf { it > 0f }
            ?: 512f
        val docH = svg.documentHeight.takeIf { it > 0f }
            ?: viewBox?.height()?.takeIf { it > 0f }
            ?: 512f
        val targetH = (targetW * (docH / docW)).roundToInt().coerceAtLeast(24)
        svg.documentWidth = targetW.toFloat()
        svg.documentHeight = targetH.toFloat()
        val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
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
        val text = settings.watermarkText.trim()
        val sizeScale = settings.watermarkScalePercent.coerceIn(5, 60) / 20f
        val textSize = (min(width, height) * 0.036f * sizeScale).coerceIn(18f, 140f)
        val margin = (min(width, height) * 0.035f).coerceAtLeast(18f)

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
            WatermarkPosition.CENTER -> {
                x = (width - textW) / 2f
                y = (height + textH) / 2f
            }
        }
        canvas.drawText(text, x, y, textPaint)
    }
}
