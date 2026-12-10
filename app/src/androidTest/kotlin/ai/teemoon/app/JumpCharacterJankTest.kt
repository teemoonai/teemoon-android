package ai.teemoon.app

// android-only: the smoke tour's jump check (tools/smoke_tour.sh runs it after SmokeTourTest). The maintainer on the 2959b997 dev
// install (2026-12-03): "Tapping character when chat is at top shows rough scrolling". From the very top of the rich 40-turn
// long thread (code, tables, think blocks, markdown, photos: well over ten screens) a tap on the peeking character
// (chat.jumpCharacter, the jump to latest) must land at the end — the last turn above the composer's edge and clear of the
// character's drawing — and draw the way there without a stutter: gfxinfo's janky frames for the jump at most
// [MAX_JANKY_PERCENT] and slow-UI-thread frames at most [MAX_SLOW_UI].
//
// The character's tap is the plain button's jump (JumpCharacterTarget's onJump is ChatScreen's jumpToLatest): the far
// jump snaps to one screen above the end and glides the last screen (67630d34). This holds it on a device, on the app's own
// Choreographer clock (RealClockDriver: no compose rule, whose test clock would pace the glide's frames).
//
// The thresholds, from the Pixel 10 Pro on line/112 at 2959b997 (2026-12-03, this class, one jump): 42 frames, 2 janky
// (4.76%), p50 7 ms, p90 13 ms, p95 48 ms, p99 150 ms, 2 slow UI-thread frames — the snap's frame (one screen of rich rows
// composed at once) and one in the glide. With margin: at most 10% janky and 4 slow UI-thread frames. The whole-way glide
// this replaced (11-29) drew ~5 frames of 230-380 ms each, which reads far above both. At least [MIN_FRAMES] frames: the
// glide ran on the display's clock (at an animator scale of 0 it is one frame, and nothing is measured). The numbers
// of each run are in logcat (tag teemoon, "[jumpjank]") and in the e2e app's files dir (jumpjank/gfxinfo.txt).

