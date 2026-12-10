// android leads (1.2.0 themes, ThemeDecor.kt). The mascot as a user meets it: on mochi's chat, larger on the empty chat;
// never on, or round, a trust screen (themes-1.1.md guardrail 8: the trust ladder and expert, the incident sheet, the
// send gate and the E2EE asks take the theme's colours but never its mascot or pattern); its first version's idle (the bob) at
// the bottom too (the maintainer via pm 2026-12-02, "Original idle everywhere"); still under "remove animations";
// decorative for TalkBack. Robolectric (the motion package: its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.E2EEAsk
import ai.teemoon.app.E2EESendChoice
import ai.teemoon.app.MascotBob
import ai.teemoon.app.SendAskAlert
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.Themes
import ai.teemoon.app.TrustScreen
import ai.teemoon.app.TrustUi112Fixtures
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.providers.Provider
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class ThemeMascotTest {
    // this class reads the per-frame pose, bob, pop or blur from semantics: the readout on (the app never sets it)
    @org.junit.Before fun readoutOn() { ai.teemoon.app.MotionReadout.on = true }
    @org.junit.After fun readoutOff() { ai.teemoon.app.MotionReadout.on = false }

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var ask by mutableStateOf(false)
    private val gate = E2EEAsk("can't encrypt this message", "the enclave's key could not be checked.", listOf(E2EESendChoice.DontSend))

    private fun chat(theme: ai.teemoon.app.ThemeSpec = Themes.MOCHI) {
        val vm = ChatViewModel(provider = { Provider.nearAI }, systemPrompt = { ai.teemoon.app.AppSettings.DEFAULT_SYSTEM_PROMPT })
        vm.restore(emptyList())
        rule.setContent { TeemoonTheme(theme = theme) {
            Box {
                ChatScreen(focusOnEmpty = false, vm = vm, title = "chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF)
                if (ask) SendAskAlert(gate, actionFor = { it.label to {} }, onDismiss = {})
            }
        } }
        rule.waitForIdle()
    }

    private fun mascots() = rule.onAllNodesWithTag("theme.mascot", useUnmergedTree = true).fetchSemanticsNodes().size
    private fun patterns() = rule.onAllNodesWithTag("theme.pattern", useUnmergedTree = true).fetchSemanticsNodes().size

    @Test fun mochisEmptyChatHasItsMascotAndPatternAndTheDefaultHasNeither() {
        chat()
        assertEquals(1, mascots())
        assertEquals(true, patterns() > 0)
        val size = rule.onNodeWithTag("theme.mascot", useUnmergedTree = true).fetchSemanticsNode().size
        // the chat's size (62dp) at xxhdpi: one character size everywhere since 55401bbc (pm 2026-12-05, option c), the
        // empty chat no longer draws the larger 96dp slot
        assertEquals(62f * 3f, size.height.toFloat(), 2f)
    }

    @Test fun theDefaultThemeDrawsNoMascotOrPattern() {
        chat(Themes.TEEMOON)
        assertEquals(0, mascots()); assertEquals(0, patterns())
    }

    /** The send gate / an E2EE ask over the chat: the mascot and the pattern go while it is up, and come back after. */
    @Test fun aTrustAskOverTheChatTakesTheMascotAndPatternAway() {
        chat()
        assertEquals(1, mascots())
        rule.runOnIdle { ask = true }; rule.waitForIdle()
        assertEquals(0, mascots()); assertEquals(0, patterns())
        rule.runOnIdle { ask = false }; rule.waitForIdle()
        assertEquals(1, mascots())
    }

    /** Inside a trust screen nothing decorative composes, even a mascot asked for directly. */
    @Test fun theTrustScreenNeverDrawsTheMascotOrPattern() {
        val s = TrustUi112Fixtures.snapshot()
        rule.setContent { TeemoonTheme(theme = Themes.MOCHI) {
            TrustScreen(s, onBack = {}, onReverify = {})
            androidx.compose.runtime.CompositionLocalProvider(ai.teemoon.app.LocalOnTrustSurface provides true) { ai.teemoon.app.JumpCharacterArt(Themes.MOCHI, 62.dp, jumpAvailable = false, state = ai.teemoon.app.JumpCharacterState()) }
        } }
        rule.waitForIdle()
        assertEquals(0, mascots()); assertEquals(0, patterns())
    }

    /** Word-art (the coconut can's; here on nap cat, AxisThemes) is the chat title's alone: a trust screen's title is plain (one colour, no spans). */
    @Test fun theTrustScreenTitleIsPlainAndOnlyTheChatTitleIsWordArt() {
        val s = TrustUi112Fixtures.snapshot()
        rule.setContent { TeemoonTheme(theme = ai.teemoon.app.AxisThemes.NAP_CAT_WORD_ART) { TrustScreen(s, onBack = {}, onReverify = {}) } }
        rule.waitForIdle()
        val trustTitle = rule.onAllNodesWithText("who can read this?", useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
        assertEquals(true, trustTitle.isNotEmpty())
        assertEquals(true, trustTitle.all { it.spanStyles.isEmpty() })
    }

    /** Word-art is the palette's (its title cycle) on a PLAIN chat title: nap cat with the can's four-colour cycle and a plain title. */
    @Test fun theChatTitleIsWordArt() {
        chat(ai.teemoon.app.AxisThemes.NAP_CAT_WORD_ART.copy(title = ai.teemoon.app.TitleStyle.PLAIN))
        val title = rule.onAllNodesWithText("chat", useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
        assertEquals(true, title.any { it.spanStyles.size == 4 })
    }

    @Test fun theMascotIsDecorativeForTalkBack() {
        chat()
        val n = rule.onNodeWithTag("theme.mascot", useUnmergedTree = true).fetchSemanticsNode()
        assertNull(n.config.getOrNull(SemanticsProperties.ContentDescription))
        assertNull(n.config.getOrNull(SemanticsProperties.Role))
        assertEquals(false, n.config.contains(androidx.compose.ui.semantics.SemanticsActions.OnClick))
    }

    /** "Remove animations" (the animator scale at 0): the bunny sits still at rest; with animations it starts its bob at −3dp. */
    @Test fun removeAnimationsStopsTheBob() {
        val resolver = rule.activity.contentResolver
        android.provider.Settings.Global.putFloat(resolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            chat()
            rule.mainClock.advanceTimeBy(900)
            assertEquals(0f, rule.onNodeWithTag("theme.mascot", useUnmergedTree = true).fetchSemanticsNode().config[MascotBob], 0.001f)
        } finally { android.provider.Settings.Global.putFloat(resolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }
    }

    /**
     * The maintainer via pm 2026-12-02: "Original idle everywhere" (superseding 2026-12-01's "no animation at the bottom"). With
     * animations on, the empty chat is at the bottom (no jump to take) and the bunny keeps its first version's idle: the bob
     * runs, its drawing never swapped. The clock is stepped by hand (an auto-advancing test clock cancels infinite animations).
     */
    @Test fun atTheBottomTheMascotIdles() {
        rule.mainClock.autoAdvance = false
        chat()
        val seen = HashSet<Float>()
        repeat(14) {
            repeat(6) { rule.mainClock.advanceTimeByFrame() }
            val n = rule.onNodeWithTag("theme.mascot", useUnmergedTree = true).fetchSemanticsNode()
            seen += n.config[MascotBob]
            assertEquals("the bunny's drawing is its own in every idle frame", Themes.MOCHI.character!!.drawable, n.config[ai.teemoon.app.ThemeArtRes])
        }
        assertEquals("the idle bob runs at the bottom: $seen", true, seen.size > 2)
        assertEquals("the bob only rises off its seat: $seen", true, seen.all { it <= 0.001f && it >= -2f * ai.teemoon.app.MascotMotion.BOB.value - 0.001f })
    }
}
