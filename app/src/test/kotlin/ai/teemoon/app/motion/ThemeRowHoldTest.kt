// The row's hold is 0.2 s (port of iOS, variant/row-hold-0.2 → feat/character-haptic): the maintainer 2026-12-07 felt the
// 0.26 s long press as long. A tap stays a tap (released at 0.18 s), and a scroll that starts on the character (12 dp in its
// first 0.1 s, past the touch slop) never opens the row. review holds the value until the maintainer has felt it on iOS: this branch is
// not merged. Robolectric, the motion JVM.
package ai.teemoon.app.motion

import ai.teemoon.app.MotionReadout
import ai.teemoon.app.ThemeRowMotion
import ai.teemoon.app.Themes
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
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
class ThemeRowHoldTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val c by lazy { RowChat(rule) }

    @Before fun asTheAppRuns() { MotionReadout.on = false }

    @Test fun theHoldIs200ms() {
        assertEquals("variant: the maintainer felt 0.26 s as long (2026-12-07; iOS)", 200, ThemeRowMotion.HOLD_MS)
    }

    /** Held 208 ms (13 frames): the row is open. At 0.26 s it was not yet. */
    @Test fun aHoldOf208msOpensTheRow() {
        c.open(Themes.TEEMOON)
        c.target().performTouchInput { down(center) }
        c.step(208)
        assertEquals("held 208 ms, the row is open", 1, c.count("themeRow"))
        c.target().performTouchInput { up() }; c.step(2_000)
    }

    /**
     * Released at 176 ms (11 frames): a tap, never the long press. A tap jumps to the latest and opens no row (the
     * maintainer's call, 2026-12-20, which undid 's tap-opens-the-row at the end).
     */
    @Test fun aTapReleasedAt176msJumpsAndOpensNoRow() {
        c.open(Themes.TEEMOON)
        ai.teemoon.app.JumpTimeline.events.clear()
        c.target().performTouchInput { down(center) }
        c.step(176)
        c.target().performTouchInput { up() }
        c.step(2_000)
        assertEquals("the tap opened the row", null, c.switcher.row)
        assertEquals(0, c.count("themeRow"))
        assertEquals("the tap took the jump", true, ai.teemoon.app.JumpTimeline.events.any { it.second == "tap" })
        assertEquals(Themes.TEEMOON.id, c.settings.appTheme)
    }

    /**
     * A scroll that starts on the character: past the touch slop inside its first 0.1 s, then held: the row never opens.
     * iOS's case moves 12 pt against its own 10 pt slop (JumpPress.slop); Android's press cancels past the system's touch
     * slop (8 dp on a Pixel; Robolectric reports 16 dp), so the move here is that slop and 2 dp more.
     */
    @Test fun aScrollStartingOnTheCharacterNeverOpensTheRow() {
        c.open(Themes.TEEMOON)
        val d = rule.density.density
        val slop = android.view.ViewConfiguration.get(rule.activity).scaledTouchSlop.toFloat()
        c.target().performTouchInput { down(center) }
        c.step(48)
        c.target().performTouchInput { moveBy(Offset(0f, -(slop + 2f * d)), 16) }
        c.step(400)
        assertEquals("a scroll starting on the character opened the row", 0, c.count("themeRow"))
        c.target().performTouchInput { up() }; c.step(600)
    }
}
