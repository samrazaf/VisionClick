package com.visionclick.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

class SelectionView(context: Context) : View(context) {
    private var bitmap: Bitmap? = null
    private var startX = 0f
    private var startY = 0f
    private var currentX = 0f
    private var currentY = 0f
    private var hasSelection = false
    private var imageRect = RectF()
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x553867D6
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF55D6BE.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    fun setBitmap(value: Bitmap) {
        bitmap = value
        hasSelection = false
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = bitmap ?: return
        val scale = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        val drawW = bmp.width * scale
        val drawH = bmp.height * scale
        val left = (width - drawW) / 2f
        val top = (height - drawH) / 2f
        imageRect.set(left, top, left + drawW, top + drawH)
        canvas.drawBitmap(bmp, null, imageRect, imagePaint)
        if (hasSelection) {
            val rect = selectionRect()
            canvas.drawRect(rect, shadePaint)
            canvas.drawRect(rect, borderPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                if (imageRect.width() <= 0 || imageRect.height() <= 0) return false
                startX = event.x.coerceIn(imageRect.left, imageRect.right)
                startY = event.y.coerceIn(imageRect.top, imageRect.bottom)
                currentX = startX; currentY = startY
                hasSelection = true
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                currentX = event.x.coerceIn(imageRect.left, imageRect.right)
                currentY = event.y.coerceIn(imageRect.top, imageRect.bottom)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                currentX = event.x.coerceIn(imageRect.left, imageRect.right)
                currentY = event.y.coerceIn(imageRect.top, imageRect.bottom)
                invalidate()
                return true
            }
        }
        return true
    }

    private fun selectionRect() = RectF(
        minOf(startX, currentX), minOf(startY, currentY),
        maxOf(startX, currentX), maxOf(startY, currentY)
    )

    fun getSelectedBitmapRect(): android.graphics.Rect? {
        val bmp = bitmap ?: return null
        if (!hasSelection || imageRect.width() <= 0 || imageRect.height() <= 0) return null
        val r = selectionRect()
        if (r.width() < 5 || r.height() < 5) return null
        val sx = bmp.width / imageRect.width()
        val sy = bmp.height / imageRect.height()
        return android.graphics.Rect(
            ((r.left - imageRect.left) * sx).toInt().coerceIn(0, bmp.width - 1),
            ((r.top - imageRect.top) * sy).toInt().coerceIn(0, bmp.height - 1),
            ((r.right - imageRect.left) * sx).toInt().coerceIn(1, bmp.width),
            ((r.bottom - imageRect.top) * sy).toInt().coerceIn(1, bmp.height)
        )
    }
}
