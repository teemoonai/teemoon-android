// The trust caption wraps inside the title pill, never cut (pm 2026-12-05, from the cut C report): the pill's 16 dp sides
// (3d234b5a) cut NVIDIA's outage caption on a 320 dp screen to "encrypted · hardware not co…"
// (SendGateAlertSnapshotTest sendGate_nvidiaOutage_chatCaption). A trust caption cut mid-word says less than the verdict
// does, so the caption takes a second line and the pill grows; the padding and the wording stay. The caption is the trust
// snapshot's own string (TrustSnapshot.chip.label), never composed here. Robolectric, so it lives in the motion check's JVM
// (a Robolectric test in the unit JVM fails every Paparazzi test after it: app/build.gradle.kts).
package ai.teemoon.app.motion

import ai.teemoon.app.CircleButton
import ai.teemoon.app.EdgeMode
import ai.teemoon.app.NavBar
import ai.teemoon.app.SendGateFixtures
import ai.teemoon.app.TeemoonColors
import ai.teemoon.app.TeemoonTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class TitlePillCaptionWrapsTest {
    @get:Rule val rule = createComposeRule()

    private data class Case(val width: Int, val scale: Float, val settings: Boolean, val mode: EdgeMode)

    @Test fun theTrustCaptionIsDrawnWholeInsideThePill() {
        val caption = SendGateFixtures.snapshot(SendGateFixtures.nvidiaOutage).chip.label
        assertTrue("the fixture's caption is the long one: \"$caption\"", caption.length > 25)
        // 320 dp (the narrowest phone, the golden's width) and 360; the default size and the largest; the chat with and without its settings button
        val cases = listOf(320, 360).flatMap { w -> listOf(1f, 2f).flatMap { s -> listOf(false, true).flatMap { st -> EdgeMode.entries.map { Case(w, s, st, it) } } } }
        var case by mutableStateOf(cases.first())
        rule.setContent { val c = case
            TeemoonTheme(dark = true) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, c.scale)) {
                    Box(Modifier.width(c.width.dp)) {
                        NavBar(title = "near.ai", subtitle = caption, subtitleColor = TeemoonColors.orange, wordArtTitle = true,
                            titleLeading = { Icon(Icons.Filled.Lock, null, tint = TeemoonColors.orange) }, titleChevron = true, onTitle = {},
                            titlePill = c.mode,
                            leading = { CircleButton(Icons.AutoMirrored.Filled.List, "chats", {}) },
                            trailing = { if (c.settings) CircleButton(Icons.Filled.Settings, "settings", {}) })
                    }
                }
            }
        }
        val wrappedSeen = ArrayList<String>()
        val broken = cases.mapNotNull { c ->
            case = c; rule.waitForIdle()
            val label = "${c.width}dp ×${c.scale} settings=${c.settings} ${c.mode}"
            val node = rule.onAllNodes(hasTestTag("chat.trustChip"), useUnmergedTree = true).fetchSemanticsNodes().single()
            val pill = rule.onAllNodes(hasTestTag("chat.titleBlock"), useUnmergedTree = true).fetchSemanticsNodes().single().boundsInRoot
            val text = node.config[SemanticsProperties.Text].joinToString("") { it.text }
            val out = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
            val layout = out.single()
            // drawn whole: every character on a line, no line ellipsized or taller than the text's box, and every line's ink
            // inside the pill (the caption draws its overflow: a centred line can sit a few px past the box Compose sizes it to,
            // 616 px against its 624 px paragraph at 360 dp, and the default clip took the last letter's edge there)
            val lines = 0 until layout.lineCount
            val b = node.boundsInRoot
            val glyphsOut = lines.filter { b.left + layout.getLineLeft(it) < pill.left || b.left + layout.getLineRight(it) > pill.right }
            val clipped = layout.layoutInput.overflow != TextOverflow.Visible && lines.any { layout.getLineLeft(it) < -0.5f || layout.getLineRight(it) > layout.size.width + 0.5f }
            val cut = clipped || layout.didOverflowHeight || lines.any { layout.isLineEllipsized(it) } ||
                layout.getLineEnd(layout.lineCount - 1, visibleEnd = true) < caption.length
            val inside = glyphsOut.isEmpty() && b.top >= pill.top && b.bottom <= pill.bottom
            // each line centred in the pill, within 1.5 dp (a wrapped caption drawn left-aligned reads as a broken pill)
            val slack = 1.5f * node.layoutInfo.density.density
            val offCentre = lines.filter { abs(b.left + (layout.getLineLeft(it) + layout.getLineRight(it)) / 2 - pill.center.x) > slack }
            if (layout.lineCount > 1) wrappedSeen += "$label: ${layout.lineCount} lines"
            when {
                text != caption -> "$label: drew \"$text\""
                cut -> "$label: cut: ${layout.lineCount} line(s), clipped $clipped, ellipsized ${lines.map { layout.isLineEllipsized(it) }}, visible to ${layout.getLineEnd(layout.lineCount - 1, visibleEnd = true)} of ${caption.length}"
                !inside -> "$label: the caption outside the pill $pill: box $b, line ink ${lines.map { (b.left + layout.getLineLeft(it)).toInt()..(b.left + layout.getLineRight(it)).toInt() }}"
                offCentre.isNotEmpty() -> "$label: line(s) $offCentre off the pill's centre ${pill.center.x}: ${lines.map { b.left + (layout.getLineLeft(it) + layout.getLineRight(it)) / 2 }}"
                else -> null
            }
        }
        println("TITLE-PILL caption lines:\n" + wrappedSeen.joinToString("\n"))
        assertEquals("a trust caption drawn cut, or outside its pill", emptyList<String>(), broken)
        assertTrue("the narrow cases wrapped (else the test reads nothing): $wrappedSeen", wrappedSeen.isNotEmpty())
    }

    /**
     * "end-to-end" never breaks across the pill's lines (pm 2026-12-05; iOS CaptionNoBreakTests 80bd7590, green at 990416cb): the caption is
     * drawn with U+2011 hyphens (TrustVerdict.drawn), so a narrow pill at the largest text wraps it before "end-to-end" or
     * after it, never after "end-to-". Its semantics stay the plain caption (TalkBack, and every test that finds it).
     */
    @Test fun endToEndIsNeverBrokenInsideThePill() {
        val caption = ai.teemoon.confidential.AttestationState.DEGRADED.caption
        assertTrue("the caption says end-to-end: \"$caption\"", "end-to-end" in caption)
        val cases = listOf(320, 360).flatMap { w -> listOf(1f, 1.5f, 2f).flatMap { s -> listOf(false, true).flatMap { st -> EdgeMode.entries.map { Case(w, s, st, it) } } } }
        var case by mutableStateOf(cases.first())
        rule.setContent { val c = case
            TeemoonTheme(dark = true) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, c.scale)) {
                    Box(Modifier.width(c.width.dp)) {
                        NavBar(title = "glm 5.3 flash", subtitle = caption, subtitleColor = TeemoonColors.orange, wordArtTitle = true,
                            titleLeading = { Icon(Icons.Filled.Lock, null, tint = TeemoonColors.orange) }, titleChevron = true, onTitle = {},
                            titlePill = c.mode,
                            leading = { CircleButton(Icons.AutoMirrored.Filled.List, "chats", {}) },
                            trailing = { if (c.settings) CircleButton(Icons.Filled.Settings, "settings", {}) })
                    }
                }
            }
        }
        val wrappedSeen = ArrayList<String>()
        val broken = cases.flatMap { c ->
            case = c; rule.waitForIdle()
            val label = "${c.width}dp ×${c.scale} settings=${c.settings} ${c.mode}"
            val node = rule.onAllNodes(hasTestTag("chat.trustChip"), useUnmergedTree = true).fetchSemanticsNodes().single()
            val said = node.config[SemanticsProperties.Text].joinToString("") { it.text }
            val out = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
            val layout = out.single(); val drawn = layout.layoutInput.text.text
            val span = Regex("end[-\u2011]to[-\u2011]end").find(drawn)?.range
            val lineEnds = (0 until layout.lineCount - 1).map { layout.getLineEnd(it) }
            if (layout.lineCount > 1) wrappedSeen += "$label: ${(0 until layout.lineCount).map { drawn.substring(layout.getLineStart(it), layout.getLineEnd(it)).trim() }}"
            listOfNotNull(
                if (said != caption) "$label: TalkBack reads \"$said\", wants the plain caption" else null,
                if ("end-to" in drawn || "to-end" in drawn) "$label: drawn with an ASCII hyphen: \"$drawn\"" else null,
                if (span == null) "$label: drew \"$drawn\", no end-to-end in it" else null,
                span?.let { r -> lineEnds.filter { it > r.first && it <= r.last }.takeIf { it.isNotEmpty() }?.let {
                    "$label: a line breaks inside \"end-to-end\": ${(0 until layout.lineCount).map { i -> drawn.substring(layout.getLineStart(i), layout.getLineEnd(i)) }}" } },
            )
        }
        println("TITLE-PILL end-to-end lines:\n" + wrappedSeen.joinToString("\n"))
        assertEquals("end-to-end broken across lines, or the caption not the verdict's", emptyList<String>(), broken)
        assertTrue("the narrow cases wrapped (else the test reads nothing): $wrappedSeen", wrappedSeen.isNotEmpty())
    }
}
