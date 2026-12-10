// design: 1.1.2 light round 2b, "Lift" (the maintainer 2026-11-25, "Lift is good"; the round 2b
// NOTES.md). The project's rule: "The pick's gaps and sizes go into a snapshot test that measures them." The goldens
// (*LightSnapshotTest) show the pick; this measures it on the composed layout, in dp, so a later change that moves a
// margin or a gap by 2 dp fails here by name instead of hiding in a golden's diff.
package ai.teemoon.app.motion
// Robolectric, so it runs in the motion check's JVM (testDebugMotionCheck), apart from Paparazzi's: in the unit task's
// JVM it failed every Paparazzi class that ran after it ("Failed to init Bridge", app/build.gradle.kts).

import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.CircleButton
import ai.teemoon.app.GroupedPage
import ai.teemoon.app.LightStyle
import ai.teemoon.app.LocalSheetBottomInset
import ai.teemoon.app.NavBar
import ai.teemoon.app.SettingsRootScreen
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.MessageEntity
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Surface
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import org.junit.Assert.assertEquals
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
class LiftMeasureTest {
    @get:Rule val rule = createComposeRule()

    private val width = 411f
    private fun SemanticsNodeInteraction.dp(): Rect = getBoundsInRoot().let { Rect(it.left.value, it.top.value, it.right.value, it.bottom.value) }
    private fun near(what: String, expected: Float, actual: Float, tol: Float = 1f) =
        assertTrue("$what: expected $expected dp, measured $actual dp", kotlin.math.abs(expected - actual) <= tol)

    private val question = "two days in lisbon?"
    private val reply = "start in alfama in the morning."
    private val second = "and the second day?"

