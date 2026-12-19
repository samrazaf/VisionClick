package com.visionclick.app

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class MatchResult(val found: Boolean, val score: Float, val rect: Rect?, val method: String)

/**
 * Recherche d'un bouton (image enregistrée) dans une capture d'écran.
 *  1. comparaison d'image en niveaux de gris (grossier puis affiné), d'abord près de la position d'origine ;
 *  2. contrôle de la couleur moyenne ;
 *  3. (en secours, voir [Ocr]) recherche du texte du bouton.
 */
object Matcher {
    val NOT_FOUND = MatchResult(false, 0f, null, "aucun")

    private class Gray(val w: Int, val h: Int, val d: IntArray)

    fun usableText(t: String) = t.trim().length >= 2 && t != "Bouton sans texte"

    fun findImage(screen: Bitmap, tpl: Bitmap, hint: Rect?, threshold: Float, color: Int?): MatchResult {
        val tw = tpl.width
        val th = tpl.height
        if (tw < 4 || th < 4 || screen.width < tw || screen.height < th) return NOT_FOUND

        // facteur de réduction : le modèle réduit fait environ 20 x 20 px
        var f = sqrt(tw.toDouble() * th / 400.0).toInt().coerceIn(1, 8)
        while (f > 1 && min(tw, th) / f < 8) f--

        val sc = toGray(screen, f)
        val tc = toGray(tpl, f)
        if (tc.w < 3 || tc.h < 3 || sc.w < tc.w || sc.h < tc.h) return NOT_FOUND
        val denom = max(meanAbsDev(tc), 8.0)
        val ts = if (tc.w * tc.h > 900) 2 else 1
        val samples = ((tc.w + ts - 1) / ts) * ((tc.h + ts - 1) / ts)
        val maxX = sc.w - tc.w
        val maxY = sc.h - tc.h

        var best: LongArray? = null
        if (hint != null) {
            val m = max(max(tw, th) * 2, 200) / f
            val x0 = (hint.left / f - m).coerceIn(0, maxX)
            val x1 = (hint.left / f + m).coerceIn(0, maxX)
            val y0 = (hint.top / f - m).coerceIn(0, maxY)
            val y1 = (hint.top / f + m).coerceIn(0, maxY)
            val r = search(sc, tc, x0..x1, y0..y1, ts)
            if (quality(r[0], samples, denom) >= threshold) best = r
        }
        if (best == null) best = search(sc, tc, 0..maxX, 0..maxY, ts)

        // affinage en pleine résolution autour du meilleur candidat
        val full = toGray(screen, 1)
        val tf = toGray(tpl, 1)
        val cx = best[1].toInt() * f
        val cy = best[2].toInt() * f
        val fx0 = (cx - f).coerceIn(0, screen.width - tw)
        val fx1 = (cx + f).coerceIn(0, screen.width - tw)
        val fy0 = (cy - f).coerceIn(0, screen.height - th)
        val fy1 = (cy + f).coerceIn(0, screen.height - th)
        val ts1 = sqrt(tw.toDouble() * th / 4000.0).toInt().coerceAtLeast(1)
        val samples1 = ((tw + ts1 - 1) / ts1) * ((th + ts1 - 1) / ts1)
        val r = search(full, tf, fx0..fx1, fy0..fy1, ts1)
        val q = quality(r[0], samples1, max(meanAbsDev(tf), 8.0))
        val rect = Rect(r[1].toInt(), r[2].toInt(), r[1].toInt() + tw, r[2].toInt() + th)
        if (q < threshold) return MatchResult(false, q, rect, "image")

        // contrôle de la couleur moyenne (évite de confondre deux boutons de même forme)
        if (color != null && colorDistance(avgColor(screen, rect), color) > 90) {
            return MatchResult(false, q, rect, "couleur")
        }
        return MatchResult(true, q, rect, "image")
    }

    /** Renvoie [SAD, x, y] du meilleur emplacement dans les plages données. */
    private fun search(s: Gray, t: Gray, xr: IntRange, yr: IntRange, ts: Int): LongArray {
        var best = Long.MAX_VALUE
        var bx = xr.first
        var by = yr.first
        for (y in yr) {
            for (x in xr) {
                var sad = 0L
                var ty = 0
                while (ty < t.h) {
                    val sRow = (y + ty) * s.w + x
                    val tRow = ty * t.w
                    var tx = 0
                    while (tx < t.w) {
                        sad += abs(s.d[sRow + tx] - t.d[tRow + tx])
                        tx += ts
                    }
                    if (sad >= best) break
                    ty += ts
                }
                if (sad < best) { best = sad; bx = x; by = y }
            }
        }
        return longArrayOf(best, bx.toLong(), by.toLong())
    }

    /**
     * 1 = identique. Une zone unie de même teinte donne ~0 (au lieu d'un faux « 90 % »),
     * car l'écart est rapporté au contraste propre du modèle.
     */
    private fun quality(sad: Long, samples: Int, denom: Double): Float =
        (1.0 - (sad.toDouble() / samples) / denom).toFloat()

    private fun meanAbsDev(g: Gray): Double {
        var sum = 0L
        for (v in g.d) sum += v
        val mean = sum.toDouble() / g.d.size
        var dev = 0.0
        for (v in g.d) dev += abs(v - mean)
        return dev / g.d.size
    }

    private fun toGray(bmp: Bitmap, f: Int): Gray {
        val w = bmp.width / f
        val h = bmp.height / f
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val out = IntArray(w * h)
        val area = f * f
        for (y in 0 until h) {
            for (x in 0 until w) {
                var s = 0
                for (dy in 0 until f) {
                    val row = (y * f + dy) * bmp.width + x * f
                    for (dx in 0 until f) {
                        val c = px[row + dx]
                        s += (((c shr 16) and 255) * 77 + ((c shr 8) and 255) * 150 + (c and 255) * 29) shr 8
                    }
                }
                out[y * w + x] = s / area
            }
        }
        return Gray(w, h, out)
    }

    private fun avgColor(bmp: Bitmap, r: Rect): Int {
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

    private fun colorDistance(a: Int, b: Int): Double {
        val dr = ((a shr 16) and 255) - ((b shr 16) and 255)
        val dg = ((a shr 8) and 255) - ((b shr 8) and 255)
        val db = (a and 255) - (b and 255)
        return sqrt((dr * dr + dg * dg + db * db).toDouble())
    }
}

/** Recherche du texte d'un bouton dans une capture (reconnaissance de texte ML Kit). */
object Ocr {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    suspend fun find(bmp: Bitmap, text: String): MatchResult {
        val target = norm(text.lines().maxByOrNull { it.length } ?: text)
        if (target.length < 2) return Matcher.NOT_FOUND
        val result: Text = suspendCancellableCoroutine<Text?> { cont ->
            recognizer.process(InputImage.fromBitmap(bmp, 0))
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
        } ?: return Matcher.NOT_FOUND
        var exact: Rect? = null
        var partial: Rect? = null
        outer@ for (block in result.textBlocks) {
            for (line in block.lines) {
                val n = norm(line.text)
                if (n == target) { exact = line.boundingBox; break@outer }
                if (partial == null) {
                    if (n.contains(target)) {
                        partial = line.boundingBox
                    } else {
                        for (el in line.elements) {
                            if (norm(el.text) == target) { partial = el.boundingBox; break }
                        }
                    }
                }
            }
        }
        val r = exact ?: partial
        return if (r != null) MatchResult(true, 0.9f, Rect(r), "texte") else Matcher.NOT_FOUND
    }
}
