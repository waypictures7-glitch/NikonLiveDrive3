package com.nikonlive.drive.editor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * Interactive rule-of-thirds crop & straighten guide overlay.
 * Emits normalized crop coordinates [0..1] whenever the user drags corners or moves the box.
 */
class CropOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onCropChanged: ((left: Float, top: Float, right: Float, bottom: Float) -> Unit)? = null

    private val cropRect = RectF(0.05f, 0.05f, 0.95f, 0.95f)
    private var lockedAspectRatio: Float? = null // width / height, null = free

    private val scrimPaint = Paint().apply {
        color = Color.argb(130, 0, 0, 0)
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFE100")
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFE100")
        style = Paint.Style.FILL
    }

    private var activeDragMode = DragMode.NONE
    private var lastX = 0f
    private var lastY = 0f

    private enum class DragMode { NONE, MOVE, TL, TR, BL, BR }

    fun setNormalizedCrop(left: Float, top: Float, right: Float, bottom: Float) {
        cropRect.set(
            left.coerceIn(0f, 0.9f),
            top.coerceIn(0f, 0.9f),
            right.coerceIn(0.1f, 1f),
            bottom.coerceIn(0.1f, 1f)
        )
        invalidate()
    }

    fun setAspectRatio(ratio: Float?) {
        lockedAspectRatio = ratio
        if (ratio != null && width > 0 && height > 0) {
            val viewRatio = width.toFloat() / height.toFloat()
            val normRatio = ratio / viewRatio
            val w: Float
            val h: Float
            if (normRatio >= 1f) {
                w = 0.88f
                h = (w / normRatio).coerceAtMost(0.88f)
            } else {
                h = 0.88f
                w = (h * normRatio).coerceAtMost(0.88f)
            }
            val cx = 0.5f
            val cy = 0.5f
            cropRect.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
            notifyListener()
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val l = cropRect.left * w
        val t = cropRect.top * h
        val r = cropRect.right * w
        val b = cropRect.bottom * h

        // Darkened outer scrim
        canvas.drawRect(0f, 0f, w, t, scrimPaint)
        canvas.drawRect(0f, b, w, h, scrimPaint)
        canvas.drawRect(0f, t, l, b, scrimPaint)
        canvas.drawRect(r, t, w, b, scrimPaint)

        // Rule-of-thirds grid
        val thirdW = (r - l) / 3f
        val thirdH = (b - t) / 3f
        canvas.drawLine(l + thirdW, t, l + thirdW, b, gridPaint)
        canvas.drawLine(l + thirdW * 2f, t, l + thirdW * 2f, b, gridPaint)
        canvas.drawLine(l, t + thirdH, r, t + thirdH, gridPaint)
        canvas.drawLine(l, t + thirdH * 2f, r, t + thirdH * 2f, gridPaint)

        // Outer crop border + corner handles
        canvas.drawRect(l, t, r, b, borderPaint)
        val radius = 12f
        canvas.drawCircle(l, t, radius, handlePaint)
        canvas.drawCircle(r, t, radius, handlePaint)
        canvas.drawCircle(l, b, radius, handlePaint)
        canvas.drawCircle(r, b, radius, handlePaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val nx = (event.x / w).coerceIn(0f, 1f)
        val ny = (event.y / h).coerceIn(0f, 1f)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = nx
                lastY = ny
                activeDragMode = detectMode(nx, ny)
                return activeDragMode != DragMode.NONE
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = nx - lastX
                val dy = ny - lastY
                lastX = nx
                lastY = ny
                applyDrag(dx, dy)
                invalidate()
                notifyListener()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activeDragMode = DragMode.NONE
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun detectMode(nx: Float, ny: Float): DragMode {
        val tol = 0.08f
        return when {
            abs(nx - cropRect.left) < tol && abs(ny - cropRect.top) < tol -> DragMode.TL
            abs(nx - cropRect.right) < tol && abs(ny - cropRect.top) < tol -> DragMode.TR
            abs(nx - cropRect.left) < tol && abs(ny - cropRect.bottom) < tol -> DragMode.BL
            abs(nx - cropRect.right) < tol && abs(ny - cropRect.bottom) < tol -> DragMode.BR
            cropRect.contains(nx, ny) -> DragMode.MOVE
            else -> DragMode.NONE
        }
    }

    private fun applyDrag(dx: Float, dy: Float) {
        val minSize = 0.15f
        when (activeDragMode) {
            DragMode.MOVE -> {
                val cw = cropRect.width()
                val ch = cropRect.height()
                val nl = (cropRect.left + dx).coerceIn(0f, 1f - cw)
                val nt = (cropRect.top + dy).coerceIn(0f, 1f - ch)
                cropRect.set(nl, nt, nl + cw, nt + ch)
            }
            DragMode.TL -> {
                cropRect.left = (cropRect.left + dx).coerceIn(0f, cropRect.right - minSize)
                cropRect.top = (cropRect.top + dy).coerceIn(0f, cropRect.bottom - minSize)
            }
            DragMode.TR -> {
                cropRect.right = (cropRect.right + dx).coerceIn(cropRect.left + minSize, 1f)
                cropRect.top = (cropRect.top + dy).coerceIn(0f, cropRect.bottom - minSize)
            }
            DragMode.BL -> {
                cropRect.left = (cropRect.left + dx).coerceIn(0f, cropRect.right - minSize)
                cropRect.bottom = (cropRect.bottom + dy).coerceIn(cropRect.top + minSize, 1f)
            }
            DragMode.BR -> {
                cropRect.right = (cropRect.right + dx).coerceIn(cropRect.left + minSize, 1f)
                cropRect.bottom = (cropRect.bottom + dy).coerceIn(cropRect.top + minSize, 1f)
            }
            DragMode.NONE -> Unit
        }
    }

    private fun notifyListener() {
        onCropChanged?.invoke(cropRect.left, cropRect.top, cropRect.right, cropRect.bottom)
    }
}
