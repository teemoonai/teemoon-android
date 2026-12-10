package ai.teemoon.app

// android-only: the appearance grid's frames under flings (perf/120-theme-grid-scroll, the maintainer 2026-12-08 on the Pixel:
// "Setting appearance themes is not smoothly scrolling"). Settings → appearance, then three flings down and up the grid
// (each mini chat is the real ChatScreen in its theme: ThemeMiniChat). FrameMetrics on the activity's window collects every
// frame from the first fling to the last one's settle; logcat (tag teemoon, "[gridscroll]") gets the frame count, frames
// over 8.3 and 16.6 ms, p50 / p90 / p99 / max, and p50/p99 per stage. Numbers only, no gate. Modelled on
// ThemeRowSlideJankTest.
//
// Phone-safe: the e2e app only, a fresh store on the fake local endpoint (nothing leaves the device), every input after a
// check that the e2e app is in front, no system back or home, no settings changes. With the window animations off a fling
// ends at once and nothing is measured: the test is skipped then rather than turning them on.
//
// Release configuration: assembleBenchmark + assembleBenchmarkAndroidTest with -Pteemoon.testRelease=true -Pteemoon.e2eId=true:
//   adb shell am instrument -w -e class ai.teemoon.app.ThemeGridScrollJankTest ai.teemoon.e2e.test/ai.teemoon.app.TeemoonTestRunner

import android.content.Intent
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.ui.layout.positionOnScreen
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/** Settings → appearance in the e2e app, for the grid's device checks (ThemeGridScrollJankTest, ThemeGridPictureTest). */
abstract class ThemeGridDriver : RealClockDriver() {
    protected val out = File(ctx.getExternalFilesDir(null), "gridscroll").apply { mkdirs() }

    /** Settings → appearance on a fresh e2e store; the page's scrolling viewport on screen. */
    protected fun openAppearance(): androidx.compose.ui.geometry.Rect {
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
        Thread.sleep(2_500)
        assertE2eInFront(); tap(waitFor("no settings button") { find { it.desc() == "settings" || it.text() == "settings" } }); Thread.sleep(1_000)
        assertE2eInFront(); tap(waitFor("no appearance row") { find { it.text() == "appearance" } }); Thread.sleep(1_500)
        waitFor("the grid did not open") { byTag("appearance.theme") }
        return box("page.scroll")
    }
    protected fun box(tag: String): androidx.compose.ui.geometry.Rect = onTree { a -> a.last { it.tag() == tag && it.boundsInWindow.height > 0 }.let { n ->
        val p = n.layoutInfo.coordinates.positionOnScreen(); androidx.compose.ui.geometry.Rect(p, androidx.compose.ui.geometry.Size(n.size.width.toFloat(), n.size.height.toFloat())) } }
    protected fun close() { scenario?.close(); scenario = null; server?.close(); server = null }

    /** The page's scroll offset and its end, px (the page's own semantics). */
    protected fun scrollAt(): Pair<Float, Float> = onTree { a -> a.last { it.tag() == "page.scroll" && it.boundsInWindow.height > 0 }
        .config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].let { it.value() to it.maxValue() } }
    /** The grid is on screen in the e2e app: the only state any input here may go into. */
    protected fun assertOnTheGrid(why: String) {
        assertE2eInFront()
        assertTrue("$why: the appearance grid is not on screen (the sheet closed?): refusing input", byTag("appearance.theme") != null)
    }
}

@RunWith(AndroidJUnit4::class)
class ThemeGridScrollJankTest : ThemeGridDriver() {
    private val metrics = ArrayList<LongArray>()
    @Volatile private var collecting = false

