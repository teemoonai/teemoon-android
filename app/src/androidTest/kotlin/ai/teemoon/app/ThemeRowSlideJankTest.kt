package ai.teemoon.app

// android-only: the theme row's frames under a held, sliding finger (fix/120-row-frame-cost, 2026-12-07). The maintainer wants the
// row smooth; iOS measured its row at ~15 fps (the whole row re-ran its UI each frame; seven vector characters resized and
// re-rasterised on the CPU each frame) and fixed it by rasterising each character once and animating transforms only.
// This is Android's before / after measure: no gate, numbers only.
//
// One long press on the jump character opens the row; the same finger then slides back and forth across all seven slots
// for [SLIDE_MS] at the press's height (each slot change: a hop, a wiggle, the leans, the label and a live re-theme), and
// lifts on the slot it began on (no theme change). JankStats (androidx.metrics) on the activity's window collects every
// frame's duration over the slide; logcat (tag teemoon, "[rowslide]") gets p50 / p90 / p99 / max frame ms, the frames over
// 8.3 ms and over 16.6 ms, the display's refresh rate, and per frame the row's compositions, its characters drawn from
// their vectors, its slots' placements (layout passes) and the root host's whole-app draws (ThemeRowFrameCost,
// ThemeRowHostDraws: plain counters). FrameMetrics splits each frame by stage (p50/p99 per stage), and each frame over
// 100 ms is logged with its split and whether a slot change (a live re-theme) came just before it.
//
// Phone-safe: the e2e app only, a seeded chat on the fake local endpoint (nothing leaves the device), every input after a
// check that the e2e app is in front, no system back or home, no settings changes. With the window animations off the
// row's motion is one frame and nothing is measured: the test is skipped then rather than turning them on.
//
// Run the installed APKs (assembleDebug + assembleDebugAndroidTest with -Pteemoon.e2eId=true):
//   adb shell am instrument -w -e class ai.teemoon.app.ThemeRowSlideJankTest ai.teemoon.e2e.test/ai.teemoon.app.TeemoonTestRunner
// Frames are judged on the release configuration: assembleBenchmark + assembleBenchmarkAndroidTest with
// -Pteemoon.testRelease=true -Pteemoon.e2eId=true (the same package names).
// The run is four arms (ARMS, FrameCostArms: test hooks, false in every app run): as shipped for SLIDE_MS, then edge blur
// off, crossfade off, the row's clip off and the composer panel opaque for ARM_SLIDE_MS each; per arm the stage split, and every frame over 16.6 ms
// attributed to a slot change, a crossfade picture or neither, with the palette reads (colour readers composed) in it.

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.MotionEvent
import android.view.Window
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.semantics.SemanticsNode
import androidx.metrics.performance.FrameData
import androidx.metrics.performance.FrameDataApi31
import androidx.metrics.performance.JankStats
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class ThemeRowSlideJankTest : RealClockDriver() {
    private val all = Themes.all
    private val out = File(ctx.getExternalFilesDir(null), "rowslide").apply { deleteRecursively(); mkdirs() }

    /** Frame durations (ns) while [collecting]; JankStats calls back on the main thread. */
    private val frames = ArrayList<Long>()
    @Volatile private var collecting = false
    private var jank: JankStats? = null
    private var refreshHz = 0f
    private var hapticCalls0 = 0; private var hapticNanos0 = 0L; private var hapticCalls = 0; private var hapticMs = 0.0

    /** Each frame's FrameMetrics stages (ns, in [STAGES] order, then the intended vsync) while [collecting]. */
    private val metrics = ArrayList<LongArray>()
    private var metricsThread: android.os.HandlerThread? = null
    private var metricsListener: Window.OnFrameMetricsAvailableListener? = null
    /** When the injected finger crossed into another slot (System.nanoTime, the FrameMetrics vsync clock). */
    private val slotChanges = ArrayList<Long>()
    private var xsForSlots: List<Float> = emptyList()
    private var lastSlot = -1

    private fun open() {
        server = FakeSseServer(lines = 2, delayMs = 10)
        scenario = ActivityScenario.launch(Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(UiTestSeeding.EXTRA_FLAG, true)
            putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true)
            putExtra(UiTestSeeding.EXTRA_NO_BRAVE_KEY, true)
            putExtra(UiTestSeeding.EXTRA_LOCAL_ENDPOINT, server!!.baseUrl)
            putExtra(UiTestSeeding.EXTRA_LOCAL_MODEL, "fake-model")
            putExtra(UiTestSeeding.EXTRA_LONG_THREAD, 6)
        })
        waitFor("the chat did not open") { byTag("chat.composer") }
        Thread.sleep(2_500)   // the seeding runs off the main thread
        assertE2eInFront(); tap(waitFor("no chats button") { byLabel("chats") }); Thread.sleep(800)
        assertE2eInFront(); tap(waitFor("no long thread in the list") { byLabel("long thread") }); Thread.sleep(1_500)
        waitFor("no jump character in the chat") { byTag("chat.jumpCharacter") }
        Thread.sleep(800)
        scenario!!.onActivity { a ->
            @Suppress("DEPRECATION")
            refreshHz = a.windowManager.defaultDisplay.refreshRate
            jank = JankStats.createAndTrack(a.window) { d: FrameData ->
                if (!collecting) return@createAndTrack
                val ns = (d as? FrameDataApi31)?.frameDurationTotalNanos ?: d.frameDurationUiNanos
                synchronized(frames) { frames += ns }
            }.apply { isTrackingEnabled = true }
            val t = android.os.HandlerThread("rowslide-metrics").apply { start() }; metricsThread = t
            val l = Window.OnFrameMetricsAvailableListener { _, m, _ ->
                if (!collecting) return@OnFrameMetricsAvailableListener
                val row = LongArray(STAGES.size + 1) { k -> if (k < STAGES.size) m.getMetric(STAGES[k].second) else m.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP) }
                synchronized(metrics) { metrics += row }
            }
            metricsListener = l
            a.window.addOnFrameMetricsAvailableListener(l, android.os.Handler(t.looper))
        }
    }

    private fun SemanticsNode.onScreen(): Rect {
        val p = layoutInfo.coordinates.positionOnScreen()
        return Rect(p, androidx.compose.ui.geometry.Size(size.width.toFloat(), size.height.toFloat()))
    }
    private fun box(tag: String): Rect = onTree { a -> a.first { it.tag() == tag && it.boundsInWindow.height > 0 }.onScreen() }
    private fun rowOpen(): Boolean = onTree { a -> a.any { it.tag() == "themeRow" } }

    /** The held finger from [a] to [b], a move every 16 ms over [ms] (no semantics reads inside: the measured window). */
    private fun drag(down: Long, a: Offset, b: Offset, ms: Long) {
        val steps = (ms / 16).toInt().coerceAtLeast(2)
        for (i in 1..steps) { Thread.sleep(16); val p = a + (b - a) * (i.toFloat() / steps); inject(MotionEvent.ACTION_MOVE, down, p.x, p.y)
            // the slot under the finger (the panel's equal slots): a change re-themes the app
            if (collecting && xsForSlots.size > 1) { val step = xsForSlots[1] - xsForSlots[0]
                val k = ((p.x - (xsForSlots[0] - step / 2f)) / step).toInt().coerceIn(0, xsForSlots.size - 1)
                if (k != lastSlot) { if (lastSlot >= 0) synchronized(slotChanges) { slotChanges += System.nanoTime() }; lastSlot = k } } }
    }

    private fun pct(sorted: List<Long>, q: Double): Double = sorted[((sorted.size - 1) * q).toInt()] / 1e6

    /** Each frame's (Choreographer frame time, palette reads so far), while [collecting] and [FrameCostArms.trace]. */
    private val readSamples = java.util.Collections.synchronizedList(ArrayList<LongArray>())
    private val sampler = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!collecting) return
            readSamples += longArrayOf(frameTimeNanos, FrameCostArms.paletteReads.toLong())
            android.view.Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** Everything one arm collected, reset before it. */
    private fun reset() {
        synchronized(frames) { frames.clear() }; synchronized(metrics) { metrics.clear() }; synchronized(slotChanges) { slotChanges.clear() }
        readSamples.clear(); ThemeRowHostDraws.recordTimes.clear(); lastSlot = -1
    }

    /** Close the arm's activity, its listeners and its server. */
    private fun close() {
        scenario?.onActivity { a -> jank?.isTrackingEnabled = false; metricsListener?.let { runCatching { a.window.removeOnFrameMetricsAvailableListener(it) } } }
        metricsThread?.quitSafely(); metricsThread = null; metricsListener = null; jank = null
        scenario?.close(); scenario = null
        server?.close(); server = null
    }

    @Test fun holdAndSlideAcrossTheRow() {
        val scale = shell("settings get global animator_duration_scale").trim()
        assumeTrue("window animations are off (animator_duration_scale=$scale): the row's motion is one frame; run without --no-window-animation",
            scale != "0" && scale != "0.0")
        logVibrator()
        try {
            // the A/B arms: each one cost out, the same slide, its own launch (the hooks are read as the activity composes)
            for ((name, set) in ARMS) {
                FrameCostArms.edgeSolid = false; FrameCostArms.noCrossfade = false; FrameCostArms.noRowClip = false; FrameCostArms.opaquePanel = false
                set(); FrameCostArms.trace = true
                arm(name, if (name == "shipped") SLIDE_MS else ARM_SLIDE_MS)
                close()
            }
        } finally {
            FrameCostArms.edgeSolid = false; FrameCostArms.noCrossfade = false; FrameCostArms.noRowClip = false; FrameCostArms.opaquePanel = false
            FrameCostArms.trace = false
        }
    }

    /**
     * The close (ThemeRowRelease, iOS; feat/120-row-release-hop): hold, slide three slots on, rest, then lift there
     * and count every frame from the lift until the row has gone (the double hop, the sparkles, the others' wave, the hop
     * home: ~1.5 s). The lift keeps that theme. Numbers only, as the slide's: logcat "[rowclose]" and summary-close.txt.
     */
    @Test fun liftAndClose() {
        val scale = shell("settings get global animator_duration_scale").trim()
        assumeTrue("window animations are off (animator_duration_scale=$scale): the close is one frame", scale != "0" && scale != "0.0")
        reset()
        open()
        try {
            val start = all.indexOfFirst { it.id == (ctx.applicationContext as TeemoonApplication).state?.settings?.appTheme }.coerceAtLeast(0)
            val press = box("chat.jumpCharacter").center
            val panel = box("chat.panel")
            val xs = all.indices.map { ThemeRowGeometry.slotCentre(it, panel.left, panel.width, all.size) }
            val pick = (start + 3) % all.size
            assertE2eInFront()
            val down = SystemClock.uptimeMillis()
            inject(MotionEvent.ACTION_DOWN, down, press.x, press.y)
            var t0 = 0L; var t1 = 0L
            try {
                Thread.sleep(ThemeRowMotion.HOLD_MS + 1_200L)
                assertTrue("the long press did not open the row", rowOpen())
                drag(down, press, Offset(xs[pick], press.y), 300)
                Thread.sleep(600)
            } finally {
                assertE2eInFront()
                collecting = true; t0 = SystemClock.uptimeMillis()
                inject(MotionEvent.ACTION_UP, down, xs[pick], press.y)
            }
            // until the row is gone (the close ends at closesAt), at most 4 s
            while (SystemClock.uptimeMillis() - t0 < 4_000 && rowOpen()) Thread.sleep(16)
            t1 = SystemClock.uptimeMillis(); collecting = false
            Thread.sleep(300)
            val ns = synchronized(frames) { frames.sorted() }
            assertTrue("too few frames in the close (${ns.size})", ns.size >= 20)
            fun f(d: Double) = String.format(Locale.US, "%.2f", d)
            val summary = "[close] frames=${ns.size} over ${t1 - t0}ms refresh=${f(refreshHz.toDouble())}Hz p50=${f(pct(ns, 0.50))}ms p90=${f(pct(ns, 0.90))}ms " +
                "p99=${f(pct(ns, 0.99))}ms max=${f(ns.last() / 1e6)}ms over8.3=${ns.count { it > 8_333_333 }} over16.6=${ns.count { it > 16_666_666 }}"
            File(out, "summary-close.txt").writeText(summary + "\n")
            File(out, "frames_ns-close.txt").writeText(ns.joinToString("\n"))
            Log.w(TAG, "[rowclose] $summary")
            assertTrue("the pick was not kept", (ctx.applicationContext as TeemoonApplication).state?.settings?.appTheme == all[pick].id)
        } finally { close() }
    }

    /** Once per run: which haptic primitives this phone's vibrator plays (the row's tick: RowTicks.TICK, VIRTUAL_KEY). */
    @android.annotation.SuppressLint("InlinedApi")
    private fun logVibrator() {
        val v: android.os.Vibrator? = if (android.os.Build.VERSION.SDK_INT >= 31) ctx.getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
            else @Suppress("DEPRECATION") ctx.getSystemService(android.os.Vibrator::class.java)
        if (v == null) { Log.w(TAG, "[rowslide] vibrator: none"); return }
        val line = if (android.os.Build.VERSION.SDK_INT >= 31) {
            val c = android.os.VibrationEffect.Composition::class.java
            fun one(p: Int) = v.areAllPrimitivesSupported(p)
            "PRIMITIVE_TICK=${one(android.os.VibrationEffect.Composition.PRIMITIVE_TICK)} PRIMITIVE_CLICK=${one(android.os.VibrationEffect.Composition.PRIMITIVE_CLICK)} " +
                "PRIMITIVE_LOW_TICK=${one(android.os.VibrationEffect.Composition.PRIMITIVE_LOW_TICK)} all3=${v.areAllPrimitivesSupported(android.os.VibrationEffect.Composition.PRIMITIVE_TICK,
                    android.os.VibrationEffect.Composition.PRIMITIVE_CLICK, android.os.VibrationEffect.Composition.PRIMITIVE_LOW_TICK)} (${c.simpleName})"
        } else "API ${android.os.Build.VERSION.SDK_INT}: no primitive query"
        Log.w(TAG, "[rowslide] vibrator: hasVibrator=${v.hasVibrator()} amplitudeControl=${v.hasAmplitudeControl()} $line; the row's tick: ${RowTicks.TICK}")
    }

    /** One arm: open the chat, hold the character, slide back and forth across the row for [slideMs], lift on the start. */
    private fun arm(name: String, slideMs: Long) {
        reset()
        open()
        val start = all.indexOfFirst { it.id == (ctx.applicationContext as TeemoonApplication).state?.settings?.appTheme }.coerceAtLeast(0)
        val press = box("chat.jumpCharacter").center
        val panel = box("chat.panel")
        val xs = all.indices.map { ThemeRowGeometry.slotCentre(it, panel.left, panel.width, all.size) }
        val y = press.y
        Log.w(TAG, "[rowslide] [$name] press $press, panel $panel, start slot $start, refresh ${refreshHz}Hz")
        assertE2eInFront()
        val down = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, down, press.x, press.y)
        var comps = 0; var vectors = 0; var placed = 0; var host = 0; var t0 = 0L; var t1 = 0L
        try {
            Thread.sleep(ThemeRowMotion.HOLD_MS + 1_200L)   // the hold, and the row's wave settled
            assertTrue("[$name] the long press did not open the row", rowOpen())
            drag(down, press, Offset(xs[start], y), 200)
            // the measured slide: end to end and back, a slot every SLOT_MS, until slideMs
            val c0 = ThemeRowFrameCost.compositions; val v0 = ThemeRowFrameCost.vectorDraws
            val p0 = ThemeRowFrameCost.placements; val h0 = ThemeRowHostDraws.draws
            hapticCalls0 = ThemeRowHaptics.calls; hapticNanos0 = ThemeRowHaptics.nanos
            xsForSlots = xs; lastSlot = start
            t0 = SystemClock.uptimeMillis(); collecting = true
            inst.runOnMainSync { android.view.Choreographer.getInstance().postFrameCallback(sampler) }
            var at = xs[start]
            val path = (all.indices.toList() + all.indices.reversed().toList())
            outer@ while (true) for (k in path) {
                if (SystemClock.uptimeMillis() - t0 >= slideMs) break@outer
                drag(down, Offset(at, y), Offset(xs[k], y), SLOT_MS); at = xs[k]
            }
            collecting = false; t1 = SystemClock.uptimeMillis()
            comps = ThemeRowFrameCost.compositions - c0; vectors = ThemeRowFrameCost.vectorDraws - v0
            placed = ThemeRowFrameCost.placements - p0; host = ThemeRowHostDraws.draws - h0
            hapticCalls = ThemeRowHaptics.calls - hapticCalls0; hapticMs = (ThemeRowHaptics.nanos - hapticNanos0) / 1e6
            drag(down, Offset(at, y), Offset(xs[start], y), 400)   // back to the start: the lift changes nothing
            Thread.sleep(400)
        } finally {
            collecting = false
            assertE2eInFront()
            inject(MotionEvent.ACTION_UP, down, xs[start], y)
        }
        Thread.sleep(2_500)
        val ns = synchronized(frames) { frames.sorted() }
        assertTrue("[$name] too few frames to measure (${ns.size})", ns.size >= 60)
        fun f(d: Double) = String.format(Locale.US, "%.2f", d)
        val n = ns.size
        val summary = "[$name] frames=$n over ${t1 - t0}ms refresh=${f(refreshHz.toDouble())}Hz p50=${f(pct(ns, 0.50))}ms p90=${f(pct(ns, 0.90))}ms " +
            "p99=${f(pct(ns, 0.99))}ms max=${f(ns.last() / 1e6)}ms over8.3=${ns.count { it > 8_333_333 }} over16.6=${ns.count { it > 16_666_666 }} " +
            "rowCompositions=$comps (${f(comps.toDouble() / n)}/frame) vectorDraws=$vectors (${f(vectors.toDouble() / n)}/frame) " +
            "slotPlacements=$placed (${f(placed.toDouble() / n)}/frame) hostAppDraws=$host (${f(host.toDouble() / n)}/frame) " +
            "haptics=$hapticCalls in ${f(hapticMs)}ms on main (${f(if (hapticCalls > 0) hapticMs / hapticCalls else 0.0)}ms each)"
        File(out, "summary-$name.txt").writeText(summary + "\n")
        File(out, "frames_ns-$name.txt").writeText(ns.joinToString("\n"))
        Log.w(TAG, "[rowslide] $summary")
        stages(name)
    }

    /**
     * Per stage (FrameMetrics), p50 and p99 over the arm's frames; each frame over [SPIKE_MS]; then every frame over 16.6 ms
     * with its split, whether a slot change (a re-theme) came within [SLOT_WINDOW_MS] before its vsync, whether a crossfade
     * picture was recorded in it or the frame before, and the palette reads (colour readers' compositions) in its frame;
     * and the line N16 = near a slot change + with a picture + other.
     */
    private fun stages(name: String) {
        val rows = synchronized(metrics) { metrics.toList() }
        val changes = synchronized(slotChanges) { slotChanges.toList() }
        val pictures = synchronized(ThemeRowHostDraws.recordTimes) { ThemeRowHostDraws.recordTimes.toList() }
        val samples = synchronized(readSamples) { readSamples.toList() }
        if (rows.isEmpty()) { Log.w(TAG, "[rowslide] [$name] no FrameMetrics frames"); return }
        fun ms(ns: Long) = String.format(Locale.US, "%.2f", ns / 1e6)
        val lines = ArrayList<String>()
        lines += "[$name] stages over ${rows.size} frames, ${changes.size} slot changes, ${pictures.size} pictures: " + STAGES.indices.joinToString(" ") { k ->
            val v = rows.map { it[k] }.sorted(); "${STAGES[k].first}=p50 ${ms(v[v.size / 2])}/p99 ${ms(v[((v.size - 1) * 0.99).toInt()])}" }
        val total = STAGES.indexOfFirst { it.first == "TOTAL" }
        val frameNs = if (refreshHz > 0f) (1e9 / refreshHz).toLong() else 8_333_333L
        fun nearChange(r: LongArray): Long? { val v = r[STAGES.size]
            return changes.filter { it <= v + r[total] }.maxOrNull()?.let { (v - it) / 1_000_000L }?.takeIf { it <= SLOT_WINDOW_MS } }
        fun picture(r: LongArray): Boolean { val v = r[STAGES.size]; return pictures.any { it in (v - frameNs)..(v + r[total]) } }
        /** The palette reads between this frame's Choreographer callback and the next one's (±1 frame). */
        fun reads(r: LongArray): Long? { val v = r[STAGES.size]
            val i = samples.indexOfFirst { it[0] >= v - frameNs / 2 }; if (i < 0 || i + 1 >= samples.size) return null
            return samples[i + 1][1] - samples[i][1] }
        val spikes = rows.filter { it[total] > SPIKE_MS * 1_000_000L }
        lines += "[$name] frames over ${SPIKE_MS}ms: ${spikes.size}, ${spikes.count { nearChange(it) != null }} of them within ${SLOT_WINDOW_MS}ms after a slot change"
        val over16 = rows.filter { it[total] > 16_666_666L }
        var near = 0; var withPicture = 0; var other = 0
        for (r in over16) {
            val nc = nearChange(r); val pic = picture(r)
            if (nc != null) near++; if (pic) withPicture++; if (nc == null && !pic) other++
            lines += "[$name] over16: " + STAGES.indices.joinToString(" ") { k -> "${STAGES[k].first}=${ms(r[k])}" } +
                " slotChange=${nc?.let { "yes (${it}ms before vsync)" } ?: "no"} picture=${if (pic) "yes" else "no"} paletteReads=${reads(r) ?: "?"}"
        }
        // per slot change: the arms and the runs slide over different numbers of slots (the spread between runs is about ±10 in N16)
        val perSlot = if (changes.isNotEmpty()) String.format(Locale.US, "%.2f", over16.size.toDouble() / changes.size) else "?"
        lines += "[$name] N16=${over16.size}: near a slot change $near, with a picture $withPicture, other $other; per slot change $perSlot over ${changes.size} (runs spread about ±10 in N16)"
        File(out, "stages-$name.txt").writeText(lines.joinToString("\n") + "\n")
        lines.forEach { Log.w(TAG, "[rowslide] $it") }
    }

    companion object {
        /** The FrameMetrics stages logged, in order (GPU: API 31+, -1 below). */
        @android.annotation.SuppressLint("InlinedApi")
        val STAGES = listOf("INPUT" to FrameMetrics.INPUT_HANDLING_DURATION, "ANIMATION" to FrameMetrics.ANIMATION_DURATION,
            "LAYOUT_MEASURE" to FrameMetrics.LAYOUT_MEASURE_DURATION, "DRAW" to FrameMetrics.DRAW_DURATION, "SYNC" to FrameMetrics.SYNC_DURATION,
            "COMMAND_ISSUE" to FrameMetrics.COMMAND_ISSUE_DURATION, "SWAP_BUFFERS" to FrameMetrics.SWAP_BUFFERS_DURATION,
            "GPU" to FrameMetrics.GPU_DURATION, "TOTAL" to FrameMetrics.TOTAL_DURATION)
        const val SPIKE_MS = 100L
        /** The A/B arms, in order: as shipped, then each one cost out (FrameCostArms; test hooks only). */
        val ARMS: List<Pair<String, () -> Unit>> = listOf(
            "shipped" to {}, "noEdgeBlur" to { FrameCostArms.edgeSolid = true },
            "noCrossfade" to { FrameCostArms.noCrossfade = true }, "noRowClip" to { FrameCostArms.noRowClip = true },
            "opaquePanel" to { FrameCostArms.opaquePanel = true })
        /** Each of the three cost-out arms' slide. */
        const val ARM_SLIDE_MS = 6_000L
        const val SLOT_WINDOW_MS = 120L
        /** The measured slide's length, and the time from one slot's centre to the next. */
        const val SLIDE_MS = 12_000L
        const val SLOT_MS = 300L
    }
}
