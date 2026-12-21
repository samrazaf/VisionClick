package com.visionclick.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.drawable.Icon
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import android.view.Display
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/**
 * Cœur de l'automatisation. Service d'accessibilité = seul moyen autorisé par Android pour
 *  - capturer l'écran d'une autre appli (takeScreenshot),
 *  - effectuer un appui sur l'écran (dispatchGesture),
 *  - savoir quelle appli est au premier plan (pour « revenir à l'application précédente »).
 */
class AutomationService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: AutomationService? = null
        const val ACTION_STOP = "com.visionclick.app.STOP_SCENARIO"
        private const val CHANNEL = "visionclick_scenario"
        private const val NOTIF_ID = 2402
        private const val ERR_INTERVAL_TOO_SHORT = 3
        const val ERR_SECURE_WINDOW = 6
        const val ERR_NO_PROJECTION = -1   // Android 10 : autorisation de capture absente
    }

    lateinit var ui: OverlayController
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val shotExecutor = Executors.newSingleThreadExecutor()
    private var engineJob: Job? = null
    private var engine: ScenarioEngine? = null
    private var currentScenario: Scenario? = null
    private var chainCount = 0
    private var chainJob: Job? = null
    private var recSteps = mutableListOf<Step>()
    private var recScenarioId = ""
    private var recLast = 0L

    @Volatile
    var lastShotError = 0

    // suivi des applications au premier plan (la plus récente en premier)
    private val history = mutableListOf<String>()
    @Volatile
    private var currentPkg: String? = null
    private val homePackages: Set<String> by lazy {
        packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo.packageName }.toSet()
    }

    val isRunning: Boolean get() = engineJob?.isActive == true

    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { stopScenario("Arrêté depuis la notification.") }
    }

    // ------------------------------------------------------------ cycle de vie

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        ui = OverlayController(this).also { c ->
            c.onStart = { startScenario(Store.selectedScenarioId(this)) }
            c.onPauseResume = { togglePause() }
            c.onStop = { stopScenario("Scénario arrêté.") }
            c.onPrevApp = { goToPreviousApp() }
            c.onRecordGesture = { x1, y1, x2, y2, swipe -> onRecorded(x1, y1, x2, y2, swipe) }
            c.onRecFinish = { finishRecording() }
            c.onRecUndo = { undoRecording() }
            c.onRecPrevApp = { addRecStep(Step(StepType.BACK_APP, seconds = 2)); goToPreviousApp() }
            c.onOpenApp = {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            c.onCycle = { delta -> cycleScenario(delta) }
            c.onClose = { if (!isRunning) c.hidePanel() }
        }
        ContextCompat.registerReceiver(this, stopReceiver, IntentFilter(ACTION_STOP), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == "com.android.systemui" || pkg.contains("inputmethod") || pkg in homePackages) return
        if (pkg == packageName) {
            // les fenêtres flottantes de VisionClick ne comptent pas : seule l'activité principale
            if (event.className?.toString()?.endsWith("MainActivity") == true) currentPkg = pkg
            return
        }
        currentPkg = pkg
        synchronized(history) {
            history.remove(pkg)
            history.add(0, pkg)
            while (history.size > 10) history.removeAt(history.lastIndex)
        }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        shutdown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }

    private fun shutdown() {
        instance = null
        engineJob?.cancel()
        runCatching { unregisterReceiver(stopReceiver) }
        if (::ui.isInitialized) ui.destroy()
        scope.cancel()
        shotExecutor.shutdown()
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID)
    }

    // ------------------------------------------------------------ pilotage

    fun showPanel(): Boolean {
        if (!ui.showPanel()) return false
        refreshScenarioName()
        return true
    }

    private fun refreshScenarioName() {
        val list = Store.loadScenarios(this)
        val sel = list.firstOrNull { it.id == Store.selectedScenarioId(this) } ?: list.firstOrNull()
        if (sel != null) Store.setSelectedScenario(this, sel.id)
        ui.setScenarioName(sel?.name ?: "Aucun scénario (crée-en un dans VisionClick)")
    }

    private fun cycleScenario(delta: Int) {
        val list = Store.loadScenarios(this)
        if (list.isEmpty()) { ui.banner("Aucun scénario enregistré.", OverlayController.Tone.WARN); return }
        val i = list.indexOfFirst { it.id == Store.selectedScenarioId(this) }.coerceAtLeast(0)
        val next = list[(i + delta + list.size) % list.size]
        Store.setSelectedScenario(this, next.id)
        ui.setScenarioName(next.name)
    }

    fun startScenario(id: String?, chained: Boolean = false) {
        if (isRunning) { ui.banner("Une tâche est déjà en cours.", OverlayController.Tone.WARN); return }
        if (ui.recording) { ui.banner("Termine d’abord l’enregistrement.", OverlayController.Tone.WARN); return }
        if (!chained) { chainCount = 0; chainJob?.cancel(); chainJob = null }
        val sc = Store.loadScenarios(this).firstOrNull { it.id == id } ?: Store.loadScenarios(this).firstOrNull()
        if (!showPanel()) return
        if (sc == null) { ui.banner("Aucune tâche à lancer.", OverlayController.Tone.ERROR); return }
        if (Build.VERSION.SDK_INT < 30 && Store.scenarioUsesColor(this, sc) && !ProjectionService.isActive) {
            ui.banner("Android 10 : cette tâche vérifie une couleur. Autorise la capture dans VisionClick (section 00).", OverlayController.Tone.ERROR)
            ui.setState(OverlayController.UiState.IDLE)
            return
        }
        currentScenario = sc
        Store.setSelectedScenario(this, sc.id)
        ui.setScenarioName(sc.name)
        ui.setState(OverlayController.UiState.RUNNING)
        ui.setLocked(sc.lockOnStart)
        val eng = ScenarioEngine(this, ui, sc)
        engine = eng
        postNotification("Tâche en cours : ${sc.name}")
        engineJob = scope.launch {
            val message = try {
                eng.run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Erreur : ${e.localizedMessage}"
            }
            finishScenario(message)
        }
    }

    private fun finishScenario(message: String) {
        val eng = engine
        val sc = currentScenario
        engine = null
        val nextId = when (eng?.outcome) {
            Outcome.DONE -> sc?.nextOnDone
            Outcome.FAILED -> sc?.nextOnFail
            else -> null
        } ?: ""
        val next = if (nextId.isNotBlank()) Store.loadScenarios(this).firstOrNull { it.id == nextId } else null
        ui.hideAsk()
        if (next != null && chainCount < 100) {
            chainCount++
            ui.banner("➡ $message — suite : « ${next.name} » dans 2 s", OverlayController.Tone.INFO)
            chainJob = scope.launch { delay(2000); startScenario(next.id, true) }
            return
        }
        ui.setLocked(false)
        ui.setState(OverlayController.UiState.IDLE)
        ui.banner(if (next != null) "$message (limite d’enchaînement atteinte)" else message, OverlayController.Tone.OK)
        chainCount = 0
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID)
    }

    fun stopScenario(message: String) {
        val chaining = chainJob?.isActive == true
        if (!isRunning && !chaining) return
        chainJob?.cancel(); chainJob = null; chainCount = 0
        engineJob?.cancel()
        engineJob = null
        engine = null
        ui.hideAsk()
        ui.setLocked(false)
        ui.setState(OverlayController.UiState.IDLE)
        ui.banner(message, OverlayController.Tone.WARN)
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID)
    }

    // ------------------------------------------------------------ enregistrement des actions

    fun startRecording(id: String) {
        if (isRunning) { ui.banner("Arrête d’abord la tâche en cours.", OverlayController.Tone.WARN); return }
        val sc = Store.loadScenarios(this).firstOrNull { it.id == id } ?: return
        if (!showPanel()) return
        recScenarioId = id
        recSteps = mutableListOf()
        recLast = 0L
        ui.setScenarioName(sc.name)
        ui.setRecording(true)
        ui.banner("⏺ Fais tes actions dans l’autre application : appuis et glissements sont mémorisés (avec les pauses).", OverlayController.Tone.INFO)
    }

    private fun recCount() = recSteps.count { it.type != StepType.WAIT }

    private fun addRecStep(step: Step) {
        val now = SystemClock.elapsedRealtime()
        if (recLast != 0L) {
            val gap = (now - recLast) / 1000
            if (gap >= 1) recSteps.add(Step(StepType.WAIT, seconds = gap.toInt().coerceIn(1, 60)))
        }
        recSteps.add(step)
        recLast = now
        ui.banner("⏺ ${recCount()} action(s) enregistrée(s)", OverlayController.Tone.OK)
    }

    private fun onRecorded(x1: Int, y1: Int, x2: Int, y2: Int, swipe: Boolean) {
        addRecStep(if (swipe) Step(StepType.SWIPE, x = x1, y = y1, x2 = x2, y2 = y2) else Step(StepType.TAP, x = x1, y = y1))
        // l'appui de l'utilisateur a été absorbé : on le rejoue pour que l'application le reçoive
        scope.launch { gesture(x1, y1, x2, y2, if (swipe) 300 else 60) }
    }

    private fun undoRecording() {
        if (recSteps.isEmpty()) return
        recSteps.removeAt(recSteps.lastIndex)
        if (recSteps.lastOrNull()?.type == StepType.WAIT) recSteps.removeAt(recSteps.lastIndex)
        recLast = 0L
        ui.banner("↶ Dernière action annulée (${recCount()} restante(s))", OverlayController.Tone.WARN)
    }

    private fun finishRecording() {
        val list = Store.loadScenarios(this)
        val sc = list.firstOrNull { it.id == recScenarioId }
        val n = recCount()
        if (sc != null && recSteps.isNotEmpty()) {
            sc.steps.addAll(recSteps)
            Store.saveScenarios(this, list)
        }
        recSteps = mutableListOf()
        ui.setRecording(false)
        ui.banner(if (n > 0) "✔ $n action(s) ajoutée(s) à « ${sc?.name} »" else "Rien d’enregistré.", OverlayController.Tone.OK)
    }

    private fun togglePause() {
        val e = engine ?: return
        e.paused = !e.paused
        ui.setState(if (e.paused) OverlayController.UiState.PAUSED else OverlayController.UiState.RUNNING)
        ui.banner(if (e.paused) "⏸ En pause" else "▶ Reprise", OverlayController.Tone.INFO)
    }

    // ------------------------------------------------------------ applications

    fun openApp(pkg: String): Boolean {
        val intent = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { startActivity(intent); true } catch (_: Exception) { false }
    }

    /** Application utilisée juste avant celle qui est affichée maintenant. */
    fun previousPackage(): String? = synchronized(history) {
        val cur = currentPkg
        if (cur != null && cur != packageName && history.firstOrNull() == cur) history.getOrNull(1) else history.firstOrNull()
    }

    fun goToPreviousApp(): Boolean {
        val pkg = previousPackage()
        val ok = pkg != null && openApp(pkg)
        ui.banner(
            if (ok) "↩ Retour à ${Describer(this).app(pkg!!)}" else "Aucune application précédente connue.",
            if (ok) OverlayController.Tone.INFO else OverlayController.Tone.WARN
        )
        return ok
    }

    // ------------------------------------------------------------ lecture des textes affichés

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** Cherche à l'écran un élément affichant ce texte (aucune capture d'écran). Renvoie sa zone, ou null. */
    fun findText(text: String): Rect? {
        val target = norm(text.lines().maxByOrNull { it.length } ?: text)
        if (target.length < 2) return null
        val root = rootInActiveWindow ?: return null
        var exact: Rect? = null
        var partial: Rect? = null
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (exact != null || depth > 40) return
            if (n.isVisibleToUser) {
                val label = norm((n.text ?: n.contentDescription)?.toString() ?: "")
                if (label.isNotEmpty()) {
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    if (!r.isEmpty) {
                        if (label == target) exact = r
                        else if (partial == null && label.contains(target) && label.length <= target.length * 3) partial = r
                    }
                }
            }
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                walk(c, depth + 1)
                @Suppress("DEPRECATION") c.recycle()
            }
        }
        try { walk(root, 0) } finally { @Suppress("DEPRECATION") root.recycle() }
        return exact ?: partial
    }

    // ------------------------------------------------------------ écran

    /** Capture l'écran (sans enregistrer de fichier). Renvoie null si impossible (écran protégé…). */
    suspend fun screenshot(): Bitmap? {
        if (Build.VERSION.SDK_INT < 30) {
            // Android 10 : pas de takeScreenshot(), on passe par la projection d'écran
            lastShotError = if (ProjectionService.isActive) 0 else ERR_NO_PROJECTION
            return ProjectionService.grab()
        }
        for (attempt in 0 until 3) {
            val bmp = shotOnce()
            if (bmp != null) return bmp
            if (lastShotError != ERR_INTERVAL_TOO_SHORT) return null
            delay(700)   // Android limite à environ 1 capture par seconde
        }
        return null
    }

    @RequiresApi(30)
    private suspend fun shotOnce(): Bitmap? = suspendCancellableCoroutine { cont ->
        lastShotError = 0
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, shotExecutor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    var bmp: Bitmap? = null
                    try {
                        val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        bmp = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        hw?.recycle()
                    } catch (_: Exception) {
                    } finally {
                        result.hardwareBuffer.close()
                    }
                    if (cont.isActive) cont.resume(bmp)
                }

                override fun onFailure(errorCode: Int) {
                    lastShotError = errorCode
                    if (cont.isActive) cont.resume(null)
                }
            })
        } catch (e: Exception) {
            if (cont.isActive) cont.resume(null)
        }
    }

    suspend fun tap(x: Int, y: Int): Boolean = gesture(x, y, x, y, 60)

    /**
     * Appui (x1 = x2, y1 = y2) ou glissement. La bulle et le verrou deviennent « non tactiles » le temps du geste ;
     * on attend que cela soit appliqué AVANT d'envoyer le geste, sinon il serait absorbé par ces fenêtres.
     * Si Android refuse le geste, on essaie un clic « accessibilité » sur l'élément cliquable sous le point.
     */
    suspend fun gesture(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
        ui.setTouchThrough(true)
        try {
            delay(150)
            val ok = dispatchOnce(x1, y1, x2, y2, durationMs)
            if (!ok && x1 == x2 && y1 == y2) return clickNodeAt(x1, y1)
            return ok
        } finally {
            ui.setTouchThrough(false)
        }
    }

    private suspend fun dispatchOnce(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val path = Path().apply {
                moveTo(x1.toFloat(), y1.toFloat())
                if (x1 != x2 || y1 != y2) lineTo(x2.toFloat(), y2.toFloat())
            }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
                .build()
            val accepted = dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                override fun onCancelled(g: GestureDescription?) { if (cont.isActive) cont.resume(false) }
            }, null)
            if (!accepted && cont.isActive) cont.resume(false)
        }

    /** Plan B : ACTION_CLICK sur le plus petit élément cliquable contenant le point. */
    @Suppress("DEPRECATION")
    private fun clickNodeAt(x: Int, y: Int): Boolean {
        val root = rootInActiveWindow ?: return false
        var best: AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 40) return
            val r = Rect()
            n.getBoundsInScreen(r)
            if (n.isVisibleToUser && n.isClickable && r.contains(x, y)) {
                val area = r.width().toLong() * r.height()
                if (area < bestArea) { best?.recycle(); best = AccessibilityNodeInfo.obtain(n); bestArea = area }
            }
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                walk(c, depth + 1)
                c.recycle()
            }
        }
        try { walk(root, 0) } finally { root.recycle() }
        val target = best ?: return false
        val ok = target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        target.recycle()
        return ok
    }

    // ------------------------------------------------------------ notification

    private fun postNotification(message: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Scénarios VisionClick", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getBroadcast(
            this, 0, Intent(ACTION_STOP).setPackage(packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("VisionClick")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "ARRÊTER", stop
                ).build()
            )
            .build()
        nm.notify(NOTIF_ID, n)
    }
}
