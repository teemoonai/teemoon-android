// The thinking chip's dots sit on the baseline, like periods (the maintainer on his Pixel, build 4d7bec30, via pm 2026-12-09: "The
// elipses in the thinking chip on android are somehow not at period height. Theyre verically centered"). The themed
// body face, M PLUS Rounded 1c, draws U+2026 the Japanese way: three dots at mid-height across a full em (ink 285..435 of
// 1000 above the baseline; its period is 0..150). iOS's GenerationActivityChipView sets `.font(.caption)`, the system
// face, whose "…" sits on the baseline. This test measures the ink: every dot's bottom within 1 dp of the label's
// baseline, in every themed face, at the default text size and the largest (font scale 2.0), and the words stay "thinking…".
package ai.teemoon.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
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
class ChipEllipsisBaselineTest {
    @get:Rule val rule = createComposeRule()

    private data class Case(val theme: ThemeSpec, val fontScale: Float)

    // the themes with a bundled body face: a system-face theme draws the platform's own "…" (on the baseline on the
    // phone), and the host's fonts under Robolectric have no U+2026 glyph to measure (it draws no ink)
    private val themed = Themes.all.filter { it.type.body != null }

    /** Renders [content] in every themed face at font scale 1.0 and 2.0; lists each dot of [label] not on the baseline. */
    private fun dotsOffTheBaseline(label: String, within: String, content: @androidx.compose.runtime.Composable () -> Unit): List<String> {
        check(themed.isNotEmpty())
        var case by mutableStateOf(Case(themed.first(), 1f))
        rule.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, case.fontScale)) {
                TeemoonTheme(theme = case.theme, dark = true) { content() }
            }
        }
        return themed.flatMap { t -> listOf(1f, 2f).map { Case(t, it) } }.flatMap { c ->
            case = c; rule.waitForIdle()
            // found by its words: the semantics stay "thinking…" whatever is drawn
            val node = rule.onNode(hasText(label) and hasAnyAncestor(hasTestTag(within)), useUnmergedTree = true)
            val out = mutableListOf<TextLayoutResult>()
            check(node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)) { "no text layout" }
            val layout = out.single()
            val px = node.captureToImage().toPixelMap()
            // the ground: the commonest colour in the label's frame
            val ground = (0 until px.width).flatMap { x -> (0 until px.height).map { y -> px[x, y] } }.groupingBy { it }.eachCount().maxBy { it.value }.key
            fun ink(x: Int, y: Int): Boolean { val p = px[x, y]; return maxOf(abs(p.red - ground.red), abs(p.green - ground.green), abs(p.blue - ground.blue)) > 0.1f }
            val baseline = layout.getLineBaseline(0)
            val dp = rule.density.density
            val shown = layout.layoutInput.text.text
            shown.indices.filter { shown[it] == '\u2026' || shown[it] == '.' }.mapNotNull { i ->
                val box = layout.getBoundingBox(i)
                val xs = box.left.toInt().coerceAtLeast(0) until box.right.toInt().coerceAtMost(px.width)
                val bottom = xs.flatMap { x -> (0 until px.height).filter { y -> ink(x, y) } }.maxOrNull()?.let { it + 1f }
                    ?: return@mapNotNull "${c.theme.id.stored} x${c.fontScale}: no ink at '${shown[i]}' $i"
                "${c.theme.id.stored} x${c.fontScale}: '${shown[i]}' at $i ends ${"%.1f".format((baseline - bottom) / dp)} dp above the baseline"
                    .takeIf { abs(bottom - baseline) > dp }
            }.ifEmpty { if (shown.none { it == '\u2026' || it == '.' }) listOf("${c.theme.id.stored}: no dots drawn in \"$shown\"") else emptyList() }
        }
    }

    @Test fun theThinkingChipsDotsSitOnTheBaselineInEveryThemedFaceAtDefaultAndLargestText() {
        val label = activityLabel(ActivityState.Thinking, 45.0)
        assertEquals("thinking\u2026 45s", label)
        assertEquals("dots off the baseline", emptyList<String>(), dotsOffTheBaseline(label, "chat.activityChip") { ActivityChip(ActivityState.Thinking, 45.0) })
    }

    /** The reply's thinking header ("thinking… 4s", thinkingHeader), the same face's centred ellipsis. */
    @Test fun theThinkingHeadersDotsSitOnTheBaselineInEveryThemedFaceAtDefaultAndLargestText() {
        val label = thinkingHeader(isThinking = true, elapsedMs = 4_000, thoughtMs = null)
        assertEquals("thinking\u2026 4s", label)
        assertEquals("dots off the baseline", emptyList<String>(), dotsOffTheBaseline(label, "chat.thinkingHeaderRow") {
            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.testTag("chat.thinkingHeaderRow")) {
                AssistantMessageView(messageId = "m", content = "<think>\nChecking the opening hours.", generatingTimeMs = null,
                    isLLMRunning = true, streaming = true, sources = emptyList(), thinkingElapsedMs = 4_000, reveal = false)
            }
        })
    }
}
