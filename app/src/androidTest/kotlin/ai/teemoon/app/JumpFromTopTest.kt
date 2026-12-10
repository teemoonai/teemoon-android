package ai.teemoon.app

// android-only: does "scroll to the top of a long chat, then tap jump to latest" stutter? The iOS parity check of 1.2.0
// (the maintainer sees a stutter doing exactly this on iOS). Driven by tools/jump_from_top.sh, which installs the e2e app, runs
// this once, pulls what it wrote and cuts the clip.
//
// WHY NO COMPOSE TEST RULE. A compose rule swaps every window's Recomposer for one on the TEST frame clock: animations
// then step when the test advances that clock (ProofClipsTest's manual pump), not on the display's vsync — so the
// glide's pacing and its frame times would be the harness's, not the app's. Here the app runs on its own Choreographer
// clock exactly as on a phone in a hand (RealClockDriver).
//
// Each run: a fresh store with the RICH 40-turn long thread (code blocks, tables, think blocks, headings/lists/quotes,
// photos on every fourth question), opened from the chats list; flings to the very top until the list is there; then
// (recording first, when asked) waits 1 s, resets gfxinfo, taps the chevron, waits 2 s, and dumps framestats. The
// transcript's own geometry trace (ScrollTrace.kt, with Android's first/total/fromEnd columns and the jump-tap /
// jump-end events) gives the first visible row on every frame the list moved: a snap shows as one frame's leap of
// many rows, a glide as a run of frames.
//
// Out, in the app's external files dir (jumptop/): run<N>.framestats.txt, run<N>.scrolltrace.log, run<N>.taps.json,
// and with recording /sdcard/proofclip-jumptop-<N>.mp4. Runs 1..[RECORDED] are recorded, the rest are not, so the
// recorder's own cost can be told apart.

import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class JumpFromTopTest : RealClockDriver() {
    private val out = File(ctx.getExternalFilesDir(null), "jumptop").apply { deleteRecursively(); mkdirs() }

    // ── one run

    private fun intent(seed: Boolean) = Intent(ctx, MainActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        putExtra(UiTestSeeding.EXTRA_FLAG, true)
        putExtra(UiTestSeeding.EXTRA_NO_BRAVE_KEY, true)
        putExtra(UiTestSeeding.EXTRA_LOCAL_ENDPOINT, server!!.baseUrl)
        putExtra(UiTestSeeding.EXTRA_LOCAL_MODEL, "fake-model")
        putExtra("scroll_trace", true)
        if (seed) {
            putExtra(UiTestSeeding.EXTRA_FRESH_STORE, true)
            putExtra(UiTestSeeding.EXTRA_LONG_THREAD, 40)
            putExtra(UiTestSeeding.EXTRA_LONG_THREAD_RICH, true)
        }
    }

    /**
     * Seeds on one launch, then opens the app again on the finished store. The seeding runs off the main thread, and the
     * launch lands on the newest thread as soon as it exists: its view model restores the rows written SO FAR and keeps
     * them (ChatViewModel.restore runs once), so the first Pixel pass opened 22-26 of 41 rows on warm launches.
     */
    private fun launch() {
        scenario = ActivityScenario.launch(intent(seed = true))
        waitFor("the chat did not open") { byTag("chat.composer") }
        // the title is the seeding's last write: once it shows (the launch lands on the newest thread), every row is in
        waitFor("the long thread was never seeded", 30_000) { byLabel("long thread (40 turns)") }
        Thread.sleep(500)
        scenario?.close(); Thread.sleep(500)
        scenario = ActivityScenario.launch(intent(seed = false))
        waitFor("the chat did not open again") { byTag("chat.composer") }
        Thread.sleep(1_500)
    }

    /** The transcript's row count, from the last [scrolltrace] line. */
    private fun traceTotal() = File(ctx.filesDir, "scrolltrace.log").takeIf { it.isFile }?.readLines()?.lastOrNull { it.contains(" total=") }?.substringAfter(" total=")?.substringBefore(' ')?.toIntOrNull()

    private fun run(n: Int, record: Boolean) {
        launch()
        assertE2eInFront(); tap(waitFor("no chats button") { byLabel("chats") }); Thread.sleep(800)
        assertE2eInFront(); tap(waitFor("no long thread in the list") { byLabel("long thread") }); Thread.sleep(1_500)
        val t = waitFor("the long chat did not open") { byTag("chat.transcript") }
        Thread.sleep(500)
        assertTrue("the long chat opened with ${traceTotal()} rows, not all 41 (40 turns + the end spacer)", traceTotal() == 41)
        val h = ctx.resources.displayMetrics.heightPixels.toFloat()
        // to the very top by flings, as a reader does
        var flings = 0
        while (!atTop()) {
            assertTrue("never reached the top in 30 flings", flings < 30)
            assertE2eInFront(); fling(t.x, h * 0.30f, h * 0.50f); flings++
            Thread.sleep(1_200)
        }
        Log.w(TAG, "[jumptop] run $n: at the top after $flings flings")
        val jump = waitFor("no jump button at the top", 5_000) { find { it.desc() == JUMP_TO_LATEST_LABEL || it.tag() == "chat.jumpToLatest" } }
        var rec: Thread? = null; var recT0 = 0L; var firstFrameMs = 0L
        if (record) {
            val file = "/sdcard/proofclip-jumptop-$n.mp4"
            shell("rm -f $file")
            val pfd = uia.executeShellCommand("screenrecord --verbose --bit-rate 8000000 --time-limit 6 $file")
            recT0 = SystemClock.uptimeMillis()
            rec = thread(isDaemon = true) {
                ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().useLines { lines ->
                    lines.forEach { if (it.contains("Content area")) firstFrameMs = SystemClock.uptimeMillis() - recT0 }
                }
            }
            Thread.sleep(1_200)   // the encoder's first frames
        }
        Thread.sleep(1_000)   // still at the top for a second, as asked
        assertE2eInFront()
        shell("dumpsys gfxinfo $pkg reset")
        Thread.sleep(200)
        val tapAt = SystemClock.uptimeMillis()
        val tapNs = System.nanoTime()
        tap(jump)
        Thread.sleep(2_000)
        val stats = shell("dumpsys gfxinfo $pkg framestats")
        File(out, "run$n.framestats.txt").writeText("# tapNs=$tapNs record=$record flings=$flings\n$stats")
        val ended = onTree { all -> all.none { it.desc() == JUMP_TO_LATEST_LABEL } }
        Log.w(TAG, "[jumptop] run $n: tapped at ns=$tapNs; button gone=$ended; at top now=${atTop()}")
        File(ctx.filesDir, "scrolltrace.log").takeIf { it.isFile }?.copyTo(File(out, "run$n.scrolltrace.log"), overwrite = true)
        if (rec != null) {
            rec.join(10_000)
            val tapS = (tapAt - recT0 - firstFrameMs) / 1000.0
            File(out, "run$n.taps.json").writeText("[{\"t\": ${String.format(java.util.Locale.US, "%.3f", tapS)}, \"x\": ${jump.x.toInt()}, \"y\": ${jump.y.toInt()}}]\n")
        }
        scenario?.close(); scenario = null
        Thread.sleep(1_000)
    }

    @Test fun jumpFromTop() {
        val runs = args.getString("runs")?.toIntOrNull() ?: 6
        val recorded = args.getString("recorded")?.toIntOrNull() ?: RECORDED
        server = FakeSseServer(lines = 2, delayMs = 10)
        for (n in 1..runs) run(n, record = n <= recorded)
    }

    companion object { const val RECORDED = 3 }
}
