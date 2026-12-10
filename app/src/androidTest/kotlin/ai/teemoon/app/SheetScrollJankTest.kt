package ai.teemoon.app

// android-only: a sheet's list under flings (perf/120-sheet-scroll, the maintainer on the Pixel, build 32b9b10f, via pm 2026-12-09:
// "scroll performance is slow on sheets now"). Two sheets, each in dark and in light (the app's own appearance setting, so
// light draws Lift's rows with their shadow and hairline):
//   - the where sheet at its full height: a fireworks setup with 16 equipped models makes it long enough to fling;
//   - the model browser (fireworks' "browse"): 120 models in six vendor groups.
// Each: three hard flings down the list and three soft ones back up (ThemeGridScrollJankTest's gestures). FrameMetrics on
// the activity's window collects every frame from the first fling to the last one's settle; logcat (tag teemoon,
// "[sheetscroll]") and sheetscroll/<scenario>.txt get the frame count, p50 / p90 / p99 / max, frames over one refresh and
// jank (JankStats' heuristic: over twice the refresh interval), and p50/p99 per stage.
// THE BAR (pm 2026-12-09): each scenario's p90 within +10% of 4d7bec30's, the build before the continuous corner, and its jank
// no more than 1.5x 4d7bec30's (LIMITS; 4d7bec30 on the Pixel 10 Pro, 2026-12-09 18:15). One refresh at 120 Hz (8.3 ms) was
// the first bar; 4d7bec30 itself reads p90 11.5-12.6 ms, so it measured the sheets, not this regression.
//
// Phone-safe as ThemeGridScrollJankTest: the e2e app only, a fresh store on the fake local endpoint, every input after a
// check that the e2e app is in front and the sheet is open, no system back or home. Nothing leaves the device: the
// fireworks setup carries a stand-in key, and its list comes from the catalogue store's test seam (LiveCatalogStore.list),
// never api.fireworks.ai. The one setting touched is JumpCharacterJankTest's: device_suite runs the class under
// --no-window-animation, at which a fling ends in one frame, so the animator scale is 1 (the phone's own) while the flings
// run and put back as found after, pass or fail; device_suite's phone_settings ends the job at 1/1/1 and checks it.
//
//   tools/device_suite.sh --release SheetScrollJankTest   (APP_ID=ai.teemoon.e2e GRADLE_EXTRA=-Pteemoon.e2eId=true)

