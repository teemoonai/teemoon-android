// Backlog #14 (the maintainer 2026-12-11): "character line slow with the keyboard down". With the keyboard up the chat is in use
// (typing, the keyboard's own rise scrolling the transcript), so the character is awake when the finger lands; with it down
// the chat idles, and after JumpCharacterRest.REST_AFTER_MS the character rests: its frame loop has stopped and the app
// draws no frames. The press then woke nothing until the LIFT (a tap's `state.wake()`), and a long press — the row — never
// woke it at all: the whole 0.2 s hold, the finger got no motion back from the character, and the first frame the app drew
// after the rest was the row's opening. Here: a press on a resting character wakes it on the DOWN, so it moves under the
// finger within a frame or two (the hold's feedback), on the keyboard-down path where it rests. Robolectric, the motion JVM.
package ai.teemoon.app.motion

import ai.teemoon.app.JumpCharacterBob
import ai.teemoon.app.MotionReadout
import ai.teemoon.app.Themes
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performTouchInput
import org.junit.After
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
class ThemeRowKeyboardDownTest {
    // the per-frame bob from semantics: the readout on (the app never sets it)
    @Before fun readoutOn() { MotionReadout.on = true }
    @After fun readoutOff() { MotionReadout.on = false }

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val c by lazy { RowChat(rule) }

    /** The chat's character's bob (its art carries the readout; a mascot's is tagged "theme.mascot"). */
    private fun bob(): Float = rule.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(JumpCharacterBob), useUnmergedTree = true)
        .fetchSemanticsNodes().firstNotNullOfOrNull { it.config.getOrNull(JumpCharacterBob) } ?: 0f

    /** [ms] of frames: every bob seen. */
    private fun bobs(ms: Long): List<Float> { val seen = ArrayList<Float>(); var t = 0L; while (t < ms) { c.step(16); seen += bob(); t += 16 }; return seen }

    @Test fun aPressOnTheRestingCharacterWakesItOnTheDown() {
        for (t in listOf(Themes.TEEMOON, Themes.MOCHI)) {   // a stander and a peeker
            c.open(t)
            // the keyboard-down chat: nobody types, nothing scrolls, past the rest
            c.step(6_000)
            val still = bobs(160)
            assertTrue("${t.name}: at rest the character sits on its seat ($still)", still.all { kotlin.math.abs(it) < 0.001f })
            // the finger lands and holds (inside the 0.2 s hold: neither a tap yet nor the row)
            c.target().performTouchInput { down(center) }
            val held = bobs(112)
            assertEquals("${t.name}: the row is not open yet", 0, c.count("themeRow"))
            assertTrue("${t.name}: held 112 ms on a resting character, it never moved (bob $held): the down woke nothing",
                held.any { kotlin.math.abs(it) > 0.001f })
            c.target().performTouchInput { up() }; c.step(1_000)
        }
    }
}
