// A TAP on the jump character always jumps to the latest (the maintainer's call, 2026-12-20, both platforms): it scrolls to
// the end and the follow re-attaches there, so a streaming reply is followed again. A HOLD (ThemeRowMotion.HOLD_MS) opens the
// theme row, slide to pick, lift to choose. (2026-12-12) had a tap at the end, or anywhere the jump button would not
// show (inside one screen of the end), open the row sticky instead; that is gone from the touch path. The sticky row stays
// for TalkBack (activating the character at the end opens it): it closes on a pick (saved), on the character again, on any
// tap outside (swallowed: a clickable under it never fires) and on Back. Robolectric, both clocks stepped by hand (RowChat).
package ai.teemoon.app.motion

import ai.teemoon.app.JUMP_TO_LATEST_LABEL
import ai.teemoon.app.JumpCharacterGeometry
import ai.teemoon.app.JumpTimeline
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
    /** The sticky row, opened as TalkBack opens it (activating the character at the end): the only way it opens now. */
    private fun openSticky(settle: Long = 1_400) {
        val click = c.target().fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)
        assertNotNull("the character can be activated at the end", click)
        rule.runOnIdle { click!!.action!!() }; c.step(settle)
        assertNotNull("activating the character opened the row", open())
    }
    /** Whether the transcript can scroll further down (a lazy list's axis range says only that: max is value + 100 while it can). */
    private fun canScrollDown(): Boolean {
        val r = rule.onNodeWithTag("chat.transcript", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        return r.maxValue() > r.value()
    }
    private fun open() = c.switcher.row?.takeIf { it.phase == ThemeRowSession.Phase.OPEN }
    private fun label() = c.target().fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.single()

    /** At the end (the jump button would not show): a tap jumps and plays the reaction; it opens no row. */
    @Test fun aTapAtTheEndJumpsAndOpensNoRow() {
        for (t in listOf(Themes.POND, Themes.TEEMOON)) {
            c.open(t)
            assertEquals("${t.name}: at the end, no jump button", t.name, label())
            JumpTimeline.events.clear()
            tapCharacter()
            assertEquals("${t.name}: the tap opened the row", 0, c.count("themeRow")); assertNull(c.switcher.row)
            assertTrue("${t.name}: the tap took the jump", JumpTimeline.events.any { it.second == "tap" })
            assertEquals("${t.name}: nothing is saved", t.id, c.settings.appTheme)
        }
    }

    /**
     * Inside one screen of the end the jump button does not show (JumpToLatestState: it appears past one viewport), and
     * made a tap there open the row: the reader who scrolled back a little, mid-reply, lost the jump. A tap takes them
     * back to the end, where the follow re-attaches.
     */
    @Test fun aTapJustAboveTheEndJumpsBackToIt() {
        c.open(Themes.POND, exchanges = 14)
        val d = rule.density.density
        // a slow drag of 120 dp, held still before the lift so it does not fling: well past the 50 dp end band, under a screen
        val list = rule.onNodeWithTag("chat.transcript", useUnmergedTree = true)
        list.performTouchInput { down(center) }
        repeat(12) { list.performTouchInput { moveBy(Offset(0f, 10f * d), 16) }; c.step(16) }
        c.step(300); list.performTouchInput { up() }
        c.step(1_200)
        assertTrue("scrolled back a little", canScrollDown())
        assertEquals("inside one screen of the end the jump button is not offered", Themes.POND.name, label())
        tapCharacter(settle = 2_400)
        assertEquals("the tap opened the row", 0, c.count("themeRow")); assertNull(c.switcher.row)
        assertTrue("the tap took the transcript back to its end", !canScrollDown())
    }

    /** The sticky row stays up (seconds later), and the current theme hops with its name, as in the long-press row. */
    @Test fun theRowStaysOpenAfterTheLiftWithTheCurrentThemeHoppedAndNamed() {
        MotionReadout.on = true
        c.open(Themes.POND)
        openSticky(settle = 4_000)
        assertNotNull("4 s later the row is still up", open())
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
        openSticky()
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
        openSticky()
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
        openSticky()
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

    /** Away from the end the jump is available: a tap scrolls to the latest and opens no row; at the end a tap still jumps. */
    @Test fun aTapScrollsWhenTheJumpIsAvailable() {
        c.open(Themes.POND, exchanges = 14)
        rule.onNodeWithTag("chat.transcript", useUnmergedTree = true).performScrollToIndex(0)
        c.step(800)
        assertEquals("away from the end the jump is available", JUMP_TO_LATEST_LABEL, label())
        tapCharacter(settle = 2_400)
        assertEquals("the tap opened no row", 0, c.count("themeRow")); assertNull(c.switcher.row)
        assertEquals("the tap scrolled to the end", Themes.POND.name, label())
        tapCharacter()
        assertNull("at the end the tap opens no row either", c.switcher.row)
    }

    /** Reduce Motion: the row fades open with no hop and stays up; an outside tap closes it. */
    @Test fun reduceMotionOpensWithoutTheHopAndStaysUp() {
        val resolver = rule.activity.contentResolver
        android.provider.Settings.Global.putFloat(resolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            MotionReadout.on = true
            c.probe = true
            c.open(Themes.POND)
            openSticky(settle = 3_000)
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
        openSticky()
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

    /** System Back (2026-12-12, Android convention) closes the open row and does nothing else; with it shut, Back is the app's again. */
    @Test fun systemBackClosesTheRowAndNothingElse() {
        var backs = 0
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.addCallback(object : androidx.activity.OnBackPressedCallback(true) { override fun handleOnBackPressed() { backs++ } }) }
        c.open(Themes.POND)
        openSticky()
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }; c.step(2_200)
        assertNull("Back closed the row", c.switcher.row)
        assertEquals(0, c.count("themeRow"))
        assertEquals("Back went no further than the row", 0, backs)
        assertEquals("nothing changed", ThemeId.POND, c.settings.appTheme)
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }; c.step(200)
        assertEquals("with the row shut, Back is the app's", 1, backs)
    }
}
