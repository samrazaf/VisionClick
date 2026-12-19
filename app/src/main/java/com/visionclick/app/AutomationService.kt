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
import android.view.Display
import android.view.accessibility.AccessibilityEvent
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
    }

    lateinit var ui: OverlayController
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val shotExecutor = Executors.newSingleThreadExecutor()
    private var engineJob: Job? = null
    private var engine: ScenarioEngine? = null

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

    fun startScenario(id: String?) {
        if (isRunning) { ui.banner("Un scénario est déjà en cours.", OverlayController.Tone.WARN); return }
        val sc = Store.loadScenarios(this).firstOrNull { it.id == id } ?: Store.loadScenarios(this).firstOrNull()
        if (!showPanel()) return
        if (sc == null) { ui.banner("Aucun scénario à lancer.", OverlayController.Tone.ERROR); return }
        Store.setSelectedScenario(this, sc.id)
        ui.setScenarioName(sc.name)
        ui.setState(OverlayController.UiState.RUNNING)
        if (sc.lockOnStart) ui.setLocked(true)
        val eng = ScenarioEngine(this, ui, sc)
        engine = eng
        postNotification("Scénario en cours : ${sc.name}")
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
        ui.hideAsk()
        ui.setLocked(false)
        ui.setState(OverlayController.UiState.IDLE)
        ui.banner(message, OverlayController.Tone.OK)
        engine = null
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID)
    }

    fun stopScenario(message: String) {
        if (!isRunning) return
        engineJob?.cancel()
        engineJob = null
        engine = null
        ui.hideAsk()
        ui.setLocked(false)
        ui.setState(OverlayController.UiState.IDLE)
        ui.banner(message, OverlayController.Tone.WARN)
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID)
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

    // ------------------------------------------------------------ écran

    /** Capture l'écran (sans enregistrer de fichier). Renvoie null si impossible (écran protégé…). */
    suspend fun screenshot(): Bitmap? {
        for (attempt in 0 until 3) {
            val bmp = shotOnce()
            if (bmp != null) return bmp
            if (lastShotError != ERR_INTERVAL_TOO_SHORT) return null
            delay(700)   // Android limite à environ 1 capture par seconde
        }
        return null
    }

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

    /** Appui court au point (x, y) de l'écran. Le verrou tactile est traversé le temps du geste. */
    suspend fun tap(x: Int, y: Int): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        ui.setTouchThrough(true)
        val accepted = dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) {
                ui.setTouchThrough(false)
                if (cont.isActive) cont.resume(true)
            }

            override fun onCancelled(g: GestureDescription?) {
                ui.setTouchThrough(false)
                if (cont.isActive) cont.resume(false)
            }
        }, null)
        if (!accepted) {
            ui.setTouchThrough(false)
            if (cont.isActive) cont.resume(false)
        }
        cont.invokeOnCancellation { ui.setTouchThrough(false) }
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
