package com.visionclick.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.app.AlertDialog
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private lateinit var selectionView: SelectionView
    private lateinit var status: TextView
    private lateinit var templatesText: TextView
    private lateinit var capturesContainer: LinearLayout
    private lateinit var captureCountText: TextView
    private lateinit var countInput: EditText
    private lateinit var intervalInput: EditText
    private lateinit var delayInput: EditText
    private var loadedBitmap: Bitmap? = null

    private val imagePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) loadImage(uri)
    }

    private val projectionRequest = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val count = countInput.text.toString().toIntOrNull()?.coerceIn(1, 20) ?: 20
            val interval = intervalInput.text.toString().toLongOrNull()?.coerceAtLeast(500L) ?: 500L
            val delay = delayInput.text.toString().toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val service = Intent(this, CaptureService::class.java).apply {
                putExtra(CaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(CaptureService.EXTRA_RESULT_DATA, result.data)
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

    private fun buildInterface() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(11, 18, 34))
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(28))
        }

        content.addView(TextView(this).apply {
            text = "VisionClick V3"
            textSize = 30f
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        content.addView(label("Reconnaissance visuelle • Capture • Scénarios", 13f, Color.LTGRAY))

        content.addView(sectionTitle("01  ·  Capturer l’écran"))
        content.addView(label("Jusqu’à 20 images par série. Intervalle minimum : 0,5 seconde.", 13f, 0xFFB8C4D8.toInt()))
        countInput = input("20", "Nombre d’images (1 à 20)")
        intervalInput = input("500", "Intervalle en millisecondes (minimum 500)")
        delayInput = input("0", "Attente avant la première capture (ms)")
        content.addView(countInput)
        content.addView(intervalInput)
        content.addView(delayInput)

        content.addView(actionButton("AUTORISER ET DÉMARRER", true) {
            val count = countInput.text.toString().toIntOrNull()
            val interval = intervalInput.text.toString().toLongOrNull()
            val delay = delayInput.text.toString().toLongOrNull()
            when {
                count == null || count !in 1..20 -> status.text = "Le nombre d’images doit être compris entre 1 et 20."
                interval == null || interval < 500 -> status.text = "L’intervalle minimum est de 500 ms."
                delay == null || delay < 0 -> status.text = "Le délai doit être positif ou nul."
                else -> {
                    val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    projectionRequest.launch(manager.createScreenCaptureIntent())
                }
            }
        })
        content.addView(actionButton("ARRÊTER LA CAPTURE", false) {
            startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
            status.text = "Demande d’arrêt envoyée."
        })

        content.addView(sectionTitle("02  ·  Captures enregistrées"))
        captureCountText = label("0 capture", 13f, 0xFFB8C4D8.toInt())
        content.addView(captureCountText)
        content.addView(actionButton("ACTUALISER LA LISTE", false) { refreshCaptures() })
        capturesContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(capturesContainer)

        content.addView(sectionTitle("03  ·  Créer un modèle de bouton"))
        content.addView(label("Choisis une capture ci-dessus ou importe une image. Dessine ensuite un rectangle autour du bouton.", 13f, 0xFFB8C4D8.toInt()))
        content.addView(actionButton("IMPORTER UNE IMAGE", false) { imagePicker.launch("image/*") })
        selectionView = SelectionView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(340))
            setBackgroundColor(0xFF18243A.toInt())
        }
        content.addView(selectionView)
        content.addView(actionButton("ENREGISTRER LE BOUTON SÉLECTIONNÉ", true) { saveSelectedTemplate() })
        templatesText = label("Aucun modèle enregistré.", 13f, Color.WHITE)
        content.addView(templatesText)

        content.addView(sectionTitle("État de l’application"))
        status = label("Prêt. Lance une capture ou sélectionne une image.", 14f, Color.WHITE)
        content.addView(status)

        scroll.addView(content)
        root.addView(scroll)
        setContentView(root)
    }

    private fun refreshCaptures() {
        if (!::capturesContainer.isInitialized) return
        capturesContainer.removeAllViews()
        val directory = File(getExternalFilesDir(null), "VisionClick/captures")
        val files = directory.listFiles { f -> f.isFile && (f.extension.equals("jpg", true) || f.extension.equals("png", true)) }
            ?.sortedBy { it.lastModified() } ?: emptyList()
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
                val params = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                params.bottomMargin = dp(8)
                layoutParams = params
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            val number = TextView(this).apply {
                text = (index + 1).toString()
                textSize = 18f
                setTextColor(Color.WHITE)
                setTypeface(null, android.graphics.Typeface.BOLD)
                gravity = android.view.Gravity.CENTER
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
            val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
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

    private fun loadCaptureFile(file: File) {
        try {
            val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            if (bitmap == null) {
                status.text = "Impossible d’ouvrir ${file.name}."
                return
            }
            loadedBitmap = bitmap
            selectionView.setBitmap(bitmap)
            status.text = "Capture chargée : ${file.name}. Tu peux dessiner la zone du bouton."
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

    private fun getNote(fileName: String): String = getSharedPreferences("visionclick_notes", MODE_PRIVATE).getString(fileName, "") ?: ""

    private fun loadImage(uri: Uri) {
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                val bitmap = BitmapFactory.decodeStream(input)
                if (bitmap == null) { status.text = "Impossible de lire cette image."; return }
                loadedBitmap = bitmap
                selectionView.setBitmap(bitmap)
                status.text = "Image importée. Dessine un rectangle autour d’un bouton."
            }
        } catch (e: Exception) {
            status.text = "Erreur image : ${e.localizedMessage}"
        }
    }

    private fun saveSelectedTemplate() {
        val bitmap = loadedBitmap ?: run { status.text = "Sélectionne d’abord une capture."; return }
        val rect = selectionView.getSelectedBitmapRect() ?: run { status.text = "Dessine d’abord un rectangle."; return }
        val left = rect.left.coerceIn(0, bitmap.width - 1)
        val top = rect.top.coerceIn(0, bitmap.height - 1)
        val right = rect.right.coerceIn(left + 1, bitmap.width)
        val bottom = rect.bottom.coerceIn(top + 1, bitmap.height)
        val crop = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
        val color = averageColor(crop)
        val colorText = String.format(Locale.US, "#%02X%02X%02X", Color.red(color), Color.green(color), Color.blue(color))
        status.text = "Lecture du texte du modèle…"
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        recognizer.process(InputImage.fromBitmap(crop, 0))
            .addOnSuccessListener { result ->
                val labelText = result.text.trim().ifEmpty { "Bouton sans texte" }
                val prefs = getSharedPreferences("visionclick", MODE_PRIVATE)
                val array = try { JSONArray(prefs.getString("templates", "[]")) } catch (_: Exception) { JSONArray() }
                array.put(JSONObject().put("text", labelText).put("color", colorText).put("savedAt", System.currentTimeMillis()))
                prefs.edit().putString("templates", array.toString()).apply()
                status.text = "Modèle enregistré : $labelText ($colorText)."
                refreshTemplates()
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
        val array = try { JSONArray(getSharedPreferences("visionclick", MODE_PRIVATE).getString("templates", "[]")) } catch (_: Exception) { JSONArray() }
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

    private fun sectionTitle(value: String) = TextView(this).apply {
        text = value; textSize = 18f; setTextColor(Color.WHITE); setTypeface(null, android.graphics.Typeface.BOLD)
        setPadding(0, dp(22), 0, dp(8))
    }

    private fun label(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color); setPadding(0, dp(4), 0, dp(5))
    }

    private fun input(value: String, hintText: String) = EditText(this).apply {
        setText(value); hint = hintText; textSize = 15f; setSingleLine(true)
        setTextColor(Color.WHITE); setHintTextColor(0xFF9EACC2.toInt())
        setPadding(dp(12), dp(10), dp(12), dp(10)); setBackgroundColor(0xFF18243A.toInt())
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
    }

    private fun actionButton(title: String, primary: Boolean, action: () -> Unit) = Button(this).apply {
        text = title; isAllCaps = false; textSize = 14f
        setTextColor(Color.WHITE)
        setBackgroundColor(if (primary) 0xFF2866B2.toInt() else 0xFF34445E.toInt())
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(50)).apply { topMargin = dp(5); bottomMargin = dp(5) }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
