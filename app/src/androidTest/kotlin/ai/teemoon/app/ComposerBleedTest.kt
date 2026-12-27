package ai.teemoon.app

// android-only: the red-first device test for fix/120-composer-bleed (the maintainer 2026-12-09 on the Pixel at f3ae5db8, via review: "Theres bleed though in
// composer from chat text behnind composer android sloth dark"). The e2e app on the `teemoon` AVD: a seeded long thread on a fake local
// endpoint, nothing sent. The transcript is moved under the composer by the semantics action (no adb input), and two screenshots a few dp of
// scroll apart are differenced inside the composer panel: the panel's own controls are the same in both, so what changes is the transcript
// showing through it. Its edge energy is held against the same difference over sharp text above the panel.
//
// Contrast (the maintainer 2026-12-09 via review: "The transluxency of composer seems greater in Android than ios"): edges miss a blurred glow, so each
// still is also read for the CONTRAST the transcript keeps, under the panel's body and under its foot, against iOS's own stills read the same
// way. kept = the worst row's p98 of |Lm - that row's median Lm| over the zone / the sharp text's p99.9 |L - median| above the panel, where L
// is Rec.601 luma and Lm is L median-filtered over a 7-unit (dp / pt) window: the ground's ~3.5-unit dots go, blurred text stays; the row
// median takes out the glass's and the Lift shadow's vertical gradients. Zones: x from the panel's left + 32 (past its 30-unit corner: Lift's
// dark outline curves through the body's rows nearer the side) to 60% of its width (the peeker stands at the right); the body is the rows 4..18 below the panel's top (above the placeholder's glyphs), the foot the rows from the panel's
// bottom + 3 to the screen's bottom - 14 (above the home indicator / gesture handle). Sharp text: the rows 160..40 above the panel's top.
// iOS (python3 -I, PIL, the planning notes fix's sha8>/bleed.py over the 95f66143 stills full-*.png, 550 px
// wide = 1.368 px/pt, panel 24,998..526,1138 px; foot with text under it from ../../ios/bottom-strip/e34f391c/stills/after, strip rows
// 2462-2570 at 1184 wide, sharp text rows 900-1900, the worst of 6):
//   body kept  slow sloth dark 0.018 · shiba dark 0.018 · nap cat light 0.004 (Lift's opaque white panel)
//   foot kept  with text under it: dark 0.051 (teemoon dark) · light 0.076 (nap cat light); the 95f66143 stills have no text under their foot (0.004-0.013)
//
// fix/120-composer-fill (the maintainer 2026-12-09 on his Pixel at 2ae6845c, via review: "Composer still shows alot though", with his scrolled2 frame: a bright
// line half under the panel's top drew soft light streaks across the panel; then, with his iPhone shot the planning notes
// reference.png: "On ios text bw the composer and bottom screen edge is blurred. That is correct. I want that effect as its same as [Claude iOS]"). Three
// reads per still, against that iPhone shot (Display P3, converted to sRGB; 1184 px wide = 2.945 px/pt, panel 50,2147..1134,2452):
//  - the panel's colour: the body zone's mean RGB, CIE76 ΔE (sRGB D65 -> Lab) to iOS's at most [DE_LIMIT]. iOS: sloth dark the iPhone's #2D3132
//    (45.0, 49.4, 50.2); shiba dark the 95f66143 simulator still's body (62.7, 59.8, 58.1) moved by sloth's simulator -> iPhone step (-12.0, -11.8,
//    -11.6) = (50.7, 48.0, 46.5); nap cat light the 95f66143 still's Lift panel (253.3, 253.4, 253.3), opaque white, no glass to differ.
//  - streaks: the panel's upper half (rows top + 8 .. its middle, x from left + 130, past the placeholder, to 60%), (p99 - p1 of L) / the sharp
//    text's. The iPhone's reads 0.007 with a bright line half under the panel's top; the maintainer's scrolled2 frame 0.019. Limit [STREAK_LIMIT] 0.010.
//    The steps scroll 4 units apart over 48, two body lines, so some step puts a line half under the panel's top, as in his frame.
//  - the foot's blurred text: the foot zone (as above) median-filtered (7 units), (p98 - p2) / the sharp text's, the worst step. iOS: the iPhone
//    0.0445 (sloth dark; the e34f391c teemoon-dark simulator stills read 0.028-0.047, so the dark themes share it); nap cat light the e34f391c
//    stills' worst, 0.107. Held to iOS's within [FOOT_BAND] (25%) either way.

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class ComposerBleedTest {
    @get:Rule val compose = emptyComposeRule()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private var scenario: ActivityScenario<*>? = null
    private var server: FakeSseServer? = null

    @After fun tearDown() { scenario?.close(); server?.close() }

    private fun still(ms: Long) { val end = SystemClock.uptimeMillis() + ms; while (SystemClock.uptimeMillis() < end) { compose.mainClock.advanceTimeBy(16); Thread.sleep(16) } }
    private fun until(ms: Long, cond: () -> Boolean): Boolean { val end = SystemClock.uptimeMillis() + ms; while (!cond()) { if (SystemClock.uptimeMillis() > end) return false; still(50) }; return true }
    private fun shell(cmd: String): String = inst.uiAutomation.executeShellCommand(cmd).use { pfd -> android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().readText() }
    private fun e2eInFront(): Boolean = runCatching { inst.uiAutomation.rootInActiveWindow?.packageName?.toString() }.getOrNull() == ctx.packageName

    private fun open(theme: ThemeId, mode: AppAppearanceMode) {
        if (scenario == null) {
            server = FakeSseServer(lines = 2, delayMs = 10)
            val intent = Intent(ctx, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(UiTestSeeding.EXTRA_FLAG, true); putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true); putExtra(UiTestSeeding.EXTRA_NO_BRAVE_KEY, true)
                putExtra(UiTestSeeding.EXTRA_LOCAL_ENDPOINT, server!!.baseUrl); putExtra(UiTestSeeding.EXTRA_LOCAL_MODEL, "fake-model"); putExtra(UiTestSeeding.EXTRA_LONG_THREAD, 6)
            }
            scenario = ActivityScenario.launch<MainActivity>(intent)
            compose.mainClock.autoAdvance = false
            check(until(20_000) { compose.onAllNodes(hasTestTag("chat.composer")).fetchSemanticsNodes().isNotEmpty() }) { "the chat did not open" }
            still(2_500)
        }
        val settings = (ctx.applicationContext as TeemoonApplication).state?.settings ?: error("no settings")
        settings.appTheme = theme; settings.appAppearanceMode = mode; still(1_500)
        if (compose.onAllNodes(hasTestTag("chat.transcript")).fetchSemanticsNodes().isEmpty()) {
            for (label in listOf("chats", "long thread")) {
                val m = hasText(label, substring = true) or hasContentDescription(label, substring = true)
                check(until(20_000) { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }) { "no \"$label\" on screen" }
                compose.onAllNodes(m)[0].performClick(); still(900)
            }
        }
        check(until(20_000) { compose.onAllNodes(hasTestTag("chat.transcript")).fetchSemanticsNodes().isNotEmpty() }) { "the long chat did not open" }
    }

    /** The composer panel's bounds in the window; failing that, every tag on screen that names the composer, for the message. */
    private fun panelBounds(): androidx.compose.ui.geometry.Rect {
        compose.onAllNodes(hasTestTag("chat.panel"), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.let { return it.boundsInWindow }
        val tags = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("any tag") { it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.TestTag) }, useUnmergedTree = true)
            .fetchSemanticsNodes().map { it.config[androidx.compose.ui.semantics.SemanticsProperties.TestTag] + "@" + it.boundsInWindow.top.toInt() }
        error("no chat.panel; tags: " + tags.joinToString(" ").take(1500))
    }

    private fun luma(b: Bitmap): IntArray { val w = b.width; val h = b.height; val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h)
        return IntArray(w * h) { val c = px[it]; (299 * (c shr 16 and 0xff) + 587 * (c shr 8 and 0xff) + 114 * (c and 0xff)) / 1000 } }

    /** The mean edge energy (|dx| + |dy|) of the difference of [a] and [b] over the rect, luma. */
    private fun diffEdges(a: IntArray, b: IntArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int): Double {
        fun d(x: Int, y: Int) = a[y * w + x] - b[y * w + x]
        var s = 0.0; var n = 0
        for (y in y0 until y1 - 1) for (x in x0 until x1 - 1) { s += abs(d(x + 1, y) - d(x, y)) + abs(d(x, y + 1) - d(x, y)); n++ }
        return s / n
    }

    /** [L] median-filtered over a [k] x [k] window (k odd), on the rect only (a histogram per pixel: the window is ~19 px on the AVD). */
    private fun medianRect(L: IntArray, w: Int, h: Int, k: Int, x0: Int, y0: Int, x1: Int, y1: Int): IntArray {
        val r = k / 2; val out = IntArray((x1 - x0) * (y1 - y0)); val hist = IntArray(256)
        for (y in y0 until y1) for (x in x0 until x1) {
            java.util.Arrays.fill(hist, 0); var n = 0
            for (yy in maxOf(0, y - r)..minOf(h - 1, y + r)) for (xx in maxOf(0, x - r)..minOf(w - 1, x + r)) { hist[L[yy * w + xx]]++; n++ }
            var c = 0; var v = 0; while (v < 255) { c += hist[v]; if (c * 2 > n) break; v++ }
            out[(y - y0) * (x1 - x0) + (x - x0)] = v
        }
        return out
    }

    private fun pct(v: IntArray, q: Double): Int { val s = v.sorted(); return s[minOf(s.size - 1, (q * s.size).toInt())] }

    /** The zone's worst row: the p98 of |Lm - the row's median|, luma levels (see the header). */
    private fun keptZone(L: IntArray, w: Int, h: Int, k: Int, x0: Int, y0: Int, x1: Int, y1: Int): Int {
        if (y1 <= y0 || x1 <= x0) return 0
        val m = medianRect(L, w, h, k, x0, y0, x1, y1); val rw = x1 - x0
        var worst = 0
        for (y in 0 until y1 - y0) { val row = IntArray(rw) { m[y * rw + it] }; val med = pct(row, 0.5); worst = maxOf(worst, pct(IntArray(rw) { abs(row[it] - med) }, 0.98)) }
        return worst
    }

    /** The sharp text's contrast: the p99.9 of |L - the rect's median|. */
    private fun textFull(L: IntArray, w: Int, x0: Int, y0: Int, x1: Int, y1: Int): Int {
        val v = IntArray((x1 - x0) * (y1 - y0)) { i -> L[(y0 + i / (x1 - x0)) * w + x0 + i % (x1 - x0)] }
        val med = pct(v, 0.5); return pct(IntArray(v.size) { abs(v[it] - med) }, 0.999)
    }

    /** One still's contrast kept: (body, foot), each as a fraction of the sharp text's; NaN when the rows above hold no sharp text. */
    private fun contrast(L: IntArray, w: Int, h: Int, p: androidx.compose.ui.geometry.Rect, dens: Float): Pair<Double, Double> {
        val x0 = (p.left + 32 * dens).toInt(); val x1 = (p.left + (p.right - p.left) * 0.6f).toInt()
        val full = textFull(L, w, x0, maxOf(0, (p.top - 160 * dens).toInt()), x1, (p.top - 40 * dens).toInt())
        if (full < 100) return Double.NaN to Double.NaN
        val k = (7 * dens).roundToInt() or 1
        val body = keptZone(L, w, h, k, x0, (p.top + 4 * dens).toInt(), x1, (p.top + 18 * dens).toInt())
        val foot = keptZone(L, w, h, k, x0, (p.bottom + 3 * dens).toInt(), x1, (h - 14 * dens).toInt())
        return body.toDouble() / full to foot.toDouble() / full
    }

    /** What a read returns: the edge ratio's worst, and the contrast kept's worst under the body and under the foot. */
    private data class Bleed(val edges: Double, val body: Double, val foot: Double, val rgb: DoubleArray, val streak: Double, val footEnergy: Double)

    /**
     * [steps] pairs of stills 8 dp of scroll apart, from the thread's top scrolled 120 dp down (the long replies run under the panel; the end is the slack spacer's empty room); each read: the
     * panel's interior (12 dp in from its sides, 6 dp from its top and foot, the left 60%: the peeking character stands at the right) against the
     * same rect's height of sharp text above the panel. Returns the worst ratio.
     */
    /** The rect's mean colour (r, g, b, 0-255). */
    private fun meanRgb(b: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int): DoubleArray {
        val w = x1 - x0; val h = y1 - y0; val px = IntArray(w * h); b.getPixels(px, 0, w, x0, y0, w, h)
        val s = DoubleArray(3); for (c in px) { s[0] += c shr 16 and 0xff; s[1] += c shr 8 and 0xff; s[2] += c and 0xff }
        return DoubleArray(3) { s[it] / px.size }
    }

    /** One still's (streak, foot energy), each over the sharp text's contrast (the header); NaN when the rows above hold no sharp text. */
    private fun streakAndFoot(L: IntArray, w: Int, h: Int, p: androidx.compose.ui.geometry.Rect, dens: Float): Pair<Double, Double> {
        val x0 = (p.left + 32 * dens).toInt(); val x1 = (p.left + (p.right - p.left) * 0.6f).toInt()
        val full = textFull(L, w, x0, maxOf(0, (p.top - 160 * dens).toInt()), x1, (p.top - 40 * dens).toInt())
        if (full < 100) return Double.NaN to Double.NaN
        val sx0 = (p.left + 130 * dens).toInt(); val sy0 = (p.top + 8 * dens).toInt(); val sy1 = ((p.top + p.bottom) / 2).toInt()
        val up = IntArray((x1 - sx0) * (sy1 - sy0)) { i -> L[(sy0 + i / (x1 - sx0)) * w + sx0 + i % (x1 - sx0)] }
        val streak = (pct(up, 0.99) - pct(up, 0.01)).toDouble() / full
        val k = (7 * dens).roundToInt() or 1
        val fy0 = (p.bottom + 3 * dens).toInt(); val fy1 = (h - 14 * dens).toInt()
        val foot = if (fy1 > fy0) medianRect(L, w, h, k, x0, fy0, x1, fy1).let { (pct(it, 0.98) - pct(it, 0.02)).toDouble() / full } else 0.0
        return streak to foot
    }

    private fun read(name: String, theme: ThemeId, mode: AppAppearanceMode, steps: Int = 12, stepDp: Float = 4f): Bleed {
        open(theme, mode)
        val dir = File(ctx.getExternalFilesDir(null), "composer-bleed").apply { mkdirs() }
        shell("mkdir -p /data/local/tmp/composer-bleed")
        val t = compose.onAllNodes(hasTestTag("chat.transcript"))[0]
        val dens = ctx.resources.displayMetrics.density
        fun scrollBy(dp: Float) = t.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, dp * dens) }
        scrollBy(-1_000_000f); still(900); scrollBy(120f); still(700)
        var worst = 0.0; var body = 0.0; var foot = 0.0; var streak = 0.0; var footEnergy = 0.0
        val rgbs = ArrayList<DoubleArray>()
        val log = StringBuilder()
        for (i in 0 until steps) {
            check(until(4_000) { e2eInFront() }) { "the e2e app is not in front" }
            val a = inst.uiAutomation.takeScreenshot() ?: error("no screenshot")
            scrollBy(stepDp); still(500)
            val b = inst.uiAutomation.takeScreenshot() ?: error("no screenshot")
            val p = panelBounds()
            val w = a.width
            val la = luma(a); val lb = luma(b)
            val x0 = (p.left + 12 * dens).toInt(); val x1 = (p.left + (p.right - p.left) * 0.6f).toInt()
            val y0 = (p.top + 6 * dens).toInt(); val y1 = (p.bottom - 6 * dens).toInt()
            val panel = diffEdges(la, lb, w, x0, y0, x1, y1)
            val rh = y1 - y0; val ry1 = (p.top - 40 * dens).toInt(); val ry0 = ry1 - rh
            val ref = diffEdges(la, lb, w, x0, ry0, x1, ry1)
            val r = if (ref > 0.5) panel / ref else Double.NaN
            if (!r.isNaN() && r > worst) worst = r
            val (kb, kf) = contrast(la, w, a.height, p, dens)
            if (!kb.isNaN()) { body = maxOf(body, kb); foot = maxOf(foot, kf) }
            val (st, fe) = streakAndFoot(la, w, a.height, p, dens)
            if (!st.isNaN()) { streak = maxOf(streak, st); footEnergy = maxOf(footEnergy, fe) }
            val rgb = meanRgb(a, (p.left + 32 * dens).toInt(), (p.top + 4 * dens).toInt(), (p.left + (p.right - p.left) * 0.6f).toInt(), (p.top + 18 * dens).toInt()); rgbs += rgb
            if (i == 0 || i == steps / 2) for ((k, s) in listOf("a$i" to a, "b$i" to b)) { val f = File(dir, "$name-$k.png"); f.outputStream().use { s.compress(Bitmap.CompressFormat.PNG, 100, it) }; shell("cp ${f.absolutePath} /data/local/tmp/composer-bleed/") }
            val line = "$name-$i panel=${p.left.toInt()},${p.top.toInt()}..${p.right.toInt()},${p.bottom.toInt()} panelEdges %.2f refEdges %.2f ratio %.3f bodyKept %.3f footKept %.3f streak %.4f footEnergy %.4f rgb %.1f,%.1f,%.1f".format(panel, ref, r, kb, kf, st, fe, rgb[0], rgb[1], rgb[2])
            Log.w(TAG, "[composer-bleed] $line"); log.append(line).append('\n')
        }
        File(dir, "$name.txt").writeText(log.toString()); shell("cp ${File(dir, "$name.txt").absolutePath} /data/local/tmp/composer-bleed/")
        val mid = DoubleArray(3) { c -> rgbs.map { it[c] }.sorted()[rgbs.size / 2] }   // the median step's colour: a step's own text can tilt one
        return Bleed(worst, body, foot, mid, streak, footEnergy)
    }

    /** [ios]: iOS's (body, foot) contrast kept for this theme (the header), or null where there is no iOS still to hold it to. */
    private fun assertNoBleed(name: String, theme: ThemeId, mode: AppAppearanceMode, ios: Pair<Double, Double>? = null) {
        val b = read(name, theme, mode, steps = 6, stepDp = 8f)
        Log.w(TAG, "[composer-bleed] $name worst ratio %.3f (limit %.3f) bodyKept %.3f footKept %.3f (iOS %s)".format(b.edges, LIMIT, b.body, b.foot, ios))
        assertTrue("$name: the transcript reads through the composer, %.3f of sharp text's edges (limit %.3f)".format(b.edges, LIMIT), b.edges <= LIMIT)
        if (ios != null) {
            assertTrue("$name: under the panel's body the transcript keeps %.3f of its contrast, iOS %.3f".format(b.body, ios.first), b.body <= ios.first)
            assertTrue("$name: under the panel's foot the transcript keeps %.3f of its contrast, iOS %.3f".format(b.foot, ios.second), b.foot <= ios.second)
        }
    }

    /** sRGB (0-255) to CIE Lab, D65. */
    private fun lab(c: DoubleArray): DoubleArray {
        val l = DoubleArray(3) { (c[it] / 255).let { v -> if (v <= 0.04045) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4) } }
        val x = (0.4124 * l[0] + 0.3576 * l[1] + 0.1805 * l[2]) / 0.95047; val y = 0.2126 * l[0] + 0.7152 * l[1] + 0.0722 * l[2]; val z = (0.0193 * l[0] + 0.1192 * l[1] + 0.9505 * l[2]) / 1.08883
        fun f(t: Double) = if (t > 0.008856) Math.cbrt(t) else 7.787 * t + 16.0 / 116
        return doubleArrayOf(116 * f(y) - 16, 500 * (f(x) - f(y)), 200 * (f(y) - f(z)))
    }
    private fun deltaE76(a: DoubleArray, b: DoubleArray): Double { val p = lab(a); val q = lab(b); return Math.sqrt((0..2).sumOf { (p[it] - q[it]) * (p[it] - q[it]) }) }

    /** The panel as iOS draws it (fix/120-composer-fill, the header): its colour, no streaks, the foot's blurred text within [FOOT_BAND] of iOS's. */
    private fun assertIosPanel(name: String, theme: ThemeId, mode: AppAppearanceMode, ios: IosPanel) {
        val b = read(name, theme, mode)
        val de = deltaE76(b.rgb, ios.rgb)
        Log.w(TAG, "[composer-fill] $name rgb %.1f,%.1f,%.1f iOS %.1f,%.1f,%.1f dE76 %.2f streak %.4f (limit %.3f) footEnergy %.4f (iOS %.4f)".format(
            b.rgb[0], b.rgb[1], b.rgb[2], ios.rgb[0], ios.rgb[1], ios.rgb[2], de, b.streak, STREAK_LIMIT, b.footEnergy, ios.foot))
        val failures = ArrayList<String>()
        if (de > DE_LIMIT) failures += "$name: the panel reads %.1f,%.1f,%.1f, iOS %.1f,%.1f,%.1f: dE76 %.2f > %.1f".format(b.rgb[0], b.rgb[1], b.rgb[2], ios.rgb[0], ios.rgb[1], ios.rgb[2], de, DE_LIMIT)
        if (b.streak > STREAK_LIMIT) failures += "$name: text behind the panel streaks its upper half, %.4f of the text's contrast (limit %.3f; the iPhone 0.007)".format(b.streak, STREAK_LIMIT)
        if (abs(b.footEnergy - ios.foot) > FOOT_BAND * ios.foot) failures += "$name: the strip under the foot keeps %.4f of the text's contrast, iOS %.4f (±%.0f%%)".format(b.footEnergy, ios.foot, FOOT_BAND * 100)
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun panelSlothDark() = assertIosPanel("fill-sloth-dark", ThemeId.SLOW_SLOTH, AppAppearanceMode.DARK, IOS_PANEL_SLOTH_DARK)
    @Test fun panelShibaDark() = assertIosPanel("fill-shiba-dark", ThemeId.SHIBA, AppAppearanceMode.DARK, IOS_PANEL_SHIBA_DARK)
    @Test fun panelNapCatLight() = assertIosPanel("fill-napcat-light", ThemeId.NAP_CAT, AppAppearanceMode.LIGHT, IOS_PANEL_NAP_CAT_LIGHT)

    @Test fun slothDark() = assertNoBleed("sloth-dark", ThemeId.SLOW_SLOTH, AppAppearanceMode.DARK, IOS_SLOTH_DARK)
    @Test fun teemoonDark() = assertNoBleed("teemoon-dark", ThemeId.TEEMOON, AppAppearanceMode.DARK)
    @Test fun napCatDark() = assertNoBleed("napcat-dark", ThemeId.NAP_CAT, AppAppearanceMode.DARK)
    @Test fun shibaDark() = assertNoBleed("shiba-dark", ThemeId.SHIBA, AppAppearanceMode.DARK, IOS_SHIBA_DARK)
    @Test fun slothLight() = assertNoBleed("sloth-light", ThemeId.SLOW_SLOTH, AppAppearanceMode.LIGHT)
    @Test fun napCatLight() = assertNoBleed("napcat-light", ThemeId.NAP_CAT, AppAppearanceMode.LIGHT, IOS_NAP_CAT_LIGHT)

    /** iOS's panel for a theme (the header): its colour (sRGB 0-255) and its foot's blurred-text energy. */
    private class IosPanel(val rgb: DoubleArray, val foot: Double)

    private companion object {
        const val DE_LIMIT = 3.0
        const val STREAK_LIMIT = 0.010
        const val FOOT_BAND = 0.25
        val IOS_PANEL_SLOTH_DARK = IosPanel(doubleArrayOf(45.0, 49.4, 50.2), 0.0445)
        val IOS_PANEL_SHIBA_DARK = IosPanel(doubleArrayOf(50.7, 48.0, 46.5), 0.0445)
        val IOS_PANEL_NAP_CAT_LIGHT = IosPanel(doubleArrayOf(253.3, 253.4, 253.3), 0.107)
        const val TAG = "teemoon"
        /** No readable text through the panel: its moving edges at most 5% of sharp text's (iOS's glass shows none readable). */
        const val LIMIT = 0.05
        /** iOS's contrast kept (body, foot), the header's readings. */
        val IOS_SLOTH_DARK = 0.018 to 0.051
        val IOS_SHIBA_DARK = 0.018 to 0.051
        val IOS_NAP_CAT_LIGHT = 0.004 to 0.076
    }
}
