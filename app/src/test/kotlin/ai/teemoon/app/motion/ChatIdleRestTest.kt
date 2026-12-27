// The character rests when nobody is using the chat (the maintainer 2026-12-07 via review, "Rest when idle"; iOS). The idle bob
// was an infinite transition (JumpCharacterArt's rememberInfiniteTransition("idle")), so an open chat redrew the character
// every frame forever: the Pixel measured it with ChatIdleFrameRateTest. Here, as a user leaves it: for every character
// theme, light and dark, an empty chat with no touch, scroll, reply or typing for 6 s, then the next 2 s of frames: the bob
// sits on its seat (0) and never moves. Robolectric (the motion package: its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.JumpCharacterBob
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.ThemeSpec
import ai.teemoon.app.Themes
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.providers.Provider
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class ChatIdleRestTest {
    // the per-frame bob from semantics: the readout on (the app never sets it)
    @org.junit.Before fun readoutOn() { ai.teemoon.app.MotionReadout.on = true }
    @org.junit.After fun readoutOff() { ai.teemoon.app.MotionReadout.on = false }

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var shown by mutableStateOf<Pair<ThemeSpec, Boolean>?>(null)

    private fun character(): SemanticsNode? = rule.onRoot(useUnmergedTree = true).fetchSemanticsNode().let { root ->
        val all = ArrayList<SemanticsNode>(); fun walk(n: SemanticsNode) { all += n; n.children.forEach(::walk) }; walk(root)
        all.firstOrNull { it.config.getOrNull(JumpCharacterBob) != null }
    }

    @Test fun anIdleChatStopsDrawingTheCharacterInEveryTheme() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            val s = shown
            if (s != null) key(s) { TeemoonTheme(theme = s.first, dark = s.second) {
                val vm = ChatViewModel(provider = { Provider.nearAI }, systemPrompt = { ai.teemoon.app.AppSettings.DEFAULT_SYSTEM_PROMPT })
                vm.restore(emptyList())
                ChatScreen(focusOnEmpty = false, vm = vm, title = "chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF)
            } }
        }
        val themes = Themes.all.filter { it.character != null }
        assertTrue("no character themes", themes.isNotEmpty())
        val moving = ArrayList<String>()
        var checked = 0
        for (theme in themes) for (dark in listOf(false, true)) {
            rule.runOnIdle { shown = theme to dark }
            rule.mainClock.advanceTimeByFrame()
            // the chat mounted: a switch to light mounts its effects only at the next semantics read (the test harness),
            // so the 6 s count from here
            character()
            // 6 s with nothing happening
            repeat(6_000 / 16) { rule.mainClock.advanceTimeByFrame() }
            val node = character() ?: continue   // a theme whose chat draws no character art here
            checked++
            val seen = HashSet<Float>()
            repeat(2_000 / 16) { rule.mainClock.advanceTimeByFrame(); seen += character()?.config?.getOrNull(JumpCharacterBob) ?: 0f }
            seen += node.config[JumpCharacterBob]
            if (seen.size > 1 || seen.any { kotlin.math.abs(it) > 0.001f }) moving += "${theme.id}/${if (dark) "dark" else "light"} bob=${seen.sorted().take(4)}"
        }
        assertTrue("no theme drew its character", checked > 0)
        assertEquals("still moving after 6 s idle: $moving", emptyList<String>(), moving)
    }
}
