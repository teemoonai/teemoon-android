// ports: the planning notes (iOS's row profile) and the crop script of
//        the planning notes (cmp.py: line 1 = 0-18 pt below the pills, the best-ink frame) — the top edge held to
//        iOS's numbers on the PIXEL's own text (fix/120-title-edge-match-ios, 2026-12-06: iOS is the reference).
//
// TitleEdgeProfileTest models the edge on Java2D text with a blur of sigma = radius in pt; the Pixel's stills of 8488c67c read line 1 under the pills
// SHARPER than that model (cmp.py: teemoon dark 1.21, nap cat light 0.91; iOS 0.84 and 0.56). Two reasons, both fixed here: Android's BlurEffect radius
// is not a sigma (hwui's RenderEffect passes it through Blur::convertRadiusToSigma: sigma = 0.57735 r + 0.5 px), and the metric depends on the font's
// own rendering (the Pixel's sharp body rows read ~1.6 by cmp.py's arithmetic, Java2D's far less).
//
// So this model starts from the Pixel's own pixels: titleedge/pixel-<look>-2db5939a.png is the luma of a 2db5939a still (rows 440-1249 of 2410, the
// e2e app's seeded long thread, fully sharp there), its text lines tiled up under the pills at each phase, then drawn as ComposerEdgeBlur.titleEdge
// draws it (each layer's weights times the host's top fade applied BEFORE its blur, a Decal gaussian at hwui's sigma, the copies added, the dim over),
// resized to 1184 px as PIL's LANCZOS does, and measured with profile.py's arithmetic at cmp.py's pill rows (189-322). Calibration: the 8488c67c
// layers read here 1.28 / 0.77 (Python, same pipeline: 1.282 / 0.768); the Pixel read 1.21 / 0.91 (its napcat frame is one phase of this sweep's
// 0.71-1.10).
package ai.teemoon.app

