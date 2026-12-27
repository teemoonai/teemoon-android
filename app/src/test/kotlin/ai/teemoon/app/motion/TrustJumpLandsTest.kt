// protects: the trust page's links, 2026-12-26: "known code ↓" came to rest with its title under the bar, "genuine hardware ↓" at the
// screen's foot. A jump ends with the section's title just under the bar, or as high as the page's end allows (iOS scrollTo, .top).
package ai.teemoon.app.motion

import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.TrustRung
import ai.teemoon.app.TrustScreen
import ai.teemoon.app.TrustUi112Fixtures
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class TrustJumpLandsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun aLinkLandsItsSectionsTitleUnderTheBar() {
        val page = TrustUi112Fixtures.snapshot(incidents = false)
        // the sealed key's step waits on the hardware check, as it links while that check is out
        val s = page.copy(expertNodes = page.expertNodes.map { if (it.id == "target") it.copy(jumpTitle = "genuine hardware", jumpTarget = "genuine hardware") else it })
        rule.setContent { TeemoonTheme(dark = true) { TrustScreen(s, onBack = {}, onReverify = {}, onCopyScript = {}, initialRung = TrustRung.EXPERT) } }
        val landed = listOf("known code", "genuine hardware").map { title ->
            rule.onAllNodesWithText("$title ↓").onFirst().performScrollTo().performClick(); rule.waitForIdle()
            val bar = rule.onNodeWithTag("sheet.headerBand", useUnmergedTree = true).fetchSemanticsNode().let { it.positionInRoot.y + it.size.height }
            val scroll = rule.onAllNodes(hasScrollAction()).fetchSemanticsNodes().firstNotNullOf { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) }
            val under = (rule.onNodeWithText(title).fetchSemanticsNode().positionInRoot.y - bar) / rule.density.density
            println("$title: title $under dp under the bar, scrolled ${scroll.value()} of ${scroll.maxValue()}")
            // 9 + 16 dp of the bar's band and fade, 12 of the card's own padding
            title to (under in 25f..40f || (under > 40f && scroll.value() == scroll.maxValue()))
        }
        assertEquals(landed.map { it.first to true }, landed)
    }
}
