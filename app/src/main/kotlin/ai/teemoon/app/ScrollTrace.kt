// ports: teemoon/Views/Chat/ScrollTrace.swift (iOS v1.2.0) — TranscriptTrace.geometry and ScrollTraceFile (the [scrolltrace]
//        line, same columns in the same order); StreamTrace / WireTrace (the pacer and wire curves) are not ported yet
package ai.teemoon.app

import android.content.Context
import java.io.File

/**
 * Ground truth for "how does the transcript actually move while a reply streams" — the question behind every
 * scroll-smoothness change. It exists because the obvious ways to answer it are wrong: a test that polls the tree
 * waits for idle on every query and perturbs the thing it measures until only the perturbation is left (iOS measured
 * 761pt of real drift read back as 178pt); a screen recording only recovers motion it can search for, and a jump larger
 * than the search window comes back as a small wrong number — exactly backwards, since jumps are the defect.
 *
 * The list knows its own offset. Asking it costs one line per geometry change, and the answer is read out of band —
 * `tools/check_scroll_trace.py`, with the app left completely alone.
 *
 * Debuggable builds only, and off unless the launch intent carries `scroll_trace`, so a shipping build cannot reach it
 * and an ordinary debug run does not pay for it. Each line is
 *
 *     [scrolltrace] t=<s> offset=<dp> contentH=<dp> visibleH=<dp> rows=<n> gen=<0|1> intr=<0|1> drag=<0|1> follow=<0|1>
 *
 * — the SAME line as iOS, so the overscroll metric (samples where offset + visible > contentH + 250) and the walk-away
 * hand-off verdict are comparable across the two transcripts. That comparability is the whole value: the SwiftUI
 * transcript traced ~600 overscrolled samples per generation (the blank screen) and the collection view's target is 0.
 *
 * `contentH` is what a LazyColumn can know: the offset plus the last row's bottom while that row is laid out, and a
 * lower bound (the viewport's bottom edge, `past = 0`) while it is not — a lazy list has no content size to read.
 */
object ScrollTraceEnabled { @Volatile var value = false }

object TranscriptTrace {
    /**
     * Android adds three columns AFTER iOS's (the parsers match iOS's prefix): the first visible row's index, the row
     * count, and the last row's distance below the viewport's end in dp (-1 while it is not laid out). The jump-from-top
     * measurement (JumpFromTopTest) reads them to tell a snap from a glide: `offset` re-anchors when its tracked row
     * leaves, so a snap does not show in it.
     */
    fun geometry(offset: Double, contentHeight: Double, visibleHeight: Double, rows: Int, generating: Boolean, interrupted: Boolean, dragged: Boolean, following: Boolean, first: Int = -1, total: Int = -1, fromEndDp: Double = -1.0) {
        if (!ScrollTraceEnabled.value) return
        val t = System.nanoTime() / 1e9
        ScrollTraceFile.append("[scrolltrace] t=$t offset=$offset contentH=$contentHeight visibleH=$visibleHeight rows=$rows gen=${if (generating) 1 else 0} intr=${if (interrupted) 1 else 0} drag=${if (dragged) 1 else 0} follow=${if (following) 1 else 0} first=$first total=$total fromEnd=$fromEndDp")
    }
    /** A discrete event on the same clock — a turn's start and end — so the analysis can find the hand-off. */
    fun event(name: String) {
        if (!ScrollTraceEnabled.value) return
        ScrollTraceFile.append("[streamevent] t=${System.nanoTime() / 1e9} $name")
    }
}

/**
 * The composer block on the same clock: which composer drew it (one per screen, so a second id is a second composer),
 * its top and height in px, and how many photos it holds. The send-motion check (SendMotionTest) reads it after the
 * send — one composer, the height never growing as the strip folds and the keyboard leaves — instead of polling the
 * tree, which steps the clock and stalls the keyboard's real-time slide.
 */
object ComposerTrace {
    /** Photos the strip draws right now (the Composer writes it as it composes); 0 once a send has taken them. */
    @Volatile var stripDrawn = 0
    fun geometry(id: Int, top: Float, height: Int, photos: Int) {
        if (!ScrollTraceEnabled.value) return
        ScrollTraceFile.append("[composertrace] t=${System.nanoTime() / 1e9} id=$id top=$top h=$height photos=$photos drawn=$stripDrawn")
    }
}

/** The trace in the app's private files (`scrolltrace.log`), truncated when tracing is enabled; pulled with `run-as`. */
object ScrollTraceFile {
    private var file: File? = null
    private val lock = Any()
    fun enable(context: Context) {
        synchronized(lock) { file = File(context.filesDir, "scrolltrace.log").also { it.writeText("") } }
        ScrollTraceEnabled.value = true
    }
    fun append(line: String) { synchronized(lock) { file?.appendText(line + "\n") } }
}
