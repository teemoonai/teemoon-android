package ai.teemoon.app

// android-only: the "before" number for the chat character's idle bob (2026-12-07). JumpCharacterArt composes
// rememberInfiniteTransition(label = "idle") with Motion.bob() whenever the character idles, so a chat on screen redraws every
// frame while nothing happens. The maintainer picked "Rest when idle" (iOS leads the fix); this measures what an idle chat costs now.
//
// Arms, each after SETTLE_MS with no input, then IDLE_MS with no input, frames counted by a FrameMetrics listener on the window:
// - chat: a seeded long thread open (the jump character on screen, idling);
// - threads: the threads list (the control).
// The idle-off arm (Reduce Motion) is not run: Reduce Motion comes only from the system's animator scale (systemReducesMotion)
// and the test never changes phone settings; there is no test hook for the idle. No assertions on the numbers: they are logged,
// tag teemoon, "idlefps arm=... frames=... fps=... janky=...".
//
// Phone-safe: the e2e app only, a seeded chat on the fake local endpoint, every tap after a check that the e2e app is in front,
// no system back or home, no settings changes.
//
// Release-like build: ./gradlew :app:assembleBenchmark :app:assembleBenchmarkAndroidTest -Pteemoon.testRelease=true -Pteemoon.e2eId=true
//   adb shell am instrument -w -r -e class ai.teemoon.app.ChatIdleFrameRateTest ai.teemoon.e2e.test/ai.teemoon.app.TeemoonTestRunner

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class ChatIdleFrameRateTest : RealClockDriver() {
    /** Each frame's TOTAL_DURATION (ns) while [collecting]. */
    private val frames = ArrayList<Long>()
    @Volatile private var collecting = false
    private var refreshHz = 0f
    private var metricsThread: android.os.HandlerThread? = null
    private var metricsListener: Window.OnFrameMetricsAvailableListener? = null

    private fun launch() {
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
        scenario!!.onActivity { a ->
            @Suppress("DEPRECATION")
            refreshHz = a.windowManager.defaultDisplay.refreshRate
            val t = android.os.HandlerThread("idlefps-metrics").apply { start() }; metricsThread = t
            val l = Window.OnFrameMetricsAvailableListener { _, m, _ ->
                if (collecting) synchronized(frames) { frames += m.getMetric(FrameMetrics.TOTAL_DURATION) }
            }
            metricsListener = l
            a.window.addOnFrameMetricsAvailableListener(l, android.os.Handler(t.looper))
        }
    }

    private fun close() {
        scenario?.onActivity { a -> metricsListener?.let { runCatching { a.window.removeOnFrameMetricsAvailableListener(it) } } }
        metricsThread?.quitSafely(); metricsThread = null; metricsListener = null
        scenario?.close(); scenario = null
        server?.close(); server = null
    }

    /** SETTLE_MS with no input, then IDLE_MS counted with no input. */
    private fun measure(arm: String) {
        Thread.sleep(SETTLE_MS)
        synchronized(frames) { frames.clear() }
        val t0 = SystemClock.uptimeMillis(); collecting = true
        Thread.sleep(IDLE_MS)
        collecting = false; val ms = SystemClock.uptimeMillis() - t0
        Thread.sleep(300)   // late FrameMetrics callbacks for frames inside the window
        val ns = synchronized(frames) { frames.toList() }
        val budget = if (refreshHz > 0f) (1e9 / refreshHz).toLong() else 8_333_333L
        fun f(d: Double) = String.format(Locale.US, "%.2f", d)
        Log.w(TAG, "idlefps arm=$arm frames=${ns.size} fps=${f(ns.size * 1000.0 / ms)} janky=${ns.count { it > budget }} " +
            "over16.6=${ns.count { it > 16_666_666L }} over${f(budget / 1e6)}ms window=${ms}ms refresh=${f(refreshHz.toDouble())}Hz")
    }

    @Test fun idleFrameRate() {
        val scale = shell("settings get global animator_duration_scale").trim()
        Log.w(TAG, "idlefps animator_duration_scale=$scale (0 = Reduce Motion: the idle is off)")
        Log.w(TAG, "idlefps arm=chatNoIdle skipped: Reduce Motion is the system setting only, no test hook")
        try {
            // (a) the long thread open, its character idling
            launch()
            assertE2eInFront(); tap(waitFor("no chats button") { byLabel("chats") }); Thread.sleep(800)
            assertE2eInFront(); tap(waitFor("no long thread in the list") { byLabel("long thread") }); Thread.sleep(1_500)
            waitFor("no jump character in the chat") { byTag("chat.jumpCharacter") }
            measure("chat")
            // (c) the threads list, the control
            assertE2eInFront(); tap(waitFor("no chats button") { byLabel("chats") })
            measure("threads")
        } finally { close() }
    }

    companion object {
        const val SETTLE_MS = 3_000L
        const val IDLE_MS = 10_000L
    }
}
