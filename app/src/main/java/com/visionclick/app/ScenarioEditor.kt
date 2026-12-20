package com.visionclick.app

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.Collections
import java.util.UUID

/** Éditeur plein écran d'un scénario : étapes, conditions SI / ALORS / SINON, actions. */
class ScenarioEditor(private val act: Activity, private val onSaved: () -> Unit) {
    private val ui = Ui(act)

    private fun fullscreen(): Pair<Dialog, LinearLayout> {
        val dialog = Dialog(act, android.R.style.Theme_Material_NoActionBar)
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(11, 18, 34))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        dialog.setContentView(root)
        dialog.window?.setLayout(ui.MATCH, ui.MATCH)
        return dialog to root
    }

    private fun scrollArea(root: LinearLayout): LinearLayout {
        val content = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(16))
        }
        root.addView(ScrollView(act).apply {
            layoutParams = LinearLayout.LayoutParams(ui.MATCH, 0, 1f)
            addView(content)
        })
        return content
    }

    // ============================================================ scénario

    fun open(existing: Scenario?) {
        val sc = existing?.let { Scenario.fromJson(it.toJson()) }
            ?: Scenario(UUID.randomUUID().toString(), "Nouvelle tâche", 1, true)
        val desc = Describer(act)
        val (dialog, root) = fullscreen()
        val content = scrollArea(root)

        content.addView(ui.label("Éditeur de tâche", 22f, Color.WHITE))
        val nameInput = ui.input(sc.name, "Nom de la tâche")
        val repeatInput = ui.numberInput(sc.repeat.toString(), "Nombre de tours (1 = une seule fois)")
        val lockCheck = ui.check("Verrouiller l’écran pendant l’exécution (évite les touches accidentelles)", sc.lockOnStart)
        content.addView(nameInput)
        content.addView(ui.label("Nombre de tours (le scénario recommence du début à chaque tour)", 12f, ui.MUTED))
        content.addView(repeatInput)
        content.addView(lockCheck)

        // enchaînement : que faire quand cette tâche est terminée / échoue
        content.addView(ui.sectionTitle("Enchaînement"))
        val allSc = Store.loadScenarios(act)
        fun nextName(id: String) = when {
            id.isBlank() -> "aucune (s’arrêter)"
            id == sc.id -> "cette tâche (recommencer)"
            else -> allSc.firstOrNull { it.id == id }?.name ?: "(tâche supprimée)"
        }
        val doneBtn = ui.actionButton("", false) {}
        val failBtn = ui.actionButton("", false) {}
        fun refreshChain() {
            doneBtn.text = "Quand elle est terminée → ${nextName(sc.nextOnDone)}"
            failBtn.text = "Si elle échoue → ${nextName(sc.nextOnFail)}"
        }
        fun chooseNext(title: String, onPick: (String) -> Unit) {
            val others = allSc.filter { it.id != sc.id }
            val ids = listOf("", sc.id) + others.map { it.id }
            val labels = listOf("Aucune (s’arrêter)", "Cette tâche (recommencer)") + others.map { it.name }
            AlertDialog.Builder(act).setTitle(title)
                .setItems(labels.toTypedArray()) { _, w -> onPick(ids[w]); refreshChain() }.show()
        }
        doneBtn.setOnClickListener { chooseNext("Quand cette tâche est terminée, lancer :") { sc.nextOnDone = it } }
        failBtn.setOnClickListener { chooseNext("Si cette tâche échoue, lancer :") { sc.nextOnFail = it } }
        refreshChain()
        content.addView(doneBtn)
        content.addView(failBtn)
        content.addView(ui.label("« Échoue » = bouton toujours introuvable après les nouvelles vérifications, ou règle « Arrêter ».", 12f, ui.MUTED))

        content.addView(ui.sectionTitle("Étapes"))
        val stepsBox = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        content.addView(stepsBox)

        fun render() {
            stepsBox.removeAllViews()
            if (sc.steps.isEmpty()) stepsBox.addView(ui.label("Aucune étape. Ajoute-en une ci-dessous.", 13f, ui.MUTED))
            sc.steps.forEachIndexed { i, s ->
                val card = ui.card()
                card.addView(ui.label("Étape ${i + 1} · ${desc.typeName(s)}", 15f, Color.WHITE))
                if (s.type == StepType.CONDITION) {
                    card.addView(ui.label(desc.ifLine(s), 13f, Color.WHITE))
                    card.addView(ui.label(desc.thenLine(s), 13f, ui.GREEN))
                    card.addView(ui.label(desc.elseLine(s), 13f, ui.ORANGE))
                } else {
                    card.addView(ui.label(desc.simple(s), 13f, ui.MUTED))
                }
                card.addView(ui.buttonRow(
                    ui.actionButton("↑", false) { if (i > 0) { Collections.swap(sc.steps, i, i - 1); render() } },
                    ui.actionButton("↓", false) { if (i < sc.steps.size - 1) { Collections.swap(sc.steps, i, i + 1); render() } },
                    ui.actionButton("Modifier", false) { editStep(s) { sc.steps[i] = it; render() } },
                    ui.actionButton("Suppr.", false) { sc.steps.removeAt(i); render() }
                ))
                stepsBox.addView(card)
            }
        }
        render()

        content.addView(ui.actionButton("+ AJOUTER UNE ÉTAPE", true) {
            editStep(null) { sc.steps.add(it); render() }
        })

        root.addView(ui.buttonRow(
            ui.actionButton("ANNULER", false) { dialog.dismiss() },
            ui.actionButton("ENREGISTRER", true) {
                val name = nameInput.text.toString().trim()
                if (name.isEmpty()) { toast("Donne un nom à la tâche."); return@actionButton }
                sc.name = name
                sc.repeat = repeatInput.text.toString().toIntOrNull()?.coerceIn(1, 999) ?: 1
                sc.lockOnStart = lockCheck.isChecked
                Store.upsertScenario(act, sc)
                dialog.dismiss()
                onSaved()
            }
        ).apply { setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(8)) })
        dialog.show()
    }

    // ================================================================ étape

    private fun typeLabel(t: StepType) = when (t) {
        StepType.CONDITION -> "Condition : SI un bouton est visible"
        StepType.WAIT -> "Attendre (3, 5, 10 s ou libre)"
        StepType.OPEN_APP -> "Ouvrir une application"
        StepType.BACK_APP -> "Revenir à l’application précédente"
        StepType.TAP -> "Appui à une position (x, y)"
        StepType.SWIPE -> "Glissement (de x, y vers x, y)"
    }

    private fun editStep(initial: Step?, onDone: (Step) -> Unit) {
        val st = initial?.let { Step.fromJson(it.toJson()) } ?: Step(StepType.CONDITION, timeoutSec = 10)
        val templates = Store.loadTemplates(act)
        val desc = Describer(act)
        val (dialog, root) = fullscreen()
        val content = scrollArea(root)

        var secondsInput: EditText? = null
        var timeoutInput: EditText? = null
        var confirmCheck: android.widget.CheckBox? = null
        var coordInputs: List<EditText> = emptyList()

        fun sync() {
            secondsInput?.text?.toString()?.toIntOrNull()?.let { st.seconds = it.coerceIn(0, 3600) }
            timeoutInput?.text?.toString()?.toIntOrNull()?.let { st.timeoutSec = it.coerceIn(0, 3600) }
            confirmCheck?.let { st.confirm = it.isChecked }
            fun v(i: Int) = coordInputs.getOrNull(i)?.text?.toString()?.toIntOrNull() ?: 0
            if (coordInputs.size >= 2) { st.x = v(0); st.y = v(1) }
            if (coordInputs.size >= 4) { st.x2 = v(2); st.y2 = v(3) }
        }

        fun render() {
            content.removeAllViews()
            secondsInput = null; timeoutInput = null; confirmCheck = null; coordInputs = emptyList()
            content.addView(ui.label("Éditeur d’étape", 22f, Color.WHITE))
            content.addView(ui.actionButton("Type : ${typeLabel(st.type)}", false) {
                sync()
                val types = StepType.values()
                AlertDialog.Builder(act).setTitle("Type d’étape")
                    .setItems(types.map { typeLabel(it) }.toTypedArray()) { _, w -> st.type = types[w]; render() }
                    .show()
            })

            when (st.type) {
                StepType.WAIT -> {
                    content.addView(ui.label("Durée de l’attente (secondes)", 13f, ui.MUTED))
                    val inp = ui.numberInput(st.seconds.toString(), "Secondes")
                    secondsInput = inp
                    content.addView(inp)
                    content.addView(ui.buttonRow(
                        ui.actionButton("3 s", false) { inp.setText("3") },
                        ui.actionButton("5 s", false) { inp.setText("5") },
                        ui.actionButton("10 s", false) { inp.setText("10") }
                    ))
                }
                StepType.OPEN_APP -> {
                    content.addView(ui.actionButton("Application : ${desc.app(st.pkg)}", false) {
                        sync(); pickApp { st.pkg = it; render() }
                    })
                    content.addView(ui.label("Temps laissé à l’application pour s’afficher (secondes)", 13f, ui.MUTED))
                    val inp = ui.numberInput(st.seconds.toString(), "Secondes"); secondsInput = inp; content.addView(inp)
                }
                StepType.BACK_APP -> {
                    content.addView(ui.label(
                        "Ouvre l’application utilisée juste avant celle qui est affichée. Utile pour aller et venir entre deux applications.",
                        13f, ui.MUTED
                    ))
                    content.addView(ui.label("Temps laissé à l’application pour s’afficher (secondes)", 13f, ui.MUTED))
                    val inp = ui.numberInput(st.seconds.toString(), "Secondes"); secondsInput = inp; content.addView(inp)
                }
                StepType.TAP, StepType.SWIPE -> {
                    val swipe = st.type == StepType.SWIPE
                    content.addView(ui.label(
                        if (swipe) "Point de départ puis point d’arrivée (pixels de l’écran) :" else "Position de l’appui (pixels de l’écran) :",
                        13f, ui.MUTED
                    ))
                    val list = mutableListOf(ui.numberInput(st.x.toString(), "x"), ui.numberInput(st.y.toString(), "y"))
                    if (swipe) { list.add(ui.numberInput(st.x2.toString(), "x d’arrivée")); list.add(ui.numberInput(st.y2.toString(), "y d’arrivée")) }
                    list.forEach { content.addView(it) }
                    coordInputs = list
                    content.addView(ui.label("Astuce : le bouton « ENREGISTRER » d’une tâche remplit ces valeurs tout seul.", 12f, ui.MUTED))
                }
                StepType.CONDITION -> {
                    val tname = templates.firstOrNull { it.id == st.templateId }?.displayName ?: "(choisir)"
                    content.addView(ui.label("SI ce bouton est visible à l’écran :", 14f, Color.WHITE))
                    content.addView(ui.actionButton("Bouton : $tname", false) {
                        sync(); pickTemplate(templates) { st.templateId = it.id; render() }
                    })
                    content.addView(ui.label(
                        "Attendre jusqu’à N secondes qu’il apparaisse (0 = ne vérifier qu’une fois) :", 13f, ui.MUTED
                    ))
                    val ti = ui.numberInput(st.timeoutSec.toString(), "Secondes"); timeoutInput = ti; content.addView(ti)
                    val cc = ui.check("Demander confirmation avant chaque clic", st.confirm); confirmCheck = cc; content.addView(cc)

                    content.addView(ui.label("ALORS (le bouton est visible) :", 15f, ui.GREEN))
                    content.addView(actionList(st.then, thenKinds, desc, ui.GREEN, { render() }, { sync() }))
                    content.addView(ui.label("SINON (le bouton n’est pas là) :", 15f, ui.ORANGE))
                    content.addView(actionList(st.otherwise, elseKinds, desc, ui.ORANGE, { render() }, { sync() }))
                    content.addView(ui.label(
                        "Exemple : SINON → cliquer sur « Actualiser » → attendre 5 s → revérifier (jusqu’à 5 fois).",
                        12f, ui.MUTED
                    ))
                }
            }
        }
        render()

        root.addView(ui.buttonRow(
            ui.actionButton("ANNULER", false) { dialog.dismiss() },
            ui.actionButton("VALIDER", true) {
                sync()
                if (st.type == StepType.CONDITION && templates.none { it.id == st.templateId }) {
                    toast("Choisis le bouton à chercher."); return@actionButton
                }
                dialog.dismiss()
                onDone(st)
            }
        ).apply { setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(8)) })
        dialog.show()
    }

    // ================================================================ actions

    private val thenKinds = listOf(
        ActionKind.CLICK_FOUND, ActionKind.CLICK_TEMPLATE, ActionKind.WAIT, ActionKind.OPEN_APP,
        ActionKind.BACK_APP, ActionKind.GOTO, ActionKind.CONTINUE, ActionKind.STOP
    )
    private val elseKinds = listOf(
        ActionKind.CLICK_TEMPLATE, ActionKind.WAIT, ActionKind.RETRY, ActionKind.OPEN_APP,
        ActionKind.BACK_APP, ActionKind.GOTO, ActionKind.CONTINUE, ActionKind.STOP
    )

    private fun kindLabel(k: ActionKind) = when (k) {
        ActionKind.CLICK_FOUND -> "Cliquer sur le bouton trouvé"
        ActionKind.CLICK_TEMPLATE -> "Cliquer sur un autre bouton…"
        ActionKind.WAIT -> "Attendre N secondes…"
        ActionKind.RETRY -> "Revérifier la condition…"
        ActionKind.CONTINUE -> "Passer à l’étape suivante"
        ActionKind.STOP -> "Arrêter le scénario"
        ActionKind.GOTO -> "Aller à une autre étape…"
        ActionKind.OPEN_APP -> "Ouvrir une application…"
        ActionKind.BACK_APP -> "Revenir à l’application précédente"
    }

    private fun actionList(
        list: MutableList<Action>, kinds: List<ActionKind>, desc: Describer, color: Int,
        rerender: () -> Unit, sync: () -> Unit
    ): LinearLayout {
        val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        if (list.isEmpty()) box.addView(ui.label("(rien : passe à l’étape suivante)", 12f, ui.MUTED))
        list.forEachIndexed { i, a ->
            box.addView(ui.card().apply {
                orientation = LinearLayout.HORIZONTAL
                addView(ui.label("${i + 1}. ${desc.action(a)}", 14f, color), LinearLayout.LayoutParams(0, ui.WRAP, 1f))
                addView(ui.label("✕", 20f, Color.WHITE).apply {
                    setPadding(ui.dp(14), 0, ui.dp(6), 0)
                    setOnClickListener { sync(); list.removeAt(i); rerender() }
                })
            })
        }
        box.addView(ui.actionButton("+ Ajouter une action", false) {
            sync()
            pickAction(kinds) { list.add(it); rerender() }
        })
        return box
    }

    private fun pickAction(kinds: List<ActionKind>, done: (Action) -> Unit) {
        AlertDialog.Builder(act).setTitle("Ajouter une action")
            .setItems(kinds.map { kindLabel(it) }.toTypedArray()) { _, which ->
                val k = kinds[which]
                when (k) {
                    ActionKind.CLICK_TEMPLATE -> pickTemplate(Store.loadTemplates(act)) { done(Action(k, templateId = it.id)) }
                    ActionKind.WAIT -> numberPrompt("Attendre combien de secondes ?", 5) { done(Action(k, seconds = it)) }
                    ActionKind.RETRY -> numberPrompt("Nombre maximum de nouvelles vérifications", 3) { done(Action(k, maxRetries = it)) }
                    ActionKind.GOTO -> numberPrompt("Aller à l’étape n°", 1) { done(Action(k, stepIndex = it)) }
                    ActionKind.OPEN_APP -> pickApp { done(Action(k, pkg = it, seconds = 2)) }
                    else -> done(Action(k))
                }
            }
            .setNegativeButton("Annuler", null).show()
    }

    // ================================================================= choix

    private fun pickTemplate(templates: List<ButtonTemplate>, done: (ButtonTemplate) -> Unit) {
        if (templates.isEmpty()) { toast("Crée d’abord un modèle de bouton (section 03)."); return }
        AlertDialog.Builder(act).setTitle("Choisir un bouton")
            .setItems(templates.map { it.displayName }.toTypedArray()) { _, w -> done(templates[w]) }
            .setNegativeButton("Annuler", null).show()
    }

    private fun pickApp(done: (String) -> Unit) {
        val pm = act.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .filter { it.second != act.packageName }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
        if (apps.isEmpty()) { toast("Aucune application trouvée."); return }
        AlertDialog.Builder(act).setTitle("Choisir une application")
            .setItems(apps.map { it.first }.toTypedArray()) { _, w -> done(apps[w].second) }
            .setNegativeButton("Annuler", null).show()
    }

    private fun numberPrompt(title: String, default: Int, done: (Int) -> Unit) {
        val field = EditText(act).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(default.toString())
            setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(12))
        }
        AlertDialog.Builder(act).setTitle(title).setView(field)
            .setNegativeButton("Annuler", null)
            .setPositiveButton("OK") { _, _ -> done(field.text.toString().toIntOrNull()?.coerceIn(0, 3600) ?: default) }
            .show()
    }

    private fun toast(msg: String) = Toast.makeText(act, msg, Toast.LENGTH_LONG).show()
}
