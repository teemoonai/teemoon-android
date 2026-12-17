package ai.teemoon.app

// Backlog #63 (pm 2026-12-13: "We judge C on frame times, not on looks alone"). One sheet frame scrolled under flings,
// once per corner (CornerVariantShapes.kt, sharedTest): A today (native circle, 44), B concentric (native circle, 38),
// C_CLIP (the continuous Generic outline as clip and ground: what 2c9a984 / e041511 shipped and dbf6102 / f554eac took
// out after the Pixel read p90 20-33 ms against 11.5-12.6), and C_GROUND (the continuous ground drawn from one cached
// outline, the content clipped by the native circle inside it). The frame is the sheet's own geometry at rest (8 dp in
// from the sides, 72 dp from the top), its X a 44 dp disc in the corner, a LazyColumn of 200 rows on 12 dp native cards
// under it; the same for every mode, so the corner is the only difference. Hosted in MainActivity (the e2e app, the
// benchmark build type: release code, not the interpreter) by setContent, after a fresh-store launch.
//
// FrameMetrics from the first fling to the last settle, per mode: sheetcorner/<mode>.txt and logcat (tag teemoon,
// "[sheetcorner]") get frames, p50 / p90 / p99 / max, frames over one refresh, jank (over two), and p50 / p90 per stage,
// COMMAND_ISSUE and GPU being the stages a path clip shows up in. It asserts only that each mode was measured; the
// verdict is the numbers side by side. The runs go A, B, C_CLIP, C_GROUND, A again, so a drifting phone shows as A ≠ A.
//
//   tools/device.sh --release SheetCornerFrameTimeTest   (APP_ID=ai.teemoon.e2e GRADLE_EXTRA=-Pteemoon.e2eId=true)
//   adb pull /sdcard/Android/data/ai.teemoon.e2e/files/sheetcorner

