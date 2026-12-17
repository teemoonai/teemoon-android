// diag (backlog #14, the maintainer 12-11: "character line slow with the keyboard down"): the row's cost with the keyboard down and
// with it up, side by side on the JVM. Numbers only, printed; not a gate. Robolectric, the motion JVM.
@file:OptIn(androidx.compose.runtime.InternalComposeTracingApi::class)

package ai.teemoon.app.motion

import ai.teemoon.app.MotionReadout
import ai.teemoon.app.ThemeRowHostDraws
import ai.teemoon.app.Themes
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composer
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The window's insets as a phone gives them: the bars, and the keyboard [imeDp] tall (0: down). */
fun keyboard(rule: androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, ComponentActivity>, imeDp: Int) {
    rule.runOnUiThread {
        val d = rule.activity.resources.displayMetrics.density
        val ins = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, (24 * d).toInt(), 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, (24 * d).toInt()))
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, (imeDp * d).toInt()))
            .setVisible(WindowInsetsCompat.Type.ime(), imeDp > 0)
            .build()
        ViewCompat.dispatchApplyWindowInsets(rule.activity.window.decorView, ins)
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xhdpi", application = android.app.Application::class)
class ThemeRowKeyboardProbe {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val c by lazy { RowChat(rule) }
    private val tracer = CompositionCounts()

    @Before fun asTheAppRuns() { MotionReadout.on = false; Composer.setTracer(tracer) }
    @After fun off() { Composer.setTracer(CompositionCounts.Off) }

    private fun drawn(ms: Long) { var t = 0L; while (t < ms) { c.step(16); rule.onRoot().captureToImage(); t += 16 } }

    @Test fun keyboardDownAgainstUp() {
        for (imeDp in listOf(0, 300, 0, 300)) {
            c.open(Themes.TEEMOON, exchanges = 12)
            keyboard(rule, imeDp); drawn(400)
            val panel = c.panel()
            // lead 3: idle past the rest (4 s), then the press: frames until the row is up
            c.step(5_000); rule.onRoot().captureToImage()
            val pressWall = System.nanoTime()
            c.press(settle = 0)
            var framesToRow = -1
            for (f in 1..40) { c.step(16); rule.onRoot().captureToImage(); if (c.count("themeRow") == 1) { framesToRow = f; break } }
            val pressMs = (System.nanoTime() - pressWall) / 1e6
            drawn(1_200)
            // lead 4 / the crossfade: one slot change, its compositions, its picture, its frames to the new colours, its wall time
            val pics0 = ThemeRowHostDraws.pictures
            tracer.runs.clear(); tracer.on = true
            val from = c.drawnColours
            val wall = System.nanoTime()
            c.slide(3, settle = 0)
            var framesToColours = -1
            for (f in 1..30) { c.step(16); rule.onRoot().captureToImage(); if (c.drawnColours != from) { framesToColours = f; break } }
            drawn(300)
            val slideMs = (System.nanoTime() - wall) / 1e6
            tracer.on = false
            val comps = tracer.runs.values.sum()
            val pic = ThemeRowHostDraws.lastCapture
            println("[kbprobe] ime=${imeDp}dp panelTop=${panel.top} framesToRow=$framesToRow (press wall ${"%.0f".format(pressMs)} ms) " +
                "reTheme: frames=$framesToColours compositions=$comps pictures=${ThemeRowHostDraws.pictures - pics0} picture=${pic.width}x${pic.height} (${pic.width.toLong() * pic.height / 1000} kpx) wall=${"%.0f".format(slideMs)} ms")
            println("[kbprobe] top:\n" + tracer.top(8))
            c.target().performTouchInput { up() }; c.step(2_200)
        }
    }
}
