package com.visionclick.app

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.max
import kotlin.math.sqrt

data class MatchResult(val found: Boolean, val score: Float, val rect: Rect?, val method: String)

/** Outils de couleur et de texte. (La détection d'un bouton se fait par lecture du texte, voir AutomationService.findText.) */
object Matcher {
    val NOT_FOUND = MatchResult(false, 0f, null, "aucun")

    fun usableText(t: String) = t.trim().length >= 2 && t != "Bouton sans texte"

    /** Couleur moyenne d'une zone de la capture. */
    fun avgColor(bmp: Bitmap, r: Rect): Int {
        val l = r.left.coerceIn(0, bmp.width - 1)
        val t = r.top.coerceIn(0, bmp.height - 1)
        val rr = r.right.coerceIn(l + 1, bmp.width)
        val bb = r.bottom.coerceIn(t + 1, bmp.height)
        val stepX = max((rr - l) / 20, 1)
        val stepY = max((bb - t) / 20, 1)
        var sr = 0L; var sg = 0L; var sb = 0L; var n = 0L
        var y = t
        while (y < bb) {
            var x = l
            while (x < rr) {
                val c = bmp.getPixel(x, y)
                sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255; n++
                x += stepX
            }
            y += stepY
        }
        if (n == 0L) return 0
        return (0xFF shl 24) or ((sr / n).toInt() shl 16) or ((sg / n).toInt() shl 8) or (sb / n).toInt()
    }

    /** Écart entre deux couleurs : 0 = identiques, ~441 = noir contre blanc. */
    fun colorDistance(a: Int, b: Int): Double {
        val dr = ((a shr 16) and 255) - ((b shr 16) and 255)
        val dg = ((a shr 8) and 255) - ((b shr 8) and 255)
        val db = (a and 255) - (b and 255)
        return sqrt((dr * dr + dg * dg + db * db).toDouble())
    }
}
