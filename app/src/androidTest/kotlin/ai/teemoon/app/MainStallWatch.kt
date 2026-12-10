package ai.teemoon.app

// android-only, test-only: what holds the main thread during a send (SendGlideJankTest's active arm, 2026-12-07: 450-600 ms
// p90/p99 frames on every send after the transcript fix). Every main-looper message over [thresholdMs] is logged (tag teemoon,
// "[stall]") with its target and callback (the Looper's own dispatch line), and the main thread's stack, sampled every
// [sampleMs] while a message runs, gives the most common top [frames] frames of that message. Nothing here runs in the app.

import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Printer
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class MainStallWatch(private val out: File?, private val thresholdMs: Long = 50, private val sampleMs: Long = 20, private val frames: Int = 12) {
    private val main = Looper.getMainLooper()
    /** The dispatch running now (its serial, the Looper's line, its start), or null between messages. */
    private class Running(val serial: Int, val line: String, val startMs: Long) { val stacks = ConcurrentHashMap<String, AtomicInteger>() }
    @Volatile private var running: Running? = null
    private val serial = AtomicInteger()
    @Volatile private var on = false
    private var sampler: Thread? = null
    /** Each stall's summary, in order: also written to [out]. */
    val stalls = java.util.Collections.synchronizedList(ArrayList<String>())

    private val printer = Printer { line ->
        if (line.startsWith(">>>>>")) running = Running(serial.incrementAndGet(), line, SystemClock.uptimeMillis())
        else if (line.startsWith("<<<<<")) {
            val r = running ?: return@Printer
            running = null
            val ms = SystemClock.uptimeMillis() - r.startMs
            if (ms >= thresholdMs) report(r, ms)
        }
    }

    private fun report(r: Running, ms: Long) {
        val samples = r.stacks.values.sumOf { it.get() }
        val top = r.stacks.entries.maxByOrNull { it.value.get() }
        val head = "[stall] ${ms} ms main message: ${r.line.removePrefix(">>>>> Dispatching to ").take(240)} (stack samples $samples, most common ${top?.value?.get() ?: 0})"
        val text = head + (top?.key?.let { "\n$it" } ?: "")
        Log.w(RealClockDriver.TAG, text)
        stalls += text
        out?.let { runCatching { it.appendText(text + "\n\n") } }
    }

    fun start() {
        if (on) return
        on = true
        main.setMessageLogging(printer)
        sampler = Thread({
            val thread = main.thread
            while (on) {
                val r = running
                if (r != null && SystemClock.uptimeMillis() - r.startMs >= sampleMs) {
                    val stack = thread.stackTrace.take(frames).joinToString("\n") { "    at $it" }
                    if (running === r) r.stacks.getOrPut(stack) { AtomicInteger() }.incrementAndGet()
                }
                try { Thread.sleep(sampleMs) } catch (_: InterruptedException) { return@Thread }
            }
        }, "main-stall-watch").apply { isDaemon = true; start() }
    }

    fun stop() {
        if (!on) return
        on = false
        main.setMessageLogging(null)
        sampler?.interrupt(); sampler = null
        running = null
    }
}
