//  Duo / foldables polish, call 4 (2026-12-18, revised for every theme): the open chat's sidebar row, read from the
// DRAWN row (Robolectric's native graphics) for every theme in light and dark. Where white reads at 4.5:1 on the theme's
// accent the row is that accent with white text; otherwise the accent at 18 % with the normal ink, at 4.5:1, and a 3 dp
// accent bar at the leading edge. Red on e903fc9d, where the row was A2's 20 % wash under the label colour with no bar.
package ai.teemoon.app

import ai.teemoon.chat.ThreadEntity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w951dp-h669dp-xhdpi", application = android.app.Application::class)
class SidebarSelectionContrastTest {
    @get:Rule val rule = createComposeRule()

    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance() + 0.05; val lb = b.luminance() + 0.05
        return maxOf(la, lb) / minOf(la, lb)
    }
    private fun near(a: Color, b: Color) = abs(a.red - b.red) < 0.03f && abs(a.green - b.green) < 0.03f && abs(a.blue - b.blue) < 0.03f

    private var theme by mutableStateOf<ThemeSpec?>(null)
    private var dark by mutableStateOf(true)

    private fun failuresFor(cases: List<Pair<ThemeSpec?, Boolean>>): List<String> {
        val now = 1_766_750_400_000L
        val threads = listOf(ThreadEntity("t3", "what is a trusted execution environment?", now - 3_600_000), ThreadEntity("t4", "summarise the lease agreement", now - 7_200_000))
        rule.setContent { TeemoonTheme(dark = dark, theme = theme) { ThreadsScreen(threads, onOpen = {}, onNew = {}, onClose = {}, nowMs = { now }, sidebar = true, selectedId = "t4",
            previews = mapOf("t4" to "The lease runs 12 months with a 60-day notice.")) } }
        val density = 2   // xhdpi
        val out = ArrayList<String>()
        for ((t, d) in cases) {
            theme = t; dark = d
            rule.waitForIdle()
            val name = "${t?.id?.stored ?: "tint orange"} ${if (d) "dark" else "light"}"
            val img = rule.onNodeWithTag("sidebar.row.selected", useUnmergedTree = true).captureToImage().toPixelMap()
            // the row's interior: clear of the rounded corners and of the leading bar
            val x0 = 12 * density; val x1 = img.width - 12 * density
            val inner = ArrayList<Color>()
            for (y in 0 until img.height) for (x in x0 until x1) inner += img[x, y]
            val fill = inner.groupingBy { it }.eachCount().maxBy { it.value }.key
            // the sidebar draws on its own pane tone (sidebar tone, 2026-12-20: PaneTone), so the wash is composited over that
            val palette = (t?.palette(d) ?: if (d) TeemoonPalette.dark(AppTintColor.ORANGE) else TeemoonPalette.light(AppTintColor.ORANGE)).pane()
            val look = SidebarSelection.of(palette)
            val text = inner.maxBy { contrast(it, fill) }
            if (contrast(text, fill) < 4.5) out += "$name: the row's text reads ${"%.2f".format(contrast(text, fill))}:1 on its fill $fill"
            if (look.solid) {
                if (contrast(Color.White, fill) < 4.5) out += "$name: white on the solid accent $fill reads ${"%.2f".format(contrast(Color.White, fill))}:1"
                val lightest = inner.maxBy { it.luminance() }
                if (!(lightest.red > 0.9f && lightest.green > 0.9f && lightest.blue > 0.9f)) out += "$name: the solid row's text is not white ($lightest)"
            } else {
                // the bar: the leading 3 dp, mid-height, is the accent itself
                val bar = img[1, img.height / 2]
                if (!near(bar, look.bar!!)) out += "$name: no accent bar at the leading edge ($bar, wanted ${look.bar})"
                if (!near(fill, SidebarSelection.drawnFill(palette))) out += "$name: the wash is $fill, wanted ${SidebarSelection.drawnFill(palette)}"
            }
        }
        return out
    }

    @Test fun everyThemeInLightAndDark() {
        val f = failuresFor(Themes.all.flatMap { t -> listOf(t to false, t to true) })
        assertTrue(f.joinToString("\n"), f.isEmpty())
    }

    @Test fun theDefaultTintInLightAndDark() {
        val f = failuresFor(listOf(null to false, null to true))
        assertTrue(f.joinToString("\n"), f.isEmpty())
    }
}
