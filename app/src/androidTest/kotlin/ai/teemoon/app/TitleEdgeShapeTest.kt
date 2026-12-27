package ai.teemoon.app

// android-only: the red-first device test for fix/120-title-edge-rect (the maintainer 2026-12-06, "Android title blurring is wrong"; the Pixel 10 Pro, dev app
// c53b2fbc, shiba dark, a long reply scrolled under the title bar). The e2e app on the AVD (or the Pixel's e2e app): a seeded long thread on a fake
// local endpoint, nothing sent. The transcript is scrolled through the top edge in 6 dp steps by the semantics action (no adb input), and each
// whole-screen screenshot is read by TitleEdgeShape. The stills are copied to /data/local/tmp/titleedge-shape/ for the crops.

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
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

@RunWith(AndroidJUnit4::class)
class TitleEdgeShapeTest {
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
    private fun tapLabel(label: String) {
        val m = hasText(label, substring = true) or hasContentDescription(label, substring = true)
        check(until(20_000) { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }) { "no \"$label\" on screen" }
        compose.onAllNodes(m)[0].performClick(); still(700)
    }

    private fun openLongThread(theme: ThemeId, mode: AppAppearanceMode, rich: Boolean = false) {
        if (scenario == null) {
            server = FakeSseServer(lines = 2, delayMs = 10)
            val intent = Intent(ctx, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(UiTestSeeding.EXTRA_FLAG, true); putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true); putExtra(UiTestSeeding.EXTRA_NO_BRAVE_KEY, true)
                putExtra(UiTestSeeding.EXTRA_LOCAL_ENDPOINT, server!!.baseUrl); putExtra(UiTestSeeding.EXTRA_LOCAL_MODEL, "fake-model"); putExtra(UiTestSeeding.EXTRA_LONG_THREAD, 6)
                if (rich) putExtra(UiTestSeeding.EXTRA_LONG_THREAD_RICH, true)   // the first question carries a photo
            }
            scenario = ActivityScenario.launch<MainActivity>(intent)
            compose.mainClock.autoAdvance = false
            check(until(20_000) { compose.onAllNodes(hasTestTag("chat.composer")).fetchSemanticsNodes().isNotEmpty() }) { "the chat did not open" }
            still(2_500)
        }
        val settings = (ctx.applicationContext as TeemoonApplication).state?.settings ?: error("no settings")
        settings.appTheme = theme; settings.appAppearanceMode = mode; still(1_200)
        if (compose.onAllNodes(hasTestTag("chat.transcript")).fetchSemanticsNodes().isEmpty()) { tapLabel("chats"); tapLabel("long thread"); still(1_200) }
        check(until(20_000) { compose.onAllNodes(hasTestTag("chat.transcript")).fetchSemanticsNodes().isNotEmpty() }) { "the long chat did not open" }
    }

    private fun geometry(width: Int): TitleEdgeShape.Geometry {
        val density = ctx.resources.displayMetrics.density
        val bar = compose.onAllNodes(hasTestTag("chat.titleBar")).fetchSemanticsNodes().first().boundsInWindow
        val pills = compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag("chat.titleBar"))).fetchSemanticsNodes().map { it.boundsInWindow }
            .filter { it.height > 20 * density && it.top < bar.bottom }
        check(pills.isNotEmpty()) { "no pills in the title bar" }
        return TitleEdgeShape.Geometry(hostTop = bar.top.toInt(), pillsTop = pills.minOf { it.top }.toInt(), pillsBottom = pills.maxOf { it.bottom }.toInt(),
            pillCols = pills.map { it.left.toInt()..it.right.toInt() }, density = density, left = (12 * density).toInt(), right = width - (12 * density).toInt())
    }

    /** The chat scrolled through the top edge in [steps] 6 dp steps from ~190 dp below its top; each still read, saved as <name>-<i>.png. */
    private fun sweep(name: String, steps: Int = 24): List<TitleEdgeShape.Read> {
        val dir = File(ctx.getExternalFilesDir(null), "titleedge-shape").apply { mkdirs() }
        shell("mkdir -p /data/local/tmp/titleedge-shape")
        val t = compose.onAllNodesWithTag("chat.transcript")[0]
        val density = ctx.resources.displayMetrics.density
        fun scrollBy(dp: Float) = t.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, dp * density) }
        scrollBy(-1_000_000f); still(500)
        scrollBy(190f); still(900)
        val out = ArrayList<TitleEdgeShape.Read>()
        val log = StringBuilder()
        for (i in 0 until steps) {
            check(until(4_000) { e2eInFront() }) { "the e2e app is not in front" }
            val shot = inst.uiAutomation.takeScreenshot() ?: error("no screenshot")
            val g = geometry(shot.width)
            val r = TitleEdgeShape.read(shot, g); out += r
            val f = File(dir, "$name-$i.png"); f.outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            shell("cp ${f.absolutePath} /data/local/tmp/titleedge-shape/")
            val line = "$name-$i hostTop=${g.hostTop} pills=${g.pillsTop}..${g.pillsBottom} density=$density $r"
            Log.w(TAG, "[title-edge-shape] $line"); log.append(line).append('\n')
            scrollBy(-6f); still(400)
        }
        File(dir, "$name.txt").writeText(log.toString()); shell("cp ${File(dir, "$name.txt").absolutePath} /data/local/tmp/titleedge-shape/")
        return out
    }

    /**
     * The maintainer's state (2026-12-06): shiba dark, a long reply moving through the top edge. Every still with text behind the pills: no hard top edge at the
     * host's top ([TOP_STEP] luma at most over the status bar's ground), no hard side edge behind the pills ([SIDE_STEP]), no row sliced at the pills'
     * bottom ([SLICE]); every still with a line centred 2-18 dp under the pills: those lines' median sharpness within [LINE1_TOLERANCE] of iOS's [LINE1_IOS] (2026-12-06, iOS is the reference), and the
     * text sharp (0.85) from 45 dp below the pills at the latest.
     */
    @Test fun shibaDarkMidScrollEdgeIsSoft() {
        openLongThread(ThemeId.SHIBA, AppAppearanceMode.DARK)
        val reads = sweep("shiba-dark")
        val under = reads.filter { it.bandInk > 2.0 }
        val lined = reads.filter { !it.line1Sharp.isNaN() }
        val failures = ArrayList<String>()
        if (under.size < 4) failures += "only ${under.size} stills had text behind the pills: the sweep did not cross the edge"
        under.maxByOrNull { it.topStep }?.takeIf { it.topStep > TOP_STEP }?.let { failures += "a hard top edge: the host's top rows read %.1f luma over the status bar's (limit %.1f)".format(it.topStep, TOP_STEP) }
        under.maxByOrNull { it.sideStep }?.takeIf { it.sideStep > SIDE_STEP }?.let { failures += "a hard side edge behind the pills: a %.1f luma jump at x=%d (limit %.1f)".format(it.sideStep, it.sideAt, SIDE_STEP) }
        under.filter { !it.slice.isNaN() }.maxByOrNull { it.slice }?.takeIf { it.slice > SLICE }?.let { failures += "a row sliced at the pills' bottom: sharpness jumps %.2f across it (limit %.2f)".format(it.slice, SLICE) }
        if (lined.size < 4) failures += "only ${lined.size} stills had a line under the pills"
        val l1 = lined.map { it.line1Sharp }.sorted()
        if (l1.isNotEmpty() && abs(l1[l1.size / 2] - LINE1_IOS) > LINE1_TOLERANCE) failures += "line 1 under the pills: median sharpness %.2f (softest %.2f), iOS %.2f ±%.2f".format(l1[l1.size / 2], l1.first(), LINE1_IOS, LINE1_TOLERANCE)
        reads.filter { !it.sharpBy.isNaN() }.maxByOrNull { it.sharpBy }?.takeIf { it.sharpBy > 45.0 }?.let { failures += "text not sharp until %.1f dp below the pills (limit 45)".format(it.sharpBy) }
        val summary = "stills ${reads.size}, with text behind the pills ${under.size}, with line 1 ${lined.size}; max topStep %.1f, max sideStep %.1f, max slice %.2f, line 1 sharpness median %.2f min %.2f, sharp by %.1f dp at the latest"
            .format(under.maxOfOrNull { it.topStep } ?: Double.NaN, under.maxOfOrNull { it.sideStep } ?: Double.NaN, under.filter { !it.slice.isNaN() }.maxOfOrNull { it.slice } ?: Double.NaN,
                l1.getOrElse(l1.size / 2) { Double.NaN }, l1.firstOrNull() ?: Double.NaN, reads.filter { !it.sharpBy.isNaN() }.maxOfOrNull { it.sharpBy } ?: Double.NaN)
        Log.w(TAG, "[title-edge-shape] $summary")
        assertTrue("$summary\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * The band level with the pills unreadable in dark mode (fix/120-title-band-unreadable, the maintainer 2026-12-07 via review: "in dark mode you can make out the
     * text still behind title"; 33659de1's teemoon-dark crop showed "intent" and "inds t" in the gaps): teemoon dark, the look he saw, through the same
     * sweep; every still with text behind the pills keeps its band edge ([TitleEdgeShape.Read.bandEdge]) at most [BAND_EDGE].
     */
    @Test fun teemoonDarkBandBehindThePillsIsUnreadable() {
        openLongThread(ThemeId.TEEMOON, AppAppearanceMode.DARK)
        val reads = sweep("teemoon-dark")
        val under = reads.filter { it.bandInk > 2.0 }
        val worst = under.maxOfOrNull { it.bandEdge } ?: Double.NaN
        val summary = "stills ${reads.size}, with text behind the pills ${under.size}; band edge at the worst %.3f (limit %.3f)".format(worst, BAND_EDGE)
        Log.w(TAG, "[title-edge-shape] $summary")
        assertTrue("$summary: only ${under.size} stills had text behind the pills", under.size >= 4)
        assertTrue("$summary: glyphs readable behind the pills", worst <= BAND_EDGE)
    }

    /**
     * The first question's photo (the rich thread's, fine vertical lines over a gradient) scrolled up through the top edge in 6 dp steps from the
     * list's top; every still with the photo under the pills' bottom and at least 72 dp below it read by [TitleEdgeShape.readPhoto], saved as
     * <name>-<i>.png beside the text sweep's.
     */
    private fun photoSweep(name: String): List<TitleEdgeShape.PhotoRead> {
        val dir = File(ctx.getExternalFilesDir(null), "titleedge-shape").apply { mkdirs() }
        shell("mkdir -p /data/local/tmp/titleedge-shape")
        val t = compose.onAllNodesWithTag("chat.transcript")[0]
        val density = ctx.resources.displayMetrics.density
        fun scrollBy(dp: Float) = t.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, dp * density) }
        scrollBy(-1_000_000f); still(900)
        scrollBy(4f); still(600)
        val out = ArrayList<TitleEdgeShape.PhotoRead>()
        val log = StringBuilder()
        for (i in 0 until 20) {
            check(until(4_000) { e2eInFront() }) { "the e2e app is not in front" }
            val shot = inst.uiAutomation.takeScreenshot() ?: error("no screenshot")
            val g = geometry(shot.width)
            val img = compose.onAllNodes(hasTestTag("chat.image")).fetchSemanticsNodes().map { it.boundsInWindow }.minByOrNull { it.top }
            val r = img?.let { TitleEdgeShape.readPhoto(shot, g, android.graphics.Rect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt())) }
            if (r != null) out += r
            val f = File(dir, "$name-$i.png"); f.outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            shell("cp ${f.absolutePath} /data/local/tmp/titleedge-shape/")
            val line = "$name-$i pills=${g.pillsTop}..${g.pillsBottom} density=$density image=$img ${r ?: "photo not across the edge"}"
            Log.w(TAG, "[title-edge-shape] $line"); log.append(line).append('\n')
            scrollBy(6f); still(400)
        }
        File(dir, "$name.txt").writeText(log.toString()); shell("cp ${File(dir, "$name.txt").absolutePath} /data/local/tmp/titleedge-shape/")
        return out
    }

    private fun assertPhotoUnderThePills(name: String, theme: ThemeId, mode: AppAppearanceMode) {
        openLongThread(theme, mode, rich = true)
        val reads = photoSweep(name)
        val worst = reads.maxByOrNull { it.seam }
        val sharpest = reads.maxOfOrNull { it.sharp } ?: Double.NaN
        val summary = "$name: stills with the photo across the edge ${reads.size}; worst seam ${worst ?: "-"}; sharpest 2-8 dp under the pills %.2f".format(sharpest)
        Log.w(TAG, "[title-edge-shape] $summary")
        val failures = ArrayList<String>()
        if (reads.size < 4) failures += "only ${reads.size} stills had the photo across the edge"
        if (worst != null && worst.seam > PHOTO_SEAM) failures += "a seam across the photo %.1f dp below the pills: a row %.1f luma off its neighbours (limit %.1f)".format(worst.seamAt, worst.seam, PHOTO_SEAM)
        if (sharpest > LINE1_IOS + LINE1_TOLERANCE) failures += "the photo 2-8 dp under the pills reads %.2f sharp, text's line 1 is held to %.2f".format(sharpest, LINE1_IOS + LINE1_TOLERANCE)
        assertTrue("$summary\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * A photo under the pills goes through the same blur and dim as text, with no seam (fix/120-title-blur-image, the maintainer 2026-12-08 on the Pixel, dev
     * 4326ad3a, shiba dark, an on-device chat with a photo: "Android title blur still not perfect"): every still's photo, 2-8 dp under the pills, at
     * most as sharp as text's line 1 is held to (iOS's 0.43 + 0.1), and no row of it more than [PHOTO_SEAM] luma off its neighbours' mean.
     */
    @Test fun shibaDarkPhotoUnderThePillsHasNoSeam() = assertPhotoUnderThePills("photo-shiba-dark", ThemeId.SHIBA, AppAppearanceMode.DARK)
    @Test fun shibaLightPhotoUnderThePillsHasNoSeam() = assertPhotoUnderThePills("photo-shiba-light", ThemeId.SHIBA, AppAppearanceMode.LIGHT)

    /**
     * The blur runs up through the status bar, as iOS 26's soft scroll-edge effect does (fix/120-title-band-top, the maintainer 2026-12-09 via review: "Android the
     * blurred text doent reach above the top of the title bar whereas it does in ios"; iOS title-top-slowSloth-dark.png): every still with text
     * behind the pills shows it, blurred, in the strip above them too: the median still's strip ink at least [STRIP_SHARE] of the band's behind the
     * pills. On the AVD before the fix: sloth dark 0.05-0.24 (the strip reads its ground, 0.5 luma), nap cat light 0.17-0.38.
     */
    private fun assertBlurReachesTheStatusBar(name: String, theme: ThemeId, mode: AppAppearanceMode, iosTop: Double) {
        openLongThread(theme, mode)
        val reads = sweep(name).filter { it.bandInk > 2.0 }
        // the median still: the sweep's last stills reach the thread's top, whose first line starts below the strip (nothing to show there)
        val ratios = reads.map { it.stripInk / it.bandInk }.sorted()
        val median = ratios.getOrElse(ratios.size / 2) { Double.NaN }
        val summary = "$name: stills with text behind the pills ${reads.size}; the strip's ink over the band's: median %.2f, range %.2f-%.2f (limit %.2f)"
            .format(median, ratios.firstOrNull() ?: Double.NaN, ratios.lastOrNull() ?: Double.NaN, STRIP_SHARE)
        // the screen's top rows, 0 .. TOP_ROWS_DP (fix/120-title-band-top, the maintainer 2026-12-09 via review: "Android blurred text doesnt extend to top of
        // screen while ios does"): the median still's blurred-text energy at least TOP_SHARE of iOS's in the same rows
        val tops = reads.map { it.topEnergy }.sorted()
        val top = tops.getOrElse(tops.size / 2) { Double.NaN }
        val topSummary = "the screen's top %.0f dp of rows: blurred-text energy median %.2f, range %.2f-%.2f; iOS %.2f (limit %.2f)"
            .format(TitleEdgeShape.TOP_ROWS_DP, top, tops.firstOrNull() ?: Double.NaN, tops.lastOrNull() ?: Double.NaN, iosTop, TOP_SHARE * iosTop)
        Log.w(TAG, "[title-edge-shape] $name: $topSummary")
        assertTrue("$summary: only ${reads.size} stills had text behind the pills", reads.size >= 4)
        assertTrue("$summary: the strip above the pills is plain", median >= STRIP_SHARE)
        assertTrue("$name: $topSummary: the blurred chat does not reach the screen's top", top >= TOP_SHARE * iosTop)
    }

    @Test fun slothDarkBlurReachesTheStatusBar() = assertBlurReachesTheStatusBar("strip-sloth-dark", ThemeId.SLOW_SLOTH, AppAppearanceMode.DARK, TOP_IOS_SLOTH_DARK)
    @Test fun napCatLightBlurReachesTheStatusBar() = assertBlurReachesTheStatusBar("strip-napcat-light", ThemeId.NAP_CAT, AppAppearanceMode.LIGHT, TOP_IOS_NAPCAT_LIGHT)

    private companion object {
        const val TAG = "teemoon"
        const val TOP_STEP = 3.0
        const val SIDE_STEP = 3.0
        const val SLICE = 0.35
        /**
         * iOS's line 1 on THIS reader's metric (TitleEdgeShape.read ported to Python and run on iOS's top-teemoon-dark stills, the dark look
         * like this test's shiba dark; fix/120-title-edge-match-ios): the six stills with a line centred 2-18 dp under the pills read 0.31-0.54,
         * median 0.43 (cmp.py's metric on the same stills: 0.84). The Pixel at 33659de1 reads shiba dark 0.37-0.56, median 0.45; at 2db5939a/8488c67c
         * 0.57-0.81, median 0.70, which fails. Replaces the floor of 0.44 (Claude iOS's), which held line 1 from being too soft but not too sharp.
         */
        const val LINE1_IOS = 0.43
        const val LINE1_TOLERANCE = 0.1
        /**
         * The band's edge, this reader's metric: iOS's top-teemoon-dark stills read 0.041-0.054 in the gaps (the three whose reference rows hold
         * body text; TitleEdgeShape.read's band ported to Python and run on them), so iOS + 0.02. The Pixel at 33659de1 read up to 0.088 in teemoon dark
         * and fails; the model of this branch (TitleEdgePixelModelTest, cmp.py's units) reads a third of 33659de1's.
         */
        const val BAND_EDGE = 0.07
        /**
         * A seam: a row of the photo this far (luma) off the mean of the rows above and below it. The maintainer's still (2026-12-08) read 27.5 at 18 dp and
         * 4.1 at 30 dp below the pills. The e2e app's seeded photo on the Pixel: 24.5 at 17.9 dp before the whole-row bounds, then 1.8-2.1 at 29.7 dp
         * (the group cut the last copy's blur tail at END), and 0.9 median, 1.1 at the worst, with the group ended past the tail (GROUP_END): 1.5.
         */
        const val PHOTO_SEAM = 1.5
        /** The status bar's strip shows the blurred chat: its ink at least this share of the band's behind the pills (a plain strip reads only the ground's dots). */
        const val STRIP_SHARE = 0.4
        /**
         * iOS's blurred-text energy in the screen's top rows ([TitleEdgeShape.Read.topEnergy]'s method, ported to Python (python3 -I, PIL) and
         * run on the planning notes: rows 0..6 pt, the middle 30% of the width, per pixel |luma - ground| (ground the
         * commonest luma from the status bar's foot, 62 pt, to 220 pt below the pills, 106 pt), minus the mean of the body rows 60-220 pt below the
         * pills that read under 3 luma (the dots, 0.40-0.50)). title-top-slowSloth-dark 7.34, full-slowSloth-dark 7.46: 7.40. title-top-napCat-light
         * 5.32, full-napCat-light 5.39: 5.36. Android's median still is held to [TOP_SHARE] of it. The same read offline on the AVD's stills (all 24,
         * not only those with text behind the pills): 87beb09b 0.60 / 0.47, with the fix 9.37 / 6.09.
         */
        const val TOP_IOS_SLOTH_DARK = 7.40
        const val TOP_IOS_NAPCAT_LIGHT = 5.36
        const val TOP_SHARE = 0.5
    }
}
