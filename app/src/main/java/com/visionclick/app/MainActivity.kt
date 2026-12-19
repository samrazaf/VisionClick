package com.visionclick.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var selectionView: SelectionView
    private lateinit var status: TextView
    private var loadedBitmap: Bitmap? = null

    private val imagePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) loadImage(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 18, 18, 18)
            setBackgroundColor(Color.rgb(15, 23, 42))
        }

        val heading = TextView(this).apply {
            text = "VisionClick"
            textSize = 26f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_VERTICAL
        }
        val intro = TextView(this).apply {
            text = "Importe une capture d’écran, puis dessine un rectangle autour du bouton à reconnaître."
            textSize = 14f
            setTextColor(Color.LTGRAY)
            setPadding(0, 8, 0, 12)
        }

        val pick = Button(this).apply {
            text = "Choisir une capture d’écran"
            setOnClickListener { imagePicker.launch("image/*") }
        }

        selectionView = SelectionView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        val analyze = Button(this).apply {
            text = "Analyser la zone dessinée"
            setOnClickListener { analyzeSelection() }
        }

        status = TextView(this).apply {
            text = "Étape 1 : importe une image."
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(0, 12, 0, 4)
        }

        root.addView(heading)
        root.addView(intro)
        root.addView(pick)
        root.addView(selectionView)
        root.addView(analyze)
        root.addView(status)
        setContentView(root)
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
                status.text = "Image chargée. Dessine un rectangle autour du bouton."
            }
        } catch (e: Exception) {
            status.text = "Erreur lors de l’ouverture de l’image : ${e.localizedMessage}"
        }
    }

    private fun analyzeSelection() {
        val bitmap = loadedBitmap ?: run {
            status.text = "Importe d’abord une capture d’écran."
            return
        }
        val rect = selectionView.getSelectedBitmapRect() ?: run {
            status.text = "Dessine d’abord un rectangle sur le bouton."
            return
        }

        val left = rect.left.coerceIn(0, bitmap.width - 1)
        val top = rect.top.coerceIn(0, bitmap.height - 1)
        val right = rect.right.coerceIn(left + 1, bitmap.width)
        val bottom = rect.bottom.coerceIn(top + 1, bitmap.height)
        val crop = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)

        val color = averageColor(crop)
        val colorText = String.format(
            Locale.US, "#%02X%02X%02X",
            Color.red(color), Color.green(color), Color.blue(color)
        )

        status.text = "Analyse du texte…"
        val image = InputImage.fromBitmap(crop, 0)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        recognizer.process(image)
            .addOnSuccessListener { result ->
                val foundText = result.text.trim().ifEmpty { "(aucun texte détecté)" }
                status.text = "Zone enregistrée\nTexte : $foundText\nCouleur moyenne : $colorText\n\nV1 : cette version apprend une zone depuis une capture. Elle ne clique pas encore sur les autres applications."
                recognizer.close()
            }
            .addOnFailureListener { error ->
                status.text = "Erreur OCR : ${error.localizedMessage}"
                recognizer.close()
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