import android.content.Intent
import android.util.Log
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class JumpCharacterJankTest : RealClockDriver() {
    private val out = File(ctx.getExternalFilesDir(null), "jumpjank").apply { deleteRecursively(); mkdirs() }
    @Volatile private var drawsWere = 0
    @Volatile private var recordsWere = 0

    private fun intent(seed: Boolean) = Intent(ctx, MainActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        putExtra(UiTestSeeding.EXTRA_FLAG, true)
        putExtra(UiTestSeeding.EXTRA_NO_BRAVE_KEY, true)
        putExtra(UiTestSeeding.EXTRA_LOCAL_ENDPOINT, server!!.baseUrl)
        putExtra(UiTestSeeding.EXTRA_LOCAL_MODEL, "fake-model")
        if (seed) {
            putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true)
            putExtra(UiTestSeeding.EXTRA_LONG_THREAD, TURNS)
            putExtra(UiTestSeeding.EXTRA_LONG_THREAD_RICH, true)
        }
    }

    /** Every node, unmerged (a turn's tag sits inside a merged row). */
    private fun <T> onUnmerged(read: (List<SemanticsNode>) -> T): T {
        var r: Result<T>? = null
        scenario!!.onActivity { a ->
            val vs = mutableListOf<androidx.compose.ui.platform.ViewRootForTest>(); roots(a.window.decorView, vs)
            val all = mutableListOf<SemanticsNode>()
            fun walk(n: SemanticsNode) { all += n; n.children.forEach(::walk) }
            vs.forEach { walk(it.semanticsOwner.unmergedRootSemanticsNode) }
            r = runCatching { read(all) }
        }
        return r!!.getOrThrow()
    }

    /** gfxinfo's summary numbers for the app since the reset. */
    data class Jank(val total: Int, val janky: Int, val jankyPercent: Double, val p50: Int, val p90: Int, val p95: Int, val p99: Int, val slowUi: Int, val slowDraw: Int) {
        override fun toString() = "frames=$total janky=$janky (${"%.2f".format(java.util.Locale.US, jankyPercent)}%) p50=${p50}ms p90=${p90}ms p95=${p95}ms p99=${p99}ms slowUI=$slowUi slowDraw=$slowDraw"
        companion object {
            fun parse(s: String): Jank {
                fun int(re: String) = Regex(re, RegexOption.MULTILINE).find(s)?.groupValues?.get(1)?.toIntOrNull() ?: -1
                val j = Regex("""^\s*Janky frames: (\d+) \(([\d.]+)%\)""", RegexOption.MULTILINE).find(s)
                return Jank(int("""^\s*Total frames rendered: (\d+)"""), j?.groupValues?.get(1)?.toInt() ?: -1, j?.groupValues?.get(2)?.toDouble() ?: -1.0,
                    int("""^\s*50th percentile: (\d+)ms"""), int("""^\s*90th percentile: (\d+)ms"""), int("""^\s*95th percentile: (\d+)ms"""), int("""^\s*99th percentile: (\d+)ms"""),
                    int("""^\s*Number Slow UI thread: (\d+)"""), int("""^\s*Number Slow issue draw commands: (\d+)"""))
            }
        }
    }

    /** Seeds the rich long thread, opens it, and flings it to the very top; returns the transcript's centre. */
    private fun openLongThread(): androidx.compose.ui.geometry.Offset {
        server = FakeSseServer(lines = 2, delayMs = 10)
        // seed on one launch, then open again on the finished store (JumpFromTopTest.launch: a launch mid-seed keeps a part)
        scenario = ActivityScenario.launch(intent(seed = true))
        waitFor("the chat did not open") { byTag("chat.composer") }
        waitFor("the long thread was never seeded", 30_000) { byLabel("long thread ($TURNS turns)") }
        Thread.sleep(500); scenario?.close(); Thread.sleep(500)
        scenario = ActivityScenario.launch(intent(seed = false))
        waitFor("the chat did not open again") { byTag("chat.composer") }
        Thread.sleep(1_500)
        assertE2eInFront(); tap(waitFor("no chats button") { byLabel("chats") }); Thread.sleep(800)
        assertE2eInFront(); tap(waitFor("no long thread in the list") { byLabel("long thread") }); Thread.sleep(1_500)
        val t = waitFor("the long chat did not open") { byTag("chat.transcript") }
        Thread.sleep(500)
        return t
    }

    /** Flings the transcript back to its top; the number of flings it took. */
    private fun flingToTop(t: androidx.compose.ui.geometry.Offset): Int {
        val h = ctx.resources.displayMetrics.heightPixels.toFloat()
        var flings = 0
        while (!atTop()) {
            assertTrue("never reached the top in 30 flings", flings < 30)
            assertE2eInFront(); fling(t.x, h * 0.30f, h * 0.50f); flings++
            Thread.sleep(1_200)
        }
        Thread.sleep(1_000)
        return flings
    }

    /** The edge host's counters (ComposerEdgeHost), read by name so this class also runs on a build before them (e44fd813); null there. */
    private fun edgeCounts(): Triple<Int, Int, Long>? = runCatching {
        val c = Class.forName("ai.teemoon.app.ComposerEdgeHostDraws"); val o = c.getField("INSTANCE").get(null)
        Triple(c.getMethod("getDraws").invoke(o) as Int, c.getMethod("getRecords").invoke(o) as Int, c.getMethod("getOffscreenRows").invoke(o) as Long)
    }.getOrNull()

    /** One jump from the top, measured: gfxinfo since a reset just before the tap, and the hosts' counters over it. */
    private fun measuredJump(): Pair<String, String> {
        // the character, offering the jump (its TalkBack label says so while the jump is available)
        val character = waitFor("no jump character offering the jump at the top", 5_000) { find { it.tag() == "chat.jumpCharacter" && it.desc() == JUMP_TO_LATEST_LABEL } }
        // ANIMATIONS ON for the jump: Gradle runs the suite with animationsDisabled (am instrument --no-window-animation), and
        // at an animator scale of 0 Compose finishes the glide in one frame (the first Pixel run of this class: 3 frames in
        // 2 s) — the phone in a hand runs at 1. Put back as found, pass or fail.
        val was = shell("settings get global animator_duration_scale").trim()
        var edge0: Triple<Int, Int, Long>? = null
        val stats = try {
            shell("settings put global animator_duration_scale 1"); Thread.sleep(1_000)
            assertE2eInFront()
            shell("dumpsys gfxinfo $pkg reset")
            Thread.sleep(200)
            drawsWere = ThemeRowHostDraws.draws; recordsWere = ThemeRowHostDraws.records
            edge0 = edgeCounts()
            if (composeProfileOn) composeProfile.start()
            val trace = if (methodTraceNext) java.io.File(ctx.filesDir, "jump.trace").also { it.delete(); android.os.Debug.startMethodTracingSampling(it.path, 64 shl 20, 250) } else null
            tap(character)
            if (trace != null) { Thread.sleep(900); android.os.Debug.stopMethodTracing(); methodTraceNext = false; methodTraceSummary = runCatching { MethodTraceSummary.of(trace) }.getOrElse { "trace unreadable: $it" } }
            Thread.sleep(if (trace != null) 1_100 else 2_000)   // the snap and the glide (~0.6 s) with room to settle
            if (composeProfileOn) composeProfile.stop()
            shell("dumpsys gfxinfo $pkg framestats")
        } finally { shell("settings put global animator_duration_scale ${if (was == "null" || was.isEmpty()) "1" else was}") }
        // the transcript's edge host (ComposerEdgeHost) over the jump: its draws, and its layer recordings (the picture, each band's
        // blur and the ramps' masks: fix/120-edge-draw-cost; "n/a" on a build without it). Then the theme row's host (ThemeRow.kt): its
        // draws, and its recordings of the app into the crossfade's layer (none while the row is closed,
        // IdlePerFrameTest.theClosedRowRecordsNoLayerPerFrame; the jump does not redraw that host, so both read 0)
        val edge1 = edgeCounts()
        val edge = if (edge0 != null && edge1 != null) "edge draws=${edge1.first - edge0.first} edge layer records=${edge1.second - edge0.second} edge offscreen rows=${edge1.third - edge0.third}"
            else "edge draws=n/a edge layer records=n/a edge offscreen rows=n/a"
        return stats to "$edge; host draws=${ThemeRowHostDraws.draws - drawsWere} layer records=${ThemeRowHostDraws.records - recordsWere}; ${renderCost(stats) ?: "no framestats"}"
    }

    /**
     * Composition over the jump, by composable (Compose's CompositionTracer: every composable call's start and end on the main
     * thread, the debug build carries the markers): each one's own time (its time less its children's) and its calls. The rest
     * of a frame's UI time is measure, layout and drawing's recording. Logged per pooled jump: the total and the top 15.
     */
    @OptIn(androidx.compose.runtime.InternalComposeTracingApi::class)
    private class ComposeProfile : androidx.compose.runtime.CompositionTracer {
        @Volatile private var on = false
        private val stack = ArrayList<Pair<String, Long>>(); private val kids = ArrayList<Long>()
        val calls = HashMap<String, Int>(); val self = HashMap<String, Long>()
        override fun isTraceInProgress() = on
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) { stack += info.substringBefore(" (") to System.nanoTime(); kids += 0L }
        override fun traceEventEnd() {
            if (stack.isEmpty()) return
            val (name, t0) = stack.removeAt(stack.size - 1); val k = kids.removeAt(kids.size - 1)
            val total = System.nanoTime() - t0
            calls.merge(name, 1, Int::plus); self.merge(name, total - k, Long::plus)
            if (kids.isNotEmpty()) kids[kids.size - 1] = kids.last() + total
        }
        fun start() { calls.clear(); self.clear(); stack.clear(); kids.clear(); androidx.compose.runtime.Composer.setTracer(this); on = true }
        fun stop() { on = false }
        override fun toString() = "composing ${"%.1f".format(java.util.Locale.US, self.values.sum() / 1e6)} ms in ${calls.values.sum()} calls; top " +
            self.entries.sortedByDescending { it.value }.take(15).joinToString(" ") { (k, v) -> "${k.substringAfterLast('.').ifEmpty { k }.let { n -> if (n == "<anonymous>") k.removeSuffix(".<anonymous>").substringAfterLast('.') + "{}" else n }}=${"%.1f".format(java.util.Locale.US, v / 1e6)}/${calls.getValue(k)}" }
    }
    private val composeProfile = ComposeProfile()
    /** The composition profile runs with the instrumentation argument `composeProfile=true` (its tracer slows composition: off by default). */
    private val composeProfileOn = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("composeProfile") == "true"
    /** The next measured jump is method-traced (Debug's sampling trace, 250 µs) over its first 0.9 s: the rows composed ahead and the snap. */
    @Volatile private var methodTraceNext = false
    @Volatile private var methodTraceSummary: String? = null

    /** Landed at the end: the jump no longer offered, the lowest turn above the composer's edge and clear of the character. */
    private fun assertLandedAtTheEnd() {
        // Not the scroll range's end: the jump lands the last row's bottom on the composer's edge, and the slack spacer after it
        // stays below (the first run read 18691 of 18791 px at a correct landing).
        onUnmerged { all ->
            fun tagged(tag: String) = all.filter { it.config.getOrNull(SemanticsProperties.TestTag) == tag && it.boundsInWindow.height > 0f }
            val edge = (tagged("poster.composer") + tagged("chat.panel")).first().boundsInWindow.top
            val d = ctx.resources.displayMetrics.density
            // placed rows inside the transcript's visible box only: a row measured ahead but not placed reads as the whole list (LowestTurn)
            val last = LowestTurn.of(all.filter { it.config.getOrNull(SemanticsProperties.TestTag).let { t -> t == "chat.turn.reply" || t == "chat.turn.user" } }
                .map { LowestTurn.Read(it.boundsInWindow, it.layoutInfo.isPlaced) }, tagged("chat.transcript").firstOrNull()?.boundsInWindow)
            assertTrue("no turn laid out at the end", last != null)
            assertTrue("the last turn $last reaches under the composer's edge ($edge px)", last!!.bottom <= edge + 0.6f * d)
            tagged("chat.jumpCharacter.art").firstOrNull()?.boundsInWindow?.let { a ->
                val drawn = Rect(a.left, a.top - 2 * MascotMotion.BOB.value * d, a.right, minOf(a.bottom, edge))
                assertTrue("the last turn $last is under the character's drawing $drawn", !last.overlaps(drawn))
            }
            assertTrue("the jump is still offered at the end", all.none { it.config.getOrNull(SemanticsProperties.TestTag) == "chat.jumpCharacter" &&
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(JUMP_TO_LATEST_LABEL) == true })
        }
    }

    @Test fun aTapOnTheCharacterFromTheTopLandsAtTheEndWithoutAStutter() {
        val t = openLongThread()
        val flings = flingToTop(t)
        val (stats, host) = measuredJump()
        val jank = Jank.parse(stats)
        File(out, "gfxinfo.txt").writeText("# flings=$flings $host\n$stats")
        Log.w(TAG, "[jumpjank] character tap from the top after $flings flings: $jank; $host")
        assertLandedAtTheEnd()
        assertTrue("gfxinfo did not parse: $jank", jank.total > 0 && jank.jankyPercent >= 0)
        assertTrue("the jump drew too few frames to measure (were animations off?): $jank", jank.total >= MIN_FRAMES)
        assertTrue("the jump stuttered: $jank (at most $MAX_JANKY_PERCENT% janky)", jank.jankyPercent <= MAX_JANKY_PERCENT)
        assertTrue("the jump stuttered: $jank (at most $MAX_SLOW_UI slow UI-thread frames)", jank.slowUi <= MAX_SLOW_UI)
    }

    /**
     * The same jump [POOLED_JUMPS] times in one run, pooled (pm 2026-12-04): one jump is ~30 frames, so one slow frame moves its p90 and
     * its janky % by whole steps and two runs of one build read 9.4% and 16.7%. Pooled, the slow draw frames are summed over ~150
     * frames and the p90 is read from the summed frame-time histogram (gfxinfo's HISTOGRAM line), so a cost that lands on every jump
     * shows as a count, not a coin toss. The gate is the draw side: at most [MAX_POOLED_SLOW_DRAW] slow draw frames over all the jumps
     * and a pooled p90 of at most [MAX_POOLED_P90_MS] ms. The slow UI frames (the snap's) are logged, not held: their fix is separate.
     *
     * Measured on the Pixel 10 Pro, 2026-12-04 (fix/120-edge-draw-cost): e44fd813, before the composer edge, 0 slow draw frames in each
     * of its four pooled runs (~160 frames), p90 44-61 ms, rt median 2.6 ms; every edge variant of this branch 8-14 (rt median 4.1-5.5
     * ms), each slow draw frame one of the snap's frames already janky from the UI thread. p90 moves by a histogram bucket and does not
     * separate them; the slow-draw count does. v3 itself (91a41936) is not yet measured this way.
     */
    @Test fun fiveJumpsFromTheTopPooledDrawCost() {
        val t = openLongThread()
        val per = ArrayList<Jank>(); val hist = sortedMapOf<Int, Int>(); var records = 0; var edgeKnown = true; val rt = ArrayList<Double>(); val ui = ArrayList<Double>()
        repeat(POOLED_JUMPS) { i ->
            methodTraceNext = i == 1 && androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("methodTrace") == "true"
            val flings = flingToTop(t)
            val (stats, host) = measuredJump()
            val jank = Jank.parse(stats); per += jank
            histogram(stats).forEach { (ms, n) -> hist[ms] = (hist[ms] ?: 0) + n }
            renderCost(stats)?.let { rt += it.rt; ui += it.ui }
            Regex("""edge layer records=(\d+)""").find(host)?.groupValues?.get(1)?.toInt()?.let { records += it } ?: run { edgeKnown = false }
            File(out, "gfxinfo-pooled-${i + 1}.txt").writeText("# flings=$flings $host\n$stats")
            Log.w(TAG, "[jumpjank] pooled jump ${i + 1}/$POOLED_JUMPS after $flings flings: $jank; $host")
            Log.w(TAG, "[jumpjank] timeline ${i + 1}: ${timeline(stats)}")
            if (composeProfileOn) Log.w(TAG, "[jumpjank] compose ${i + 1}: $composeProfile")
            methodTraceSummary?.let { sum -> sum.chunked(3000).forEachIndexed { k, part -> Log.w(TAG, "[jumpjank] methodtrace ${i + 1}.$k: $part") }; methodTraceSummary = null }
            assertLandedAtTheEnd()
            assertTrue("the jump drew too few frames to measure (were animations off?): $jank", jank.total >= MIN_FRAMES)
        }
        val frames = per.sumOf { it.total }; val slowDraw = per.sumOf { it.slowDraw }; val slowUi = per.sumOf { it.slowUi }; val janky = per.sumOf { it.janky }
        val p90 = percentile(hist, 0.90); val p95 = percentile(hist, 0.95)
        val summary = "frames=$frames janky=$janky (${"%.2f".format(java.util.Locale.US, 100.0 * janky / maxOf(frames, 1))}%) p90=${p90}ms p95=${p95}ms slowUI=$slowUi slowDraw=$slowDraw " +
            "ui max ${"%.0f".format(java.util.Locale.US, ui.maxOrNull() ?: -1.0)} ms, ui p90 ${"%.0f".format(java.util.Locale.US, ui.sorted().getOrNull((ui.size * 9) / 10) ?: -1.0)} ms, ui > $MAX_UI_MS ms in ${ui.count { it > MAX_UI_MS }} frames; " +
            "rt median ${"%.1f".format(java.util.Locale.US, rt.sorted().getOrNull(rt.size / 2) ?: -1.0)} ms, rt >= $SLOW_RT_MS ms in ${rt.count { it >= SLOW_RT_MS }} frames; " +
            "edge layer records=${if (edgeKnown) records else "n/a"} (${per.joinToString(" ") { "${it.total}/${it.slowDraw}" }} frames/slowDraw per jump)"
        Log.w(TAG, "[jumpjank] pooled over $POOLED_JUMPS jumps: $summary")
        assertTrue("the jumps' draw cost: $summary (at most $MAX_POOLED_SLOW_DRAW slow draw frames)", slowDraw <= MAX_POOLED_SLOW_DRAW)
        assertTrue("the jumps' frame time: $summary (a pooled p90 of at most $MAX_POOLED_P90_MS ms)", p90 in 1..MAX_POOLED_P90_MS)
    }

    /** The render thread's share of each frame (framestats, ms): issue (IssueDrawCommandsStart to SwapBuffers) and rt (to FrameCompleted). */
    data class RenderCost(val issue: List<Double>, val rt: List<Double>, val slow: String, val ui: List<Double> = emptyList()) {
        fun median(v: List<Double>) = v.sorted().getOrNull(v.size / 2) ?: -1.0
        override fun toString() = "ui max ${"%.0f".format(java.util.Locale.US, ui.maxOrNull() ?: -1.0)} ms, rt median ${"%.1f".format(java.util.Locale.US, median(rt))} ms, issue median ${"%.1f".format(java.util.Locale.US, median(issue))} ms; " +
            "frames with rt >= $SLOW_RT_MS ms (ui/issue/rt ms): ${slow.ifEmpty { "none" }}"
    }

    /**
     * framestats' frames since the reset (the PROFILEDATA rows), the render thread's part of each. gfxinfo's "Number Slow issue draw
     * commands" is HWUI's JankTracker kSlowRT: a JANKY frame whose IssueDrawCommandsStart to FrameCompleted is at least 0.75 of the
     * frame interval (6.25 ms at 120 Hz). The frames listed are those at [SLOW_RT_MS] or more, with their UI time beside: on this jump
     * they are the snap's frames, janky already from the UI thread (95-300 ms), which the edge's render pass tips over the line.
     */
    private fun renderCost(s: String): RenderCost? {
        val lines = s.lines()
        val at = lines.indexOfFirst { it.trim() == "---PROFILEDATA---" }.takeIf { it >= 0 } ?: return null
        val head = lines[at + 1].split(",").map { it.trim() }
        fun col(n: String) = head.indexOf(n)
        val flags = col("Flags"); val vsync = col("IntendedVsync"); val syncQ = col("SyncQueued"); val issue = col("IssueDrawCommandsStart")
        val swap = col("SwapBuffers"); val done = col("FrameCompleted")
        if (listOf(flags, vsync, syncQ, issue, swap, done).any { it < 0 }) return null
        val rows = lines.drop(at + 2).takeWhile { it.trim() != "---PROFILEDATA---" && it.isNotBlank() }
            .map { r -> r.split(",").map { it.trim().toLongOrNull() ?: 0L } }.filter { it.size > done && it[flags] == 0L }
        fun d(a: Long, b: Long) = (b - a) / 1e6
        val slow = rows.withIndex().filter { (_, r) -> d(r[issue], r[done]) >= SLOW_RT_MS }.joinToString(" ") { (i, r) ->
            "#$i ${"%.0f/%.1f/%.1f".format(java.util.Locale.US, d(r[vsync], r[syncQ]), d(r[issue], r[swap]), d(r[issue], r[done]))}"
        }
        // ui: the UI thread's part of a frame, its vsync to the sync (input, animation, layout, composition, recording)
        return RenderCost(rows.map { d(it[issue], it[swap]) }, rows.map { d(it[issue], it[done]) }, slow, rows.map { d(it[vsync], it[syncQ]) })
    }

    /**
     * The jump's steps (JumpTimeline, read by name: absent on a build before it) beside its frames: each step's time in ms from the
     * first frame's intended vsync, then each frame over 16 ms as "#i start+ui".
     */
    private fun timeline(s: String): String {
        val ev = runCatching {
            val c = Class.forName("ai.teemoon.app.JumpTimeline"); val o = c.getField("INSTANCE").get(null)
            @Suppress("UNCHECKED_CAST") (c.getMethod("getEvents").invoke(o) as Collection<Pair<Long, String>>).toList()
        }.getOrNull() ?: return "n/a"
        val lines = s.lines(); val at = lines.indexOfFirst { it.trim() == "---PROFILEDATA---" }.takeIf { it >= 0 } ?: return "no framestats"
        val head = lines[at + 1].split(",").map { it.trim() }
        val vs = head.indexOf("IntendedVsync"); val sq = head.indexOf("SyncQueued"); val fl = head.indexOf("Flags")
        val rows = lines.drop(at + 2).takeWhile { it.trim() != "---PROFILEDATA---" && it.isNotBlank() }.map { r -> r.split(",").map { it.trim().toLongOrNull() ?: 0L } }.filter { it.size > sq && it[fl] == 0L }
        val t0 = rows.firstOrNull()?.get(vs) ?: return "no frames"
        fun ms(t: Long) = "%.0f".format(java.util.Locale.US, (t - t0) / 1e6)
        return ev.joinToString(" ") { "${it.second}@${ms(it.first)}" } + " | frames " +
            rows.withIndex().filter { (_, r) -> (r[sq] - r[vs]) / 1e6 > 16 }.joinToString(" ") { (i, r) -> "#$i ${ms(r[vs])}+${"%.0f".format(java.util.Locale.US, (r[sq] - r[vs]) / 1e6)}" }
    }

    /** gfxinfo's frame-time histogram ("HISTOGRAM: 5ms=12 6ms=3 …"), the app's own (the first such line; the GPU's is "GPU HISTOGRAM"). */
    private fun histogram(s: String): Map<Int, Int> {
        val line = s.lineSequence().firstOrNull { it.trimStart().startsWith("HISTOGRAM:") } ?: return emptyMap()
        return Regex("""(\d+)ms=(\d+)""").findAll(line).associate { it.groupValues[1].toInt() to it.groupValues[2].toInt() }
    }

    /** The bucket the [q] quantile of a summed histogram falls in, ms; -1 for an empty one. */
    private fun percentile(hist: Map<Int, Int>, q: Double): Int {
        val total = hist.values.sum(); if (total == 0) return -1
        var seen = 0
        for ((ms, n) in hist.toSortedMap()) { seen += n; if (seen >= q * total) return ms }
        return hist.keys.max()
    }

    companion object {
        const val TURNS = 40
        const val MAX_JANKY_PERCENT = 10.0
        const val MAX_SLOW_UI = 4
        const val MIN_FRAMES = 20
        const val POOLED_JUMPS = 5
        const val MAX_POOLED_SLOW_DRAW = 2
        const val MAX_POOLED_P90_MS = 70
        const val SLOW_RT_MS = 6.25
        /** pm 2026-12-04 (fix/120-jump-snap-frame): no frame of the jump over 33 ms on the UI thread. Logged, not yet held. */
        const val MAX_UI_MS = 33
    }
}

