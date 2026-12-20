package com.visionclick.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/** Nombre maximum de captures conservées (et par série). */
const val MAX_CAPTURES = 50

// ============================================================ modèles de boutons

data class ButtonTemplate(
    val id: String,
    var name: String,
    val text: String,
    val color: String,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val savedAt: Long,
    var useText: Boolean = true,        // retrouver le bouton grâce à son texte affiché
    var useColor: Boolean = false,      // vérifier la couleur à l'emplacement (nécessite une capture brève)
    var usePosition: Boolean = false,   // si le texte est introuvable : utiliser la position enregistrée
    var colorTolerance: Int = 60        // écart de couleur accepté (0 à 441)
) {
    val hint: Rect get() = Rect(x, y, x + width, y + height)
    val colorInt: Int get() = try { Color.parseColor(color) } catch (_: Exception) { Color.GRAY }
    val displayName: String get() = name.ifBlank { text.ifBlank { "Bouton" } }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("text", text).put("color", color)
        .put("x", x).put("y", y).put("width", width).put("height", height).put("savedAt", savedAt)
        .put("useText", useText).put("useColor", useColor).put("usePosition", usePosition)
        .put("colorTolerance", colorTolerance)

    companion object {
        fun fromJson(o: JSONObject): ButtonTemplate {
            val savedAt = o.optLong("savedAt", System.currentTimeMillis())
            val text = o.optString("text")
            val usable = Matcher.usableText(text)
            return ButtonTemplate(
                id = o.optString("id").ifBlank { "t$savedAt" },
                name = o.optString("name").ifBlank { text },
                text = text,
                color = o.optString("color", "#000000"),
                x = o.optInt("x"), y = o.optInt("y"),
                width = o.optInt("width"), height = o.optInt("height"),
                savedAt = savedAt,
                useText = o.optBoolean("useText", usable),
                useColor = o.optBoolean("useColor", !usable),
                usePosition = o.optBoolean("usePosition", !usable),
                colorTolerance = o.optInt("colorTolerance", 60)
            )
        }
    }
}

// ================================================================== scénarios

enum class ActionKind { CLICK_FOUND, CLICK_TEMPLATE, WAIT, RETRY, CONTINUE, STOP, GOTO, OPEN_APP, BACK_APP }

/** Une action exécutée dans la branche ALORS ou SINON d'une condition. */
data class Action(
    var kind: ActionKind,
    var seconds: Int = 5,
    var templateId: String = "",
    var pkg: String = "",
    var stepIndex: Int = 1,        // numéro d'étape tel qu'affiché (1, 2, 3…)
    var maxRetries: Int = 3
) {
    fun toJson(): JSONObject = JSONObject().put("kind", kind.name).put("seconds", seconds)
        .put("templateId", templateId).put("pkg", pkg).put("stepIndex", stepIndex).put("maxRetries", maxRetries)

    companion object {
        fun fromJson(o: JSONObject) = Action(
            kind = runCatching { ActionKind.valueOf(o.optString("kind")) }.getOrDefault(ActionKind.CONTINUE),
            seconds = o.optInt("seconds", 5), templateId = o.optString("templateId"),
            pkg = o.optString("pkg"), stepIndex = o.optInt("stepIndex", 1), maxRetries = o.optInt("maxRetries", 3)
        )
    }
}

enum class StepType { WAIT, CONDITION, OPEN_APP, BACK_APP, TAP, SWIPE }

