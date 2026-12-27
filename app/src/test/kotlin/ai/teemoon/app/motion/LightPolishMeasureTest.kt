// design: 1.1.2 light polish (the maintainer 2026-11-28, "Park themes, fix light"): the request panel is variant "1 white card" and the
// sources chip variant "b one capsule" (the planning notes). The goldens show the picks; this
// measures them on the composed layout, light against dark, so dark's drawing is pinned by the same test.
package ai.teemoon.app.motion
// Robolectric, so it runs in the motion check's JVM (testDebugMotionCheck), apart from Paparazzi's (app/build.gradle.kts).

import ai.teemoon.app.LastRequestDebugInfo
import ai.teemoon.app.RequestDebugCard
import ai.teemoon.app.SourcesChip
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.inference.GroundingSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-notnight-xxhdpi", application = android.app.Application::class)
class LightPolishMeasureTest {
    @get:Rule val rule = createComposeRule()

    private val url = "https://api.fireworks.ai/inference/v1/chat/completions"
    private val info = LastRequestDebugInfo(providerName = "fireworks", modelID = "glm-5p3", url = url,
        requestHeaders = mapOf("Content-Type" to "application/json"), requestBodyJson = "{ }", responseBody = "…", toolCalls = emptyList(),
        threadID = "t", totalDuration = 6.9, timeToFirstToken = 1.4, outputTokens = 412, isE2EEActive = false, teeVerification = null)

    private fun card(dark: Boolean) = rule.setContent {
        TeemoonTheme(dark = dark) { Surface { Box(Modifier.padding(12.dp)) { RequestDebugCard(info, onCopy = {}) } } }
    }

    /** The colour at [xDp] in from the card's left edge, halfway down. */
    private fun cardPixel(xDp: Float): Int {
        val image = rule.onNodeWithTag("chat.debugCard").captureToImage()
        val px = (xDp * rule.density.density).toInt()
        return image.toPixelMap()[px, image.height / 2].toArgb()
    }

    private fun near(what: String, expected: Color, actual: Int, tol: Int = 3) {
        val e = expected.toArgb()
        val off = listOf(16, 8, 0).maxOf { kotlin.math.abs(((e shr it) and 0xFF) - ((actual shr it) and 0xFF)) }
        assertTrue("$what: expected #${Integer.toHexString(e)}, drew #${Integer.toHexString(actual)}", off <= tol)
    }

    /** Light: a white card with a 1 dp #DCD7CF edge (1.2.0; Lift's #D5DAE1), not the grey panel on the ground. */
    @Test fun inLightTheRequestPanelIsAWhiteCardWithAOneDpEdge() {
        card(dark = false); rule.waitForIdle()
        near("the card's fill", Color(0xFFFFFFFF), cardPixel(6f))
        near("the card's edge", Color(0xFFDCD7CF), cardPixel(0.5f))
    }

    /** Dark keeps its panel: the secondary background, no edge. */
    @Test fun inDarkTheRequestPanelIsUnchanged() {
        card(dark = true); rule.waitForIdle()
        near("the panel's fill", Color(0xFF1C1C1E), cardPixel(6f))
        near("no edge", Color(0xFF1C1C1E), cardPixel(0.5f))
    }

    /** Light: the url wraps whole; it no longer scrolls sideways (where it read as cut). */
    @Test fun inLightTheUrlWrapsAndDoesNotScrollSideways() {
        card(dark = false); rule.waitForIdle()
        assertNull(rule.onNodeWithText(url).fetchSemanticsNode().config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange))
    }

    @Test fun inDarkTheUrlStillScrollsSideways() {
        card(dark = true); rule.waitForIdle()
        assertNotNull(rule.onNodeWithText(url).fetchSemanticsNode().config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange))
    }

    private val three = listOf(GroundingSource("https://a.example", "a.example", "A"), GroundingSource("https://b.example", "b.example", "B"),
        GroundingSource("https://c.example", "c.example", "C"))

    /** The chip's outer width less the capsule's: what the stack's peeks take. */
    private fun peekWidth(dark: Boolean): Float {
        rule.setContent { TeemoonTheme(dark = dark) { Surface { Box(Modifier.padding(12.dp)) { Box(Modifier.testTag("wrap")) { SourcesChip(three) } } } } }
        rule.waitForIdle()
        val outer = rule.onNodeWithTag("wrap").getBoundsInRoot()
        val capsule = rule.onNodeWithTag("chat.sourcesChip").getBoundsInRoot()
        return (outer.right - capsule.right).value
    }

    /** Light: one capsule with the count; no peeks behind it and no room kept for them. */
    @Test fun inLightTheSourcesChipIsOneCapsule() = assertEquals(0f, peekWidth(dark = false), 0.5f)

    /** Dark is one capsule too since the quiet sources chip (1.2.0, 2026-11-29): no peeks, no room kept for them. */
    @Test fun inDarkTheSourcesChipIsOneCapsuleToo() = assertEquals(0f, peekWidth(dark = true), 0.5f)
}
