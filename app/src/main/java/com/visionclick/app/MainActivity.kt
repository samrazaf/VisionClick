package com.visionclick.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var selectionView: SelectionView
    private lateinit var status: TextView
    private lateinit var templatesText: TextView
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
            status.text = "Capture lancée : maximum $count images, intervalle ${interval} ms. Consulte la notification VisionClick."
        } else {
            status.text = "Autorisation de capture refusée."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 16, 16, 16)
            setBackgroundColor(Color.rgb(15, 23, 42))
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        fun heading(text: String) = TextView(this).apply {
            this.text = text
            textSize = 19f
            setTextColor(Color.WHITE)
            setPadding(0, 14, 0, 6)
        }
        fun hint(text: String) = TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(Color.LTGRAY)
            setPadding(0, 4, 0, 8)
        }
        fun field(value: String, label: String): EditText {
            val wrapper = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            wrapper.addView(TextView(this).apply { text = label; setTextColor(Color.LTGRAY); textSize = 13f })
            return EditText(this).apply {
                setText(value)
                setSingleLine(true)
                textSize = 16f
                setTextColor(Color.WHITE)
                setHintTextColor(Color.GRAY)
                setHint(label)
                setPadding(12, 8, 12, 8)
                setBackgroundColor(Color.rgb(35, 45, 65))
            }
        }

        content.addView(TextView(this).apply {
            text = "VisionClick V2"
            textSize = 27f
            setTextColor(Color.WHITE)
        })
        content.addView(hint("Capture en série jusqu’à 20 images, avec un intervalle minimum de 500 ms. Les captures sont enregistrées dans le dossier privé de l’application."))

        content.addView(heading("1. Captures d’écran en série"))
        countInput = field("20", "Nombre de captures (1 à 20)")
        intervalInput = field("500", "Intervalle entre captures (ms, minimum 500)")
        delayInput = field("0", "Délai initial avant la première capture (ms)")
        content.addView(countInput)
        content.addView(intervalInput)
        content.addView(delayInput)

        val startCapture = Button(this).apply {
            text = "Autoriser et démarrer les captures"
            setOnClickListener {
                val count = countInput.text.toString().toIntOrNull()
                val interval = intervalInput.text.toString().toLongOrNull()
                val delay = delayInput.text.toString().toLongOrNull()
                if (count == null || count !in 1..20) {
                    status.text = "Le nombre doit être compris entre 1 et 20."
                } else if (interval == null || interval < 500) {
                    status.text = "L’intervalle minimum est de 500 ms."
                } else if (delay == null || delay < 0) {
                    status.text = "Le délai initial doit être positif ou nul."
                } else {
                    val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    projectionRequest.launch(manager.createScreenCaptureIntent())
                }
            }
        }
        content.addView(startCapture)
        content.addView(hint("Android affichera une demande d’autorisation. Une notification restera visible pendant la capture. Tu peux arrêter la série depuis le bouton ci-dessous."))

        val stopCapture = Button(this).apply {
            text = "Arrêter les captures"
            setOnClickListener { startService(Intent(this@MainActivity, CaptureService::class.java).setAction(CaptureService.ACTION_STOP)) }
        }
        content.addView(stopCapture)

        content.addView(heading("2. Bibliothèque de boutons"))
        content.addView(hint("Importe une capture, dessine une zone autour d’un bouton, puis enregistre son texte et sa couleur comme modèle. Tu peux enregistrer plusieurs modèles."))
        val choose = Button(this).apply {
            text = "Choisir une capture pour créer un modèle"
            setOnClickListener { imagePicker.launch("image/*") }
        }
        content.addView(choose)
        selectionView = SelectionView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 420)
        }
        content.addView(selectionView)
        val saveTemplate = Button(this).apply {
            text = "Enregistrer la zone comme modèle"
            setOnClickListener { saveSelectedTemplate() }
        }
        content.addView(saveTemplate)
        templatesText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(0, 8, 0, 8)
        }
        content.addView(templatesText)
        content.addView(heading("État"))
        status = TextView(this).apply {
            text = "Prêt. Choisis une capture ou démarre une série."
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(0, 8, 0, 16)
        }
        content.addView(status)

        scroll.addView(content)
        root.addView(scroll)
        setContentView(root)
        refreshTemplates()
    }

    private fun loadImage(uri: Uri) {
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                val bitmap = BitmapFactory.decodeStream(input)
                if (bitmap == null) {
                    status.text = "Impossible de lire cette image."
                    return
                }
                loadedBitmap = bitmap
                selectionView.setBitmap(bitmap)
                status.text = "Image chargée. Dessine un rectangle autour d’un bouton."
            }
        } catch (e: Exception) {
            status.text = "Erreur image : ${e.localizedMessage}"
        }
    }

    private fun saveSelectedTemplate() {
        val bitmap = loadedBitmap ?: run {
            status.text = "Importe d’abord une capture."
            return
        }
        val rect = selectionView.getSelectedBitmapRect() ?: run {
            status.text = "Dessine d’abord un rectangle."
            return
        }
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
                val label = result.text.trim().ifEmpty { "Bouton sans texte" }
                val prefs = getSharedPreferences("visionclick", MODE_PRIVATE)
                val array = try { JSONArray(prefs.getString("templates", "[]")) } catch (_: Exception) { JSONArray() }
                array.put(JSONObject().put("text", label).put("color", colorText).put("savedAt", System.currentTimeMillis()))
                prefs.edit().putString("templates", array.toString()).apply()
                status.text = "Modèle enregistré : $label ($colorText)."
                refreshTemplates()
                recognizer.close()
            }
            .addOnFailureListener { error ->
                status.text = "Erreur OCR : ${error.localizedMessage}"
                recognizer.close()
            }
    }

    private fun refreshTemplates() {
        if (!::templatesText.isInitialized) return
        val array = try {
            JSONArray(getSharedPreferences("visionclick", MODE_PRIVATE).getString("templates", "[]"))
        } catch (_: Exception) { JSONArray() }
        if (array.length() == 0) {
            templatesText.text = "Aucun modèle enregistré."
            return
        }
        val lines = (0 until array.length()).map { i ->
            val item = array.getJSONObject(i)
            "${i + 1}. ${item.optString("text")} — ${item.optString("color")}"
        }
        templatesText.text = "Modèles enregistrés :\n" + lines.joinToString("\n")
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
                r += Color.red(c); g += Color.green(c); b += Color.blue(c)
                count++
                x += stepX
            }
            y += stepY
        }
        if (count == 0L) return Color.TRANSPARENT
        return Color.rgb((r / count).toInt(), (g / count).toInt(), (b / count).toInt())
    }
}
