package com.visionclick.app

import android.Manifest
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class MainActivity : ComponentActivity() {
    private val ui by lazy { Ui(this) }
    private val MATCH get() = ui.MATCH
    private val WRAP get() = ui.WRAP

    private lateinit var scroll: ScrollView
    private lateinit var selectionTitle: TextView
    private lateinit var selectionView: SelectionView
    private lateinit var selectionInfo: TextView
    private lateinit var status: TextView
    private lateinit var permsText: TextView
    private lateinit var nameInput: EditText
    private lateinit var templatesContainer: LinearLayout
    private lateinit var scenariosContainer: LinearLayout
    private lateinit var capturesContainer: LinearLayout
    private lateinit var captureCountText: TextView
    private lateinit var countInput: EditText
    private lateinit var intervalInput: EditText
    private lateinit var delayInput: EditText
    private var loadedBitmap: Bitmap? = null
    private var fullDialog: Dialog? = null
    private val editor by lazy { ScenarioEditor(this) { refreshScenarios(); status.text = "Scénario enregistré." } }

    private val imagePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) loadImage(uri)
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> launchProjectionRequest() }

    private val projectionRequest = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            val count = countInput.text.toString().toIntOrNull()?.coerceIn(1, MAX_CAPTURES) ?: MAX_CAPTURES
            val interval = intervalInput.text.toString().toLongOrNull()?.coerceAtLeast(500L) ?: 500L
            val delay = delayInput.text.toString().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val service = Intent(this, CaptureService::class.java).apply {
                putExtra(CaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(CaptureService.EXTRA_RESULT_DATA, data)
                putExtra(CaptureService.EXTRA_COUNT, count)
                putExtra(CaptureService.EXTRA_INTERVAL, interval)
                putExtra(CaptureService.EXTRA_DELAY, delay)
            }
            startForegroundService(service)
            status.text = "Capture lancée. Va sur l’écran à capturer, puis reviens et actualise la liste."
        } else {
            status.text = "Autorisation de capture refusée."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildInterface()
        refreshTemplates()
        refreshScenarios()
        refreshCaptures()
        refreshPermissions()
    }

    override fun onResume() {
        super.onResume()
        if (::capturesContainer.isInitialized) { refreshCaptures(); refreshPermissions() }
    }

    override fun onDestroy() {
        fullDialog?.dismiss()
        fullDialog = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ UI

    private fun buildInterface() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(11, 18, 34))
        }
        applySystemInsets(root)

        scroll = ScrollView(this).apply { layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f) }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(18), ui.dp(18), ui.dp(18), ui.dp(28))
        }

        content.addView(TextView(this).apply {
            text = "VisionClick V4"; textSize = 30f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
        })
        content.addView(ui.label("Reconnaissance visuelle • Scénarios SI / SINON • Bulle flottante", 13f, Color.LTGRAY))

        // ---- 00 Autorisations
        content.addView(ui.sectionTitle("00  ·  Autorisations"))
        permsText = ui.label("", 14f, Color.WHITE)
        content.addView(permsText)
        content.addView(ui.actionButton("AUTORISER L’AFFICHAGE PAR-DESSUS LES APPLIS", false) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        content.addView(ui.actionButton("ACTIVER LE SERVICE D’ACCESSIBILITÉ", false) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        content.addView(ui.label(
            "Dans Accessibilité → « VisionClick » → activer. Si Android affiche « Paramètre restreint » : " +
                "Réglages → Applications → VisionClick → menu ⋮ → « Autoriser les paramètres restreints », puis réessaie.",
            12f, 0xFF9EACC2.toInt()
        ))

        // ---- 01 Capture
        content.addView(ui.sectionTitle("01  ·  Capturer l’écran"))
        content.addView(ui.label("Jusqu’à $MAX_CAPTURES images (stock total limité à $MAX_CAPTURES). Intervalle minimum : 0,5 seconde.", 13f, ui.MUTED))
        countInput = ui.numberInput("20", "Nombre d’images (1 à $MAX_CAPTURES)")
        intervalInput = ui.numberInput("500", "Intervalle en millisecondes (minimum 500)")
        delayInput = ui.numberInput("0", "Attente avant la première capture (ms)")
        content.addView(countInput); content.addView(intervalInput); content.addView(delayInput)
        content.addView(ui.actionButton("AUTORISER ET DÉMARRER", true) { requestCapture() })
        content.addView(ui.actionButton("ARRÊTER LA CAPTURE", false) {
            if (CaptureService.isRunning) {
                startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
                status.text = "Demande d’arrêt envoyée."
            } else status.text = "Aucune capture en cours."
        })

        // ---- 02 Liste
        content.addView(ui.sectionTitle("02  ·  Captures enregistrées"))
        captureCountText = ui.label("0 capture", 13f, ui.MUTED)
        content.addView(captureCountText)
        content.addView(ui.buttonRow(
            ui.actionButton("ACTUALISER", false) { refreshCaptures() },
            ui.actionButton("TOUT SUPPRIMER", false) { confirmDeleteAllCaptures() }
        ))
        capturesContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(capturesContainer)

        // ---- 03 Modèle de bouton
        selectionTitle = ui.sectionTitle("03  ·  Créer un modèle de bouton")
        content.addView(selectionTitle)
        content.addView(ui.label(
            "1. Choisis une capture dans la liste (ou importe une image).\n" +
                "2. Trace le rectangle autour du bouton (« plein écran » = plus précis).\n" +
                "3. Donne-lui un nom, puis enregistre-le.", 13f, ui.MUTED
        ))
        content.addView(ui.actionButton("IMPORTER UNE IMAGE", false) { imagePicker.launch("image/*") })

        selectionView = SelectionView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, ui.dp(380)).apply { topMargin = ui.dp(6) }
            setBackgroundColor(0xFF18243A.toInt())
        }
        selectionInfo = ui.label(describe(null), 13f, Color.WHITE)
        selectionView.onSelectionChanged = { rect -> selectionInfo.text = describe(rect) }
        content.addView(selectionView)
        content.addView(selectionInfo)
        content.addView(ui.label("1 doigt : dessiner · points : ajuster · intérieur : déplacer · 2 doigts : zoom", 11f, 0xFF9EACC2.toInt()))
        content.addView(ui.actionButton("DESSINER EN PLEIN ÉCRAN (PLUS PRÉCIS)", true) { openFullscreenSelector() })
        content.addView(ui.buttonRow(
            ui.actionButton("EFFACER", false) { selectionView.clearSelection() },
            ui.actionButton("ZOOM 1×", false) { selectionView.resetZoom() }
        ))

        content.addView(ui.label("Nom du bouton :", 13f, ui.MUTED))
        nameInput = ui.input("", "Ex. : Commencer")
        content.addView(nameInput)
        content.addView(ui.buttonRow(
            ui.actionButton("Commencer", false) { nameInput.setText("Commencer") },
            ui.actionButton("Tâche suivante", false) { nameInput.setText("Tâche suivante") },
            ui.actionButton("Actualiser", false) { nameInput.setText("Actualiser") }
        ))
        content.addView(ui.actionButton("ENREGISTRER LE BOUTON SÉLECTIONNÉ", true) { saveSelectedTemplate() })

        // ---- 04 Modèles
        content.addView(ui.sectionTitle("04  ·  Boutons enregistrés"))
        templatesContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(templatesContainer)

        // ---- 05 Scénarios
        content.addView(ui.sectionTitle("05  ·  Scénarios (SI / SINON)"))
        content.addView(ui.label(
            "Un scénario enchaîne des étapes : attendre, ouvrir une appli, revenir à la précédente, " +
                "ou une condition « SI le bouton est visible ALORS … SINON … ».", 13f, ui.MUTED
        ))
        content.addView(ui.actionButton("NOUVEAU SCÉNARIO", true) { editor.open(null) })
        content.addView(ui.actionButton("CRÉER LE SCÉNARIO D’EXEMPLE", false) { createExampleScenario() })
        scenariosContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(scenariosContainer)

        // ---- 06 Bulle flottante
        content.addView(ui.sectionTitle("06  ·  Bulle flottante"))
        content.addView(ui.label(
            "La bulle reste affichée par-dessus les autres applications : tu peux y choisir un scénario, le démarrer, " +
                "le mettre en pause, verrouiller l’écran ou revenir à l’application précédente, sans revenir ici.", 13f, ui.MUTED
        ))
        content.addView(ui.actionButton("AFFICHER LA BULLE FLOTTANTE", true) {
            val svc = ensureReady() ?: return@actionButton
            if (svc.showPanel()) { status.text = "Bulle affichée."; moveTaskToBack(true) }
        })

        scroll.addView(content)
        root.addView(scroll)

        status = TextView(this).apply {
            text = "Prêt. Commence par les autorisations (section 00)."
            textSize = 13f; maxLines = 3
            setTextColor(Color.WHITE); setBackgroundColor(0xFF18243A.toInt())
            setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(10))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        root.addView(status)
        setContentView(root)
    }

    private fun applySystemInsets(view: View) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun describe(rect: Rect?): String =
        if (rect == null) "Aucune sélection — dessine un rectangle autour du bouton."
        else "Sélection : ${rect.width()} × ${rect.height()} px (x=${rect.left}, y=${rect.top})"

    // --------------------------------------------------------- autorisations

    private fun refreshPermissions() {
        val overlay = Settings.canDrawOverlays(this)
        val access = AutomationService.instance != null
        val notif = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        permsText.text = (if (overlay) "✔" else "✖") + " Affichage par-dessus les applications\n" +
            (if (access) "✔" else "✖") + " Service d’accessibilité (captures d’écran + clics)\n" +
            (if (notif) "✔" else "✖") + " Notifications"
    }

    /** Vérifie les autorisations nécessaires aux scénarios ; renvoie le service si tout est prêt. */
    private fun ensureReady(): AutomationService? {
        if (!Settings.canDrawOverlays(this)) {
            status.text = "Autorise d’abord l’affichage par-dessus les autres applications."
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return null
        }
        val svc = AutomationService.instance
        if (svc == null) {
            status.text = "Active le service d’accessibilité « VisionClick »."
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return null
        }
        return svc
    }

    // ------------------------------------------------- sélecteur plein écran

    private fun openFullscreenSelector() {
        val bmp = loadedBitmap ?: run {
            status.text = "Charge d’abord une capture de la liste ou une image importée."
            return
        }
        fullDialog?.dismiss()
        val dialog = Dialog(this, android.R.style.Theme_Material_NoActionBar)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(11, 18, 34))
        }
        applySystemInsets(root)
        root.addView(ui.label(
            "Glisse un doigt pour tracer le rectangle · tire les points blancs pour l’ajuster · pince à 2 doigts pour zoomer",
            12f, ui.MUTED
        ).apply { setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(4)) })
        val info = ui.label(describe(null), 13f, Color.WHITE).apply { setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(6)) }
        root.addView(info)

        val big = SelectionView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
            setBackgroundColor(Color.BLACK)
            setBitmap(bmp)
            setSelection(selectionView.getSelectedBitmapRect())
        }
        big.onSelectionChanged = { rect -> info.text = describe(rect) }
        info.text = describe(big.getSelectedBitmapRect())
        root.addView(big)

        val bar = ui.buttonRow(
            ui.actionButton("ANNULER", false) { dialog.dismiss() },
            ui.actionButton("EFFACER", false) { big.clearSelection() },
            ui.actionButton("VALIDER", true) {
                val rect = big.getSelectedBitmapRect()
                selectionView.setSelection(rect)
                dialog.dismiss()
                status.text = if (rect == null) "Aucun rectangle validé."
                else "Rectangle validé (${rect.width()} × ${rect.height()} px). Donne un nom puis enregistre."
                scroll.post { scroll.smoothScrollTo(0, selectionTitle.top) }
            }
        )
        bar.setPadding(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(8))
        root.addView(bar)

        dialog.setContentView(root)
        dialog.window?.setLayout(MATCH, MATCH)
        dialog.setOnDismissListener { if (fullDialog === dialog) fullDialog = null }
        fullDialog = dialog
        dialog.show()
    }

    // ------------------------------------------------------------- capture

    private fun requestCapture() {
        val count = countInput.text.toString().toIntOrNull()
        val interval = intervalInput.text.toString().toLongOrNull()
        val delay = delayInput.text.toString().toLongOrNull()
        val existing = Store.captureFiles(this).size
        when {
            CaptureService.isRunning -> status.text = "Une capture est déjà en cours."
            count == null || count !in 1..MAX_CAPTURES -> status.text = "Le nombre d’images doit être compris entre 1 et $MAX_CAPTURES."
            interval == null || interval < 500 -> status.text = "L’intervalle minimum est de 500 ms."
            delay == null || delay < 0 -> status.text = "Le délai doit être positif ou nul."
            existing >= MAX_CAPTURES -> status.text = "Limite de $MAX_CAPTURES captures atteinte : supprime-en avant d’en refaire."
            existing + count > MAX_CAPTURES ->
                status.text = "Il ne reste de place que pour ${MAX_CAPTURES - existing} capture(s) (maximum $MAX_CAPTURES en tout)."
            Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else -> launchProjectionRequest()
        }
    }

    private fun launchProjectionRequest() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionRequest.launch(manager.createScreenCaptureIntent())
    }

    // --------------------------------------------------------------- liste

    private fun refreshCaptures() {
        if (!::capturesContainer.isInitialized) return
        capturesContainer.removeAllViews()
        val files = Store.captureFiles(this)
        captureCountText.text = "${files.size} / $MAX_CAPTURES capture(s) enregistrée(s)"
        if (files.isEmpty()) {
            capturesContainer.addView(ui.label("Aucune capture pour le moment. Démarre une série pour remplir cette liste.", 13f, 0xFF9EACC2.toInt()))
            return
        }
        files.forEachIndexed { index, file ->
            val card = ui.card().apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            card.addView(TextView(this).apply {
                text = (index + 1).toString(); textSize = 18f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER; setBackgroundColor(0xFF2866B2.toInt())
                layoutParams = LinearLayout.LayoutParams(ui.dp(38), ui.dp(38))
            })
            card.addView(ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(ui.dp(68), ui.dp(68)).apply { leftMargin = ui.dp(10); rightMargin = ui.dp(10) }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(decodeThumbnail(file))
            })
            val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f) }
            details.addView(ui.label("Capture ${index + 1}", 15f, Color.WHITE))
            details.addView(ui.label(SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()).format(Date(file.lastModified())), 11f, 0xFF9EACC2.toInt()))
            val note = getNote(file.name)
            details.addView(ui.label(if (note.isBlank()) "Tâche : à définir" else "Tâche : $note", 12f, ui.MUTED))
            card.addView(details)
            card.addView(ui.label("🗑", 22f, Color.WHITE).apply {
                setPadding(ui.dp(10), ui.dp(6), ui.dp(4), ui.dp(6))
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity).setTitle("Supprimer la capture ${index + 1} ?")
                        .setNegativeButton("Annuler", null)
                        .setPositiveButton("Supprimer") { _, _ -> file.delete(); refreshCaptures() }.show()
                }
            })
            card.setOnClickListener { loadCaptureFile(file) }
            card.setOnLongClickListener { editTaskNote(file); true }
            capturesContainer.addView(card)
        }
    }

    private fun confirmDeleteAllCaptures() {
        val n = Store.captureFiles(this).size
        if (n == 0) { status.text = "Aucune capture à supprimer."; return }
        AlertDialog.Builder(this).setTitle("Supprimer les $n captures ?")
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Tout supprimer") { _, _ ->
                Store.captureFiles(this).forEach { it.delete() }
                refreshCaptures()
                status.text = "Captures supprimées."
            }.show()
    }

    private fun showInSelector(bitmap: Bitmap) {
        loadedBitmap = bitmap
        selectionView.setBitmap(bitmap)
        scroll.post { scroll.smoothScrollTo(0, selectionTitle.top) }
    }

    private fun loadCaptureFile(file: File) {
        try {
            val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            if (bitmap == null) { status.text = "Impossible d’ouvrir ${file.name}."; return }
            showInSelector(bitmap)
            status.text = "Capture chargée : ${file.name}. Trace le rectangle autour du bouton."
        } catch (e: Exception) {
            status.text = "Erreur de lecture : ${e.localizedMessage}"
        }
    }

    private fun decodeThumbnail(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 240 || bounds.outHeight / sample > 240) sample *= 2
        return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun editTaskNote(file: File) {
        val field = EditText(this).apply {
            setText(getNote(file.name)); hint = "Ex. : repérer le bouton Continuer"
            setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("Tâche liée à cette capture")
            .setMessage("Décris ce que VisionClick devra reconnaître ou vérifier pour cette étape.")
            .setView(field)
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Enregistrer") { _, _ ->
                getSharedPreferences("visionclick_notes", MODE_PRIVATE).edit().putString(file.name, field.text.toString().trim()).apply()
                refreshCaptures()
                status.text = "Tâche enregistrée pour la capture ${file.name}."
            }
            .show()
    }

    private fun getNote(fileName: String): String =
        getSharedPreferences("visionclick_notes", MODE_PRIVATE).getString(fileName, "") ?: ""

    private fun loadImage(uri: Uri) {
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                val bitmap = BitmapFactory.decodeStream(input)
                if (bitmap == null) { status.text = "Impossible de lire cette image."; return }
                showInSelector(bitmap)
                status.text = "Image importée. Trace un rectangle autour d’un bouton."
            }
        } catch (e: Exception) {
            status.text = "Erreur image : ${e.localizedMessage}"
        }
    }

    // ------------------------------------------------------------- modèles

    private fun saveSelectedTemplate() {
        val bitmap = loadedBitmap ?: run { status.text = "Sélectionne d’abord une capture."; return }
        val rect = selectionView.getSelectedBitmapRect() ?: run { status.text = "Dessine d’abord un rectangle."; return }
        val left = rect.left.coerceIn(0, bitmap.width - 1)
        val top = rect.top.coerceIn(0, bitmap.height - 1)
        val right = rect.right.coerceIn(left + 1, bitmap.width)
        val bottom = rect.bottom.coerceIn(top + 1, bitmap.height)
        var crop = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
        if (crop === bitmap) crop = bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val color = averageColor(crop)
        val colorText = String.format(Locale.US, "#%02X%02X%02X", Color.red(color), Color.green(color), Color.blue(color))
        val typedName = nameInput.text.toString().trim()
        status.text = "Lecture du texte du modèle…"
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        recognizer.process(InputImage.fromBitmap(crop, 0))
            .addOnSuccessListener { result ->
                val text = result.text.trim().ifEmpty { "Bouton sans texte" }
                val now = System.currentTimeMillis()
                val template = ButtonTemplate(
                    id = UUID.randomUUID().toString(),
                    name = typedName.ifBlank { if (text == "Bouton sans texte") "Bouton" else text.lines().first() },
                    text = text, color = colorText,
                    x = left, y = top, width = right - left, height = bottom - top, savedAt = now,
                    useOcr = Matcher.usableText(text)
                )
                Store.addTemplate(this, template, crop)
                status.text = "Bouton « ${template.name} » enregistré (image + texte + couleur $colorText)."
                nameInput.setText("")
                refreshTemplates()
                selectionView.clearSelection()
                recognizer.close()
                crop.recycle()
            }
            .addOnFailureListener { error ->
                status.text = "Erreur OCR : ${error.localizedMessage}"
                recognizer.close()
                crop.recycle()
            }
    }

    private fun refreshTemplates() {
        if (!::templatesContainer.isInitialized) return
        templatesContainer.removeAllViews()
        val list = Store.loadTemplates(this)
        if (list.isEmpty()) {
            templatesContainer.addView(ui.label("Aucun bouton enregistré.", 13f, Color.WHITE))
            return
        }
        list.forEach { t ->
            val card = ui.card().apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            card.addView(ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(ui.dp(84), ui.dp(56)).apply { rightMargin = ui.dp(10) }
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(Color.BLACK)
                val f = Store.templateFile(this@MainActivity, t.id)
                if (f.exists()) setImageBitmap(BitmapFactory.decodeFile(f.absolutePath))
            })
            val d = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f) }
            d.addView(ui.label(t.displayName, 15f, Color.WHITE))
            d.addView(ui.label(
                "Texte : ${t.text.replace('\n', ' ')} · ${t.color} · ${t.width}×${t.height} px\n" +
                    "Seuil ${(t.threshold * 100).toInt()} % · texte (OCR) ${if (t.useOcr) "oui" else "non"}",
                11f, 0xFF9EACC2.toInt()
            ))
            card.addView(d)
            card.addView(ui.label("✎", 22f, Color.WHITE).apply {
                setPadding(ui.dp(10), ui.dp(6), ui.dp(6), ui.dp(6)); setOnClickListener { editTemplate(t) }
            })
            card.addView(ui.label("🗑", 22f, Color.WHITE).apply {
                setPadding(ui.dp(6), ui.dp(6), ui.dp(4), ui.dp(6))
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity).setTitle("Supprimer « ${t.displayName} » ?")
                        .setMessage("Les scénarios qui l’utilisent ignoreront cette étape.")
                        .setNegativeButton("Annuler", null)
                        .setPositiveButton("Supprimer") { _, _ -> Store.deleteTemplate(this@MainActivity, t.id); refreshTemplates() }.show()
                }
            })
            templatesContainer.addView(card)
        }
    }

    private fun editTemplate(t: ButtonTemplate) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0) }
        val nameField = EditText(this).apply { setText(t.name); hint = "Nom" }
        val thrField = EditText(this).apply {
            setText((t.threshold * 100).toInt().toString()); hint = "Seuil de ressemblance (50 à 99 %)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val ocr = CheckBox(this).apply { text = "Chercher aussi le texte du bouton (OCR) si l’image ne correspond pas"; isChecked = t.useOcr }
        box.addView(nameField); box.addView(thrField); box.addView(ocr)
        AlertDialog.Builder(this).setTitle("Modifier le bouton").setView(box)
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Enregistrer") { _, _ ->
                val all = Store.loadTemplates(this)
                all.firstOrNull { it.id == t.id }?.let {
                    it.name = nameField.text.toString().trim().ifBlank { it.text }
                    it.threshold = ((thrField.text.toString().toIntOrNull() ?: 80).coerceIn(50, 99)) / 100f
                    it.useOcr = ocr.isChecked
                }
                Store.saveTemplates(this, all)
                refreshTemplates()
            }.show()
    }

    private fun averageColor(bitmap: Bitmap): Int {
        val stepX = (bitmap.width / 20).coerceAtLeast(1)
        val stepY = (bitmap.height / 20).coerceAtLeast(1)
        var r = 0L; var g = 0L; var b = 0L; var count = 0L
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                val c = bitmap.getPixel(x, y)
                r += Color.red(c); g += Color.green(c); b += Color.blue(c); count++
                x += stepX
            }
            y += stepY
        }
        return if (count == 0L) Color.TRANSPARENT else Color.rgb((r / count).toInt(), (g / count).toInt(), (b / count).toInt())
    }

    // ----------------------------------------------------------- scénarios

    private fun refreshScenarios() {
        if (!::scenariosContainer.isInitialized) return
        scenariosContainer.removeAllViews()
        val list = Store.loadScenarios(this)
        if (list.isEmpty()) {
            scenariosContainer.addView(ui.label("Aucun scénario. Crée-en un, ou génère l’exemple après avoir enregistré 3 boutons.", 13f, Color.WHITE))
            return
        }
        list.forEach { sc ->
            val card = ui.card()
            card.addView(ui.label(sc.name, 16f, Color.WHITE))
            card.addView(ui.label(
                "${sc.steps.size} étape(s) · ${sc.repeat} tour(s) · verrouillage de l’écran : ${if (sc.lockOnStart) "oui" else "non"}",
                12f, ui.MUTED
            ))
            card.addView(ui.buttonRow(
                ui.actionButton("LANCER", true) { launchScenario(sc) },
                ui.actionButton("MODIFIER", false) { editor.open(sc) },
                ui.actionButton("SUPPR.", false) {
                    AlertDialog.Builder(this).setTitle("Supprimer « ${sc.name} » ?")
                        .setNegativeButton("Annuler", null)
                        .setPositiveButton("Supprimer") { _, _ ->
                            Store.saveScenarios(this, Store.loadScenarios(this).filter { it.id != sc.id })
                            refreshScenarios()
                        }.show()
                }
            ))
            scenariosContainer.addView(card)
        }
    }

    private fun launchScenario(sc: Scenario) {
        val svc = ensureReady() ?: return
        Store.setSelectedScenario(this, sc.id)
        status.text = "Scénario « ${sc.name} » lancé : suis la bulle flottante."
        svc.startScenario(sc.id)
        moveTaskToBack(true)
    }

    /** Scénario d'exemple : Commencer → Tâche suivante (sinon Actualiser, attendre 5 s, revérifier). */
    private fun createExampleScenario() {
        val all = Store.loadTemplates(this)
        fun find(vararg names: String) = all.firstOrNull { t -> names.any { it.equals(t.displayName, true) } }
        val start = find("Commencer")
        val next = find("Tâche suivante", "Tache suivante")
        val refresh = find("Actualiser")
        if (start == null || next == null || refresh == null) {
            status.text = "Enregistre d’abord 3 boutons nommés « Commencer », « Tâche suivante » et « Actualiser »."
            return
        }
        val sc = Scenario(UUID.randomUUID().toString(), "Exemple : tâche suivante", 1, true)
        sc.steps.add(Step(StepType.CONDITION, templateId = start.id, timeoutSec = 10, confirm = true).apply {
            then.add(Action(ActionKind.CLICK_FOUND))
            otherwise.add(Action(ActionKind.CONTINUE))
        })
        sc.steps.add(Step(StepType.WAIT, seconds = 3))
        sc.steps.add(Step(StepType.CONDITION, templateId = next.id, timeoutSec = 10, confirm = true).apply {
            then.add(Action(ActionKind.CLICK_FOUND))
            otherwise.add(Action(ActionKind.CLICK_TEMPLATE, templateId = refresh.id))
            otherwise.add(Action(ActionKind.WAIT, seconds = 5))
            otherwise.add(Action(ActionKind.RETRY, maxRetries = 5))
        })
        Store.upsertScenario(this, sc)
        refreshScenarios()
        status.text = "Scénario d’exemple créé."
    }
}