/**
 * Debug's method trace (the .trace format: a text header naming threads and methods, then binary records of method entries and
 * exits on each thread with their times), read back on the device: the main thread's methods by their own time (wall clock),
 * and by package, so the jump's frames can be put down to composition, measure, text layout and the rest.
 */
object MethodTraceSummary {
    fun of(f: java.io.File): String {
        val bytes = f.readBytes()
        // the header ends at the line "*end"
        val endMarker = "*end\n".toByteArray()
        var at = 0
        while (at < bytes.size - endMarker.size && !bytes.copyOfRange(at, at + endMarker.size).contentEquals(endMarker)) at++
        val header = String(bytes, 0, at)
        val methods = HashMap<Long, String>(); var mainTid = -1
        var section = ""
        for (line in header.lines()) {
            if (line.startsWith("*")) { section = line; continue }
            if (section == "*threads") { val p = line.split('\t'); if (p.size >= 2 && p[1] == "main") mainTid = p[0].toInt() }
            if (section == "*methods") { val p = line.split('\t'); if (p.size >= 3) methods[java.lang.Long.decode(p[0])] = p[1].substringAfterLast('/') + "." + p[2] }
        }
        val buf = java.nio.ByteBuffer.wrap(bytes, at + endMarker.size, bytes.size - at - endMarker.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buf.int /* magic */; val version = buf.short.toInt(); val dataOffset = buf.short.toInt(); buf.long /* start */
        val recordSize = if (version >= 3) buf.short.toInt() else if (version == 2) 10 else 9
        buf.position(at + endMarker.size + dataOffset)
        val stack = ArrayList<Long>(); val self = HashMap<Long, Long>(); val incl = HashMap<Long, Long>(); var last = -1L
        // what runs under these, by inclusive time (the first method of each name found in the header)
        val focusNames = listOf("MarkdownParagraphKt.MarkdownParagraph", "MarkdownTextKt.MarkdownText", "MessageViewsKt.AssistantMessageView", "LayoutNode.remeasure")
        val focusIds = focusNames.map { f -> methods.entries.firstOrNull { it.value.endsWith(f) }?.key ?: -1L }
        val under = focusNames.map { HashMap<Long, Long>() }
        val clock = header.lines().firstOrNull { it.startsWith("clock=") }?.substringAfter('=') ?: "dual"
        while (buf.remaining() >= recordSize) {
            val start = buf.position()
            val tid = if (version == 1) buf.get().toInt() and 0xff else buf.short.toInt() and 0xffff
            val mid = buf.int.toLong() and 0xffffffffL
            val t1 = buf.int.toLong() and 0xffffffffL
            val wall = if (clock == "dual") buf.int.toLong() and 0xffffffffL else t1
            buf.position(start + recordSize)
            if (tid != mainTid) continue
            val action = (mid and 3L).toInt(); val method = mid and 3L.inv()
            if (last >= 0 && stack.isNotEmpty()) { val dt = wall - last; self.merge(stack.last(), dt, Long::plus); for (m in stack.toHashSet()) incl.merge(m, dt, Long::plus)
                for ((fi, focus) in focusIds.withIndex()) { val at = stack.indexOf(focus); if (at >= 0) for (m in stack.subList(at + 1, stack.size).toHashSet()) under[fi].merge(m, dt, Long::plus) } }
            last = wall
            if (action == 0) stack += method else if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
        }
        val total = self.values.sum().coerceAtLeast(1)
        fun name(m: Long) = methods[m] ?: "0x%x".format(m)
        fun ours(n: String) = n.startsWith("ai.teemoon") || n.startsWith("com.mikepenz") || n.startsWith("org.intellij") || n.startsWith("androidx.compose.ui.text") || n.startsWith("androidx.compose.foundation.text") || n.startsWith("androidx.compose.animation") || n.startsWith("android.text") || n.contains("regex")
        return "main thread ${total / 1000} ms; top inclusive (app, renderer, text): " + incl.entries.filter { ours(name(it.key)) }.sortedByDescending { it.value }.take(70)
            .joinToString(" | ") { "${name(it.key).removePrefix("androidx.compose.")} ${"%.1f".format(java.util.Locale.US, it.value / 1000.0)}" } +
            focusNames.withIndex().joinToString("") { (fi, f) -> "; UNDER $f: " + under[fi].entries.sortedByDescending { it.value }.take(35).joinToString(" | ") { "${name(it.key).removePrefix("androidx.compose.")} ${"%.1f".format(java.util.Locale.US, it.value / 1000.0)}" } } +
            "; top self: " + self.entries.sortedByDescending { it.value }.take(60).joinToString(" | ") { "${name(it.key)} ${"%.1f".format(java.util.Locale.US, it.value / 1000.0)}" }
    }
}
