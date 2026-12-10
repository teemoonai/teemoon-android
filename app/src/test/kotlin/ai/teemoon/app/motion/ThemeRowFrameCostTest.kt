// The theme row's per-frame cost (fix/120-row-frame-cost, 2026-12-07). iOS measured its row at ~15 fps under a sliding
// finger: the whole row re-ran its UI each frame, and its seven vector characters were resized and re-rasterised on the CPU
// each frame. Its fix rasterises each character once and animates transforms only, with the same timings and poses. Here
// the same shape is held on the JVM: while a slot's hop, wiggle and the neighbours' leans animate, frame after frame, the
// row composes nothing, and no character is drawn from its vector nor rasterised again; and the frames do move. Then the
// rest of the frame (the Pixel, after the raster fix: p50 still 9.7 ms at 120 Hz): nothing is laid out again per frame
// (the slots' readout boxes held still as the app runs), and the root's host never redraws the app per frame (the
// crossfade's picture fades over it, not through it: the app is re-recorded once per slot change, for the picture). Every
// frame is drawn (Robolectric draws the window only when asked: a capture per frame, as IdlePerFrameTest does).
// Robolectric, the motion JVM.
@file:OptIn(androidx.compose.runtime.InternalComposeTracingApi::class)

package ai.teemoon.app.motion