import android.content.Intent
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class SheetCornerFrameTimeTest : RealClockDriver() {
    private val out = File(ctx.getExternalFilesDir(null), "sheetcorner").apply { mkdirs() }

    @Test fun aBcA() = withAnimations {
        launch()
        val order = listOf(SheetCornerMode.A_TODAY, SheetCornerMode.B_CONCENTRIC, SheetCornerMode.C_CLIP, SheetCornerMode.C_GROUND, SheetCornerMode.A_TODAY)
        val lines = order.mapIndexed { i, mode -> show(mode); measure("${i + 1}-${mode.name.lowercase()}") }
        File(out, "summary.txt").writeText(lines.joinToString("\n") + "\n")
        lines.forEach { Log.w(TAG, "[sheetcorner] $it") }
    }

    private fun launch() {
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
    }

    private fun show(mode: SheetCornerMode) {
        scenario!!.onActivity { a -> a.setContent { VariantSheet(mode) } }
        waitFor("the $mode sheet did not draw") { byTag("sheetcorner.list.${mode.name}") }
        Thread.sleep(1_500)
    }

    @Composable private fun VariantSheet(mode: SheetCornerMode) {
        Box(Modifier.fillMaxSize().background(Color(0xFF4A4A4E))) {
            Box(Modifier.fillMaxSize().padding(top = 72.dp, start = 8.dp, end = 8.dp, bottom = 8.dp).sheetCorners(mode, Color(0xFF1C1C1E))) {
                LazyColumn(Modifier.fillMaxSize().testTag("sheetcorner.list.${mode.name}"), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 76.dp, bottom = 24.dp)) {
                    items((0 until 200).toList()) { i ->
                        Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(52.dp).clip(ROW).background(Color(0xFF2C2C2E)), contentAlignment = Alignment.CenterStart) {
                            BasicText("row $i · a model name and its price", Modifier.padding(horizontal = 16.dp), style = TextStyle(color = Color.White, fontSize = 16.sp))
                        }
                    }
                }
                // the X: 44 dp, 16 dp in (B and C's inset; A's start inset is 8, which moves nothing the frame times see)
                Box(Modifier.padding(16.dp).size(44.dp).clip(CircleShape).background(Color(0xFF3A3A3C)))
            }
        }
    }

    private fun measure(name: String): String {
        val page = onTree { a -> a.first { it.tag().startsWith("sheetcorner.list.") }.boundsInWindow }
        val metrics = ArrayList<LongArray>()
        val collecting = java.util.concurrent.atomic.AtomicBoolean(false)
        var refresh = 0f
        val t = android.os.HandlerThread("sheetcorner-metrics").apply { start() }
        val l = Window.OnFrameMetricsAvailableListener { _, m, _ ->
            if (!collecting.get()) return@OnFrameMetricsAvailableListener
            synchronized(metrics) { metrics += LongArray(STAGES.size) { k -> m.getMetric(STAGES[k].second) } }
        }
        scenario!!.onActivity { a -> @Suppress("DEPRECATION") run { refresh = a.windowManager.defaultDisplay.refreshRate }
            a.window.addOnFrameMetricsAvailableListener(l, android.os.Handler(t.looper)) }
        val x = page.center.x; val lo = page.top + page.height * 0.80f; val hi = page.top + page.height * 0.30f
        Thread.sleep(800)
        collecting.set(true)
        try {
            repeat(4) {
                assertE2eInFront(); fling(x, lo, hi - lo); Thread.sleep(1_800)
                assertE2eInFront(); fling(x, hi, UP_DY, ms = UP_MS); Thread.sleep(1_800)
            }
        } finally {
            collecting.set(false)
            scenario!!.onActivity { a -> runCatching { a.window.removeOnFrameMetricsAvailableListener(l) } }
            t.quitSafely()
        }
        val rows = synchronized(metrics) { metrics.toList() }
        assertTrue("$name: too few frames to measure (${rows.size})", rows.size >= 60)
        val total = STAGES.indexOfFirst { it.first == "TOTAL" }
        val ns = rows.map { it[total] }.sorted()
        fun pct(v: List<Long>, q: Double) = v[((v.size - 1) * q).toInt()] / 1e6
        fun f(d: Double) = String.format(Locale.US, "%.2f", d)
        val interval = (1e9 / refresh).toLong()
        val summary = "$name frames=${ns.size} refresh=${f(refresh.toDouble())}Hz p50=${f(pct(ns, 0.50))}ms p90=${f(pct(ns, 0.90))}ms " +
            "p99=${f(pct(ns, 0.99))}ms max=${f(ns.last() / 1e6)}ms over1refresh=${ns.count { it > interval }} jank=${ns.count { it > 2 * interval }}"
        val stages = STAGES.indices.joinToString(" ") { k -> val v = rows.map { it[k] }.sorted(); "${STAGES[k].first}=p50 ${f(pct(v, 0.5))}/p90 ${f(pct(v, 0.9))}" }
        File(out, "$name.txt").writeText("$summary\n$stages\n")
        File(out, "$name.frames_ns.txt").writeText(ns.joinToString("\n"))
        return "$summary | $stages"
    }

    /** Animator scale 1 for the flings, put back as found (SheetScrollJankTest's rule). */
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
        private val ROW = RoundedCornerShape(12.dp)
        const val UP_DY = 260f
        const val UP_MS = 130L
        @android.annotation.SuppressLint("InlinedApi")
        val STAGES = listOf("INPUT" to FrameMetrics.INPUT_HANDLING_DURATION, "ANIMATION" to FrameMetrics.ANIMATION_DURATION,
            "LAYOUT_MEASURE" to FrameMetrics.LAYOUT_MEASURE_DURATION, "DRAW" to FrameMetrics.DRAW_DURATION, "SYNC" to FrameMetrics.SYNC_DURATION,
            "COMMAND_ISSUE" to FrameMetrics.COMMAND_ISSUE_DURATION, "SWAP_BUFFERS" to FrameMetrics.SWAP_BUFFERS_DURATION,
            "GPU" to FrameMetrics.GPU_DURATION, "TOTAL" to FrameMetrics.TOTAL_DURATION)
    }
}