import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleEdgePixelModelTest {
    /** One Pixel still: its ground, the pills' bottom (px of 1080), its text lines' period, the first source line and the row the tiling stops at. */
    private data class Look(val name: String, val dark: Boolean, val ground: Double, val pillsBottom: Int, val period: Int, val src0: Int, val seam: Int,
                            val iosSharp: Double, val iosInk: Double, val iosBandInk: Double, val iosBandEdge: Double)

    private val looks = listOf(
        Look("teemoon-dark", true, 0.0, 288, 58, 471, 470, iosSharp = 0.84, iosInk = 0.41, iosBandInk = 0.21, iosBandEdge = 0.08),
        Look("napcat-light", false, 244.49, 294, 69, 453, 452, iosSharp = 0.56, iosInk = 0.42, iosBandInk = 0.29, iosBandEdge = 0.08),
    )

    /** cmp.py's line 1 and line 2, and the band level with the pills ([bandInk], [bandEdge]: see [measure]). */
    private data class Zones(val l1Ink: Double, val l1Sharp: Double, val l2Ink: Double, val l2Sharp: Double, val bandInk: Double = 0.0, val bandEdge: Double = 0.0)

    // ── the Pixel's picture ─────────────────────────────────────────────────────────────────────────────────────────────
    private fun crop(look: Look): Array<DoubleArray> {
        val img = ImageIO.read(javaClass.getResourceAsStream("/titleedge/pixel-${look.name}-2db5939a.png")!!)
        val full = Array(H) { DoubleArray(W) { look.ground } }
        for (y in 0 until img.height) for (x in 0 until W) full[CROP_TOP + y][x] = (img.raster.getSample(x, y, 0)).toDouble()
        return full
    }

    /** The still with its lines tiled up under the pills, [phase] px later; nothing above the host's top (the status bar's foot). */
    private fun source(full: Array<DoubleArray>, look: Look, phase: Int): Array<DoubleArray> {
        val s = Array(H) { full[it].copyOf() }
        for (y in HOST until look.seam) s[y] = full[look.src0 + (y - look.seam - phase).mod(2 * look.period)].copyOf()
        for (y in 0 until HOST) s[y] = DoubleArray(W) { look.ground }
        return s
    }

    // ── ComposerEdgeBlur.titleEdge ──────────────────────────────────────────────────────────────────────────────────────
    private fun gaussian(a: Array<DoubleArray>, rows: Int, sigma: Double): Array<DoubleArray> {
        val r = (4.0 * sigma + 0.5).toInt()   // scipy's truncate = 4
        val k = DoubleArray(2 * r + 1) { exp(-0.5 * (it - r) * (it - r) / (sigma * sigma)) }.let { v -> val s = v.sum(); DoubleArray(v.size) { v[it] / s } }
        val tmp = Array(rows) { y -> DoubleArray(W) { x -> var s = 0.0; for (i in -r..r) { val yy = y + i; if (yy in 0 until rows) s += k[i + r] * a[yy][x] }; s } }
        return Array(rows) { y -> DoubleArray(W) { x -> var s = 0.0; for (i in -r..r) { val xx = x + i; if (xx in 0 until W) s += k[i + r] * tmp[y][xx] }; s } }
    }

    private fun render(src: Array<DoubleArray>, look: Look, layers: List<TitleEdgeBands.Layer>, dim: List<Pair<Double, Double>>): Array<DoubleArray> {
        val g = look.ground; val pb = look.pillsBottom
        val sharpFrom = layers.single { it.radius == 0.0 }.stops.first { it.second >= 1.0 }.first
        val end = pb + sharpFrom * D
        val rows = (ceil(end).toInt() + 40).coerceIn(0, H)
        val ink = Array(rows) { y -> DoubleArray(W) { src[y][it] - g } }
        val sum = Array(rows) { DoubleArray(W) }
        for (l in layers) {
            val wt = DoubleArray(rows) { y -> if (y < HOST) 0.0 else TitleEdgeBands.weight(l, (y - pb) / D) * topFade((y - HOST) / D) }
            var c = Array(rows) { y -> DoubleArray(W) { ink[y][it] * wt[y] } }
            if (l.radius > 0.0) c = gaussian(c, rows, 0.57735 * l.radius * D + 0.5)   // hwui: Blur::convertRadiusToSigma
            for (y in 0 until rows) for (x in 0 until W) sum[y][x] += c[y][x]
        }
        val last = dim.last().first
        return Array(H) { y ->
            if (y >= rows || y >= end) return@Array src[y].copyOf()
            if (y < HOST) return@Array DoubleArray(W) { g }
            val yy = (y - pb) / D; val dv = if (yy < last) dimAt(dim, yy) else 0.0
            DoubleArray(W) { x -> (sum[y][x] * (1 - dv) + g).coerceIn(0.0, 255.0) }
        }
    }

    /** The host's top fade with the TOP_FADE of [TitleEdgeBands] (dp from the host's top). */
    private fun topFade(yDp: Double) = TitleEdgeBands.topFade(yDp)

    // ── PIL's LANCZOS resize to 1184 px wide (8 bit, horizontal pass then vertical) ─────────────────────────────────────────
    private fun lanczos(x: Double): Double {
        fun sinc(v: Double) = if (v == 0.0) 1.0 else sin(PI * v) / (PI * v)
        return if (x >= -3.0 && x < 3.0) sinc(x) * sinc(x / 3.0) else 0.0
    }

    private class Coeffs(val min: IntArray, val k: Array<LongArray>)

    private fun coeffs(inSize: Int, outSize: Int): Coeffs {
        val scale = inSize.toDouble() / outSize; val fs = max(scale, 1.0); val support = 3.0 * fs
        val mins = IntArray(outSize); val ks = arrayOfNulls<LongArray>(outSize)
        for (xx in 0 until outSize) {
            val center = (xx + 0.5) * scale
            val xmin = max((center - support + 0.5).toInt(), 0); val xmax = min((center + support + 0.5).toInt(), inSize) - xmin
            val w = DoubleArray(xmax) { lanczos((it + xmin - center + 0.5) / fs) }; val ww = w.sum()
            mins[xx] = xmin
            ks[xx] = LongArray(xmax) { val v = w[it] / ww * (1 shl PRECISION); if (v < 0) (-0.5 + v).toLong() else (0.5 + v).toLong() }
        }
        return Coeffs(mins, ks.requireNoNulls())
    }

    private fun clip8(v: Long): Double = (v shr PRECISION).coerceIn(0L, 255L).toDouble()

    private fun to1184(a: Array<DoubleArray>): Array<DoubleArray> {
        val u = Array(H) { y -> LongArray(W) { floor(a[y][it] + 0.5).toLong().coerceIn(0L, 255L) } }   // np.round to uint8 (no .5 ties in practice)
        val ch = coeffs(W, OUT_W); val cv = coeffs(H, OUT_H)
        val needIn = min(H, cv.min[PROFILE_ROWS] + cv.k[PROFILE_ROWS].size + 1)   // one row past the profile's: its last row's gradient reads the next
        val hor = Array(needIn) { y -> LongArray(OUT_W) { xx -> var s = 1L shl (PRECISION - 1); val m = ch.min[xx]; for ((i, k) in ch.k[xx].withIndex()) s += u[y][m + i] * k; clip8(s).toLong() } }
        return Array(PROFILE_ROWS + 1) { yy -> DoubleArray(OUT_W) { x -> var s = 1L shl (PRECISION - 1); val m = cv.min[yy]; for ((i, k) in cv.k[yy].withIndex()) s += hor[m + i][x] * k; clip8(s) } }
    }

    // ── profile.py + cmp.py's zones ─────────────────────────────────────────────────────────────────────────────────────
    private fun percentile(v: DoubleArray, q: Double): Double {
        val s = v.sorted(); val idx = q / 100.0 * (s.size - 1); val lo = floor(idx).toInt(); val hi = min(lo + 1, s.size - 1)
        return s[lo] + (s[hi] - s[lo]) * (idx - lo)
    }

    private fun measure(l: Array<DoubleArray>, dark: Boolean): Zones {
        val px = OUT_W / 402.0
        data class Row(val y: Int, val ink: Double, val grad: Double, val ground: Double = Double.NaN)
        val rows = (0 until PROFILE_ROWS).map { y ->
            val cols = (48 until 1130).filter { x -> !(y < 165 && (x < 330 || x >= 820)) && !(y >= PILLS_TOP && y < PILLS_BOTTOM) }
            if (cols.size < 40) return@map Row(y, Double.NaN, Double.NaN)
            val r = DoubleArray(cols.size) { l[y][cols[it]] }
            val ground = percentile(r, if (dark) 10.0 else 90.0)
            val ink = r.sumOf { abs(it - ground) } / r.size
                        val grad = cols.sumOf { x -> abs(l[y][min(x + 1, OUT_W - 1)] - l[y][x]) + abs(l[y + 1][x] - l[y][x]) } / cols.size
            Row(y, ink, grad, ground)
        }
        val ref = rows.filter { it.y >= PILLS_BOTTOM + 60 * px && !it.ink.isNaN() }
        val inks = ref.map { it.ink }.toDoubleArray(); val p75 = percentile(inks, 75.0)
        val ir = inks.filter { it >= p75 }.average(); val ar = ref.filter { it.ink > 0.25 * ir }.map { it.grad / it.ink }.average()
        fun zone(a: Double, b: Double): Pair<Double, Double> {
            val sel = rows.filter { val pt = (it.y - PILLS_BOTTOM) / px; pt >= a && pt < b && !it.ink.isNaN() }
            val ink = sel.map { it.ink / ir }
            val sh = sel.filter { it.ink > 0.12 * ir }
            return ink.average() to sh.sumOf { (it.grad / it.ink) / ar * (it.ink / ir) } / sh.sumOf { it.ink / ir }
        }
        val (i1, s1) = zone(0.0, 18.0); val (i2, s2) = zone(27.0, 45.0)
        // The band level with the pills (the maintainer 2026-12-07 via review, dark mode: "you can make out the text still behind title"): its rows (the host's top,
        // 172 px of 1080, to the pills' bottom) in the gaps between the pills on the Pixel (3 dp in from each), against the still's ground (the median of
        // its body rows' grounds). ink: mean |luma - ground| over a sharp line's; edge: mean gradient over a sharp line's (ink x sharpness), so 1 is
        // sharp text and 0 nothing to read. band.py in the planning notes reads the same off a still.
        val g = ref.map { it.ground }.sorted().let { v -> if (v.size % 2 == 1) v[v.size / 2] else (v[v.size / 2 - 1] + v[v.size / 2]) / 2 }
        val s = OUT_W / 1080.0
        val gapCols = BAND_GAPS.flatMap { (a, b) -> ((a * s).roundToInt() until (b * s).roundToInt()).toList() }
        val bandRows = (BAND_TOP * s).roundToInt() until (PILLS_BOTTOM_PX * s).roundToInt()
        var bi = 0.0; var bg = 0.0; var n = 0
        for (y in bandRows) for (x in gapCols) { bi += abs(l[y][x] - g); bg += abs(l[y][min(x + 1, OUT_W - 1)] - l[y][x]) + abs(l[y + 1][x] - l[y][x]); n++ }
        return Zones(i1, s1, i2, s2, bi / n / ir, bg / n / (ir * ar))
    }

    /** Every phase (6 px steps through two lines' period): the zones of the edge drawn with [layers]. */
    /** [TitleEdgeBands.dimAt] over any [stops]. */
    private fun dimAt(stops: List<Pair<Double, Double>>, y: Double): Double {
        if (y <= stops.first().first) return stops.first().second
        for ((a, b) in stops.zipWithNext()) if (y <= b.first) return a.second + (b.second - a.second) * (y - a.first) / (b.first - a.first)
        return 0.0
    }

    private fun sweep(look: Look, layers: List<TitleEdgeBands.Layer>, dim: List<Pair<Double, Double>> = TitleEdgeBands.DIM_STOPS): List<Zones> {
        val full = crop(look)
        return (0 until look.period step 6).map { ph -> measure(to1184(render(source(full, look, ph), look, layers, dim)), look.dark) }
    }

    /** cmp.py's pick: the frame with the most ink on line 1. */
    private fun best(z: List<Zones>) = z.maxBy { it.l1Ink }

    /**
     * 2026-12-06 (iOS is the reference): line 1 under the pills reads iOS's sharpness by cmp.py's arithmetic, teemoon dark 0.84 and nap cat
     * light 0.56, within [SHARP_TOLERANCE]; its ink stays about where 8488c67c had it (0.50 / 0.36; iOS 0.41 / 0.42), within [INK_TOLERANCE] of iOS's;
     * and line 2 (27-45 pt) is sharp again, at least [LINE2_SHARP] of the unblurred picture's in every frame, as on iOS.
     */
    @Test fun lineOneUnderThePillsReadsIOSsSharpnessOnThePixelsText() {
        val failures = ArrayList<String>(); val table = StringBuilder()
        for (look in looks) {
            val got = sweep(look, TitleEdgeBands.LAYERS); val sharp = sweep(look, SHARP)
            val b = best(got)
            table.append("%-13s line 1 ink %.2f (iOS %.2f) sharp %.2f (iOS %.2f); line 2 sharp %.2f of the unblurred %.2f at the softest frame\n".format(
                look.name, b.l1Ink, look.iosInk, b.l1Sharp, look.iosSharp, got.indices.minOf { got[it].l2Sharp / sharp[it].l2Sharp }, sharp.minOf { it.l2Sharp }))
            if (abs(b.l1Sharp - look.iosSharp) > SHARP_TOLERANCE) failures += "${look.name}: line 1 sharpness %.2f, iOS %.2f".format(b.l1Sharp, look.iosSharp)
            if (abs(b.l1Ink - look.iosInk) > INK_TOLERANCE) failures += "${look.name}: line 1 ink %.2f, iOS %.2f".format(b.l1Ink, look.iosInk)
            for (i in got.indices) if (got[i].l2Sharp < LINE2_SHARP * sharp[i].l2Sharp) failures += "${look.name} phase ${6 * i}: line 2 sharpness %.2f, unblurred %.2f".format(got[i].l2Sharp, sharp[i].l2Sharp)
        }
        println("TITLE-EDGE on the Pixel's text, cmp.py's metric:\n$table")
        assertTrue("$table" + failures.joinToString("\n"), failures.isEmpty())
    }

    /** The check bites: 8488c67c's layers (1.1 dp and 0.5 dp under the pills), which the Pixel read at 1.21 / 0.91, read too sharp here too. */
    /**
     * The band level with the pills unreadable (the maintainer 2026-12-07 via review: "in dark mode you can make out the text still behind title"; the 33659de1
     * crop showed "intent" and "inds t" in the gaps between the pills): in its worst frame (text right behind the pills) the band's ink at most
     * [BAND_INK_OVER] and its edge at most [BAND_EDGE_OVER] over iOS's worst still (band.py on its top-<look> stills, the same rows and gaps:
     * teemoon dark ink 0.21 edge 0.08, nap cat light 0.29 / 0.08). Line 1 stays held by [lineOneUnderThePillsReadsIOSsSharpnessOnThePixelsText].
     */
    @Test fun theBandLevelWithThePillsIsUnreadableAsOnIOS() {
        val failures = ArrayList<String>(); val table = StringBuilder()
        for (look in looks) {
            val got = sweep(look, TitleEdgeBands.LAYERS)
            val ink = got.maxOf { it.bandInk }; val edge = got.maxOf { it.bandEdge }
            table.append("%-13s band ink %.2f (iOS %.2f) edge %.2f (iOS %.2f), the worst frame\n".format(look.name, ink, look.iosBandInk, edge, look.iosBandEdge))
            if (ink > look.iosBandInk + BAND_INK_OVER) failures += "${look.name}: band ink %.2f over iOS's %.2f".format(ink, look.iosBandInk)
            if (edge > look.iosBandEdge + BAND_EDGE_OVER) failures += "${look.name}: band edge %.2f over iOS's %.2f: glyphs readable".format(edge, look.iosBandEdge)
        }
        println("TITLE-EDGE the band level with the pills on the Pixel's text:\n$table")
        assertTrue("$table" + failures.joinToString("\n"), failures.isEmpty())
    }

    /** The check bites: 33659de1's band (4.5 dp to 2 dp above the pills' bottom, a 10% dim), which the Pixel read at ink 0.42 edge 0.19 in teemoon dark. */
    @Test fun theReadableBandOf33659de1IsCaught() {
        val look = looks.first { it.name == "teemoon-dark" }
        val got = sweep(look, TUNED_33659DE1, dim = DIM_33659DE1)
        val edge = got.maxOf { it.bandEdge }
        println("TITLE-EDGE 33659de1's band, teemoon dark: edge %.2f (the Pixel read 0.19; iOS %.2f)".format(edge, look.iosBandEdge))
        assertTrue("33659de1's band is not caught: edge %.2f".format(edge), edge > look.iosBandEdge + BAND_EDGE_OVER)
    }

    @Test fun theLayersThePixelReadTooSharpAreCaught() {
        val look = looks.first { it.name == "teemoon-dark" }
        val b = best(sweep(look, OLD_8488C67C, dim = DIM_33659DE1))
        println("TITLE-EDGE 8488c67c's layers, teemoon dark: line 1 sharp %.2f (the Pixel read 1.21; iOS %.2f)".format(b.l1Sharp, look.iosSharp))
        assertTrue("8488c67c's line 1 is not caught: %.2f".format(b.l1Sharp), b.l1Sharp - look.iosSharp > SHARP_TOLERANCE)
        assertTrue("the model no longer reads the Pixel's 1.21 for 8488c67c: %.2f".format(b.l1Sharp), abs(b.l1Sharp - 1.21) <= 0.1)
    }

    private companion object {
        const val W = 1080; const val H = 2410; const val CROP_TOP = 440
        const val OUT_W = 1184; const val OUT_H = 2642   // PIL: round(2410 * 1184 / 1080)
        const val PROFILE_ROWS = 1300
        const val HOST = 172                       // the host's top on the Pixel 10 Pro (the status bar's foot), px
        const val D = 2.625                        // the Pixel 10 Pro's density
        const val PILLS_TOP = 189; const val PILLS_BOTTOM = 322   // cmp.py's APILLS: 172 and 294 px of 1080 at 1184
        const val PRECISION = 22                   // PIL's 8 bpc PRECISION_BITS
        const val SHARP_TOLERANCE = 0.1
        /** The band (px of 1080 on the Pixel 10 Pro): from the host's top to the pills' bottom (teemoon's 288 rounded to nap cat's 294, as cmp.py), in the gaps. */
        const val BAND_TOP = 172; const val PILLS_BOTTOM_PX = 294
        val BAND_GAPS = listOf(145 to 206, 842 to 935)
        const val BAND_INK_OVER = 0.05
        const val BAND_EDGE_OVER = 0.02
        const val INK_TOLERANCE = 0.1
        const val LINE2_SHARP = 0.85

        val SHARP = listOf(TitleEdgeBands.Layer(0.0, listOf(-200.0 to 1.0, -199.0 to 1.0)))
        /** The layers and dim of 33659de1 (the first iOS match: line 1 right, the band readable), and 8488c67c's dim (the same). */
        val TUNED_33659DE1 = listOf(
            TitleEdgeBands.Layer(4.5, listOf(-14.0 to 1.0, -2.0 to 0.0)),
            TitleEdgeBands.Layer(1.6, listOf(-14.0 to 0.0, -2.0 to 1.0, 2.0 to 1.0, 14.0 to 0.0)),
            TitleEdgeBands.Layer(1.2, listOf(2.0 to 0.0, 14.0 to 1.0, 18.0 to 1.0, 30.0 to 0.0)),
            TitleEdgeBands.Layer(0.0, listOf(18.0 to 0.0, 30.0 to 1.0)),
        )
        val DIM_33659DE1 = listOf(0.0 to 0.10, 8.0 to 0.30, 16.0 to 0.25, 28.0 to 0.0)
        val OLD_8488C67C = listOf(
            TitleEdgeBands.Layer(4.5, listOf(-14.0 to 1.0, -2.0 to 0.0)),
            TitleEdgeBands.Layer(1.1, listOf(-14.0 to 0.0, -2.0 to 1.0, 2.0 to 1.0, 14.0 to 0.0)),
            TitleEdgeBands.Layer(0.5, listOf(2.0 to 0.0, 14.0 to 1.0, 18.0 to 1.0, 30.0 to 0.0)),
            TitleEdgeBands.Layer(0.0, listOf(18.0 to 0.0, 30.0 to 1.0)),
        )
    }
}