data class Step(
    var type: StepType,
    var seconds: Int = 3,            // WAIT : durée ; OPEN_APP / BACK_APP : temps laissé à l'appli pour s'afficher
    var templateId: String = "",     // CONDITION : bouton cherché
    var timeoutSec: Int = 0,         // CONDITION : attendre jusqu'à N s que le bouton apparaisse
    var confirm: Boolean = false,    // CONDITION : demander confirmation avant chaque clic
    var pkg: String = "",            // OPEN_APP
    var x: Int = 0,                  // TAP / SWIPE : point de départ
    var y: Int = 0,
    var x2: Int = 0,                 // SWIPE : point d'arrivée
    var y2: Int = 0,
    val then: MutableList<Action> = mutableListOf(),
    val otherwise: MutableList<Action> = mutableListOf()
) {
    fun toJson(): JSONObject = JSONObject().put("type", type.name).put("seconds", seconds)
        .put("templateId", templateId).put("timeoutSec", timeoutSec).put("confirm", confirm).put("pkg", pkg)
        .put("x", x).put("y", y).put("x2", x2).put("y2", y2)
        .put("then", JSONArray().also { a -> then.forEach { a.put(it.toJson()) } })
        .put("else", JSONArray().also { a -> otherwise.forEach { a.put(it.toJson()) } })

    companion object {
        fun fromJson(o: JSONObject): Step {
            val s = Step(
                type = runCatching { StepType.valueOf(o.optString("type")) }.getOrDefault(StepType.WAIT),
                seconds = o.optInt("seconds", 3), templateId = o.optString("templateId"),
                timeoutSec = o.optInt("timeoutSec", 0), confirm = o.optBoolean("confirm", false),
                pkg = o.optString("pkg"),
                x = o.optInt("x"), y = o.optInt("y"), x2 = o.optInt("x2"), y2 = o.optInt("y2")
            )
            o.optJSONArray("then")?.let { a -> for (i in 0 until a.length()) s.then.add(Action.fromJson(a.getJSONObject(i))) }
            o.optJSONArray("else")?.let { a -> for (i in 0 until a.length()) s.otherwise.add(Action.fromJson(a.getJSONObject(i))) }
            return s
        }
    }
}

data class Scenario(
    val id: String,
    var name: String,
    var repeat: Int = 1,
    var lockOnStart: Boolean = true,
    val steps: MutableList<Step> = mutableListOf(),
    var nextOnDone: String = "",     // tâche à lancer quand celle-ci est terminée
    var nextOnFail: String = ""      // tâche à lancer si celle-ci échoue (bouton introuvable…)
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("repeat", repeat)
        .put("lockOnStart", lockOnStart).put("nextOnDone", nextOnDone).put("nextOnFail", nextOnFail)
        .put("steps", JSONArray().also { a -> steps.forEach { a.put(it.toJson()) } })

    companion object {
        fun fromJson(o: JSONObject): Scenario {
            val sc = Scenario(o.optString("id"), o.optString("name", "Scénario"), o.optInt("repeat", 1), o.optBoolean("lockOnStart", true))
            sc.nextOnDone = o.optString("nextOnDone")
            sc.nextOnFail = o.optString("nextOnFail")
            o.optJSONArray("steps")?.let { a -> for (i in 0 until a.length()) sc.steps.add(Step.fromJson(a.getJSONObject(i))) }
            return sc
        }
    }
}

// ================================================================== stockage

object Store {
    private fun prefs(c: Context) = c.getSharedPreferences("visionclick", Context.MODE_PRIVATE)

    // ---- captures
    fun captureDir(c: Context): File = File(c.getExternalFilesDir(null), "VisionClick/captures")

    fun captureFiles(c: Context): List<File> =
        captureDir(c).listFiles { f -> f.isFile && (f.extension.equals("jpg", true) || f.extension.equals("png", true)) }
            ?.sortedWith(compareBy({ it.lastModified() }, { it.name })) ?: emptyList()

    // ---- modèles
    private fun templateDir(c: Context) = File(c.filesDir, "templates").apply { mkdirs() }
    fun templateFile(c: Context, id: String) = File(templateDir(c), "$id.png")