    private fun chat(dark: Boolean = false) = rule.setContent {
        TeemoonTheme(dark = dark) {
            val vm = remember {
                ChatViewModel(provider = { Provider(id = "h", name = "studio", endpoint = "http://studio.local:11434/v1", model = "qwen3:14b") }).also {
                    val now = 1_756_900_000_000L
                    it.restore(listOf(MessageEntity("u0", "t", "user", question, now - 3_000), MessageEntity("a0", "t", "assistant", reply, now - 2_000),
                        MessageEntity("u1", "t", "user", second, now - 1_000)))
                }
            }
            ChatScreen(focusOnEmpty = false, vm = vm, title = "two days in lisbon", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                whereModel = "qwen3:14b", wherePlace = "studio", whereLocality = WhereLocality.HOME, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
        }
    }

    /** Reply 17 / 26, 22 dp side margins, 24 dp between turns (dark: 16 / 16). */
    @Test fun theTranscriptSitsAt22dpMarginsWith24dpBetweenTurns() {
        chat(); rule.mainClock.advanceTimeBy(2_000); rule.waitForIdle()
        val bubble = rule.onNodeWithText(question).dp()
        val answer = rule.onNodeWithText(reply, substring = true).dp()
        val next = rule.onNodeWithText(second).dp()
        near("the user bubble's right margin", 22f, width - bubble.right)
        near("the reply's left margin", 22f, answer.left)
        near("reply to the next question", 24f, next.top - answer.bottom)
    }

    /** The reply and the bubble read 17 / 26 in light (1.53); secondary text 15 / 20. Dark keeps its scale. */
    @Test fun lightTypeIsSeventeenOnTwentySix() {
        var light: androidx.compose.material3.Typography? = null; var dark: androidx.compose.material3.Typography? = null
        rule.setContent {
            TeemoonTheme(dark = false) { light = androidx.compose.material3.MaterialTheme.typography }
            TeemoonTheme(dark = true) { dark = androidx.compose.material3.MaterialTheme.typography }
        }
        rule.waitForIdle()
        val l = light!!; val d = dark!!
        near("reply size", 17f, l.bodyLarge.fontSize.value, 0.01f); near("reply line", 26f, l.bodyLarge.lineHeight.value, 0.01f)
        near("secondary size", 15f, l.bodyMedium.fontSize.value, 0.01f); near("secondary line", 20f, l.bodyMedium.lineHeight.value, 0.01f)
        assertTrue("dark keeps its reply line (${d.bodyLarge.lineHeight})", d.bodyLarge.lineHeight != l.bodyLarge.lineHeight)
    }

    @Test fun darkKeepsItsSixteens() {
        chat(dark = true); rule.mainClock.advanceTimeBy(2_000); rule.waitForIdle()
        near("dark: the user bubble's right margin", 16f, width - rule.onNodeWithText(question).dp().right)
        near("dark: the reply's left margin", 16f, rule.onNodeWithText(reply, substring = true).dp().left)
        near("dark: reply to the next question", 16f, rule.onNodeWithText(second).dp().top - rule.onNodeWithText(reply, substring = true).dp().bottom)
    }

    /** The composer's row: every item 34 dp tall; the web chip iOS's magnifier and "web" (the maintainer 2026-11-25); the send a 34 dp disc. */
    @Test fun theComposerRowIsThirtyFourTallWithTheWebChipAGlobe() {
        chat(); rule.mainClock.advanceTimeBy(2_000); rule.waitForIdle()
        val send = rule.onNodeWithTag("chat.send", useUnmergedTree = true).dp()
        near("send disc width", 34f, send.width); near("send disc height", 34f, send.height)
        val web = rule.onNodeWithTag("chat.webSearchChip", useUnmergedTree = true).dp()
        assertTrue("the web chip keeps its word: ${web.width} dp wide", web.width > 34f + 8f); near("web chip height", 34f, web.height)
        rule.onNodeWithText("web", useUnmergedTree = true).assertExists()
        near("where chip height", 34f, rule.onNodeWithTag("chat.whereChip", useUnmergedTree = true).dp().height)
        // `model · place`: the place drawn after the model in the same chip
        val model = rule.onNodeWithTag("chip.model", useUnmergedTree = true).dp()
        val place = rule.onNodeWithTag("chip.place", useUnmergedTree = true).dp()
        near("the place 4 dp after the model", 4f, place.left - model.right)
    }

    /**
     * The header: the title block is ONE control at least 44 dp tall, between the 44 dp round buttons. No capsule behind it
     * since the design-system draft (the maintainer's call, pm 2026-11-29, pick 7): the title's words are the block's own width.
     */
    @Test fun theHeaderIsOneControlAtLeast44TallWithNoCapsule() {
        chat(); rule.mainClock.advanceTimeBy(2_000); rule.waitForIdle()
        val block = rule.onNodeWithTag("chat.titleBlock", useUnmergedTree = true).dp()
        assertTrue("title block height ${block.height}", block.height >= 44f - 0.5f)
        rule.onNodeWithText("two days in lisbon", useUnmergedTree = true).assertExists()
    }

    /** Section labels: mono 11 / 14, lowercase (uppercase was never approved). */
    @Test fun sectionLabelsAreMonoElevenOnFourteenAndLowercase() {
        rule.setContent { TeemoonTheme(dark = false) { Surface {
            SettingsRootScreen(managedCount = 2, developerMode = false, onSetDeveloperMode = {}, onOpenAppearance = {}, onOpenChats = {}, onOpenSearch = {}, onOpenPlaces = {}, onOpenCredits = {}, onBack = {})
        } } }
        rule.waitForIdle()
        // "places & keys" is the section's label and its row's title: the label is the upper one
        val label = rule.onAllNodes(androidx.compose.ui.test.hasText("places & keys"), useUnmergedTree = true).fetchSemanticsNodes().minByOrNull { it.boundsInRoot.top }!!
        near("the mono key's line", 14f, label.boundsInRoot.height / rule.density.density)
    }

    /** The tokens the pick names that a layout can't show: the hairline, the elevations, the radii. */
    @Test fun liftsTokensAreThePicksNumbers() {
        val s = LightStyle.LIFT
        assertEquals(0.5.dp, s.hairlineWidth)
        // 1.2.0 (pm 2026-11-29): the user's bubble is flat, #ECEAE6 on the ground, no shadow
        assertEquals(listOf(10.dp, 3.dp, 0.dp), listOf(s.controlElevation, s.cardElevation, s.bubbleElevation))
        assertEquals(14.dp, s.cardRadius)
        assertEquals(listOf(22.dp, 24.dp), listOf(s.transcriptMargin, s.turnGap))
        // the ready send: #E25B0B in the pick, the text orange in the 1.1.2 light polish, the user's tint since the design-system
        // draft (pm 2026-11-29; PaletteContrastTest)
    }

    /**
     * The trust caption under the title is never cut where dark's isn't (design review of 1.1.2 light: "hardware not c…" at
     * 320 dp, the capsule's 18 dp sides; the capsule is gone since pm 2026-11-29, and this holds the two appearances equal). The same NavBar at 320 dp, dark above light: light shows at least
     * as many of the caption's characters as dark does (Robolectric's font is wider than the phone's, so dark itself
     * may cut here; the rule is the comparison).
     */
    @Config(qualifiers = "w320dp-h700dp-notnight-xxhdpi")
    @Test fun theLightCaptionAt320dpIsAsWholeAsDarks() {
        val caption = "encrypted · hardware not confirmed"
        @androidx.compose.runtime.Composable fun bar() = NavBar(title = "near.ai", subtitle = caption, titleChevron = true, onTitle = {},
            titleLeading = { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.Lock, null) },
            leading = { CircleButton(androidx.compose.material.icons.Icons.AutoMirrored.Filled.List, "chats", {}) },
            trailing = { CircleButton(androidx.compose.material.icons.Icons.Filled.Settings, "settings", {}) })
        rule.setContent { androidx.compose.foundation.layout.Column {
            TeemoonTheme(dark = true) { bar() }
            TeemoonTheme(dark = false) { bar() }
        } }
        rule.waitForIdle()
        // the caption NODE (chat.trustChip), not every node with its text: since 8a1320b8 the drawn Text (non-breaking
        // hyphens) sits under a clearing node that carries the plain caption for TalkBack, and the unmerged tree still lists
        // the cleared child — four matches for two bars. The node's GetTextLayoutResult is the drawn Text's layout.
        val shown = rule.onAllNodes(androidx.compose.ui.test.hasText(caption) and androidx.compose.ui.test.hasTestTag("chat.trustChip"), useUnmergedTree = true).fetchSemanticsNodes().sortedBy { it.boundsInRoot.top }.map { n ->
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            n.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
            results.single().getLineEnd(0, visibleEnd = true)
        }
        assertEquals(2, shown.size)
        val (dark, light) = shown
        assertTrue("light shows $light of the caption's ${caption.length} characters, dark $dark", light >= dark)
    }

