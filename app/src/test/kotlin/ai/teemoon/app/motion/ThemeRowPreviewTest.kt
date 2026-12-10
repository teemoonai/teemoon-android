// The row's slide previews colours only (port of iOS, 2026-12-06: "Each slot change re-themed fonts too and the
// 0.2 s crossfade dissolved two wraps of the transcript"). While the finger slides, the app draws the hovered theme's
// colours, identity and ground over the SAVED theme's fonts, shape, layout, title and motion, so a slide never re-wraps the
// transcript (on a Pixel at 120 Hz each slot change's new fonts re-laid out every visible message: the ~134 ms frames,
// ThemeRowSlideJankTest); the fonts change once, on the lift that keeps a pick. A cancel (the finger far above the row)
// ends the preview: the saved theme whole, nothing half-applied. Robolectric, the motion JVM.
package ai.teemoon.app.motion

import ai.teemoon.app.MotionReadout
import ai.teemoon.app.ThemeId
import ai.teemoon.app.ThemeRowGeometry
import ai.teemoon.app.ThemeSpec
import ai.teemoon.app.Themes
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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
class ThemeRowPreviewTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val c by lazy { RowChat(rule) }
    private val all = Themes.all

    @Before fun asTheAppRuns() { MotionReadout.on = false }

    /** What the app drew after each step: its type and shape (the fonts' axis) and its colours. */
    private class Seen(val type: Any, val shape: Any, val layout: Any, val colours: Any)
    private fun seen(): Seen { val d = c.drawn!!; return Seen(d.type, d.shape, d.layout, d.dark to d.light) }
    private fun changes(xs: List<Any>) = xs.zipWithNext().count { (a, b) -> a != b }

    /** Slide across all seven slots and back, sampling what the app draws every 48 ms. */
    private fun slideAcross(start: Int): List<Seen> {
        val out = ArrayList<Seen>()
        val path = (all.indices.toList() + all.indices.reversed().toList()).filter { it != start } + start
        for (k in path) { c.slide(k, settle = 0); repeat(5) { c.step(48); out += seen() } }
        return out
    }

    @Test fun aSlideRecoloursOnlyAndTheLiftChangesTheFontsOnce() {
        val start = all.indexOf(Themes.TEEMOON)
        c.open(Themes.TEEMOON)
        c.press()
        val before = seen()
        val during = slideAcross(start)
        val typeChanges = changes(listOf<Any>(before.type) + during.map { it.type })
        val shapeChanges = changes(listOf<Any>(before.shape) + during.map { it.shape })
        val colourChanges = changes(listOf(before.colours) + during.map { it.colours })
        println("aSlideRecoloursOnly: over the slide: type changed $typeChanges times, shape $shapeChanges, layout ${changes(during.map { it.layout })}, colours $colourChanges")
        assertTrue("the slide previewed no colours ($colourChanges changes)", colourChanges >= 6)
        assertEquals("the app's fonts changed $typeChanges times during the slide (they must wait for the lift)", 0, typeChanges)
        assertEquals("the app's shape changed $shapeChanges times during the slide", 0, shapeChanges)
        assertEquals("the layout changed during the slide", 0, changes(during.map { it.layout }))
        // the lift on another slot: the fonts change once, to the pick's, and the pick is saved whole
        val pick = all.indexOf(Themes.MOCHI)
        c.slide(pick, settle = 0)
        val held = (1..6).map { c.step(48); seen().type }
        assertEquals("held on mochi, the fonts are still the saved theme's", 0, changes(listOf<Any>(before.type) + held))
        val lift = ArrayList<Any>()
        c.release(settle = 0); repeat(40) { c.step(48); lift += seen().type }
        assertEquals("the lift changed the fonts ${changes(listOf<Any>(before.type) + lift)} times (once is right)", 1, changes(listOf<Any>(before.type) + lift))
        assertEquals(ThemeId.MOCHI, c.settings.appTheme)
        assertEquals("after the lift the app draws the pick whole", Themes.MOCHI, c.drawn)
    }

    @Test fun aCancelRestoresTheSavedThemeWhole() {
        c.open(Themes.TEEMOON)
        c.press()
        c.slide(all.indexOf(Themes.POND), settle = 400)
        assertEquals("previewing pond, the fonts are teemoon's", Themes.TEEMOON.type, c.drawn!!.type)
        val p = c.panel()
        // far above the row: past ThemeRowGeometry.CANCEL_ABOVE over the row's top
        c.moveTo(Offset(c.slotX(all.indexOf(Themes.POND)), p.top - (200 + ThemeRowGeometry.CANCEL_ABOVE.value) * rule.density.density), settle = 400)
        c.release(settle = 1_500)
        assertEquals("the cancel saved something", ThemeId.TEEMOON, c.settings.appTheme)
        val d: ThemeSpec = c.drawn!!
        assertEquals("the cancel left a half-applied theme", Themes.TEEMOON, d)
    }
}