    @Test fun flingTheGridDownAndUpThreeTimes() {
        val scale = shell("settings get global animator_duration_scale").trim()
        assumeTrue("window animations are off (animator_duration_scale=$scale): a fling ends at once; run without --no-window-animation",
            scale != "0" && scale != "0.0")
        val half = openAppearance()
        Thread.sleep(3_000)   // the mini chats settled and pictured (ThemeMiniChat)
        // the sheet opens at its medium detent: a slow drag up expands it (unmeasured), so the flings scroll the grid
        assertOnTheGrid("expand"); fling(half.center.x, half.top + half.height * 0.85f, -half.height * 0.6f, ms = 600); Thread.sleep(1_500)
        val page = box("page.scroll")
        var refresh = 0f
        val t = android.os.HandlerThread("gridscroll-metrics").apply { start() }
        val l = Window.OnFrameMetricsAvailableListener { _, m, _ ->
            if (!collecting) return@OnFrameMetricsAvailableListener
            synchronized(metrics) { metrics += LongArray(STAGES.size) { k -> m.getMetric(STAGES[k].second) } }
        }
        scenario!!.onActivity { a -> @Suppress("DEPRECATION") run { refresh = a.windowManager.defaultDisplay.refreshRate }
            a.window.addOnFrameMetricsAvailableListener(l, android.os.Handler(t.looper)) }
        val x = page.center.x; val lo = page.top + page.height * 0.80f; val hi = page.top + page.height * 0.30f
        Log.w(TAG, "[gridscroll] page $page (expanded from $half), scroll ${scrollAt()}, refresh ${refresh}Hz, animator_duration_scale $scale")
        val offsets = ArrayList<String>()
        Thread.sleep(1_500)   // a proof clip's recorder starts on the line above, before the first fling
        collecting = true
        try {
            repeat(3) {
                // down the grid (the content moves up): a hard fling, to the end or near it
                assertOnTheGrid("fling down"); fling(x, lo, hi - lo); Thread.sleep(1_800); offsets += "down→${scrollAt().first.toInt()}"
                // and back up: a softer fling that stops short of the top (a fling that reaches the top hands its rest to the
                // sheet, which closes: the test then flung the chat under it, 2026-12-08)
                assertOnTheGrid("fling up"); fling(x, hi, UP_DY, ms = UP_MS); Thread.sleep(1_800); offsets += "up→${scrollAt().first.toInt()}"
            }
        } finally {
            collecting = false
            scenario!!.onActivity { a -> runCatching { a.window.removeOnFrameMetricsAvailableListener(l) } }
            t.quitSafely()
        }
        assertOnTheGrid("after the flings")
        Log.w(TAG, "[gridscroll] scroll offsets after each fling (of ${scrollAt().second.toInt()}): $offsets")
        assertTrue("the flings did not scroll the grid: $offsets", offsets.map { it.substringAfter("→") }.distinct().size >= 2)
        val rows = synchronized(metrics) { metrics.toList() }
        assertTrue("too few frames to measure (${rows.size})", rows.size >= 60)
        val total = STAGES.indexOfFirst { it.first == "TOTAL" }
        val ns = rows.map { it[total] }.sorted()
        fun pct(v: List<Long>, q: Double) = v[((v.size - 1) * q).toInt()] / 1e6
        fun f(d: Double) = String.format(Locale.US, "%.2f", d)
        val summary = "frames=${ns.size} refresh=${f(refresh.toDouble())}Hz over8.3=${ns.count { it > 8_333_333 }} over16.6=${ns.count { it > 16_666_666 }} " +
            "p50=${f(pct(ns, 0.50))}ms p90=${f(pct(ns, 0.90))}ms p99=${f(pct(ns, 0.99))}ms max=${f(ns.last() / 1e6)}ms " +
            // the time lost to dropped frames: each frame's time past one refresh interval, summed (iOS's measure, dab1ea9c)
            "lost=${f(ns.sumOf { maxOf(0L, it - (1e9 / refresh).toLong()) } / 1e6)}ms"
        val stages = STAGES.indices.joinToString(" ") { k -> val v = rows.map { it[k] }.sorted(); "${STAGES[k].first}=p50 ${f(pct(v, 0.5))}/p99 ${f(pct(v, 0.99))}" }
        File(out, "summary.txt").writeText("$summary\n$stages\n")
        File(out, "frames_ns.txt").writeText(ns.joinToString("\n"))
        Log.w(TAG, "[gridscroll] $summary")
        Log.w(TAG, "[gridscroll] stages $stages")
    }

    companion object {
        /** The soft fling back up: px and ms (about 2,000 px/s). */
        const val UP_DY = 260f
        const val UP_MS = 130L
        @android.annotation.SuppressLint("InlinedApi")
        val STAGES = listOf("INPUT" to FrameMetrics.INPUT_HANDLING_DURATION, "ANIMATION" to FrameMetrics.ANIMATION_DURATION,
            "LAYOUT_MEASURE" to FrameMetrics.LAYOUT_MEASURE_DURATION, "DRAW" to FrameMetrics.DRAW_DURATION, "SYNC" to FrameMetrics.SYNC_DURATION,
            "COMMAND_ISSUE" to FrameMetrics.COMMAND_ISSUE_DURATION, "SWAP_BUFFERS" to FrameMetrics.SWAP_BUFFERS_DURATION,
            "GPU" to FrameMetrics.GPU_DURATION, "TOTAL" to FrameMetrics.TOTAL_DURATION)
    }
}