    fun loadTemplates(c: Context): MutableList<ButtonTemplate> {
        val arr = try { JSONArray(prefs(c).getString("templates", "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        val out = mutableListOf<ButtonTemplate>()
        for (i in 0 until arr.length()) runCatching { out.add(ButtonTemplate.fromJson(arr.getJSONObject(i))) }
        return out
    }

    fun saveTemplates(c: Context, list: List<ButtonTemplate>) {
        prefs(c).edit().putString("templates", JSONArray().also { a -> list.forEach { a.put(it.toJson()) } }.toString()).apply()
    }

    fun addTemplate(c: Context, t: ButtonTemplate, image: Bitmap) {
        FileOutputStream(templateFile(c, t.id)).use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val list = loadTemplates(c)
        list.add(t)
        saveTemplates(c, list)
    }

    fun deleteTemplate(c: Context, id: String) {
        templateFile(c, id).delete()
        saveTemplates(c, loadTemplates(c).filter { it.id != id })
    }

    fun loadTemplateBitmap(c: Context, id: String): Bitmap? {
        val f = templateFile(c, id)
        return if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
    }

    // ---- scénarios
    fun loadScenarios(c: Context): MutableList<Scenario> {
        val arr = try { JSONArray(prefs(c).getString("scenarios", "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        val out = mutableListOf<Scenario>()
        for (i in 0 until arr.length()) runCatching { out.add(Scenario.fromJson(arr.getJSONObject(i))) }
        return out
    }

    fun saveScenarios(c: Context, list: List<Scenario>) {
        prefs(c).edit().putString("scenarios", JSONArray().also { a -> list.forEach { a.put(it.toJson()) } }.toString()).apply()
    }

    fun upsertScenario(c: Context, sc: Scenario) {
        val list = loadScenarios(c)
        val i = list.indexOfFirst { it.id == sc.id }
        if (i >= 0) list[i] = sc else list.add(sc)
        saveScenarios(c, list)
    }

    /** Vrai si le scénario contient un bouton dont la couleur doit être vérifiée (donc une capture d'écran). */
    fun scenarioUsesColor(c: Context, sc: Scenario): Boolean {
        val ids = loadTemplates(c).filter { it.useColor }.map { it.id }.toSet()
        if (ids.isEmpty()) return false
        return sc.steps.any { s -> s.templateId in ids || s.then.any { it.templateId in ids } || s.otherwise.any { it.templateId in ids } }
    }

    fun autorunId(c: Context): String = prefs(c).getString("autorun_scenario", "") ?: ""
    fun setAutorunId(c: Context, id: String) { prefs(c).edit().putString("autorun_scenario", id).apply() }

    fun selectedScenarioId(c: Context): String = prefs(c).getString("selected_scenario", "") ?: ""
    fun setSelectedScenario(c: Context, id: String) { prefs(c).edit().putString("selected_scenario", id).apply() }
}

// ============================================================== descriptions

/** Transforme scénarios et actions en phrases lisibles (éditeur + bulle flottante). */
class Describer(private val c: Context) {
    private val templates = Store.loadTemplates(c).associateBy { it.id }
    private val pm = c.packageManager

    fun tpl(id: String): String = templates[id]?.displayName ?: "(modèle supprimé)"

    fun app(pkg: String): String =
        if (pkg.isBlank()) "(aucune)" else try { pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString() } catch (_: Exception) { pkg }

    fun action(a: Action): String = when (a.kind) {
        ActionKind.CLICK_FOUND -> "cliquer sur le bouton trouvé"
        ActionKind.CLICK_TEMPLATE -> "cliquer sur « ${tpl(a.templateId)} »"
        ActionKind.WAIT -> "attendre ${a.seconds} s"
        ActionKind.RETRY -> "revérifier (jusqu’à ${a.maxRetries} fois)"
        ActionKind.CONTINUE -> "passer à l’étape suivante"
        ActionKind.STOP -> "arrêter le scénario"
        ActionKind.GOTO -> "aller à l’étape ${a.stepIndex}"
        ActionKind.OPEN_APP -> "ouvrir ${app(a.pkg)}"
        ActionKind.BACK_APP -> "revenir à l’application précédente"
    }

    fun actions(list: List<Action>, whenEmpty: String): String =
        if (list.isEmpty()) whenEmpty else list.joinToString(" → ") { action(it) }

    fun typeName(s: Step): String = when (s.type) {
        StepType.WAIT -> "Attente"
        StepType.CONDITION -> "Condition SI / SINON"
        StepType.OPEN_APP -> "Ouvrir une application"
        StepType.BACK_APP -> "Revenir à l’application précédente"
        StepType.TAP -> "Appui à une position"
        StepType.SWIPE -> "Glissement"
    }

    fun ifLine(s: Step): String {
        val wait = if (s.timeoutSec > 0) " (attend jusqu’à ${s.timeoutSec} s qu’il apparaisse)" else ""
        val conf = if (s.confirm) " · confirmation avant clic" else ""
        return "SI « ${tpl(s.templateId)} » est visible$wait$conf"
    }

    fun thenLine(s: Step) = "ALORS " + actions(s.then, "passer à l’étape suivante")
    fun elseLine(s: Step) = "SINON " + actions(s.otherwise, "passer à l’étape suivante")

    fun simple(s: Step): String = when (s.type) {
        StepType.WAIT -> "Attendre ${s.seconds} s"
        StepType.OPEN_APP -> "Ouvrir ${app(s.pkg)} (puis ${s.seconds} s d’attente)"
        StepType.BACK_APP -> "Revenir à l’application utilisée juste avant (puis ${s.seconds} s d’attente)"
        StepType.TAP -> "Appuyer à (${s.x}, ${s.y})"
        StepType.SWIPE -> "Glisser de (${s.x}, ${s.y}) vers (${s.x2}, ${s.y2})"
        StepType.CONDITION -> ""
    }
}
