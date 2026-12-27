// The theme row (ThemeRow.kt; the maintainer's pick, the row picker v3, 2026-12-03) on the real chat screen under the root's
// ThemeRowHost (MainActivity's order). Ported from the wheel's checks (ThemeWheelTest, retired with the wheel): a long press
// on the character opens it, from an animal and from the moon; sliding along it re-themes live with one tick per slot; the
// lift keeps the pick and persists it with a pop; a lift on the start changes nothing; the smoke tour's gesture saves from
// every theme; Reduce Motion fades only; TalkBack's next / previous still switch. New with the row: the pop-up is a wave
// out from the finger with an overshoot; the hovered slot hops and grows and its neighbours lean; the lift double-hops the
// pick and hops it home; holding the row open (and sliding) recomposes no chat per frame. ThemeRowFitTest holds the row's
// layout on the screen at 360/412dp, font 1.0/2.0, keyboard down and up. Robolectric, both clocks stepped by hand.
@file:OptIn(androidx.compose.runtime.InternalComposeTracingApi::class)

package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.InMemoryPrefs
import ai.teemoon.app.JumpCharacterGeometry
import ai.teemoon.app.LocalTheme
import ai.teemoon.app.LocalThemeSwitcher
import ai.teemoon.app.MotionReadout
import ai.teemoon.app.RowPose
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.ThemeId
import ai.teemoon.app.ThemeRowGeometry
import ai.teemoon.app.ThemeRowHost
import ai.teemoon.app.ThemeRowMotion
import ai.teemoon.app.ThemeRowSession
import ai.teemoon.app.ThemeRowSlotPose
import ai.teemoon.app.ThemeSpec
import ai.teemoon.app.ThemeSwitchCopy
import ai.teemoon.app.ThemeSwitcher
import ai.teemoon.app.Themes
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.MessageEntity
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Every haptic asked for, in order. */
class CountingHaptics : HapticFeedback {
    val types = mutableListOf<HapticFeedbackType>()
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { types += hapticFeedbackType }
    fun count(t: HapticFeedbackType) = types.count { it == t }
}

/** Every composable body that started, by the compiler's name for it (ChatTypingRecomposeTest's tracer). */
class CompositionCounts : CompositionTracer {
    @Volatile var on = false
    val runs = java.util.concurrent.ConcurrentHashMap<String, Int>()
    override fun isTraceInProgress() = on
    override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) { if (on) runs.merge(info, 1, Int::plus) }
    override fun traceEventEnd() {}
    fun of(name: String) = runs.entries.filter { it.key.startsWith("$name (") }.sumOf { it.value }
    fun top(n: Int) = runs.entries.sortedByDescending { it.value }.take(n).joinToString("\n") { "  ${it.value}  ${it.key}" }
    object Off : CompositionTracer {
        override fun isTraceInProgress() = false
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {}
        override fun traceEventEnd() {}
    }
}

/** The chat as the root draws it, under the row's host (MainActivity's order): shared by ThemeRowTest, the fit, the sweep and the idle check. */
class RowChat(private val rule: androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, ComponentActivity>) {
    lateinit var prefs: InMemoryPrefs
    lateinit var settings: AppSettings
    lateinit var switcher: ThemeSwitcher
    var drawn: ThemeSpec? = null
    /**
     * The theme whose colours the app draws: during the row's slide the hovered one's over the saved theme's fonts and
     * shape (ThemeSpec.previewing, iOS), else the saved one's.
     */
    val drawnColours: ThemeId? get() = drawn?.let { d -> Themes.all.firstOrNull { it.dark == d.dark && it.light == d.light }?.id }
    val haptics = CountingHaptics()
    private var round by mutableStateOf(0)
    private var dark by mutableStateOf(true)
    private var scale by mutableStateOf(1f)
    private var vm: ChatViewModel? = null
    private var started = false
    /** A plain clickable over the transcript (tag "probe"), set before [open]: what an outside tap must never reach while the row is up (ThemeRowTapTest). */
    var probe = false
    var probeClicks = 0

