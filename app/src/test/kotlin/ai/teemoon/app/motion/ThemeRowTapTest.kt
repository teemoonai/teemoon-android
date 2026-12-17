// #13 (pm picked variant A 2026-12-12, variants/121-character-tap bf7c14b, proof/13/A): a TAP on the jump character, when
// the jump to latest is not available, opens the same theme row the long press opens, in place, and it stays up after the
// lift. It closes on a pick (saved), on a tap on the character again (now in its slot) or on any tap outside the row; the
// outside tap is swallowed (D's rule, without D's scrim): a clickable under it never fires. The long press is unchanged;
// with the jump available a tap still scrolls to the latest. Reduce Motion: the row fades open and shut, no hop, still
// sticky. TalkBack: activating the character opens it, each theme is a focusable item with its name, the row is a pane
// (announced as it opens and closes). Robolectric, both clocks stepped by hand (RowChat).
package ai.teemoon.app.motion

import ai.teemoon.app.JUMP_TO_LATEST_LABEL
import ai.teemoon.app.JumpCharacterGeometry
import ai.teemoon.app.MotionReadout
import ai.teemoon.app.ThemeCopy
import ai.teemoon.app.ThemeId
import ai.teemoon.app.ThemeRowGeometry
import ai.teemoon.app.ThemeRowSession
import ai.teemoon.app.Themes
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
class ThemeRowTapTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val c by lazy { RowChat(rule) }
    private val all = Themes.all
    private val n = all.size
    private fun idx(id: ThemeId) = all.indexOfFirst { it.id == id }

    @Before fun asTheAppRuns() { MotionReadout.on = false }
    @After fun readoutOff() { MotionReadout.on = false }

    /** A tap on the character: down, 48 ms, up (well under the hold), then [settle]. */
    private fun tapCharacter(settle: Long = 1_400) {
        c.target().performTouchInput { down(center) }; c.step(48); c.target().performTouchInput { up() }; c.step(settle)
    }
    /** A tap at [p] (root px), anywhere on the screen. */
    private fun tapAt(p: Offset, settle: Long = 2_200) {
        val root = rule.onRoot(useUnmergedTree = true)
        root.performTouchInput { down(p) }; c.step(48); root.performTouchInput { up() }; c.step(settle)
    }
    /** Slot [i]'s visible part: its x on the panel, half way up what shows above the panel's top. */
    private fun slotPoint(i: Int): Offset {
        val box = c.box(c.node("themeRow.slot.${all[i].id.stored}"))
        val top = c.panel().top
        return Offset(c.slotX(i), (box.top + top) / 2f)
    }
    private fun open() = c.switcher.row?.takeIf { it.phase == ThemeRowSession.Phase.OPEN }
    private fun label() = c.target().fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.single()

    @Test fun aTapOpensTheRow() {
        for (t in listOf(Themes.POND, Themes.TEEMOON)) {
            c.open(t)
            assertEquals("${t.name}: at the end, no jump", t.name, label())
            assertEquals(0, c.count("themeRow"))
            tapCharacter()
            assertEquals("${t.name}: a tap opened the row", 1, c.count("themeRow"))
            assertNotNull("${t.name}: the row is open", open())
            for (i in 0 until n) assertEquals("${t.name}: every slot is there", 1, c.count("themeRow.slot.${all[i].id.stored}"))
            assertEquals("${t.name}: nothing is saved by opening it", t.id, c.settings.appTheme)
            assertEquals("${t.name}: no haptic on the open", 0, c.haptics.types.size)
        }
    }

    /** It stays up after the lift (seconds later), and the current theme hops with its name, as in the long-press row. */
    @Test fun theRowStaysOpenAfterTheLiftWithTheCurrentThemeHoppedAndNamed() {
        MotionReadout.on = true
        c.open(Themes.POND)
        tapCharacter(settle = 4_000)
        assertNotNull("4 s after the lift the row is still up", open())
        assertEquals(1, c.count("themeRow"))
        assertEquals("the name label shows", 1, c.count("themeRow.name"))
        val p = idx(ThemeId.POND)
        val rest = c.panel().top + c.box(c.node("themeRow.slot.${all[p].id.stored}")).height * (1f - JumpCharacterGeometry.fraction(all[p].character!!))
        val foot = c.pose(p).foot
        assertTrue("the current theme hops (foot $foot, rest $rest)", foot < rest - ThemeRowGeometry.HOP.value * rule.density.density / 2f)
        assertEquals("nothing previews", ThemeId.POND, c.drawnColours)
    }

    @Test fun aPickClosesTheRowAndAppliesTheTheme() {
        c.open(Themes.TEEMOON)
        tapCharacter()
        val k = idx(ThemeId.POND)
        tapAt(slotPoint(k))
        assertNull("the pick closed the row", c.switcher.row)
        assertEquals(0, c.count("themeRow"))
        assertEquals("the pick is saved", ThemeId.POND, c.settings.appTheme)
        assertEquals("and drawn", ThemeId.POND, c.drawnColours)
        assertNull(c.switcher.preview)
    }

    /** The character is in its slot while the row is up: a tap on it closes the row and changes nothing. */
    @Test fun aTapOnTheCharacterAgainCloses() {
        c.open(Themes.POND)
        tapCharacter()
        assertNotNull(open())
        tapAt(slotPoint(idx(ThemeId.POND)))
        assertNull("the tap on the character closed it", c.switcher.row)
        assertEquals(0, c.count("themeRow"))
        assertEquals(ThemeId.POND, c.settings.appTheme)
        assertEquals(ThemeId.POND, c.drawnColours)
    }

    /** The outside tap only closes the row: a clickable under it never fires; with the row shut, the same tap reaches it. */
    @Test fun anOutsideTapClosesTheRowAndIsSwallowed() {
        c.probe = true
        c.open(Themes.POND)
        tapCharacter()
        assertNotNull(open())
        val probe = c.box(c.node("probe")).center
        tapAt(probe)
        assertEquals("the outside tap reached the clickable under it", 0, c.probeClicks)
        assertNull("the outside tap closed the row", c.switcher.row)
        assertEquals(0, c.count("themeRow"))
        assertEquals("nothing changed", ThemeId.POND, c.settings.appTheme)
        tapAt(probe)
        assertEquals("with the row shut the tap reaches it", 1, c.probeClicks)
    }

    /** The long press is as it was: press, slide, lift picks; a press and lift on the start closes (never sticky). */
    @Test fun theLongPressIsUnchanged() {
        c.open(Themes.TEEMOON)
        c.press(); c.slide(idx(ThemeId.MOCHI)); c.release()
        assertEquals(ThemeId.MOCHI, c.settings.appTheme)
        assertNull(c.switcher.row); assertEquals(0, c.count("themeRow"))
        c.press(); c.release()
        assertNull("a long press lifted on the start does not stay up", c.switcher.row)
        assertEquals(0, c.count("themeRow"))
        assertEquals(ThemeId.MOCHI, c.settings.appTheme)
    }

    /** Away from the end the jump is available: a tap scrolls to the latest and opens no row; at the end a tap opens it. */
    @Test fun aTapScrollsWhenTheJumpIsAvailable() {
        c.open(Themes.POND, exchanges = 14)
        rule.onNodeWithTag("chat.transcript", useUnmergedTree = true).performScrollToIndex(0)
        c.step(800)
        assertEquals("away from the end the jump is available", JUMP_TO_LATEST_LABEL, label())
        tapCharacter(settle = 2_400)
        assertEquals("the tap opened no row", 0, c.count("themeRow")); assertNull(c.switcher.row)
        assertEquals("the tap scrolled to the end", Themes.POND.name, label())
        tapCharacter()
        assertNotNull("at the end the tap opens the row", open())
    }

    /** Reduce Motion: the row fades open with no hop and stays up; an outside tap closes it. */
    @Test fun reduceMotionOpensWithoutTheHopAndStaysUp() {
        val resolver = rule.activity.contentResolver
        android.provider.Settings.Global.putFloat(resolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            MotionReadout.on = true
            c.probe = true
            c.open(Themes.POND)
            tapCharacter(settle = 3_000)
            assertNotNull("still sticky under Reduce Motion", open())
            val p = idx(ThemeId.POND)
            val box = c.box(c.node("themeRow.slot.${all[p].id.stored}"))
            val rest = c.panel().top + box.height * (1f - JumpCharacterGeometry.fraction(all[p].character!!))
            assertEquals("no hop: the current theme at its seat", rest, c.pose(p).foot, 1.5f)
            assertEquals("the name still shows", 1, c.count("themeRow.name"))
            tapAt(c.box(c.node("probe")).center)
            assertNull(c.switcher.row); assertEquals(0, c.probeClicks)
        } finally { android.provider.Settings.Global.putFloat(resolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }
    }

    /** TalkBack: activating the character opens the row (a pane, announced); each theme is an item with its name; activating one picks it. */
    @Test fun talkBackOpensTheRowAndPicksATheme() {
        c.open(Themes.TEEMOON)
        val click = c.target().fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)
        assertNotNull("the character can be activated at the end", click)
        rule.runOnIdle { click!!.action!!() }; c.step(1_400)
        assertNotNull("activating the character opened the row", open())
        assertEquals("the row is a pane: TalkBack announces it opening and closing", ThemeCopy.THEME,
            c.node("themeRow").config.getOrNull(SemanticsProperties.PaneTitle))
        for (t in all) {
            val node = c.node("themeRow.slot.${t.id.stored}")
            assertEquals("${t.name}: named", listOf(ThemeCopy.a11y(t.name)), node.config.getOrNull(SemanticsProperties.ContentDescription))
            assertNotNull("${t.name}: can be activated", node.config.getOrNull(SemanticsActions.OnClick))
        }
        assertEquals("the current theme is the selected one", true,
            c.node("themeRow.slot.${ThemeId.TEEMOON.stored}").config.getOrNull(SemanticsProperties.Selected))
        val pick = c.node("themeRow.slot.${ThemeId.SHIBA.stored}").config[SemanticsActions.OnClick]
        rule.runOnIdle { pick.action!!() }; c.step(2_200)
        assertEquals(ThemeId.SHIBA, c.settings.appTheme)
        assertNull(c.switcher.row); assertEquals(0, c.count("themeRow"))
    }

    /** System Back (pm 2026-12-12, Android convention) closes the open row and does nothing else; with it shut, Back is the app's again. */
    @Test fun systemBackClosesTheRowAndNothingElse() {
        var backs = 0
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.addCallback(object : androidx.activity.OnBackPressedCallback(true) { override fun handleOnBackPressed() { backs++ } }) }
        c.open(Themes.POND)
        tapCharacter()
        assertNotNull(open())
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }; c.step(2_200)
        assertNull("Back closed the row", c.switcher.row)
        assertEquals(0, c.count("themeRow"))
        assertEquals("Back went no further than the row", 0, backs)
        assertEquals("nothing changed", ThemeId.POND, c.settings.appTheme)
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }; c.step(200)
        assertEquals("with the row shut, Back is the app's", 1, backs)
    }
}
