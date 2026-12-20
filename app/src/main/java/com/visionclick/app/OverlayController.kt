package com.visionclick.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Tout ce qui est dessiné PAR-DESSUS les autres applications :
 *  - la bulle de contrôle (démarrer / pause / stop / verrouiller / app précédente) qui affiche
 *    très visiblement la condition en cours (SI … ALORS … SINON …) et son résultat ;
 *  - un cadre vert/orange autour du bouton trouvé ;
 *  - le verrouillage tactile : une couche invisible plein écran qui absorbe les touches.
 * Doit être utilisé uniquement depuis le thread principal.
 */
class OverlayController(private val ctx: Context) {

    enum class UiState { IDLE, RUNNING, PAUSED }
    enum class Branch { NONE, THEN, ELSE }
    enum class Tone { INFO, OK, WARN, ERROR }
    enum class Choice { CONFIRM, SKIP, STOP }

    var onStart: () -> Unit = {}
    var onPauseResume: () -> Unit = {}
    var onStop: () -> Unit = {}
    var onPrevApp: () -> Unit = {}
    var onOpenApp: () -> Unit = {}
    var onCycle: (Int) -> Unit = {}
    var onClose: () -> Unit = {}
    var onRecordGesture: (Int, Int, Int, Int, Boolean) -> Unit = { _, _, _, _, _ -> }
    var onRecFinish: () -> Unit = {}
    var onRecUndo: () -> Unit = {}
    var onRecPrevApp: () -> Unit = {}

    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = ctx.resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())
    private fun dp(v: Int) = (v * density).toInt()

    var locked = false
        private set
    private var state = UiState.IDLE
    private var collapsed = false
    private var captureMode = false
    private var panelAttached = false
    private var lockAttached = false
    private var recAttached = false
    var recording = false
        private set
    private var highlightAttached = false

    private val overlayType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    // ------------------------------------------------------------ helpers UI

    private fun bg(color: Int, radius: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != 0) setStroke(dp(2), stroke)
    }

    private fun text(size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(ctx).apply {
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(null, Typeface.BOLD)
        setPadding(dp(6), dp(3), dp(6), dp(3))
    }

    private fun button(label: String, color: Int, onClick: () -> Unit) = Button(ctx).apply {
        text = label
        isAllCaps = false
        textSize = 12f
        setTextColor(Color.WHITE)
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(dp(6), dp(4), dp(6), dp(4))
        background = bg(color, 8)
        layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(4); topMargin = dp(3) }
        setOnClickListener { onClick() }
    }

    private fun row() = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    // ------------------------------------------------------------ la bulle

    private val dot = text(16f, Color.GRAY)
    private val title = text(14f, Color.WHITE, true).apply { text = "VisionClick" }
    private val collapseBtn = text(18f).apply { text = "▾"; setOnClickListener { collapsed = !collapsed; text = if (collapsed) "▸" else "▾"; refresh() } }
    private val closeBtn = text(18f).apply { text = "✕"; setOnClickListener { onClose() } }

    private val header = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(dot)
        addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(collapseBtn)
        addView(closeBtn)
    }

    private val scenarioName = text(13f, 0xFFE2E8F0.toInt(), true).apply { text = "Aucun scénario"; gravity = Gravity.CENTER }
    private val scenarioRow = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(text(20f).apply { text = "◀"; setOnClickListener { onCycle(-1) } })
        addView(scenarioName, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(text(20f).apply { text = "▶"; setOnClickListener { onCycle(1) } })
    }

    private val stepText = text(13f, 0xFF93C5FD.toInt(), true)
    private val ifText = text(14f, Color.WHITE, true)
    private val thenText = text(13f, 0xFFBBF7D0.toInt())
    private val elseText = text(13f, 0xFFFDE68A.toInt())
    private val banner = text(15f, Color.WHITE, true).apply {
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = bg(0xFF2866B2.toInt(), 8)
        text = "Prêt."
    }

    private val body = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addView(stepText); addView(ifText); addView(thenText); addView(elseText)
        addView(banner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
    }

    // confirmation avant un clic
    private val askText = text(14f, Color.WHITE, true)
    private var askCallback: ((Choice) -> Unit)? = null
    private val askTimeout = Runnable { finishAsk(Choice.SKIP) }
    private val askBox = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = bg(0xFF7C2D12.toInt(), 10, 0xFFFB923C.toInt())
        setPadding(dp(6), dp(6), dp(6), dp(6))
        visibility = View.GONE
        addView(askText)
        addView(row().apply {
            addView(button("✔ CONFIRMER", 0xFF16A34A.toInt()) { finishAsk(Choice.CONFIRM) })
            addView(button("Passer", 0xFF475569.toInt()) { finishAsk(Choice.SKIP) })
            addView(button("■ Stop", 0xFFDC2626.toInt()) { finishAsk(Choice.STOP) })
        })
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) }
    }

    private val startPauseBtn = button("▶ Démarrer", 0xFF16A34A.toInt()) {
        if (state == UiState.IDLE) onStart() else onPauseResume()
    }
    private val stopBtn = button("■ Stop", 0xFFDC2626.toInt()) { onStop() }
    private val lockBtn = button("🔒 Verrouiller", 0xFFB45309.toInt()) { setLocked(true) }
    private val prevBtn = button("↩ Appli préc.", 0xFF475569.toInt()) { onPrevApp() }
    private val openBtn = button("Ouvrir VC", 0xFF475569.toInt()) { onOpenApp() }
    private val controls = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addView(row().apply { addView(startPauseBtn); addView(stopBtn) })
        addView(row().apply { addView(lockBtn); addView(prevBtn); addView(openBtn) })
    }

    private val recControls = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        addView(row().apply {
            addView(button("■ Terminer", 0xFF16A34A.toInt()) { onRecFinish() })
            addView(button("↶ Annuler la dernière", 0xFF475569.toInt()) { onRecUndo() })
        })
        addView(row().apply { addView(button("↩ Appli préc. (enregistrée)", 0xFF475569.toInt()) { onRecPrevApp() }) })
    }

    private val unlockRunnable = Runnable { setLocked(false) }
    private val unlockBtn = Button(ctx).apply {
        isAllCaps = false
        textSize = 13f
        setTextColor(Color.WHITE)
        background = bg(0xFFB45309.toInt(), 8)
        text = "🔓 Maintenir 1,5 s pour déverrouiller"
        visibility = View.GONE
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply { topMargin = dp(4) }
        setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { handler.postDelayed(unlockRunnable, 1500); text = "🔓 Maintiens… ne lâche pas" }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(unlockRunnable); text = "🔓 Maintenir 1,5 s pour déverrouiller"
                }
            }
            true
        }
    }

    private val panel = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = bg(0xF2101828.toInt(), 14, 0xFF3867D6.toInt())
        setPadding(dp(8), dp(6), dp(8), dp(8))
        addView(header)
        addView(scenarioRow)
        addView(body)
        addView(askBox)
        addView(controls)
        addView(recControls)
        addView(unlockBtn)
    }

    private val panelParams = WindowManager.LayoutParams(
        dp(310), ViewGroup.LayoutParams.WRAP_CONTENT, overlayType,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START; x = dp(8); y = dp(90) }

    init {
        // La bulle se déplace en faisant glisser son en-tête.
        header.setOnTouchListener(object : View.OnTouchListener {
            var sx = 0f; var sy = 0f; var ox = 0; var oy = 0
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = panelParams.x; oy = panelParams.y }
                    MotionEvent.ACTION_MOVE -> {
                        panelParams.x = ox + (e.rawX - sx).toInt()
                        panelParams.y = oy + (e.rawY - sy).toInt()
                        if (panelAttached) wm.updateViewLayout(panel, panelParams)
                    }
                }
                return true
            }
        })
        refresh()
    }

    // ---------------------------------------------- verrouillage tactile

    private inner class LockView : View(ctx) {
        private val p = Paint().apply { style = Paint.Style.STROKE; strokeWidth = dp(4).toFloat(); color = 0xCCF59E0B.toInt() }
        override fun onDraw(canvas: Canvas) {
            val h = p.strokeWidth / 2
            canvas.drawRect(h, h, width - h, height - h, p)
        }
        override fun onTouchEvent(event: MotionEvent): Boolean = true   // absorbe toutes les touches
    }

    private val lockView = LockView()
    private val lockParams = WindowManager.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, overlayType,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }

    // ---------------------------------------------- enregistrement des actions

    private inner class RecordView : View(ctx) {
        private val p = Paint().apply { style = Paint.Style.STROKE; strokeWidth = dp(4).toFloat(); color = 0xCCDC2626.toInt() }
        private var sx = 0f
        private var sy = 0f
        override fun onDraw(canvas: Canvas) {
            val h = p.strokeWidth / 2
            canvas.drawRect(h, h, width - h, height - h, p)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY }
                MotionEvent.ACTION_UP -> {
                    val dx = e.rawX - sx
                    val dy = e.rawY - sy
                    val swipe = kotlin.math.hypot(dx.toDouble(), dy.toDouble()) > dp(24)
                    onRecordGesture(sx.toInt(), sy.toInt(), e.rawX.toInt(), e.rawY.toInt(), swipe)
                }
            }
            return true
        }
    }

    private val recordView = RecordView()
    private val recordParams = WindowManager.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, overlayType,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }

    // ---------------------------------------------- cadre autour du bouton

    private inner class HighlightView : View(ctx) {
        var rect: Rect? = null
        var label = ""
        var ok = true
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(4).toFloat() }
        private val fill = Paint().apply { style = Paint.Style.FILL }
        private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = dp(14).toFloat(); typeface = Typeface.DEFAULT_BOLD }
        private val txtBg = Paint()
        private val loc = IntArray(2)
        override fun onDraw(canvas: Canvas) {
            val r = rect ?: return
            getLocationOnScreen(loc)
            val l = (r.left - loc[0]).toFloat(); val t = (r.top - loc[1]).toFloat()
            val rr = (r.right - loc[0]).toFloat(); val b = (r.bottom - loc[1]).toFloat()
            val color = if (ok) 0xFF22C55E.toInt() else 0xFFF59E0B.toInt()
            stroke.color = color
            fill.color = (color and 0x00FFFFFF) or 0x33000000
            canvas.drawRect(l, t, rr, b, fill)
            canvas.drawRect(l, t, rr, b, stroke)
            val tw = txt.measureText(label)
            val ty = if (t > dp(30)) t - dp(8).toFloat() else b + dp(22).toFloat()
            txtBg.color = color
            canvas.drawRect(l, ty - dp(18), l + tw + dp(12), ty + dp(6), txtBg)
            canvas.drawText(label, l + dp(6), ty, txt)
        }
    }

    private val highlightView = HighlightView().apply { visibility = View.GONE }
    private val highlightParams = WindowManager.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, overlayType,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
    private val clearHighlight = Runnable { highlightView.visibility = View.GONE }

    // ===================================================================== API

    fun canDraw(): Boolean = Settings.canDrawOverlays(ctx)

    fun showPanel(): Boolean {
        if (!canDraw()) return false
        if (!panelAttached) {
            wm.addView(panel, panelParams)
            panelAttached = true
        }
        refresh()
        return true
    }

    fun hidePanel() {
        if (panelAttached) { runCatching { wm.removeView(panel) }; panelAttached = false }
    }

    val isPanelVisible: Boolean get() = panelAttached

    fun setState(s: UiState) { state = s; refresh() }

    fun setScenarioName(n: String) { scenarioName.text = n }

    fun showStep(head: String, ifLine: String?, thenLine: String?, elseLine: String?) {
        stepText.text = head
        fun set(v: TextView, s: String?) { v.text = s ?: ""; v.visibility = if (s == null) View.GONE else View.VISIBLE }
        set(ifText, ifLine); set(thenText, thenLine); set(elseText, elseLine)
        highlightBranch(Branch.NONE)
    }

    fun highlightBranch(b: Branch) {
        thenText.background = if (b == Branch.THEN) bg(0xAA15803D.toInt(), 6, 0xFF22C55E.toInt()) else null
        elseText.background = if (b == Branch.ELSE) bg(0xAAB45309.toInt(), 6, 0xFFF59E0B.toInt()) else null
        thenText.setTypeface(null, if (b == Branch.THEN) Typeface.BOLD else Typeface.NORMAL)
        elseText.setTypeface(null, if (b == Branch.ELSE) Typeface.BOLD else Typeface.NORMAL)
        thenText.alpha = if (b == Branch.ELSE) 0.45f else 1f
        elseText.alpha = if (b == Branch.THEN) 0.45f else 1f
    }

    fun banner(msg: String, tone: Tone = Tone.INFO) {
        banner.text = msg
        banner.background = bg(
            when (tone) {
                Tone.INFO -> 0xFF2866B2.toInt()
                Tone.OK -> 0xFF16A34A.toInt()
                Tone.WARN -> 0xFFD97706.toInt()
                Tone.ERROR -> 0xFFDC2626.toInt()
            }, 8
        )
    }

    fun showAsk(question: String, timeoutMs: Long, cb: (Choice) -> Unit) {
        askCallback = cb
        askText.text = question
        askBox.visibility = View.VISIBLE
        handler.removeCallbacks(askTimeout)
        handler.postDelayed(askTimeout, timeoutMs)
        collapsed = false; collapseBtn.text = "▾"
        refresh()
    }

    private fun finishAsk(c: Choice) {
        val cb = askCallback
        hideAsk()
        cb?.invoke(c)
    }

    fun hideAsk() {
        handler.removeCallbacks(askTimeout)
        askCallback = null
        askBox.visibility = View.GONE
    }

    fun setLocked(on: Boolean) {
        if (on == locked) return
        locked = on
        handler.removeCallbacks(unlockRunnable)
        if (on) {
            if (!lockAttached && canDraw()) {
                lockView.alpha = if (captureMode) 0f else 1f
                wm.addView(lockView, lockParams)
                lockAttached = true
            }
            // la bulle doit rester AU-DESSUS du verrou pour rester utilisable
            if (panelAttached) { runCatching { wm.removeView(panel) }; wm.addView(panel, panelParams) }
        } else if (lockAttached) {
            runCatching { wm.removeView(lockView) }
            lockAttached = false
        }
        refresh()
    }

    fun setRecording(on: Boolean) {
        if (on == recording) return
        recording = on
        if (on) {
            if (!recAttached && canDraw()) { wm.addView(recordView, recordParams); recAttached = true }
            if (panelAttached) { runCatching { wm.removeView(panel) }; wm.addView(panel, panelParams) }
        } else if (recAttached) {
            runCatching { wm.removeView(recordView) }
            recAttached = false
        }
        refresh()
    }

    /** Masque la bulle, le cadre et le verrou le temps d'une capture, pour qu'ils n'apparaissent pas dessus. */
    fun setCaptureMode(on: Boolean) {
        captureMode = on
        val a = if (on) 0f else 1f
        panel.alpha = a
        lockView.alpha = a
        recordView.alpha = a
        highlightView.alpha = a
    }

    /** Laisse passer les touches (le temps d'un clic automatique), à travers verrou ET bulle. */
    fun setTouchThrough(on: Boolean) {
        fun apply(p: WindowManager.LayoutParams, v: View, attached: Boolean) {
            p.flags = if (on) p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            else p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (attached) runCatching { wm.updateViewLayout(v, p) }
        }
        apply(panelParams, panel, panelAttached)
        apply(lockParams, lockView, lockAttached)
        apply(recordParams, recordView, recAttached)
    }

    fun showHighlight(rect: Rect, label: String, ok: Boolean, durationMs: Long = 1600) {
        if (!canDraw()) return
        if (!highlightAttached) {
            wm.addView(highlightView, highlightParams)
            highlightAttached = true
        }
        highlightView.rect = Rect(rect)
        highlightView.label = label
        highlightView.ok = ok
        highlightView.alpha = if (captureMode) 0f else 1f
        highlightView.visibility = View.VISIBLE
        highlightView.invalidate()
        handler.removeCallbacks(clearHighlight)
        handler.postDelayed(clearHighlight, durationMs)
    }

    fun destroy() {
        handler.removeCallbacksAndMessages(null)
        if (panelAttached) runCatching { wm.removeView(panel) }
        if (lockAttached) runCatching { wm.removeView(lockView) }
        if (recAttached) runCatching { wm.removeView(recordView) }
        recAttached = false; recording = false
        if (highlightAttached) runCatching { wm.removeView(highlightView) }
        panelAttached = false; lockAttached = false; highlightAttached = false; locked = false
    }

    // =================================================================== interne

    private fun refresh() {
        dot.setTextColor(
            when (state) {
                UiState.RUNNING -> 0xFF22C55E.toInt()
                UiState.PAUSED -> 0xFFF59E0B.toInt()
                UiState.IDLE -> Color.GRAY
            }
        )
        title.text = if (locked) "VisionClick 🔒" else if (recording) "VisionClick ⏺ Enregistrement" else "VisionClick"
        startPauseBtn.text = when (state) {
            UiState.IDLE -> "▶ Démarrer"
            UiState.RUNNING -> "⏸ Pause"
            UiState.PAUSED -> "▶ Reprendre"
        }
        stopBtn.visibility = if (state == UiState.IDLE) View.GONE else View.VISIBLE
        scenarioRow.visibility = if (state == UiState.IDLE && !locked && !recording) View.VISIBLE else View.GONE
        closeBtn.visibility = if (state == UiState.IDLE && !recording) View.VISIBLE else View.GONE
        body.visibility = if (collapsed) View.GONE else View.VISIBLE
        controls.visibility = if (locked || recording) View.GONE else View.VISIBLE
        recControls.visibility = if (recording) View.VISIBLE else View.GONE
        unlockBtn.visibility = if (locked) View.VISIBLE else View.GONE
    }
}