    fun open(theme: ThemeSpec, dark: Boolean = true, scale: Float = 1f, empty: Boolean = false, wait: Long = 2_500, exchanges: Int = 3) {
        prefs = InMemoryPrefs()
        settings = AppSettings(prefs).apply { appTheme = theme.id }
        switcher = ThemeSwitcher(saved = { settings.appTheme }, save = { settings.appTheme = it })
        val model = ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT })
        val now = 1_756_900_000_000L
        if (!empty) model.restore((0 until exchanges).flatMap { i -> listOf(MessageEntity("u$i", "t1", "user", "question ${i + 1}", now + i * 2_000),
            MessageEntity("a$i", "t1", "assistant", "A trusted execution environment keeps the model's work sealed inside the processor.", now + i * 2_000 + 1_000)) })
        else model.restore(emptyList())
        vm = model
        this.dark = dark; this.scale = scale
        haptics.types.clear()
        if (!started) {
            started = true
            rule.mainClock.autoAdvance = false
            rule.runOnUiThread { androidx.core.view.WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
            rule.setContent { androidx.compose.runtime.key(round) { val sw = switcher; val m = vm!!
                TeemoonTheme(theme = sw.shownSpec, materialFrom = sw.savedSpec, dark = this.dark) {
                    drawn = LocalTheme.current
                    CompositionLocalProvider(LocalThemeSwitcher provides sw, LocalHapticFeedback provides haptics,
                        LocalDensity provides Density(LocalDensity.current.density, this.scale)) {
                        ThemeRowHost {
                            ChatScreen(focusOnEmpty = false, vm = m, title = "a short chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                                whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() },
                                hapticsEnabled = true)
                            if (probe) androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.padding(start = 16.dp, top = 240.dp).size(96.dp)
                                .testTag("probe").clickable { probeClicks++ })
                        }
                    }
                }
            } }
        } else rule.runOnIdle { round++ }
        step(wait)
    }

    fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }
    fun count(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size
    fun target() = rule.onNodeWithTag("chat.jumpCharacter", useUnmergedTree = true)
    fun node(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
    /** A node's laid-out box in the root (positionInRoot and size: never clipped by a parent). */
    fun box(n: SemanticsNode) = Rect(n.positionInRoot, n.size.toSize())
    fun panel() = node("chat.panel").boundsInRoot
    private var pressRoot = Offset.Zero
    private fun local(root: Offset) = root - target().fetchSemanticsNode().positionInRoot
    /** Long-press the character, held past the hold: the row opens. */
    fun press(settle: Long = 1_400) { pressRoot = target().fetchSemanticsNode().boundsInRoot.center; target().performTouchInput { down(center) }; step(settle) }
    /** Slide to slot [i]'s centre (the panel's, root px), at the press's height. */
    fun slide(i: Int, settle: Long = 200) {
        val p = panel()
        val to = local(Offset(ThemeRowGeometry.slotCentre(i, p.left, p.width, Themes.all.size), pressRoot.y))
        target().performTouchInput { moveTo(to) }; step(settle)
    }
    fun release(settle: Long = 2_200) { target().performTouchInput { up() }; step(settle) }
    /** Move the held finger to [root] (root px), anywhere on the screen. */
    fun moveTo(root: Offset, settle: Long = 200) { val to = local(root); target().performTouchInput { moveTo(to) }; step(settle) }
    /** Slot [i]'s centre x on the panel (root px). */
    fun slotX(i: Int) = panel().let { ThemeRowGeometry.slotCentre(i, it.left, it.width, Themes.all.size) }
    /** Move the held finger [dxDp] from where it pressed (a jitter, a drift), at the press's height. */
    fun nudge(dxDp: Float, settle: Long = 200) {
        val to = local(pressRoot + Offset(dxDp * rule.density.density, 0f))
        target().performTouchInput { moveTo(to) }; step(settle)
    }
    fun pose(i: Int) = node("themeRow.slot.${Themes.all[i].id.stored}").config[ThemeRowSlotPose]
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xhdpi", application = android.app.Application::class)
class ThemeRowTest {
    // this class reads the per-frame poses from semantics: the readout on (the app never sets it)
    @Before fun readoutOn() { MotionReadout.on = true }
    @After fun readoutOff() { MotionReadout.on = false; Composer.setTracer(CompositionCounts.Off) }

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val c by lazy { RowChat(rule) }
    private val all = Themes.all
    private val n = all.size
    private fun idx(id: ThemeId) = all.indexOfFirst { it.id == id }
    private fun slots() = all.map { c.box(c.node("themeRow.slot.${it.id.stored}")) }

    @Test fun aLongPressOpensTheRowFromAnAnimalAndTheMoon() {
        for (t in listOf(Themes.MOCHI, Themes.TEEMOON)) {
            c.open(t)
            assertEquals(0, c.count("themeRow"))
            c.press()
            assertEquals(t.name, 1, c.count("themeRow"))
            val b = slots()
            assertEquals(t.name, n, b.size)
            for (i in 1 until n) assertTrue("${t.name}: slot $i is right of slot ${i - 1}", b[i].center.x > b[i - 1].center.x)
            assertEquals("${t.name}: the name shows", 1, c.count("themeRow.name"))
            // a tick only on a slot change (iOS, 2026-12-03): none as the row opens
            assertEquals("${t.name}: no haptic on the open", emptyList<HapticFeedbackType>(), c.haptics.types)
            c.release()
            assertEquals("${t.name}: nothing is left open", 0, c.count("themeRow"))
            assertNull(c.switcher.row)
            assertEquals("${t.name}: a press and lift without a slide changes nothing", t.id, c.settings.appTheme)
        }
    }

    /**
     * 2026-12-06 (the maintainer: "if i long press i have to also shift up to see the selections bounce"): once the row is open,
     * the held finger picks by x alone at any height from the row down to the screen's bottom — over the composer's field,
     * under it — and the lift keeps the slot under that x. From an animal and from the moon.
     */
    @Test fun theHeldFingerPicksByXOverTheComposerAndDownToTheScreensBottom() {
        val bottom by lazy { rule.onNode(androidx.compose.ui.test.isRoot()).fetchSemanticsNode().size.height.toFloat() }
        for (t in listOf(Themes.MOCHI, Themes.TEEMOON)) {
            val start = idx(t.id)
            for ((k, y) in listOf((start + 3) % n to { c.panel().top + 6 * rule.density.density }, (start + 5) % n to { c.panel().center.y },
                (start + 2) % n to { bottom - 2f })) {
                c.open(t)
                c.press()
                val pressX = c.target().fetchSemanticsNode().boundsInRoot.center.x
                c.moveTo(Offset(pressX, y()))   // straight down: still the start
                assertEquals("${t.name}: down to y ${y()}, no slot change yet", t.id, c.drawnColours)
                c.moveTo(Offset(c.slotX(k), y()))
                assertEquals("${t.name}: slid along y ${y()} to slot $k, it previews", all[k].id, c.drawnColours)
                c.release()
                assertEquals("${t.name}: the lift at y ${y()} keeps slot $k", all[k].id, c.settings.appTheme)
                assertEquals(0, c.count("themeRow"))
            }
        }
    }

    /** More than 60dp above the row's top is away: the start shows again, the lift there keeps nothing; a tap afterwards is a tap (it jumps and opens no row: the maintainer's call, 2026-12-20). */
    @Test fun farAboveTheRowCancelsAndATapAfterStillTaps() {
        c.open(Themes.POND)
        val start = idx(ThemeId.POND); val k = (start + 3) % n
        c.press()
        c.moveTo(Offset(c.slotX(k), c.panel().center.y))
        assertEquals(all[k].id, c.drawnColours)
        val d = rule.density.density
        val top = ThemeRowGeometry.rowTop(c.panel().top, ThemeRowGeometry.size(c.switcher.anchor.home.width, c.panel().width, n))
        c.moveTo(Offset(c.slotX(k), top - 59 * d))
        assertEquals("59dp above the row's top still follows", all[k].id, c.drawnColours)
        c.moveTo(Offset(c.slotX(k), top - 61 * d))
        assertEquals("61dp above the row's top cancels: the start shows again", ThemeId.POND, c.drawnColours)
        // back from away, x leads again (iOS awayShowsTheStartAndTheLiftKeepsTheTheme); away again, the lift keeps nothing
        val j = (start + 1) % n
        c.moveTo(Offset(c.slotX(j), c.panel().center.y))
        assertEquals("back from away, x leads again", all[j].id, c.drawnColours)
        c.moveTo(Offset(c.slotX(j), top - 61 * d))
        assertEquals(ThemeId.POND, c.drawnColours)
        c.release()
        assertEquals("the lift while away keeps nothing", ThemeId.POND, c.settings.appTheme)
        assertEquals(0, c.count("themeRow")); assertNull(c.switcher.row)
        // a tap after a cancelled long press is a tap: the jump, no row (ThemeRowTapTest)
        ai.teemoon.app.JumpTimeline.events.clear()
        c.target().performTouchInput { down(center) }; c.step(ThemeRowMotion.HOLD_MS - 100L); c.target().performTouchInput { up() }; c.step(600)
        assertEquals("a tap after it opens no row", 0, c.count("themeRow")); assertNull(c.switcher.row)
        assertTrue("it jumps, as a tap", ai.teemoon.app.JumpTimeline.events.any { it.second == "tap" })
    }

    /** At the end (no jump button) a tap still jumps; it opens no row and saves nothing (the maintainer's call, 2026-12-20; opened the row here). */
    @Test fun aTapAtTheEndJumpsAndSavesNothing() {
        c.open(Themes.POND)
        ai.teemoon.app.JumpTimeline.events.clear()
        c.target().performTouchInput { down(center) }; c.step(ThemeRowMotion.HOLD_MS - 100L); c.target().performTouchInput { up() }; c.step(600)
        assertEquals(0, c.count("themeRow")); assertNull(c.switcher.row)
        assertTrue("the tap took the jump", ai.teemoon.app.JumpTimeline.events.any { it.second == "tap" })
        assertEquals(ThemeId.POND, c.settings.appTheme)
    }

    @Test fun slidingAlongTheRowReThemesLiveWithATickPerSlot() {
        c.open(Themes.TEEMOON)
        c.press()
        var ticks = 0
        for (i in 1 until n) {
            c.slide(i); ticks++
            assertEquals("slot $i: the chat re-themes live", all[i].id, c.drawnColours)
            assertEquals("slot $i: a preview is not saved", ThemeId.TEEMOON, c.settings.appTheme)
        }
        c.slide(n - 1)
        assertEquals("one tick per slot change, none for the same slot", ticks, c.haptics.count(ai.teemoon.app.RowTicks.TICK))
        c.slide(0); c.release()
        assertEquals(ThemeId.TEEMOON, c.settings.appTheme)
    }

    @Test fun theLiftKeepsThePickAndPersistsItWithAPop() {
        c.open(Themes.TEEMOON)
        c.press(); c.slide(idx(ThemeId.MOCHI)); c.release()
        assertEquals(ThemeId.MOCHI, c.settings.appTheme)
        assertEquals("it reads back from the store", ThemeId.MOCHI, AppSettings(c.prefs).appTheme)
        assertEquals(ThemeId.MOCHI, c.drawnColours)
        assertNull(c.switcher.preview)
        // a tick only on a slot change (iOS, 2026-12-03): the one slot's, and none on the open or the lift
        assertEquals("only the slot change's tick", listOf(ai.teemoon.app.RowTicks.TICK), c.haptics.types)
        assertEquals(0, c.count("themeRow"))
    }

    @Test fun liftingOnTheStartChangesNothing() {
        c.open(Themes.POND)
        c.press(); c.slide(idx(ThemeId.MOCHI))
        assertEquals(ThemeId.MOCHI, c.drawnColours)
        c.slide(idx(ThemeId.POND))
        assertEquals("back on the start, the start shows again", ThemeId.POND, c.drawnColours)
        // the whole close still plays (iOS close(at:) for a nil release): the start double-hops in place
        val p = idx(ThemeId.POND)
        val rest = c.panel().top + c.box(c.node("themeRow.slot.${all[p].id.stored}")).height * (1f - JumpCharacterGeometry.fraction(all[p].character!!))
        c.target().performTouchInput { up() }
        // in its slot (not yet on its way home): its foot goes 20dp and more over its seat
        val slot = c.slotX(p) - c.box(c.node("themeRow")).left   // the row's own px
        var top = Float.MAX_VALUE; var t = 0L
        while (t < 700) { c.step(16); t += 16; if (c.count("themeRow") > 0) c.pose(p).let { if (abs(it.cx - slot) < 2f * rule.density.density) top = minOf(top, it.foot) } }
        assertTrue("the start hopped in place on a lift that kept nothing (top $top, rest $rest)", top < rest - 20 * rule.density.density)
        c.step(2_000)
        assertEquals(ThemeId.POND, c.settings.appTheme); assertNull(c.switcher.preview); assertEquals(ThemeId.POND, c.drawnColours)
        assertEquals("no pop for a cancel", 0, c.haptics.count(HapticFeedbackType.Confirm))
        assertEquals(0, c.count("themeRow"))
    }

    /**
     * The smoke tour's gesture (SmokeTourTest 5d), from every theme in both modes, as the app runs (no readout): the press at
     * the target's centre, held past the hold, a slide to the slot three ahead (its centre on the panel), the lift. It saves
     * that slot.
     */
    @Test fun theSmokeToursGestureSavesFromEveryTheme() {
        MotionReadout.on = false
        val misses = ArrayList<String>()
        for (dark in listOf(true, false)) for (start in all.indices) {
            val pick = (start + 3) % n
            c.open(all[start], dark)
            c.press(); c.slide(pick, settle = 250); c.release()
            if (c.settings.appTheme != all[pick].id) misses += "${all[start].name} ${if (dark) "dark" else "light"} -> ${all[pick].name}: saved ${c.settings.appTheme}"
            if (c.switcher.row != null) misses += "${all[start].name} ${if (dark) "dark" else "light"}: the row was left open"
        }
        assertTrue(misses.joinToString("\n"), misses.isEmpty())
    }

    /**
     * The smoke tour's gesture in every state the tour takes it in (c012cb6a failed on the Pixel, axolotl light -> mochi:
     * the slide was cancelled): an empty chat and a chat, text at 1.0 and 2.0, both modes. The press's own height is never
     * "above the row": the row's top is measured from the character's size in the chat, not its clipped box.
     */
    @Test fun theSmokeToursGestureSavesInEveryChatStateAndTextSize() {
        MotionReadout.on = false
        val misses = ArrayList<String>()
        for (empty in listOf(true, false)) for (scale in listOf(1f, 2f)) for (dark in listOf(false, true)) for (start in all.indices) {
            val pick = (start + 3) % n
            c.open(all[start], dark, scale = scale, empty = empty)
            val t = c.target().fetchSemanticsNode().boundsInRoot
            c.press(); c.slide(pick, settle = 250); c.release()
            if (c.settings.appTheme != all[pick].id) misses += "${all[start].name} ${if (dark) "dark" else "light"} empty=$empty x$scale -> ${all[pick].name}: saved ${c.settings.appTheme} (target $t, home ${c.switcher.anchor.home}, panel ${c.switcher.anchor.panel})"
            if (c.switcher.row != null) misses += "${all[start].name}: the row was left open"
        }
        assertTrue(misses.joinToString("\n"), misses.isEmpty())
    }

    /**
     * The slop is 10dp (iOS JumpPress.slop, 2026-12-03): a finger held still, jittering under 10dp, lifts on the start and
     * never changes the theme, wherever the start's slot is from the finger; past 10dp the row follows the finger.
     */
    @Test fun aStillLiftWithinTheSlopNeverChangesTheTheme() {
        assertEquals(10f, ThemeRowGeometry.SLOP.value, 0f)
        for (t in listOf(Themes.TEEMOON, Themes.SHIBA)) {   // the start far from the finger (slot 0), and under it (the last)
            c.open(t)
            c.press(); c.nudge(-9.5f); c.nudge(9.5f); c.nudge(-9.5f)
            assertEquals("${t.name}: a jitter under the slop previewed another theme", t.id, c.drawnColours)
            c.release()
            assertEquals("${t.name}: a still lift changed the theme", t.id, c.settings.appTheme)
            assertEquals("${t.name}: a still lift ticked", 0, c.haptics.count(ai.teemoon.app.RowTicks.TICK))
        }
        c.open(Themes.TEEMOON)
        c.press(); c.nudge(-30f)
        assertTrue("past the slop the row follows the finger", c.switcher.row?.hover != 0)
        c.slide(0); c.release()
    }

    /**
     * The seated character becomes the start's slot (iOS: its size goes from the seat's to the row's): the row
     * draws it from the seat at its size there, scaled down to the slot's size, and back home at the seat's size as the row
     * closes. (The seat's own drawing stands aside meanwhile, as on iOS: the row draws that one character.)
     */
    @Test fun theSeatedCharacterScalesToItsSlotAndBack() {
        for (t in listOf(Themes.TEEMOON, Themes.MOCHI)) {
            c.open(t)
            val home = c.box(rule.onAllNodesWithTag(if (t.characterIsMascot) "theme.mascot" else "chat.jumpCharacter.art", useUnmergedTree = true).fetchSemanticsNodes().single())
            val start = idx(t.id)
            c.target().performTouchInput { down(center) }
            var first: RowPose? = null; var w = 0L
            while (first == null && w < 1_000) { c.step(16); w += 16; if (c.count("themeRow") > 0) first = c.pose(start) }
            val slot = c.box(c.node("themeRow.slot.${t.id.stored}")).width
            assertEquals("${t.name}: the row starts the character at its seat's size", home.width, slot * first!!.k, 2f)
            c.step(1_200)
            assertEquals("${t.name}: in the row it is the slot's size", 1f, c.pose(start).k, 0.01f)
            c.target().performTouchInput { up() }
            var last: RowPose? = null; w = 0
            while (w < 2_000 && c.count("themeRow") > 0) { last = c.pose(start); c.step(16); w += 16 }
            assertEquals("${t.name}: it goes home at its seat's size", home.width, slot * last!!.k, 2f)
            assertEquals(0, c.count("themeRow"))
        }
    }

    /**
     * Hovering a theme with another font re-wraps nothing (iOS: the slide previews colours only, over the saved
     * theme's fonts): the last line keeps the saved theme's distance to the composer while the finger slides. The lift on
     * a theme with another font changes the fonts once and keeps the end where it is (2026-12-03, as iOS): the text
     * reflows above it, at the distance that theme's chat rests at, at its end (its character's visible height + 12dp,
     * EndInsetTest). teemoon (the system face) and mochi (M PLUS Rounded).
     */
    @Test fun aFontChangeKeepsTheEndWhereItIs() {
        MotionReadout.on = false
        fun gap(): Float {
            val last = rule.onAllNodesWithTag("chat.turn.reply", useUnmergedTree = true).fetchSemanticsNodes().maxOf { c.box(it).bottom }
            return (c.panel().top - last) / rule.density.density
        }
        val atRest = listOf(ThemeId.MOCHI, ThemeId.TEEMOON).associateWith { c.open(Themes.of(it), exchanges = 12); gap() }
        c.open(Themes.TEEMOON, exchanges = 12)
        c.press()
        val seen = ArrayList<String>()
        for (to in listOf(ThemeId.MOCHI, ThemeId.TEEMOON, ThemeId.MOCHI)) {
            c.slide(idx(to), settle = 600)
            assertEquals("hovering $to previews its colours", to, c.drawnColours)
            seen += "$to ${"%.1f".format(gap())}"
            assertEquals("hovering $to: the fonts are still teemoon's; the last line's distance to the composer (dp; at rest $atRest; hovered $seen)",
                atRest.getValue(ThemeId.TEEMOON), gap(), 1f)
        }
        c.release()
        assertEquals(ThemeId.MOCHI, c.settings.appTheme)
        assertEquals("the lift on mochi: its fonts, the end where mochi's chat rests", atRest.getValue(ThemeId.MOCHI), gap(), 1f)
    }

    /** The pick's sparkles are the mock's glyphs as text (iOS: ✦ ♥ ✦ ✧ ♥), in the pick's accent for the mode shown. */
    @Test fun theSparklesAreGlyphsInThePicksAccent() {
        assertEquals(listOf("✦", "♥", "✦", "✧", "♥"), ThemeRowMotion.SPARKLES)
        for (t in all) {
            assertEquals(t.name, t.dark.accentText, ThemeRowGeometry.sparkleColor(t, dark = true))
            assertEquals(t.name, t.light.accentText, ThemeRowGeometry.sparkleColor(t, dark = false))
        }
    }

    /** A lift while the row is still popping up (before its wave settles) closes it, and changes nothing. */
    @Test fun aLiftDuringThePopUpClosesTheRow() {
        for (t in listOf(Themes.TEEMOON, Themes.MOCHI)) {
            c.open(t)
            c.target().performTouchInput { down(center) }; c.step(ThemeRowMotion.HOLD_MS + 400L)
            assertEquals("${t.name}: the row is up", 1, c.count("themeRow"))
            // the close starts at the lift, never after the wave (iOS release: `if !closing { close(at: t) }`): the
            // farthest slot has dropped and gone by its delay + 90 + 260 ms
            c.target().performTouchInput { up() }; c.step(6 * ThemeRowMotion.DUCK_STAGGER_MS + ThemeRowMotion.DUCK_DELAY_MS + ThemeRowMotion.DUCK_MS + 48L)
            val far = if (idx(t.id) < n / 2) n - 1 else 0
            assertEquals("${t.name}: slot $far still shows after its drop", 0f, c.pose(far).alpha, 0f)
            c.step(1_600)
            assertEquals("${t.name}: the row is still open after its close", 0, c.count("themeRow"))
            assertNull(c.switcher.row)
            assertEquals(t.id, c.settings.appTheme)
        }
    }

    /** The pop-up: a wave out from the finger (45 ms a slot), each rising past its seat and settling back on it. */
    @Test fun thePopUpIsAWaveFromTheFingerWithAnOvershoot() {
        c.open(Themes.TEEMOON)   // teemoon is slot 0: the wave runs left to right
        val panelTop = c.panel().top
        c.target().performTouchInput { down(center) }
        val rose = LongArray(n) { -1L }; val highest = FloatArray(n) { Float.MAX_VALUE }
        var t = 0L
        while (t < 1_600) {
            c.step(16); t += 16
            if (c.count("themeRow") == 0) continue
            for (i in 1 until n) { val p = c.pose(i); highest[i] = minOf(highest[i], p.foot)
                if (rose[i] < 0 && p.foot - c.box(c.node("themeRow.slot.${all[i].id.stored}")).height < panelTop) rose[i] = t }
        }
        val rest = (1 until n).map { c.pose(it) }
        for (i in 2 until n) assertTrue("slot $i rose at ${rose[i]} ms, slot ${i - 1} at ${rose[i - 1]} ms", rose[i] >= rose[i - 1] && rose[i] > 0)
        assertTrue("the wave spreads: ${rose.toList()}", rose[n - 1] - rose[1] >= ThemeRowMotion.POP_STAGGER_MS * (n - 3))
        for (i in 1 until n) if (ThemeRowGeometry.lean(i, 0) == 0f) assertTrue("slot $i overshoots its seat (highest ${highest[i]}, rest ${rest[i - 1].foot})", highest[i] < rest[i - 1].foot - 1f)
        c.target().performTouchInput { up() }; c.step(1_800)
    }

    /** The slot under the finger hops and grows; the next ones lean in ±10°, the ones after ±4°. */
    @Test fun theHoveredSlotHopsAndItsNeighboursLeanIn() {
        c.open(Themes.TEEMOON)
        c.press(); c.slide(3, settle = 700)
        val d = rule.density.density
        val hovered = c.pose(3); val rest = c.pose(0)
        assertEquals("it grows", ThemeRowGeometry.HOVER_SCALE, hovered.sx, 0.02f)
        val box3 = c.box(c.node("themeRow.slot.${all[3].id.stored}"))
        val restFoot3 = c.panel().top + box3.height * (1f - JumpCharacterGeometry.fraction(all[3].character!!))
        assertEquals("it hops 16dp (its laid-out foot, in the root)", restFoot3 - ThemeRowGeometry.HOP.value * d, box3.bottom, 1.5f)
        assertEquals(10f, c.pose(2).rot, 0.5f); assertEquals(-10f, c.pose(4).rot, 0.5f)
        assertEquals(4f, c.pose(1).rot, 0.5f); assertEquals(-4f, c.pose(5).rot, 0.5f)
        assertEquals(0f, rest.rot, 0.5f)
        c.slide(0); c.release()
    }

    /** The lift: the others duck behind the panel, the pick hops twice where it is and then hops home to the seat. */
    @Test fun theLiftDoubleHopsThePickAndHopsItHome() {
        c.open(Themes.TEEMOON)
        c.press(); c.slide(3, settle = 700)
        val depth = c.box(c.node("themeRow.slot.${all[3].id.stored}")).height * (1f - JumpCharacterGeometry.fraction(all[3].character!!))
        c.target().performTouchInput { up() }
        // the seat from the panel as it is each frame: the lift changes the fonts (iOS), so the panel may move
        val feet = ArrayList<Pair<Float, Float>>(); var t = 0L
        while (t < 2_000 && c.count("themeRow") > 0) { c.step(16); t += 16; if (c.count("themeRow") > 0) feet += c.pose(3).foot to c.panel().top + depth }
        // the hops: the foot goes up, back to the seat, up again
        // (a landing is down within 4dp: the hops are timed as iOS's (ThemeRowRelease), and a 16 ms frame can fall up to
        // 3.5dp either side of the instant the foot touches the seat)
        var hops = 0; var up = false
        for ((f, restFoot) in feet) { if (!up && f < restFoot - 8f * rule.density.density) { hops++; up = true } else if (up && f > restFoot - 4f * rule.density.density) up = false }
        assertTrue("it hopped $hops times before home", hops >= 3)   // two in place, one along the edge
        assertEquals(0, c.count("themeRow"))
        assertEquals(all[3].id, c.settings.appTheme)
    }

    /** Reduce Motion: the row fades in and out, and nothing hops, grows, leans, pops or bobs. */
    @Test fun reduceMotionIsFadesOnly() {
        val resolver = rule.activity.contentResolver
        android.provider.Settings.Global.putFloat(resolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            c.open(Themes.TEEMOON)
            // through press(), so the slide below keeps the press's height (a raw down left it at y 0, the screen's top:
            // since 2026-12-06 more than 60dp above the row cancels it)
            c.press(settle = 0)
            var seen = 0
            fun still(why: String) { if (c.count("themeRow") == 0) return
                for (i in 0 until n) { val p = c.pose(i); if (p.alpha <= 0f) continue; seen++
                    val box = c.box(c.node("themeRow.slot.${all[i].id.stored}"))
                    val rest = c.panel().top + box.height * (1f - JumpCharacterGeometry.fraction(all[i].character!!))
                    assertEquals("$why: slot $i at its seat (its laid-out foot, in the root)", rest, box.bottom, 1.5f)
                    assertEquals("$why: slot $i", RowPose(p.cx, p.foot, alpha = p.alpha), p.copy(k = 1f)) } }
            repeat(60) { c.step(16); still("opening") }
            c.slide(idx(ThemeId.MOCHI), settle = 16); repeat(20) { c.step(16); still("sliding") }
            assertEquals(ThemeId.MOCHI, c.drawnColours)
            assertTrue("the row showed", seen > 0)
            c.release()
            assertEquals(ThemeId.MOCHI, c.settings.appTheme)
            assertEquals(0, c.count("themeRow"))
        } finally { android.provider.Settings.Global.putFloat(resolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }
    }

    /** TalkBack's path is unchanged: the character's next / previous theme actions apply and save the neighbour, with the row's host. */
    @Test fun talkBacksNextAndPreviousStillSwitch() {
        MotionReadout.on = false
        c.open(Themes.TEEMOON)
        fun act(label: String) { val a = c.target().fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == label }
            rule.runOnIdle { a.action() }; c.step(400) }
        act(ThemeSwitchCopy.NEXT); assertEquals(all[1].id, c.settings.appTheme)
        act(ThemeSwitchCopy.PREVIOUS); act(ThemeSwitchCopy.PREVIOUS); assertEquals(all[n - 1].id, c.settings.appTheme)
        assertEquals(0, c.count("themeRow"))
    }

    /** The frame budget: the open row's bob and a slot's hop are drawn, not composed; the chat re-runs per re-theme only. */
    @Test fun holdingOrSlidingTheRowRecomposesNoChatPerFrame() {
        MotionReadout.on = false
        c.open(Themes.TEEMOON)
        c.press(); c.slide(2, settle = 900)
        val counts = CompositionCounts().also { Composer.setTracer(it) }
        counts.on = true
        c.step(1_000)   // held still, the row bobbing
        counts.on = false
        assertEquals("the chat re-ran while the row was held still\n${counts.top(15)}", 0, counts.of("ai.teemoon.app.ChatScreen"))
        assertTrue("the row re-ran ${counts.of("ai.teemoon.app.ThemeRow")} times in 1 s held still\n${counts.top(15)}", counts.of("ai.teemoon.app.ThemeRow") <= 2)
        counts.runs.clear(); counts.on = true
        c.slide(3, settle = 1_000)   // one slot: one re-theme, then its hop and the leans
        counts.on = false
        assertTrue("one slot re-ran the chat ${counts.of("ai.teemoon.app.ChatScreen")} times (~60 would be once a frame)\n${counts.top(15)}", counts.of("ai.teemoon.app.ChatScreen") <= 4)
        c.slide(0); c.release()
    }

    /** The stills for the review (not goldens): opened, sliding, light and dark; written under build/. */
    @Test fun stills() {
        val out = File("build/theme-row-stills").apply { mkdirs() }
        fun shot(name: String) = rule.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap().let { b ->
            File(out, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
        for (dark in listOf(true, false)) {
            val mode = if (dark) "dark" else "light"
            c.open(Themes.TEEMOON, dark)
            c.press(); shot("${mode}_opened")
            c.slide(idx(ThemeId.SHIBA), settle = 700); shot("${mode}_sliding_shiba")
            c.slide(0); c.release()
        }
    }
}

/**
 * The row's layout on the screen, settled with the first, the middle and the last slot hovered: at 360 and 412dp, font 1.0
 * and 2.0, the keyboard down and up, a chat and an empty chat. Seven equal slots spanning the panel; each at its seat
 * depth; the name label on the screen and above the panel; nothing of the row drawn over the send button.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class)
class ThemeRowFitTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val c by lazy { RowChat(rule) }
    private val all = Themes.all
    private val n = all.size

    private fun check(width: String) {
        val misses = ArrayList<String>()
        val d = rule.density.density
        val stills = File("build/theme-row-stills").apply { mkdirs() }
        for (scale in listOf(1f, 2f)) for (keyboard in listOf(0f, 300f)) for (empty in listOf(false, true)) for (theme in listOf(Themes.TEEMOON, Themes.SHIBA)) {
            val case = "$width font $scale keyboard ${keyboard.toInt()}dp ${if (empty) "empty" else "chat"} ${theme.name}"
            c.open(theme, scale = scale, empty = empty, wait = 1_500)
            val kb = ScriptedKeyboard(rule.activity, heightDp = keyboard)
            if (keyboard > 0f) { kb.show(atMs = -1_000); kb.apply(0); c.step(800) }
            try {
                for (hover in listOf(0, 3, n - 1)) {
                    rule.runOnIdle { c.switcher.row = ThemeRowSession.settled(all.indexOf(theme), n, hover) }
                    c.step(300)
                    val root = rule.onAllNodes(isRoot()).onFirst().fetchSemanticsNode().boundsInRoot
                    val panel = c.panel()
                    val radius = c.switcher.anchor.radius
                    val boxes = all.map { c.box(c.node("themeRow.slot.${it.id.stored}")) }
                    val step = panel.width / n
                    // seven equal slots spanning the panel
                    for ((i, b) in boxes.withIndex()) {
                        val centre = ThemeRowGeometry.slotCentre(i, panel.left, panel.width, n)
                        if (abs(b.center.x - centre) > 1.5f) misses += "$case hover $hover: slot $i centred at ${b.center.x}, its slot's centre is $centre"
                        if (b.width > step) misses += "$case: slot $i is ${b.width / d}dp in a ${step / d}dp slot"
                    }
                    if (boxes.map { it.width.toInt() }.distinct().size != 1) misses += "$case: the slots differ in size ${boxes.map { it.width }}"
                    // each at its seat depth (the hovered one hops; its depth is its seat's plus the hop)
                    for ((i, b) in boxes.withIndex()) {
                        val hop = if (i == hover) ThemeRowGeometry.HOP.value * d else 0f
                        val hidden = (b.bottom + hop - panel.top) / b.height
                        val want = 1f - JumpCharacterGeometry.fraction(all[i].character!!)
                        if (abs(hidden - want) > 0.03f) misses += "$case hover $hover: ${all[i].name} hidden ${"%.2f".format(hidden)}, its seat is ${"%.2f".format(want)}"
                    }
                    // the name: on the screen and above the panel
                    val label = c.box(c.node("themeRow.name"))
                    if (label.left < root.left + 5f * d || label.right > root.right - 5f * d || label.top < root.top) misses += "$case hover $hover: the label $label is off the screen $root"
                    if (label.bottom > panel.top) misses += "$case hover $hover: the label reaches the panel"
                    // the send button is never under the row: every point of it is on the panel, where the row does not draw
                    rule.onAllNodesWithTag("chat.send", useUnmergedTree = true).fetchSemanticsNodes().map { c.box(it) }.forEach { send ->
                        for (fy in listOf(0.02f, 0.5f, 0.98f)) for (fx in listOf(0.02f, 0.5f, 0.98f)) {
                            val p = Offset(send.left + send.width * fx, send.top + send.height * fy)
                            if (ThemeRowGeometry.drawsAt(p, panel, radius)) misses += "$case: the row may draw over the send button at $p"
                        }
                        if (label.overlaps(send)) misses += "$case: the label is over the send button"
                    }
                    if (hover == 3 && scale == 1f && !empty && theme == Themes.TEEMOON)
                        rule.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap().let { b ->
                            File(stills, "fit_${width}_${if (keyboard > 0f) "keyboard" else "chat"}.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
                    rule.runOnIdle { c.switcher.row = null }
                    c.step(100)
                }
            } finally { if (keyboard > 0f) { ScriptedKeyboard(rule.activity, heightDp = 0f).apply(0); c.step(400) } }
        }
        assertTrue(misses.joinToString("\n"), misses.isEmpty())
    }

    private fun abs(x: Float) = kotlin.math.abs(x)

    @Config(qualifiers = "w360dp-h640dp-xhdpi") @Test fun at360dp() = check("360dp")
    @Config(qualifiers = "w412dp-h915dp-xhdpi") @Test fun at412dp() = check("412dp")

    /** The open row in light and dark, keyboard down and up, for the review (not goldens): written under build/. */
    @Config(qualifiers = "w412dp-h915dp-xhdpi") @Test fun keyboardStills() {
        val out = File("build/theme-row-stills").apply { mkdirs() }
        for (dark in listOf(true, false)) for (keyboard in listOf(0f, 300f)) {
            c.open(Themes.TEEMOON, dark, wait = 1_500)
            if (keyboard > 0f) { ScriptedKeyboard(rule.activity, heightDp = keyboard).apply { show(atMs = -1_000); apply(0) }; c.step(800) }
            rule.runOnIdle { c.switcher.row = ThemeRowSession.settled(0, n, 3) }
            c.step(300)
            rule.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap().let { b ->
                File(out, "row_${if (dark) "dark" else "light"}_${if (keyboard > 0f) "keyboard" else "chat"}.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
            rule.runOnIdle { c.switcher.row = null }
            if (keyboard > 0f) { ScriptedKeyboard(rule.activity, heightDp = 0f).apply(0); c.step(400) }
        }
    }
}
