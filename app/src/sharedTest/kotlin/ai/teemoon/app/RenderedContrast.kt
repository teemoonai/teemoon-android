// Text contrast measured on the RENDERED pixels, not the tokens (pm 2026-11-30: the maintainer's iPhone showed the coconut dark
// sources sheet's text near-invisible, panel ink on the dark sheet, while every token pair passed). One copy, shared by the
// JVM sweep (ThemeLayoutSweepTest) and the device smoke tour (SmokeTourTest): pure Kotlin over ARGB ints, nothing
// theme-specific, so it runs unchanged on any branch's sheets.
package ai.teemoon.app

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

object RenderedContrast {
    /** WCAG 2.x: text 4.5:1; large text 3:1 (at least 24px, or 18.66px and bold). */
    const val TEXT = 4.5
    const val LARGE = 3.0

    /** Whether a run of [sizeDp] (the font size in dp, font scale included) at [weight] is WCAG's large text. */
    fun isLarge(sizeDp: Float, weight: Int): Boolean = sizeDp >= 24f || (sizeDp >= 18.66f && weight >= 700)
    fun floor(large: Boolean): Double = if (large) LARGE else TEXT

    /**
     * What the eye gets from one text box: [ground] is the most common colour in and just around the box (a text box is
     * mostly the surface behind it); [glyph] is the ink, read as the pixel standing furthest from the ground in contrast,
     * after dropping the top 2% (a stray pixel of another colour), so antialiased edges do not pull it down; [inkPixels]
     * counts the pixels that differ from the ground at all. No ink at all reads 1:1 — text that is not there to see.
     */
    data class Result(val ratio: Double, val glyph: Int, val ground: Int, val inkPixels: Int)

    /**
     * Measures the box [left, top, right, bottom) of an image [w]×[h] given as ARGB [px] (row-major). Null when the box has
     * no area on the image. The ring is [ring] pixels around the box, counted towards the ground only.
     */
    fun measure(px: IntArray, w: Int, h: Int, left: Int, top: Int, right: Int, bottom: Int, ring: Int = 2): Result? {
        val l = max(0, left); val t = max(0, top); val r = min(w, right); val b = min(h, bottom)
        if (r - l < 2 || b - t < 2) return null
        // the ground: the most common exact colour (a surface is flat; an average folded the pattern's antialiased edges in)
        val counts = HashMap<Int, Int>()
        for (y in max(0, t - ring) until min(h, b + ring)) for (x in max(0, l - ring) until min(w, r + ring)) {
            val c = px[y * w + x] or (0xFF shl 24); counts[c] = (counts[c] ?: 0) + 1
        }
        val ground = counts.maxBy { it.value }.key
        val lg = luminance(ground)
        val ratios = ArrayList<Pair<Double, Int>>()
        for (y in t until b) for (x in l until r) {
            val c = px[y * w + x]
            if (channelDelta(c, ground) <= 12) continue
            ratios += ratio(luminance(c), lg) to c
        }
        if (ratios.isEmpty()) return Result(1.0, ground, ground, 0)
        ratios.sortByDescending { it.first }
        val pick = ratios[min(ratios.size - 1, ratios.size / 50)]
        return Result(pick.first, pick.second, ground, ratios.size)
    }

    private fun channelDelta(a: Int, b: Int): Int = max(max(kotlin.math.abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)),
        kotlin.math.abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF))), kotlin.math.abs((a and 0xFF) - (b and 0xFF)))

    fun luminance(c: Int): Double {
        fun lin(v: Int): Double { val s = v / 255.0; return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * lin((c shr 16) and 0xFF) + 0.7152 * lin((c shr 8) and 0xFF) + 0.0722 * lin(c and 0xFF)
    }
    fun ratio(la: Double, lb: Double): Double = (max(la, lb) + 0.05) / (min(la, lb) + 0.05)

    fun hex(c: Int): String = "#%06X".format(c and 0xFFFFFF)
}