import ai.teemoon.app.MotionReadout
import ai.teemoon.app.ThemeRowFrameCost
import ai.teemoon.app.ThemeRowHostDraws
import ai.teemoon.app.ComposerEdgeHostDraws
import ai.teemoon.app.Themes
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xhdpi", application = android.app.Application::class)
class ThemeRowFrameCostTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val c by lazy { RowChat(rule) }

    @Before fun asTheAppRuns() { MotionReadout.on = false }

    /** One frame on both clocks, then drawn; the picture's hash. */
    private fun frame(): Int {
        c.step(16)
        val b = rule.onRoot().captureToImage().asAndroidBitmap()
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return px.contentHashCode()
    }

    @Test fun aSlidingRowComposesAndRasterisesNothingPerFrame() {
        for (t in listOf(Themes.TEEMOON, Themes.MOCHI)) {   // the moon (its glow, dark) and a peeker
            c.open(t)
            c.press()
            repeat(3) { frame() }
            val start = Themes.all.indexOf(t)
            for (to in listOf((start + 3) % Themes.all.size, (start + 1) % Themes.all.size)) {
                c.slide(to, settle = 32)   // the slot change: the hover, the label and the re-theme compose here, once
                repeat(2) { frame() }
                val comps0 = ThemeRowFrameCost.compositions; val vec0 = ThemeRowFrameCost.vectorDraws; val ras0 = ThemeRowFrameCost.rasters
                val place0 = ThemeRowFrameCost.placements; val host0 = ThemeRowHostDraws.draws; val edge0 = ComposerEdgeHostDraws.records
                val hashes = (1..FRAMES).map { frame() }   // the hop (260 ms), the wiggle (420 ms), the leans (220 ms), the bob
                val comps = ThemeRowFrameCost.compositions - comps0
                val vec = ThemeRowFrameCost.vectorDraws - vec0
                val ras = ThemeRowFrameCost.rasters - ras0
                val placed = ThemeRowFrameCost.placements - place0
                val host = ThemeRowHostDraws.draws - host0
                val edge = ComposerEdgeHostDraws.records - edge0
                val distinct = hashes.zipWithNext().count { (a, b) -> a != b }
                println("aSlidingRowComposesAndRasterisesNothingPerFrame: ${t.name} → slot $to over $FRAMES frames: row compositions $comps, " +
                    "vector draws $vec (${vec.toDouble() / FRAMES}/frame), rasterisations $ras, " +
                    "slot placements $placed (${placed.toDouble() / FRAMES}/frame), host (whole-app) draws $host, edge-blur layer records $edge, frames that moved $distinct")
                assertTrue("${t.name} → $to: the measured frames did not move ($distinct of ${FRAMES - 1} changed): the check measures nothing", distinct >= FRAMES / 2)
                assertEquals("${t.name} → $to: the row composed $comps times over $FRAMES animating frames", 0, comps)
                assertEquals("${t.name} → $to: characters drawn from their vectors $vec times over $FRAMES frames", 0, vec)
                assertEquals("${t.name} → $to: characters rasterised $ras times over $FRAMES frames", 0, ras)
                assertEquals("${t.name} → $to: the row's slots were placed $placed times over $FRAMES frames (a layout pass per frame)", 0, placed)
                assertTrue("${t.name} → $to: the host redrew the whole app $host times over $FRAMES frames (the crossfade drawn through it)", host <= 1)
                // the row animates over the composer, above the transcript's edge blurs: it must not re-record them
                assertEquals("${t.name} → $to: the edge blurs' layers were re-recorded $edge times over $FRAMES frames", 0, edge)
            }
            c.slide(start); c.release()
        }
    }

    /**
     * The crossfade, drawn over the transcript in its own layer, still fades: a pixel inside a user bubble (a theme's
     * bubble fill) steps from the old theme to the new. (The chat's ground is the screen's, not the transcript's, and
     * re-colours at once, as iOS's: its transcript view is clear.)
     */
    @Test fun theCrossfadeStillFadesOverTheTranscript() {
        c.open(Themes.TEEMOON)
        c.press()
        repeat(3) { frame() }
        val bubble = rule.onNodeWithText("question 1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        c.slide(3, settle = 0)
        val seen = (1..24).map {
            c.step(16)
            val b = rule.onRoot().captureToImage().asAndroidBitmap()
            b.getPixel((bubble.right - 6f).toInt(), bubble.center.y.toInt())   // the bubble's fill, in its padding
        }
        val steps = seen.distinct().size
        println("theCrossfadeStillFadesOverTheTranscript: a bubble pixel over 24 frames after the slide: $steps values, ${seen.map { Integer.toHexString(it) }}")
        assertTrue("the re-theme did not fade (the pixel took $steps values: $seen)", steps >= 4)
        assertEquals("the fade did not end on the new theme", seen[seen.size - 2], seen.last())
        c.slide(0); c.release()
    }

    /**
     * A slot change previews the hovered theme's colours (iOS). On the Pixel at 6386f99b each one still cost ~85 ms
     * on the main thread (ANIMATION ~55 ms: the whole app recomposed; DRAW ~28 ms: its whole display list re-recorded),
     * because the theme reached the UI through static composition locals (the palette, the theme, light's chrome and
     * Material's colour scheme): a new value re-runs every composable under the root, reader or not. Here: the
     * composables outside the row that run for one slot change, held to [SLOT_CHANGE_BUDGET].
     */
    @Test fun aSlotChangeRecomposesOnlyTheColoursReaders() {
        c.open(Themes.TEEMOON, exchanges = 12)
        c.press()
        c.slide(2, settle = 900)
        val counts = CompositionCounts().also { androidx.compose.runtime.Composer.setTracer(it) }
        try {
            counts.on = true
            c.slide(3, settle = 600)   // one slot change: one colour preview and its crossfade
            counts.on = false
        } finally { androidx.compose.runtime.Composer.setTracer(CompositionCounts.Off) }
        val outside = counts.runs.entries.filter { !it.key.startsWith("ai.teemoon.app.ThemeRow") && !it.key.startsWith("ai.teemoon.app.RowLabel") }.sumOf { it.value }
        val chat = counts.of("ai.teemoon.app.ChatScreen")
        println("aSlotChangeRecomposesOnlyTheColoursReaders: one slot change ran $outside composables outside the row (ChatScreen $chat)\n${counts.top(25)}")
        // the app's own composables that re-ran (not the runtime's helpers, not the colour getters): the readers to move to the draw phase
        val app = counts.runs.entries.filter { it.key.startsWith("ai.teemoon.") && !it.key.contains(".<get-") && !it.key.startsWith("ai.teemoon.app.ThemeRow") }
            .sortedByDescending { it.value }.take(15)
        println("aSlotChangeRecomposesOnlyTheColoursReaders: the app's composables per slot change:\n" + app.joinToString("\n") { "  ${it.value}  ${it.key}" })
        assertTrue("one slot change ran $outside composables outside the row (budget $SLOT_CHANGE_BUDGET)\n${counts.top(25)}", outside <= SLOT_CHANGE_BUDGET)
        // the message rows' own colour readers read in the draw phase (the Pixel's release build, 1ea8137d: 76 of 84 frames
        // over 16.6 ms at a slot change, ANIMATION up to ~31 ms): a user bubble and the two long-press menus re-run for no slot change
        val rows = listOf("ai.teemoon.app.UserBubble", "ai.teemoon.app.CopyContextMenu", "ai.teemoon.app.ReplyContextMenu", "ai.teemoon.app.MarkdownBodyCore").associateWith { n -> counts.runs.entries.filter { it.key.startsWith("$n ") || it.key.startsWith("$n.") }.sumOf { it.value } }
        println("aSlotChangeRecomposesOnlyTheColoursReaders: message-row composables per slot change: $rows")
        assertEquals("the message rows re-ran for a slot change: $rows", 0, rows.values.sum())

    }

    /**
     * The crossfade fades the TRANSCRIPT only, as iOS's (TranscriptViewController.crossfade: a snapshot of the transcript's
     * view, faded out over it, ThemeRowMotion.themeFade): the title bar and the composer re-colour at once (their glass
     * shows the transcript under it, which fades, on iOS too: the check is in light, where the panel is opaque). One picture per
     * slot change, of the transcript's box. Every frame after the slide is drawn; per region, the distinct pictures it
     * passed through: a region that fades passes through blends (three or more), one that re-colours at once through two.
     */
    @Test fun theCrossfadeCoversTheTranscriptOnly() {
        c.open(Themes.TEEMOON, dark = false)   // light: the composer panel is opaque (no glass over the transcript)
        c.press()
        repeat(3) { frame() }
        fun region(tag: String, inset: Float = 0.25f): android.graphics.Rect {
            val b = c.node(tag).boundsInRoot
            val dx = b.width * inset; val dy = b.height * inset
            return android.graphics.Rect((b.left + dx).toInt(), (b.top + dy).toInt(), (b.right - dx).toInt(), (b.bottom - dy).toInt())
        }
        // the send button: opaque, on the composer (the panel's and the title bar's glass shows the transcript under it, which fades
        // on iOS too); the transcript: its middle third
        val panel = region("chat.panel")
        // the transcript: its middle third, between the title bar and the composer
        val tb = c.node("chat.transcript").boundsInRoot
        val transcript = android.graphics.Rect(tb.left.toInt() + 20, (tb.top + tb.height / 3).toInt(), tb.right.toInt() - 20, (tb.top + tb.height * 2 / 3).toInt())
        val seen = mapOf("panel" to panel, "transcript" to transcript).mapValues { HashSet<Int>() }
        val pictures0 = ThemeRowHostDraws.pictures; val records0 = ThemeRowHostDraws.records
        c.slide(3, settle = 0)
        val stills = java.io.File("build/theme-row-stills").apply { mkdirs() }
        repeat(24) { k ->
            c.step(16)
            val b = rule.onRoot().captureToImage().asAndroidBitmap()
            // the review's pair: mid-fade and its end (not goldens)
            if (k == 7 || k == 23) java.io.File(stills, "crossfade_${if (k == 7) "mid" else "end"}.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            for ((name, r) in mapOf("panel" to panel, "transcript" to transcript)) {
                val px = IntArray(r.width() * r.height()); b.getPixels(px, 0, r.width(), r.left, r.top, r.width(), r.height())
                seen.getValue(name) += px.contentHashCode()
            }
        }
        val pictures = ThemeRowHostDraws.pictures - pictures0
        val size = ThemeRowHostDraws.lastCapture
        val root = rule.onRoot().fetchSemanticsNode().size
        println("theCrossfadeCoversTheTranscriptOnly: distinct pictures over 24 frames: panel ${seen.getValue("panel").size}, " +
            "transcript ${seen.getValue("transcript").size}; pictures taken $pictures, the picture ${size.width}x${size.height} (the window ${root.width}x${root.height}, the transcript ${tb.width.toInt()}x${tb.height.toInt()})")
        assertEquals("one picture per slot change", 1, pictures)
        // the transcript recorded into the crossfade's layer once per picture (2026-12-07: twice, the frame drawn through the
        // layer and the frame the picture was asked in); every frame here is drawn
        val records = ThemeRowHostDraws.records - records0
        println("theCrossfadeCoversTheTranscriptOnly: the transcript recorded into the crossfade's layer $records times for one slot change")
        assertEquals("the transcript re-recorded for one picture", 1, records)
        assertTrue("the transcript did not fade (${seen.getValue("transcript").size} pictures)", seen.getValue("transcript").size >= 3)
        assertTrue("the composer faded (${seen.getValue("panel").size} pictures): it re-colours at once, as iOS's", seen.getValue("panel").size <= 2)
        assertEquals("the picture is the transcript's box", androidx.compose.ui.unit.IntSize(tb.width.toInt(), tb.height.toInt()), size)
        c.slide(0); c.release()
    }

    companion object {
        const val FRAMES = 20
        /**
         * One slot change's composables outside the row: 2329 when the theme reached the UI through static locals (every
         * composable under the root), 1414 once the palette, the theme and light's chrome are dynamic, Material's scheme
         * follows the saved theme, and the non-colour axes are read from LocalThemeAxes: what is left are the colours'
         * readers. A little headroom over that.
         */
        const val SLOT_CHANGE_BUDGET = 1_600
    }
}
