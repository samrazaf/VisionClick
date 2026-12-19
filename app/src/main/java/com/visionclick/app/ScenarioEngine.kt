package com.visionclick.app

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import com.visionclick.app.OverlayController.Tone as T
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min

/**
 * Exécute un scénario étape par étape. Tourne sur le thread principal ; les calculs lourds
 * (comparaison d'images) sont déplacés sur Dispatchers.Default.
 */
class ScenarioEngine(
    private val svc: AutomationService,
    private val ui: OverlayController,
    private val sc: Scenario
) {
    @Volatile
    var paused = false

    private val desc = Describer(svc)
    private val templates = Store.loadTemplates(svc).associateBy { it.id }
    private val bitmaps = HashMap<String, Bitmap?>()
    private val attempts = HashMap<Int, Int>()
    private var endMessage = "Scénario terminé."

    private sealed class Flow {
        object Next : Flow()
        object Stop : Flow()
        object Retry : Flow()
        data class Goto(val index: Int) : Flow()
    }

    private enum class ClickOutcome { CLICKED, SKIPPED, STOPPED, FAILED }

    private companion object {
        const val MAX_STEPS_EXECUTED = 1000     // garde-fou contre les boucles infinies
        const val POLL_MS = 1200L               // Android limite les captures à ~1 par seconde
    }

    suspend fun run(): String {
        if (sc.steps.isEmpty()) return "Ce scénario ne contient aucune étape."
        val rounds = sc.repeat.coerceIn(1, 999)
        var executed = 0
        for (round in 1..rounds) {
            attempts.clear()
            var i = 0
            while (i < sc.steps.size) {
                if (++executed > MAX_STEPS_EXECUTED) return "Arrêt de sécurité : $MAX_STEPS_EXECUTED étapes exécutées."
                when (val flow = runStep(i, round, rounds)) {
                    Flow.Next -> i++
                    Flow.Stop -> return endMessage
                    Flow.Retry -> {}
                    is Flow.Goto -> i = flow.index.coerceIn(0, sc.steps.size)
                }
            }
        }
        return "Terminé : $rounds tour(s) effectué(s)."
    }

    // ============================================================== étapes

    private suspend fun runStep(i: Int, round: Int, rounds: Int): Flow {
        val s = sc.steps[i]
        val head = "Étape ${i + 1}/${sc.steps.size}" + if (rounds > 1) " · tour $round/$rounds" else ""
        return when (s.type) {
            StepType.WAIT -> {
                ui.showStep("$head · Attente", null, null, null)
                waitSeconds(s.seconds, "Attente")
                Flow.Next
            }
            StepType.OPEN_APP -> {
                ui.showStep("$head · Ouvrir une application", desc.simple(s), null, null)
                if (svc.openApp(s.pkg)) ui.banner("📲 ${desc.app(s.pkg)} ouverte", T.INFO)
                else ui.banner("⚠ Impossible d’ouvrir ${desc.app(s.pkg)}", T.ERROR)
                waitSeconds(max(s.seconds, 1), "Chargement")
                Flow.Next
            }
            StepType.BACK_APP -> {
                ui.showStep("$head · Application précédente", desc.simple(s), null, null)
                svc.goToPreviousApp()
                waitSeconds(max(s.seconds, 1), "Chargement")
                Flow.Next
            }
            StepType.CONDITION -> runCondition(i, s, head)
        }
    }

    private suspend fun runCondition(i: Int, s: Step, head: String): Flow {
        val t = templates[s.templateId]
        if (t == null) {
            ui.showStep("$head · Condition", "Bouton introuvable dans les modèles", null, null)
            ui.banner("⚠ Modèle supprimé : étape ignorée", T.ERROR)
            sleepMs(1500)
            return Flow.Next
        }
        ui.showStep("$head · Condition", desc.ifLine(s), desc.thenLine(s), desc.elseLine(s))

        val deadline = SystemClock.elapsedRealtime() + s.timeoutSec * 1000L
        var res: MatchResult
        while (true) {
            ui.banner("🔎 Recherche de « ${t.displayName} »…", T.INFO)
            res = detect(t)
            if (res.found) break
            val left = (deadline - SystemClock.elapsedRealtime()) / 1000
            if (left <= 0) break
            ui.banner("⏳ « ${t.displayName} » pas encore affiché — encore ${left} s d’attente", T.WARN)
            sleepMs(POLL_MS)
        }

        return if (res.found) {
            attempts.remove(i)
            ui.highlightBranch(OverlayController.Branch.THEN)
            ui.banner("✔ TROUVÉ (${(res.score * 100).toInt()} %, ${res.method}) → ALORS", T.OK)
            res.rect?.let { ui.showHighlight(it, "${t.displayName} ✔", true) }
            sleepMs(900)
            runActions(s.then, i, s, res, t)
        } else {
            ui.highlightBranch(OverlayController.Branch.ELSE)
            val why = if (svc.lastShotError == AutomationService.ERR_SECURE_WINDOW) " (écran protégé)" else ""
            ui.banner("✖ NON TROUVÉ$why → SINON", T.WARN)
            sleepMs(900)
            runActions(s.otherwise, i, s, res, t)
        }
    }

    private suspend fun runActions(list: List<Action>, i: Int, s: Step, found: MatchResult, t: ButtonTemplate): Flow {
        for (a in list) {
            when (a.kind) {
                ActionKind.CLICK_FOUND -> {
                    val r = found.rect
                    if (!found.found || r == null) {
                        ui.banner("Rien à cliquer : bouton absent", T.WARN)
                    } else {
                        when (doClick(r, t.displayName, s.confirm)) {
                            ClickOutcome.STOPPED -> { endMessage = "Arrêté pendant la confirmation."; return Flow.Stop }
                            else -> {}
                        }
                    }
                }
                ActionKind.CLICK_TEMPLATE -> {
                    val t2 = templates[a.templateId]
                    if (t2 == null) {
                        ui.banner("⚠ Modèle introuvable pour ce clic", T.ERROR)
                    } else {
                        val r2 = findWithin(t2, 4)
                        val rect = r2.rect
                        if (r2.found && rect != null) {
                            ui.showHighlight(rect, t2.displayName, true)
                            when (doClick(rect, t2.displayName, s.confirm)) {
                                ClickOutcome.STOPPED -> { endMessage = "Arrêté pendant la confirmation."; return Flow.Stop }
                                else -> {}
                            }
                        } else {
                            ui.banner("✖ « ${t2.displayName} » introuvable : clic ignoré", T.WARN)
                            sleepMs(900)
                        }
                    }
                }
                ActionKind.WAIT -> waitSeconds(a.seconds, "Attente")
                ActionKind.RETRY -> {
                    val n = (attempts[i] ?: 0) + 1
                    attempts[i] = n
                    if (n > a.maxRetries) {
                        endMessage = "« ${t.displayName} » toujours absent après ${a.maxRetries} nouvelles vérifications."
                        return Flow.Stop
                    }
                    ui.banner("🔁 Nouvelle vérification $n/${a.maxRetries}", T.INFO)
                    sleepMs(700)
                    return Flow.Retry
                }
                ActionKind.CONTINUE -> return Flow.Next
                ActionKind.STOP -> { endMessage = "Arrêt demandé par une règle du scénario."; return Flow.Stop }
                ActionKind.GOTO -> return Flow.Goto(a.stepIndex - 1)
                ActionKind.OPEN_APP -> {
                    if (svc.openApp(a.pkg)) ui.banner("📲 ${desc.app(a.pkg)} ouverte", T.INFO)
                    else ui.banner("⚠ Impossible d’ouvrir ${desc.app(a.pkg)}", T.ERROR)
                    waitSeconds(max(a.seconds, 2), "Chargement")
                }
                ActionKind.BACK_APP -> {
                    svc.goToPreviousApp()
                    waitSeconds(2, "Chargement")
                }
            }
        }
        return Flow.Next
    }

    // ============================================================ détection

    /** Cherche pendant `seconds` secondes au plus. */
    private suspend fun findWithin(t: ButtonTemplate, seconds: Int): MatchResult {
        val deadline = SystemClock.elapsedRealtime() + seconds * 1000L
        var r: MatchResult
        while (true) {
            ui.banner("🔎 Recherche de « ${t.displayName} »…", T.INFO)
            r = detect(t)
            if (r.found || SystemClock.elapsedRealtime() >= deadline) return r
            sleepMs(POLL_MS)
        }
    }

    private suspend fun detect(t: ButtonTemplate): MatchResult {
        awaitNotPaused()
        var shot: Bitmap? = null
        try {
            ui.setCaptureMode(true)
            delay(120)                       // laisse le temps à la bulle de disparaître de l'écran
            shot = svc.screenshot()
        } finally {
            ui.setCaptureMode(false)
        }
        val bmp = shot ?: run {
            ui.banner("⚠ Capture impossible (code ${svc.lastShotError})", T.ERROR)
            return Matcher.NOT_FOUND
        }
        try {
            val tb = bitmaps.getOrPut(t.id) { Store.loadTemplateBitmap(svc, t.id) }
            var r = Matcher.NOT_FOUND
            if (tb != null) {
                r = withContext(Dispatchers.Default) { Matcher.findImage(bmp, tb, t.hint, t.threshold, t.colorInt) }
            }
            if (!r.found && t.useOcr && Matcher.usableText(t.text)) {
                val o = Ocr.find(bmp, t.text)
                if (o.found) r = o
            }
            return r
        } finally {
            bmp.recycle()
        }
    }

    // ================================================================ clic

    private suspend fun doClick(rect: Rect, label: String, confirm: Boolean): ClickOutcome {
        if (confirm) {
            when (ask("Cliquer sur « $label » ?")) {
                OverlayController.Choice.SKIP -> { ui.banner("Clic passé", T.WARN); return ClickOutcome.SKIPPED }
                OverlayController.Choice.STOP -> return ClickOutcome.STOPPED
                OverlayController.Choice.CONFIRM -> {}
            }
        }
        awaitNotPaused()
        val ok = svc.tap(rect.centerX(), rect.centerY())
        ui.banner(if (ok) "👆 Clic sur « $label »" else "⚠ Clic refusé par Android", if (ok) T.OK else T.ERROR)
        sleepMs(700)
        return if (ok) ClickOutcome.CLICKED else ClickOutcome.FAILED
    }

    private suspend fun ask(question: String): OverlayController.Choice = suspendCancellableCoroutine { cont ->
        ui.showAsk(question, 20_000) { choice -> if (cont.isActive) cont.resume(choice) }
        cont.invokeOnCancellation { ui.hideAsk() }
    }

    // ============================================================== temps

    private suspend fun waitSeconds(seconds: Int, label: String) {
        for (left in seconds downTo 1) {
            ui.banner("⏱ $label : $left s", T.INFO)
            sleepMs(1000)
        }
    }

    /** Pause l'écoulement du temps tant que le scénario est en pause. */
    private suspend fun sleepMs(ms: Long) {
        var left = ms
        while (left > 0) {
            val step = min(left, 100L)
            delay(step)
            if (!paused) left -= step
        }
    }

    private suspend fun awaitNotPaused() {
        while (paused) delay(100)
    }
}