import android.content.Intent
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.Provider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class SheetScrollJankTest : RealClockDriver() {
    private val out = File(ctx.getExternalFilesDir(null), "sheetscroll").apply { mkdirs() }
    private val app get() = (ctx.applicationContext as TeemoonApplication).state!!

    @Test fun whereSheetDark() = where(AppAppearanceMode.DARK)
    @Test fun whereSheetLight() = where(AppAppearanceMode.LIGHT)
    @Test fun modelListDark() = browser(AppAppearanceMode.DARK)
    @Test fun modelListLight() = browser(AppAppearanceMode.LIGHT)

    private fun where(mode: AppAppearanceMode) = withAnimations {
        launch(mode, equipped = 16)
        openWhere()
        expanded("where", WHERE_PAGE)
        measure("where-${mode.stored}", "where", WHERE_PAGE)
    }

    private fun browser(mode: AppAppearanceMode) = withAnimations {
        launch(mode, equipped = 0)
        openWhere()
        // the cloud tab (at the medium detent, before the drag can scroll the picker away), then fireworks' row: keyed, so
        // it opens the browser (PresetRow)
        assertOpen("where", "cloud tab"); tap(waitFor("no cloud tab") { find { it.text() == "cloud" } }); Thread.sleep(1_000)
        expanded("where", WHERE_PAGE)
        repeat(6) {
            if (byTag("where.preset.fireworks") != null) return@repeat
            val p = rect(WHERE_PAGE)
            assertOpen("where", "reach fireworks"); fling(p.center.x, p.top + p.height * 0.7f, -p.height * 0.25f, ms = 500); Thread.sleep(1_000)
        }
        assertOpen("where", "fireworks"); tap(waitFor("no fireworks row in the cloud tab") { byTag("where.preset.fireworks") }); Thread.sleep(1_500)
        waitFor("the browser did not list the models", 20_000) { find { it.text().contains(FAKE.first().displayName.lowercase()) } }
        Thread.sleep(1_000)
        measure("browser-${mode.stored}", "browse models") { n -> n.descendants().any { it.text().contains(FAKE.first().displayName.lowercase()) } }
    }

    // ── the app

    private fun launch(mode: AppAppearanceMode, equipped: Int) {
        server = FakeSseServer(lines = 2, delayMs = 10)
        scenario = ActivityScenario.launch(Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(UiTestSeeding.EXTRA_FLAG, true)
            putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true)
            putExtra(UiTestSeeding.EXTRA_NO_BRAVE_KEY, true)
            putExtra(UiTestSeeding.EXTRA_LOCAL_ENDPOINT, server!!.baseUrl)
            putExtra(UiTestSeeding.EXTRA_LOCAL_MODEL, "fake-model")
        })
        waitFor("the chat did not open") { byTag("chat.composer") }
        Thread.sleep(1_500)
        scenario!!.onActivity {
            // the list from the seam, never the host; the key a stand-in
            app.catalogStore.list = { _, _, _, _ -> EndpointModelCatalog.ProbeResult.Connected(FAKE) }
            val fw = Provider.fireworks
            val p = if (equipped == 0) fw else fw.copy(equippedModels = listOf(fw.model) + FAKE.take(equipped - 1).map { it.id })
            app.addProvider(p, "uitest-fireworks-key")
            app.settings.appAppearanceMode = mode
        }
        Thread.sleep(2_000)
    }

    private fun openWhere() {
        assertE2eInFront(); tap(waitFor("no where chip") { byTag("chat.whereChip") }); Thread.sleep(1_500)
        waitFor("the where sheet did not open") { byTag("page.scroll") }
    }

    /** The sheet opens at its medium detent: a slow drag up on it (unmeasured) takes it to full height. */
    private fun expanded(open: String, pick: (SemanticsNode) -> Boolean): Rect {
        val half = rect(pick)
        assertOpen(open, "expand"); fling(half.center.x, half.top + half.height * 0.85f, -half.height * 0.6f, ms = 600); Thread.sleep(1_500)
        return rect(pick).also { Log.w(TAG, "[sheetscroll] expanded: $half → $it") }
    }

    // ── the measure

    private fun measure(scenarioName: String, open: String, pick: (SemanticsNode) -> Boolean) {
        val page = rect(pick)
        val metrics = ArrayList<LongArray>()
        val collecting = java.util.concurrent.atomic.AtomicBoolean(false)
        var refresh = 0f
        val t = android.os.HandlerThread("sheetscroll-metrics").apply { start() }
        val l = Window.OnFrameMetricsAvailableListener { _, m, _ ->
            if (!collecting.get()) return@OnFrameMetricsAvailableListener
            synchronized(metrics) { metrics += LongArray(STAGES.size) { k -> m.getMetric(STAGES[k].second) } }
        }
        scenario!!.onActivity { a -> @Suppress("DEPRECATION") run { refresh = a.windowManager.defaultDisplay.refreshRate }
            a.window.addOnFrameMetricsAvailableListener(l, android.os.Handler(t.looper)) }
        val x = page.center.x; val lo = page.top + page.height * 0.80f; val hi = page.top + page.height * 0.30f
        val offsets = ArrayList<String>()
        Log.w(TAG, "[sheetscroll] $scenarioName page $page, scroll ${scrollAt(pick)}, refresh ${refresh}Hz")
        Thread.sleep(1_000)
        collecting.set(true)
        try {
            repeat(3) {
                assertOpen(open, "fling down"); fling(x, lo, hi - lo); Thread.sleep(1_800); offsets += "down→${scrollAt(pick).first.toInt()}"
                // soft, short of the top: a fling that reaches the top hands its rest to the sheet, which closes
                assertOpen(open, "fling up"); fling(x, hi, UP_DY, ms = UP_MS); Thread.sleep(1_800); offsets += "up→${scrollAt(pick).first.toInt()}"
            }
        } finally {
            collecting.set(false)
            scenario!!.onActivity { a -> runCatching { a.window.removeOnFrameMetricsAvailableListener(l) } }
            t.quitSafely()
        }
        assertOpen(open, "after the flings")
        Log.w(TAG, "[sheetscroll] $scenarioName offsets (of ${scrollAt(pick).second.toInt()}): $offsets")
        assertTrue("$scenarioName: the flings did not scroll the list: $offsets", offsets.map { it.substringAfter("→") }.distinct().size >= 2)
        val rows = synchronized(metrics) { metrics.toList() }
        assertTrue("$scenarioName: too few frames to measure (${rows.size})", rows.size >= 60)
        val total = STAGES.indexOfFirst { it.first == "TOTAL" }
        val ns = rows.map { it[total] }.sorted()
        fun pct(v: List<Long>, q: Double) = v[((v.size - 1) * q).toInt()] / 1e6
        fun f(d: Double) = String.format(Locale.US, "%.2f", d)
        val interval = (1e9 / refresh).toLong()
        val p90 = pct(ns, 0.90)
        val summary = "$scenarioName frames=${ns.size} refresh=${f(refresh.toDouble())}Hz p50=${f(pct(ns, 0.50))}ms p90=${f(p90)}ms p99=${f(pct(ns, 0.99))}ms " +
            "max=${f(ns.last() / 1e6)}ms over1refresh=${ns.count { it > interval }} jank=${ns.count { it > 2 * interval }} " +
            "lost=${f(ns.sumOf { maxOf(0L, it - interval) } / 1e6)}ms"
        val stages = STAGES.indices.joinToString(" ") { k -> val v = rows.map { it[k] }.sorted(); "${STAGES[k].first}=p50 ${f(pct(v, 0.5))}/p90 ${f(pct(v, 0.9))}/p99 ${f(pct(v, 0.99))}" }
        File(out, "$scenarioName.txt").writeText("$summary\n$stages\n")
        File(out, "$scenarioName.frames_ns.txt").writeText(ns.joinToString("\n"))
        Log.w(TAG, "[sheetscroll] $summary")
        Log.w(TAG, "[sheetscroll] $scenarioName stages $stages")
        val (baseP90, baseJank) = LIMITS.getValue(scenarioName)
        val jank = ns.count { it > 2 * interval }
        assertTrue("$scenarioName: p90 ${f(p90)} ms is over 1.1x 4d7bec30's ${f(baseP90)} ms: $summary", p90 <= baseP90 * 1.1)
        assertTrue("$scenarioName: jank $jank is over 1.5x 4d7bec30's $baseJank: $summary", jank <= baseJank * 1.5)
    }

    // ── the tree

    private fun SemanticsNode.descendants(): Sequence<SemanticsNode> = children.asSequence().flatMap { sequenceOf(it) + it.descendants() }
    private fun SemanticsNode.range() = config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
    /** The last scrolling node on screen that [pick] accepts. */
    private fun SemanticsNode.isScroller() = range() != null && boundsInWindow.height > 0
    private fun rect(pick: (SemanticsNode) -> Boolean): Rect = onTree { a ->
        val n = a.last { it.isScroller() && pick(it) }
        val p = n.layoutInfo.coordinates.positionOnScreen(); Rect(p, Size(n.size.width.toFloat(), n.size.height.toFloat()))
    }
    /** That node's scroll offset and its end, px. */
    private fun scrollAt(pick: (SemanticsNode) -> Boolean): Pair<Float, Float> =
        onTree { a -> a.last { it.isScroller() && pick(it) }.range()!!.let { it.value() to it.maxValue() } }
    /** The sheet is open in the e2e app (its title [open] in the tree): the only state any input here may go into. */
    private fun assertOpen(open: String, why: String) {
        assertE2eInFront()
        val there = onTree { a -> a.any { it.tag() == "page.scroll" || it.text() == "browse models" } && a.any { it.text() == open || it.text() == "browse models" } }
        assertTrue("$why: the $open sheet is not on screen (it closed?): refusing input", there)
    }
    /** Animator scale 1 for the flings (see the header), put back as found. */
    private fun withAnimations(body: () -> Unit) {
        val was = shell("settings get global animator_duration_scale").trim()
        try {
            if (was != "1" && was != "1.0") { shell("settings put global animator_duration_scale 1"); Thread.sleep(1_000) }
            body()
        } finally {
            if (was != "1" && was != "1.0") shell("settings put global animator_duration_scale ${if (was == "null" || was.isEmpty()) "1" else was}")
        }
    }

    companion object {
        /** 4d7bec30 on the Pixel 10 Pro (p90 ms, jank frames), the bar's base. */
        val LIMITS = mapOf("where-dark" to (11.49 to 2), "where-light" to (11.56 to 5), "browser-dark" to (12.16 to 2), "browser-light" to (12.64 to 3))
        private val WHERE_PAGE: (SemanticsNode) -> Boolean = { it.config.getOrNull(SemanticsProperties.TestTag) == "page.scroll" }
        /** The soft fling back up: px and ms (about 2,000 px/s). */
        const val UP_DY = 260f
        const val UP_MS = 130L
        private val VENDORS = listOf("deepseek", "qwen", "meta", "mistral", "moonshot", "zai")
        /** 120 models in six vendors, with prices and windows, as a fireworks list reads. */
        val FAKE: List<KnownModel> = (0 until 120).map { i ->
            val v = VENDORS[i % VENDORS.size]
            KnownModel(id = "accounts/fireworks/models/uitest-$v-${i / VENDORS.size}", displayName = "uitest $v ${i / VENDORS.size}", vendor = v,
                price = "$0.${(i % 9) + 1}0/$${(i % 4) + 1}.${(i % 7) + 1}0", contextWindow = listOf("128K", "256K", "1M")[i % 3])
        }
        @android.annotation.SuppressLint("InlinedApi")
        val STAGES = listOf("INPUT" to FrameMetrics.INPUT_HANDLING_DURATION, "ANIMATION" to FrameMetrics.ANIMATION_DURATION,
            "LAYOUT_MEASURE" to FrameMetrics.LAYOUT_MEASURE_DURATION, "DRAW" to FrameMetrics.DRAW_DURATION, "SYNC" to FrameMetrics.SYNC_DURATION,
            "COMMAND_ISSUE" to FrameMetrics.COMMAND_ISSUE_DURATION, "SWAP_BUFFERS" to FrameMetrics.SWAP_BUFFERS_DURATION,
            "GPU" to FrameMetrics.GPU_DURATION, "TOTAL" to FrameMetrics.TOTAL_DURATION)
    }
}
