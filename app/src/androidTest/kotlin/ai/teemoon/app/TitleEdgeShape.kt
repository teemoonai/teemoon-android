package ai.teemoon.app

// android-only: the top edge's shape read off a screenshot of the device (fix/120-title-edge-rect, the maintainer 2026-12-06 on the Pixel 10 Pro, dev app
// c53b2fbc, shiba dark, a long on-device reply scrolled under the title bar: "Android title blurring is wrong", the planning notes
// 2026-12-06-pixel-title-blur-wrong.png). What he saw, and what each number here reads:
//  - a hard-edged rectangle of blurred text behind the pills, its top at the host's top (the status bar's foot) and its sides at the text's sides:
//    [Read.topStep], [Read.sideStep];
//  - the line under the pills cut in half, its top blurred at 4.5 dp and its bottom at 0.8: [Read.slice];
//  - and (review, the same day: "like [Claude iOS]'s") line 1 under the pills only lightly soft, sharpness at least 0.44 ([Read.line1Sharp]), and the text fully
//    sharp by 45 dp below the pills ([Read.sharpBy], [Read.sharp45]).
// Sharpness is tools/title_edge_profile.py's (iOS profile.py): a row's mean gradient per unit of ink over the same ratio in sharp body rows, so 1 is
// sharp text, a blur lowers it and a dim (which scales gradient and ink alike) does not. All in the screenshot's px; dp through the display's density.

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal object TitleEdgeShape {
    /** The host's top fade (TitleEdgeBands.TOP_FADE), as a literal so this reads the code before the fix too. */
    const val TOP_FADE_DP = 16.0
    /** The screen's top rows [Read.topEnergy] reads: where 87beb09b's top fade left the ground (its weight 0.14 at 6 dp). */
    const val TOP_ROWS_DP = 6.0

    /** The screen's geometry, px: the transcript host's top (the status bar's foot), the pills' rows and the columns they cover. */
    class Geometry(val hostTop: Int, val pillsTop: Int, val pillsBottom: Int, val pillCols: List<IntRange>, val density: Float, val left: Int, val right: Int)

    class Read(
        val ground: Int,
        /** Mean ink behind the pills (the gaps between them), from [TOP_FADE_DP] below the host's top to the pills' bottom: is there text under the bar. */
        val bandInk: Double,
        /** The ink of the host's top 2 dp of rows over the 3 dp of status bar above them, in the gaps (luma): a hard top edge is a jump here. */
        val topStep: Double,
        /** The largest isolated one-pixel jump of the column profile behind the pills, in the gaps (luma): a hard side edge of the blur. */
        val sideStep: Double, val sideAt: Int,
        /** The sharpness of the 3 dp of rows under the pills' bottom over that of the 3 dp above it, in the gaps (a cut row: a jump). */
        val slice: Double,
        val line1Ink: Double, val line1Sharp: Double,
        /** dp below the pills of the foot of the last text line reading under 0.85 sharpness (0: none; NaN: no line). */
        val sharpBy: Double,
        val sharp45: Double,
        /**
         * The band level with the pills, read in the gaps between them (3 dp in), from the host's top to the pills' bottom: its mean gradient over a sharp
         * line's (inkRef x acuRef), so 1 is sharp text and 0 nothing to read (fix/120-title-band-unreadable, the maintainer 2026-12-07 via review: "in dark mode you
         * can make out the text still behind title").
         */
        val bandEdge: Double = Double.NaN,
        /**
         * Mean ink in the status bar's strip above the host's top (3-22 dp above it, the middle 30% of the width, clear of the clock and the icons):
         * iOS 26's soft edge blurs the chat up through it (fix/120-title-band-top, the maintainer 2026-12-09 via review: "Android the blurred text doent reach
         * above the top of the title bar whereas it does in ios").
         */
        val stripInk: Double = Double.NaN,
        /**
         * The blurred chat's energy over the whole status bar (fix/120-title-band-top, the maintainer 2026-12-09 via review: "Android blurred text doesnt extend to
         * top of screen while ios does"): the mean ink of the screen's top [TOP_ROWS_DP] of rows (at most the host's top), the middle 30% of the
         * width (clear of the clock and the icons), minus the empty ground's own ink ([groundInk]). 87beb09b drew the chat from the screen's top but
         * its 16 dp top fade still took it to nothing over the top rows, so the dots showed there and the blur was one band low in the status bar.
         * Not the whole status bar: the AVD's is 52 dp, and the blur under its lower two thirds carried the mean past iOS's on 87beb09b (5.62 / 8.39
         * against iOS's 2.70 / 6.91); 2 dp bands of the top 24 dp showed the fade in the top 8 dp only (sloth dark 0.3, 0.7, 1.4, 2.1 against
         * iOS's 9.0, 8.2, 6.6, 4.4).
         */
        val topEnergy: Double = Double.NaN,
        /** The empty ground's ink in those columns: the mean of the body rows 60-220 dp below the pills that hold no text (row ink under 3 luma; the dots). */
        val groundInk: Double = Double.NaN,
    ) {
        override fun toString() = "ground %d bandInk %.1f topStep %.1f sideStep %.1f@%d slice %.2f line1 ink %.2f sharp %.2f sharpBy %.1f dp sharp45 %.2f bandEdge %.3f stripInk %.1f topEnergy %.2f groundInk %.2f"
            .format(ground, bandInk, topStep, sideStep, sideAt, slice, line1Ink, line1Sharp, sharpBy, sharp45, bandEdge, stripInk, topEnergy, groundInk)
    }

    fun read(bmp: Bitmap, g: Geometry): Read {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h); bmp.getPixels(px, 0, w, 0, 0, w, h)
        val l = IntArray(w * h) { val c = px[it]; (299 * (c shr 16 and 0xff) + 587 * (c shr 8 and 0xff) + 114 * (c and 0xff)) / 1000 }
        fun lum(x: Int, y: Int) = l[y * w + x]
        fun dp(v: Double) = (v * g.density).toInt()
        val pb = g.pillsBottom
        val y1 = min(h - 2, pb + dp(220.0))
        // the ground: the commonest luma under the bar
        val hist = IntArray(256); for (y in g.hostTop until y1) for (x in g.left until g.right) hist[lum(x, y)]++
        val ground = hist.indices.maxBy { hist[it] }
        fun ink(x: Int, y: Int) = abs(lum(x, y) - ground).toDouble()
        fun grad(x: Int, y: Int) = (abs(lum(x + 1, y) - lum(x, y)) + abs(lum(x, y + 1) - lum(x, y))).toDouble()
        val margin = dp(3.0)
        val gaps = (g.left until g.right).filter { x -> g.pillCols.none { x in (it.first - margin)..(it.last + margin) } }
        val all = (g.left until g.right).toList()
        fun rowInk(y: Int, cols: List<Int>) = cols.sumOf { ink(it, y) } / cols.size
        fun rowGrad(y: Int, cols: List<Int>) = cols.sumOf { grad(it, y) } / cols.size

        // The user's bubble is not text: a fill is ink with no gradient, and reads as a blurred line (the first Pixel run, 2026-12-06: "line 1" at
        // 0.12-0.20 was the bubble's fill under the pills, and sharp45 0.33 its border). A bubble row: its quarter-darkest columns right of 76 dp
        // are off the ground (more than 3 luma: the fill, text or not), and the reply's left margin (12-57 dp: every reply line starts there; the
        // bubble keeps 48 dp of leading air) is empty. Its rows, and 3 dp round them, are left out of every sharpness read.
        val filled = BooleanArray(h)
        run {
            val body = (dp(76.0) until g.right).toList(); val lead = (g.left until dp(57.0)).toList()
            val fr = BooleanArray(h) { y -> y in g.hostTop until y1 + 1 && body.map { ink(it, y) }.sorted()[body.size / 4] > 3 && rowInk(y, lead) < 2 }
            for (y in 0 until h) if (fr[y]) for (k in max(0, y - margin)..min(h - 1, y + margin)) filled[k] = true
        }
        // the sharp reference: body rows 60-220 dp below the pills, full width
        val ref = (pb + dp(60.0) until y1).filter { !filled[it] }.map { rowInk(it, all) to rowGrad(it, all) }
        val inks = ref.map { it.first }.sorted(); val p75 = inks[(inks.size * 0.75).toInt().coerceAtMost(inks.size - 1)]
        val inkRef = ref.filter { it.first >= p75 }.map { it.first }.average()
        val acuRef = ref.filter { it.first > 0.25 * inkRef }.map { it.second / it.first }.average()
        fun sharp(rows: IntRange, cols: List<Int>): Double {
            val rs = rows.filter { !filled[it] }.map { rowInk(it, cols) to rowGrad(it, cols) }.filter { it.first > 0.12 * inkRef }
            if (rs.isEmpty()) return Double.NaN
            return rs.sumOf { (it.second / it.first) / acuRef * it.first } / rs.sumOf { it.first }
        }
        // The text LINES under the pills: runs of rows with ink (gaps of up to 2 rows inside a run), at least 4 dp tall, none of them filled.
        // Each line's sharpness is read over its rows below the pills' bottom (at least 2 dp of them). Reading fixed windows instead (the first
        // version) put "line 1" on the empty rows between the title bar and the first line, and its 3 dp windows read a sharp glyph row's thin
        // parts as soft, so "sharp by" was 59.8 dp in red and green alike.
        class Line(val top: Double, val bottom: Double, val sharp: Double, val ink: Double) { val centre get() = (top + bottom) / 2 }
        val lines = ArrayList<Line>()
        run {
            val inked = (pb - dp(10.0) until min(h - 1, pb + dp(75.0))).filter { !filled[it] && rowInk(it, all) > 0.12 * inkRef }
            val runs = ArrayList<MutableList<Int>>()
            for (y in inked) { if (runs.isEmpty() || y - runs.last().last() > 2) runs += mutableListOf(y) else runs.last() += y }
            for (r in runs) {
                if (r.size < dp(4.0)) continue
                val below = r.filter { it >= pb }; if (below.size < dp(2.0)) continue
                val sh = sharp(below.first()..below.last(), all)
                lines += Line((r.first() - pb) / g.density.toDouble(), (r.last() - pb) / g.density.toDouble(), sh, below.map { rowInk(it, all) }.average() / inkRef)
            }
        }
        val bandInk = (g.hostTop + dp(TOP_FADE_DP) until pb).map { rowInk(it, gaps) }.average()
        val above = (g.hostTop - dp(3.0) until g.hostTop - 1).map { rowInk(it, gaps) }.average()
        val below = (g.hostTop until g.hostTop + dp(2.0)).map { rowInk(it, gaps) }.average()

        // the column profile behind the pills, segment by segment of gap columns
        var sideStep = 0.0; var sideAt = -1
        val rows = (g.hostTop until pb).toList()
        val segments = ArrayList<IntRange>(); var start = -1
        for ((i, x) in gaps.withIndex()) { if (start < 0) start = x; if (i == gaps.lastIndex || gaps[i + 1] != x + 1) { segments += start..x; start = -1 } }
        for (s in segments) {
            if (s.last - s.first < 8) continue
            val c = DoubleArray(s.last - s.first + 1) { i -> rows.sumOf { ink(s.first + i, it) } / rows.size }
            for (i in 2 until c.size - 3) {
                val e = abs(c[i + 1] - c[i]) - max(abs(c[i] - c[i - 1]), abs(c[i + 2] - c[i + 1]))
                if (e > sideStep) { sideStep = e; sideAt = s.first + i }
            }
        }

        val slice = sharp(pb until pb + dp(3.0), gaps) - sharp(pb - dp(3.0) until pb, gaps)
        // line 1: the first line centred 2-18 dp below the pills (a line centred higher is mostly behind them)
        val first = lines.firstOrNull { it.centre >= 2.0 && it.centre < 18.0 }
        val line1Ink = first?.ink ?: 0.0
        val line1Sharp = first?.sharp ?: Double.NaN
        // sharp from: the foot of the last line under 0.85 that starts in the first 60 dp (0: every line read is sharp; NaN: no line)
        val read = lines.filter { it.top < 60.0 }
        val sharpBy = if (read.isEmpty()) Double.NaN else read.filter { it.sharp < 0.85 }.maxOfOrNull { it.bottom } ?: 0.0
        val sharp45 = sharp(pb + dp(45.0) until pb + dp(60.0), all)
        val bandEdge = (g.hostTop until pb).map { rowGrad(it, gaps) }.average() / (inkRef * acuRef)
        val mid = (w * 35 / 100 until w * 65 / 100).toList()
        val stripInk = (max(0, g.hostTop - dp(22.0)) until max(1, g.hostTop - dp(3.0))).map { rowInk(it, mid) }.average()
        val groundRows = (pb + dp(60.0) until y1).map { rowInk(it, mid) }.filter { it < 3.0 }
        val groundInk = if (groundRows.isEmpty()) 0.0 else groundRows.average()
        val topEnergy = (0 until max(1, min(g.hostTop, dp(TOP_ROWS_DP)))).map { rowInk(it, mid) }.average() - groundInk
        return Read(ground, bandInk, below - above, sideStep, sideAt, slice, line1Ink, line1Sharp, sharpBy, sharp45, bandEdge, stripInk, topEnergy, groundInk)
    }

    /**
     * A photo under the pills (fix/120-title-blur-image, the maintainer 2026-12-08 on the Pixel, dev 4326ad3a, shiba dark, an on-device chat with a photo:
     * "Android title blur still not perfect"; the planning notes). His still read a one-row bright line across
     * the photo 18 dp below the pills (+27 luma over its neighbours) and a fainter one at 30 dp (+4): text hides such a row, a photo does not.
     * [photo] is the image's bounds in the screenshot, px. Read over its columns 16 dp in from each side (the corners), below the pills only.
     */
    class PhotoRead(
        /** The largest one-row jump of the row-mean luma from its neighbours' mean, 0-40 dp below the pills (a seam), and where (dp below the pills). */
        val seam: Double, val seamAt: Double,
        /** The photo's horizontal gradient 2-8 dp below the pills over its gradient 50-70 dp below them (sharp): 1 is unblurred. */
        val sharp: Double,
    ) { override fun toString() = "photo seam %.1f at %.1f dp, sharp %.2f".format(seam, seamAt, sharp) }

    fun readPhoto(bmp: Bitmap, g: Geometry, photo: android.graphics.Rect): PhotoRead? {
        val w = bmp.width
        fun dp(v: Double) = (v * g.density).toInt()
        val pb = g.pillsBottom
        val x0 = photo.left + dp(16.0); val x1 = photo.right - dp(16.0)
        if (x1 - x0 < dp(40.0) || photo.top > pb || photo.bottom < pb + dp(72.0)) return null
        val px = IntArray(w * bmp.height); bmp.getPixels(px, 0, w, 0, 0, w, bmp.height)
        fun lum(x: Int, y: Int): Int { val c = px[y * w + x]; return (299 * (c shr 16 and 0xff) + 587 * (c shr 8 and 0xff) + 114 * (c and 0xff)) / 1000 }
        fun mean(y: Int) = (x0 until x1).sumOf { lum(it, y) }.toDouble() / (x1 - x0)
        fun gradX(y: Int) = (x0 until x1 - 1).sumOf { abs(lum(it + 1, y) - lum(it, y)) }.toDouble() / (x1 - x0 - 1)
        val ys = (pb + 1 until pb + dp(40.0)).toList()
        val m = ys.associateWith { mean(it) }
        var seam = 0.0; var at = 0
        for (y in ys.drop(1).dropLast(1)) { val e = abs(m.getValue(y) - (m.getValue(y - 1) + m.getValue(y + 1)) / 2); if (e > seam) { seam = e; at = y } }
        val band = (pb + dp(2.0) until pb + dp(8.0)).map { gradX(it) }.average()
        val ref = (pb + dp(50.0) until pb + dp(70.0)).map { gradX(it) }.average()
        return PhotoRead(seam, (at - pb) / g.density.toDouble(), band / ref)
    }
}
