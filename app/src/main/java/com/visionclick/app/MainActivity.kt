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
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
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
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

class MainActivity : ComponentActivity() {
    private lateinit var scroll: ScrollView
    private lateinit var selectionTitle: TextView
    private lateinit var selectionView: SelectionView
    private lateinit var selectionInfo: TextView
    private lateinit var status: TextView
    private lateinit var templatesText: TextView
    private lateinit var capturesContainer: LinearLayout
    private lateinit var captureCountText: TextView
    private lateinit var countInput: EditText
    private lateinit var intervalInput: EditText
    private lateinit var delayInput: EditText
    private var loadedBitmap: Bitmap? = null
    private var fullDialog: Dialog? = null

    private val imagePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) loadImage(uri)
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            // Que la permission soit accordée ou non, on continue : la capture fonctionne
            // sans notification visible, mais l'idéal est de l'avoir accordée.
            launchProjectionRequest()
        }

    private val projectionRequest = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            val count = countInput.text.toString().toIntOrNull()?.coerceIn(1, 20) ?: 20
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
            status.text = "Capture lancée. Reviens ici puis actualise la liste pour voir les images."
        } else {
            status.text = "Autorisation de capture refusée."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildInterface()
        refreshTemplates()
        refreshCaptures()
    }

    override fun onResume() {
        super.onResume()
        if (::capturesContainer.isInitialized) refreshCaptures()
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

        scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, 0, 1f)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(28))
        }

        content.addView(TextView(this).apply {
            text = "VisionClick V3"
            textSize = 30f
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
        })
        content.addView(label("Reconnaissance visuelle • Capture • Scénarios", 13f, Color.LTGRAY))

        // ---- 01 Capture
        content.addView(sectionTitle("01  ·  Capturer l’écran"))
        content.addView(label("Jusqu’à 20 images par série. Intervalle minimum : 0,5 seconde.", 13f, 0xFFB8C4D8.toInt()))
        countInput = input("20", "Nombre d’images (1 à 20)")
        intervalInput = input("500", "Intervalle en millisecondes (minimum 500)")
        delayInput = input("0", "Attente avant la première capture (ms)")
        content.addView(countInput)
        content.addView(intervalInput)
        content.addView(delayInput)

        content.addView(actionButton("AUTORISER ET DÉMARRER", true) { requestCapture() })
        content.addView(actionButton("ARRÊTER LA CAPTURE", false) {
            if (CaptureService.isRunning) {
                startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
                status.text = "Demande d’arrêt envoyée."
            } else {
                status.text = "Aucune capture en cours."
            }
        })

        // ---- 02 Liste
        content.addView(sectionTitle("02  ·  Captures enregistrées"))
        captureCountText = label("0 capture", 13f, 0xFFB8C4D8.toInt())
        content.addView(captureCountText)
        content.addView(actionButton("ACTUALISER LA LISTE", false) { refreshCaptures() })
        capturesContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(capturesContainer)

        // ---- 03 Modèle de bouton
        selectionTitle = sectionTitle("03  ·  Créer un modèle de bouton")
        content.addView(selectionTitle)
        content.addView(
            label(
                "1. Choisis une capture dans la liste ou importe une image.\n" +
                    "2. Touche « Dessiner en plein écran » pour travailler en grand.\n" +
                    "3. Trace le rectangle autour du bouton, ajuste-le avec les points, puis valide.\n" +
                    "4. Enregistre le bouton.",
                13f, 0xFFB8C4D8.toInt()
            )
        )
        content.addView(actionButton("IMPORTER UNE IMAGE", false) { imagePicker.launch("image/*") })

        selectionView = SelectionView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH, dp(380)).apply { topMargin = dp(6) }
            setBackgroundColor(0xFF18243A.toInt())
        }
        selectionInfo = label(describe(null), 13f, Color.WHITE)
        selectionView.onSelectionChanged = { rect -> selectionInfo.text = describe(rect) }
        content.addView(selectionView)
        content.addView(selectionInfo)
        content.addView(
            label(
                "1 doigt : dessiner · points : ajuster · intérieur : déplacer · 2 doigts : zoom",
                11f, 0xFF9EACC2.toInt()
            )
        )

        content.addView(actionButton("DESSINER EN PLEIN ÉCRAN (PLUS PRÉCIS)", true) { openFullscreenSelector() })
        content.addView(buttonRow(
            actionButton("EFFACER", false) { selectionView.clearSelection() },
            actionButton("ZOOM 1×", false) { selectionView.resetZoom() }
        ))
        content.addView(actionButton("ENREGISTRER LE BOUTON SÉLECTIONNÉ", true) { saveSelectedTemplate() })
        templatesText = label("Aucun modèle enregistré.", 13f, Color.WHITE)
        content.addView(templatesText)

        scroll.addView(content)
        root.addView(scroll)

        // Barre d'état fixe en bas : visible quel que soit l'endroit où l'on est dans la page
        status = TextView(this).apply {
            text = "Prêt. Lance une capture ou sélectionne une image."
            textSize = 13f
            maxLines = 3
            setTextColor(Color.WHITE)
            setBackgroundColor(0xFF18243A.toInt())
            setPadding(dp(16), dp(10), dp(16), dp(10))
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        }
        root.addView(status)
        setContentView(root)
    }

    /** Android 15 (targetSdk 35) dessine l'appli sous les barres système : on ajoute les marges. */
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

        root.addView(label(
            "Glisse un doigt pour tracer le rectangle · tire les points blancs pour l’ajuster · pince à 2 doigts pour zoomer",
            12f, 0xFFB8C4D8.toInt()
        ).apply { setPadding(dp(14), dp(10), dp(14), dp(4)) })
        val info = label(describe(null), 13f, Color.WHITE).apply { setPadding(dp(14), 0, dp(14), dp(6)) }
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

        val bar = buttonRow(
            actionButton("ANNULER", false) { dialog.dismiss() },
            actionButton("EFFACER", false) { big.clearSelection() },
            actionButton("VALIDER", true) {
                val rect = big.getSelectedBitmapRect()
                selectionView.setSelection(rect)
                dialog.dismiss()
                status.text = if (rect == null) "Aucun rectangle validé."
                else "Rectangle validé (${rect.width()} × ${rect.height()} px). Appuie sur « Enregistrer le bouton »."
                scroll.post { scroll.smoothScrollTo(0, selectionTitle.top) }
            }
        )
        bar.setPadding(dp(12), dp(4), dp(12), dp(8))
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
        when {
            CaptureService.isRunning -> status.text = "Une capture est déjà en cours."
            count == null || count !in 1..20 -> status.text = "Le nombre d’images doit être compris entre 1 et 20."
            interval == null || interval < 500 -> status.text = "L’intervalle minimum est de 500 ms."
            delay == null || delay < 0 -> status.text = "Le délai doit être positif ou nul."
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
        val directory = File(getExternalFilesDir(null), "VisionClick/captures")
        val files = directory.listFiles { f -> f.isFile && (f.extension.equals("jpg", true) || f.extension.equals("png", true)) }
            ?.sortedWith(compareBy({ it.lastModified() }, { it.name })) ?: emptyList()
        captureCountText.text = "${files.size} capture(s) enregistrée(s)"
        if (files.isEmpty()) {
            capturesContainer.addView(label("Aucune capture pour le moment. Démarre une série pour remplir cette liste.", 13f, 0xFF9EACC2.toInt()))
            return
        }
        files.forEachIndexed { index, file ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(10), dp(10), dp(10), dp(10))
                setBackgroundColor(0xFF18243A.toInt())
                layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) }
                gravity = Gravity.CENTER_VERTICAL
            }
            val number = TextView(this).apply {
                text = (index + 1).toString()
                textSize = 18f
                setTextColor(Color.WHITE)
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                setBackgroundColor(0xFF2866B2.toInt())
                layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
            }
            card.addView(number)
            val preview = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(68), dp(68)).apply { leftMargin = dp(10); rightMargin = dp(10) }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(decodeThumbnail(file))
            }
            card.addView(preview)
            val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f) }
            details.addView(label("Capture ${index + 1}", 15f, Color.WHITE))
            val date = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()).format(Date(file.lastModified()))
            details.addView(label(date, 11f, 0xFF9EACC2.toInt()))
            val note = getNote(file.name)
            details.addView(label(if (note.isBlank()) "Tâche : à définir" else "Tâche : $note", 12f, 0xFFB8C4D8.toInt()))
            card.addView(details)
            card.setOnClickListener { loadCaptureFile(file) }
            card.setOnLongClickListener { editTaskNote(file); true }
            capturesContainer.addView(card)
        }
    }

    private fun showInSelector(bitmap: Bitmap) {
        loadedBitmap = bitmap
        selectionView.setBitmap(bitmap)
        // La zone de dessin est plus bas dans la page : on y amène l'utilisateur
        scroll.post { scroll.smoothScrollTo(0, selectionTitle.top) }
    }

    private fun loadCaptureFile(file: File) {
        try {
            val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            if (bitmap == null) {
                status.text = "Impossible d’ouvrir ${file.name}."
                return
            }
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
            setText(getNote(file.name))
            hint = "Ex. : repérer le bouton Continuer"
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("Tâche liée à cette capture")
            .setMessage("Décris ce que VisionClick devra reconnaître ou vérifier pour cette étape.")
            .setView(field)
            .setNegativeButton("Annuler", null)
            .setPositiveButton("Enregistrer") { _, _ ->
                getSharedPreferences("visionclick_notes", MODE_PRIVATE).edit()
                    .putString(file.name, field.text.toString().trim()).apply()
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
        // createBitmap peut renvoyer l'image source si la zone est l'image entière :
        // on travaille alors sur une copie pour ne jamais recycler l'image chargée.
        var crop = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
        if (crop === bitmap) crop = bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val color = averageColor(crop)
        val colorText = String.format(Locale.US, "#%02X%02X%02X", Color.red(color), Color.green(color), Color.blue(color))
        status.text = "Lecture du texte du modèle…"
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        recognizer.process(InputImage.fromBitmap(crop, 0))
            .addOnSuccessListener { result ->
                val labelText = result.text.trim().ifEmpty { "Bouton sans texte" }
                val prefs = getSharedPreferences("visionclick", MODE_PRIVATE)
                val array = try { JSONArray(prefs.getString("templates", "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
                array.put(
                    JSONObject()
                        .put("text", labelText)
                        .put("color", colorText)
                        .put("x", left).put("y", top)
                        .put("width", right - left).put("height", bottom - top)
                        .put("savedAt", System.currentTimeMillis())
                )
                prefs.edit().putString("templates", array.toString()).apply()
                status.text = "Modèle enregistré : $labelText ($colorText). Tu peux tracer le bouton suivant."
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
        if (!::templatesText.isInitialized) return
        val array = try { JSONArray(getSharedPreferences("visionclick", MODE_PRIVATE).getString("templates", "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        templatesText.text = if (array.length() == 0) "Aucun modèle enregistré." else "Modèles enregistrés :\n" + (0 until array.length()).joinToString("\n") { i ->
            val item = array.getJSONObject(i)
            "${i + 1}. ${item.optString("text")} — ${item.optString("color")}"
        }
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

    // ------------------------------------------------------------- helpers

    private fun sectionTitle(value: String) = TextView(this).apply {
        text = value; textSize = 18f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
        setPadding(0, dp(22), 0, dp(8))
    }

    private fun label(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color); setPadding(0, dp(4), 0, dp(5))
    }

    private fun input(value: String, hintText: String) = EditText(this).apply {
        setText(value); hint = hintText; textSize = 15f; setSingleLine(true)
        setTextColor(Color.WHITE); setHintTextColor(0xFF9EACC2.toInt())
        setPadding(dp(12), dp(10), dp(12), dp(10)); setBackgroundColor(0xFF18243A.toInt())
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) }
    }

    private fun actionButton(title: String, primary: Boolean, action: () -> Unit) = Button(this).apply {
        text = title; isAllCaps = false; textSize = 14f
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            setColor(if (primary) 0xFF2866B2.toInt() else 0xFF34445E.toInt())
            cornerRadius = dp(10).toFloat()
        }
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(MATCH, dp(50)).apply { topMargin = dp(5); bottomMargin = dp(5) }
    }

    private fun buttonRow(vararg buttons: Button) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
        buttons.forEachIndexed { i, b ->
            b.layoutParams = LinearLayout.LayoutParams(0, dp(50), 1f).apply {
                topMargin = dp(5); bottomMargin = dp(5)
                if (i > 0) leftMargin = dp(8)
            }
            addView(b)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