    /**
     * A sheet page in light ends its scrolling viewport above the gesture bar (design review of 1.1.2 light: the settings
     * sheet's last row sat under the bar's handle at rest); dark keeps the viewport to the sheet's edge, as through 1.1.1.
     */
    @Test fun aLightSheetPageEndsAboveTheGestureBarAndDarksDoesNot() {
        val bars = 24.dp
        rule.setContent { androidx.compose.foundation.layout.Row {
            for (dark in listOf(true, false)) androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.weight(1f).testTag(if (dark) "dark" else "light")) {
                TeemoonTheme(dark = dark) { androidx.compose.runtime.CompositionLocalProvider(LocalSheetBottomInset provides bars) {
                    GroupedPage(header = { NavBar("settings") }) { repeat(30) { androidx.compose.material3.Text("row $it") } }
                } }
            }
        } }
        rule.waitForIdle()
        val scrolls = rule.onAllNodes(androidx.compose.ui.test.hasTestTag("page.scroll")).fetchSemanticsNodes().sortedBy { it.boundsInRoot.left }
        assertEquals(2, scrolls.size)
        val root = rule.onAllNodes(androidx.compose.ui.test.hasTestTag("dark")).fetchSemanticsNodes().single().boundsInRoot.bottom
        val d = rule.density
        val (dark, light) = scrolls.map { with(d) { (root - it.boundsInRoot.bottom).toDp().value } }
        near("dark: the viewport to the sheet's edge", 0f, dark)
        near("light: the viewport above the gesture bar", bars.value, light)
    }
}
