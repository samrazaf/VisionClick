package com.visionclick.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Vue de sélection d'un rectangle sur une image.
 *
 *  - 1 doigt dans le vide         : dessiner un nouveau rectangle
 *  - 1 doigt sur un point/bord    : redimensionner le rectangle
 *  - 1 doigt à l'intérieur        : déplacer le rectangle
 *  - 2 doigts                     : zoom + déplacement de l'image
 *
 * La sélection est stockée en pixels du bitmap (pas de l'écran), donc elle reste
 * exacte après un zoom, une rotation ou un passage en plein écran.
 */
class SelectionView(context: Context) : View(context) {

    private enum class Mode { NONE, CREATE, MOVE, RESIZE }

    /** Appelé à chaque changement de sélection (null = aucune sélection valide). */
    var onSelectionChanged: ((Rect?) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private var bitmap: Bitmap? = null

    // Sélection exprimée en pixels du bitmap
    private var sel: RectF? = null
    private var selBackup: RectF? = null

    private var mode = Mode.NONE
    private var resizeFlags = 0
    private var anchorX = 0f
    private var anchorY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var gestureIgnored = false

    // Zoom / déplacement de l'image
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private val imageRect = RectF()

    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dimPaint = Paint().apply { color = 0x99000000.toInt(); style = Paint.Style.FILL }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x2255D6BE; style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF55D6BE.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }
    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color_WHITE; style = Paint.Style.FILL }
    private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF55D6BE.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color_WHITE
        textSize = 13f * density
        typeface = Typeface.DEFAULT_BOLD
    }
    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC101828.toInt(); style = Paint.Style.FILL }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            lastFocusX = detector.focusX
            lastFocusY = detector.focusY
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val bmp = bitmap ?: return false
            // déplacement du centre des deux doigts
            panX += detector.focusX - lastFocusX
            panY += detector.focusY - lastFocusY
            lastFocusX = detector.focusX
            lastFocusY = detector.focusY
            updateImageRect()
            if (imageRect.width() <= 0f || imageRect.height() <= 0f) return true
            // point de l'image sous les doigts (en fraction)
            val fx = (detector.focusX - imageRect.left) / imageRect.width()
            val fy = (detector.focusY - imageRect.top) / imageRect.height()
            zoom = (zoom * detector.scaleFactor).coerceIn(1f, MAX_ZOOM)
            val base = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
            val newW = bmp.width * base * zoom
            val newH = bmp.height * base * zoom
            panX = (detector.focusX - fx * newW) - (width - newW) / 2f
            panY = (detector.focusY - fy * newH) - (height - newH) / 2f
            updateImageRect()
            invalidate()
            return true
        }
    }).also { it.isQuickScaleEnabled = false }

    // ------------------------------------------------------------------ API

    fun setBitmap(value: Bitmap) {
        bitmap = value
        sel = null
        selBackup = null
        mode = Mode.NONE
        zoom = 1f
        panX = 0f
        panY = 0f
        updateImageRect()
        invalidate()
        notifyChanged()
    }

    fun clearSelection() {
        sel = null
        selBackup = null
        mode = Mode.NONE
        invalidate()
        notifyChanged()
    }

    fun resetZoom() {
        zoom = 1f
        panX = 0f
        panY = 0f
        updateImageRect()
        invalidate()
    }

    /** Définit la sélection (en pixels du bitmap), par exemple pour synchroniser deux vues. */
    fun setSelection(rect: Rect?) {
        sel = rect?.let { RectF(it) }
        selBackup = null
        invalidate()
        notifyChanged()
    }

    /** Rectangle sélectionné en pixels du bitmap, ou null si rien de valide. */
    fun getSelectedBitmapRect(): Rect? {
        val bmp = bitmap ?: return null
        val s = sel ?: return null
        if (s.width() < MIN_CREATE_PX || s.height() < MIN_CREATE_PX) return null
        val l = floor(s.left).toInt().coerceIn(0, bmp.width - 1)
        val t = floor(s.top).toInt().coerceIn(0, bmp.height - 1)
        val r = ceil(s.right).toInt().coerceIn(l + 1, bmp.width)
        val b = ceil(s.bottom).toInt().coerceIn(t + 1, bmp.height)
        return Rect(l, t, r, b)
    }

    // ------------------------------------------------------------ géométrie

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateImageRect()
    }

    private fun updateImageRect() {
        val bmp = bitmap
        if (bmp == null || width == 0 || height == 0) {
            imageRect.setEmpty()
            return
        }
        val base = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        val w = bmp.width * base * zoom
        val h = bmp.height * base * zoom
        val margin = 48f * density
        val maxPanX = if (w > width) (w - width) / 2f + margin else 0f
        val maxPanY = if (h > height) (h - height) / 2f + margin else 0f
        panX = panX.coerceIn(-maxPanX, maxPanX)
        panY = panY.coerceIn(-maxPanY, maxPanY)
        val left = (width - w) / 2f + panX
        val top = (height - h) / 2f + panY
        imageRect.set(left, top, left + w, top + h)
    }

    private fun toBmpX(x: Float, bmp: Bitmap): Float =
        ((x - imageRect.left) / imageRect.width() * bmp.width).coerceIn(0f, bmp.width.toFloat())

    private fun toBmpY(y: Float, bmp: Bitmap): Float =
        ((y - imageRect.top) / imageRect.height() * bmp.height).coerceIn(0f, bmp.height.toFloat())

    private fun selToView(s: RectF, bmp: Bitmap): RectF {
        val sx = imageRect.width() / bmp.width
        val sy = imageRect.height() / bmp.height
        return RectF(
            imageRect.left + s.left * sx, imageRect.top + s.top * sy,
            imageRect.left + s.right * sx, imageRect.top + s.bottom * sy
        )
    }

    private fun notifyChanged() {
        onSelectionChanged?.invoke(getSelectedBitmapRect())
    }

    // --------------------------------------------------------------- dessin

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = bitmap ?: return
        updateImageRect()
        canvas.drawBitmap(bmp, null, imageRect, imagePaint)

        val s = sel ?: return
        val vr = selToView(s, bmp)
        val ir = imageRect

        // Assombrit tout ce qui est en dehors du rectangle
        canvas.drawRect(ir.left, ir.top, ir.right, vr.top, dimPaint)
        canvas.drawRect(ir.left, vr.bottom, ir.right, ir.bottom, dimPaint)
        canvas.drawRect(ir.left, vr.top, vr.left, vr.bottom, dimPaint)
        canvas.drawRect(vr.right, vr.top, ir.right, vr.bottom, dimPaint)

        canvas.drawRect(vr, fillPaint)
        canvas.drawRect(vr, borderPaint)

        // Poignées : 4 coins toujours, milieux des côtés si le rectangle est assez grand
        val radius = 9f * density
        val cx = vr.centerX()
        val cy = vr.centerY()
        drawHandle(canvas, vr.left, vr.top, radius)
        drawHandle(canvas, vr.right, vr.top, radius)
        drawHandle(canvas, vr.right, vr.bottom, radius)
        drawHandle(canvas, vr.left, vr.bottom, radius)
        if (vr.width() > 70f * density) {
            drawHandle(canvas, cx, vr.top, radius)
            drawHandle(canvas, cx, vr.bottom, radius)
        }
        if (vr.height() > 70f * density) {
            drawHandle(canvas, vr.left, cy, radius)
            drawHandle(canvas, vr.right, cy, radius)
        }

        // Étiquette de taille
        val text = "${s.width().roundToInt()} × ${s.height().roundToInt()} px"
        val padH = 6f * density
        val padV = 4f * density
        val tw = labelPaint.measureText(text)
        val th = labelPaint.textSize
        var ly = vr.top - 14f * density - th - padV * 2
        if (ly < 0f) ly = vr.top + 14f * density
        ly = ly.coerceIn(0f, maxOf(0f, height - th - padV * 2))
        val lx = vr.left.coerceIn(0f, maxOf(0f, width - tw - padH * 2))
        canvas.drawRoundRect(lx, ly, lx + tw + padH * 2, ly + th + padV * 2, 6f * density, 6f * density, labelBgPaint)
        canvas.drawText(text, lx + padH, ly + padV + th * 0.85f, labelPaint)
    }

    private fun drawHandle(canvas: Canvas, x: Float, y: Float, r: Float) {
        canvas.drawCircle(x, y, r, handleFill)
        canvas.drawCircle(x, y, r, handleStroke)
    }

    // --------------------------------------------------------------- gestes

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (bitmap == null) return false
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Empêche le ScrollView parent de voler le geste : c'était la cause
                // principale de l'impossibilité de dessiner correctement le rectangle.
                parent?.requestDisallowInterceptTouchEvent(true)
                gestureIgnored = false
                beginDrag(event.x, event.y)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!gestureIgnored) abortDrag()
                gestureIgnored = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!gestureIgnored && event.pointerCount == 1) continueDrag(event.x, event.y)
            }
            MotionEvent.ACTION_UP -> {
                if (!gestureIgnored) endDrag()
                mode = Mode.NONE
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_CANCEL -> {
                abortDrag()
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    private fun beginDrag(x: Float, y: Float) {
        val bmp = bitmap ?: return
        updateImageRect()
        if (imageRect.width() <= 0f || imageRect.height() <= 0f) return
        selBackup = sel?.let { RectF(it) }
        lastX = x
        lastY = y

        val s = sel
        if (s != null) {
            val vr = selToView(s, bmp)
            val slop = 30f * density
            var flags = 0
            val inY = y >= vr.top - slop && y <= vr.bottom + slop
            val inX = x >= vr.left - slop && x <= vr.right + slop
            if (inY) {
                val dl = abs(x - vr.left)
                val dr = abs(x - vr.right)
                if (dl <= slop && dl <= dr) flags = flags or FLAG_L else if (dr <= slop) flags = flags or FLAG_R
            }
            if (inX) {
                val dt = abs(y - vr.top)
                val db = abs(y - vr.bottom)
                if (dt <= slop && dt <= db) flags = flags or FLAG_T else if (db <= slop) flags = flags or FLAG_B
            }
            if (flags != 0) {
                mode = Mode.RESIZE
                resizeFlags = flags
                return
            }
            if (vr.contains(x, y)) {
                mode = Mode.MOVE
                return
            }
        }

        // Nouveau rectangle
        mode = Mode.CREATE
        anchorX = toBmpX(x, bmp)
        anchorY = toBmpY(y, bmp)
        sel = RectF(anchorX, anchorY, anchorX, anchorY)
        invalidate()
    }

    private fun continueDrag(x: Float, y: Float) {
        val bmp = bitmap ?: return
        val s = sel ?: return
        if (imageRect.width() <= 0f || imageRect.height() <= 0f) return
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()

        when (mode) {
            Mode.CREATE -> {
                val cx = toBmpX(x, bmp)
                val cy = toBmpY(y, bmp)
                s.set(minOf(anchorX, cx), minOf(anchorY, cy), maxOf(anchorX, cx), maxOf(anchorY, cy))
            }
            Mode.MOVE -> {
                val dx = (x - lastX) / imageRect.width() * bw
                val dy = (y - lastY) / imageRect.height() * bh
                val w = s.width()
                val h = s.height()
                val nl = (s.left + dx).coerceIn(0f, maxOf(0f, bw - w))
                val nt = (s.top + dy).coerceIn(0f, maxOf(0f, bh - h))
                s.set(nl, nt, nl + w, nt + h)
                lastX = x
                lastY = y
            }
            Mode.RESIZE -> {
                val px = toBmpX(x, bmp)
                val py = toBmpY(y, bmp)
                if (resizeFlags and FLAG_L != 0) s.left = px.coerceAtMost(s.right - MIN_SIZE_PX).coerceAtLeast(0f)
                if (resizeFlags and FLAG_R != 0) s.right = px.coerceAtLeast(s.left + MIN_SIZE_PX).coerceAtMost(bw)
                if (resizeFlags and FLAG_T != 0) s.top = py.coerceAtMost(s.bottom - MIN_SIZE_PX).coerceAtLeast(0f)
                if (resizeFlags and FLAG_B != 0) s.bottom = py.coerceAtLeast(s.top + MIN_SIZE_PX).coerceAtMost(bh)
            }
            Mode.NONE -> return
        }
        invalidate()
        notifyChanged()
    }

    private fun endDrag() {
        val s = sel
        if (mode == Mode.CREATE && s != null &&
            (s.width() < MIN_CREATE_PX || s.height() < MIN_CREATE_PX)
        ) {
            // simple appui : on garde l'ancienne sélection
            sel = selBackup?.let { RectF(it) }
            invalidate()
        }
        mode = Mode.NONE
        notifyChanged()
    }

    /** Annule le geste en cours (arrivée d'un 2e doigt, geste annulé par le système). */
    private fun abortDrag() {
        if (mode != Mode.NONE) {
            sel = selBackup?.let { RectF(it) }
            mode = Mode.NONE
            invalidate()
            notifyChanged()
        }
    }

    private companion object {
        const val FLAG_L = 1
        const val FLAG_R = 2
        const val FLAG_T = 4
        const val FLAG_B = 8
        const val MIN_SIZE_PX = 6f
        const val MIN_CREATE_PX = 8f
        const val MAX_ZOOM = 8f
        const val Color_WHITE = -1 // 0xFFFFFFFF
    }
}
