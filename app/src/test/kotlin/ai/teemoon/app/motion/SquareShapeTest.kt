// The shape axis's SQUARE corners, everywhere a square theme draws a card or a control (the maintainer, themes-1.1.md: "square
// corners everywhere except palm, moon and art"; pm 2026-11-30): a settings group (InsetGroup: settings, appearance, the
// where and sources sheets), a theme card, the chats list's search field and a trust ladder card, on the RENDERED pixels —
// the group's very corner is its own fill on the coconut can, and the ground on teemoon (a round theme is unchanged; its
// goldens hold the rest). Robolectric with native graphics, the motion JVM.
package ai.teemoon.app.motion

import ai.teemoon.app.InsetGroup
import ai.teemoon.app.SearchPill
import ai.teemoon.app.TeemoonColors
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.ThemeCard
import ai.teemoon.app.ThemeSpec
import ai.teemoon.app.Themes
import ai.teemoon.app.themeCorners
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-xxhdpi", application = android.app.Application::class)
class SquareShapeTest {
    @get:Rule val rule = createComposeRule()
    private var theme by mutableStateOf<ThemeSpec>(ai.teemoon.app.AxisThemes.NAP_CAT_SQUARE)
    private var dark by mutableStateOf(true)

    /** Whether each tagged piece's top-left corner pixel (1 px in) is its own fill (square) rather than what is behind it (round). */
    @Test fun aSquareThemesCardsAndControlsAreSquareAndARoundThemesStayRound() {
        rule.setContent { TeemoonTheme(theme = theme, dark = dark) { Surface(color = TeemoonColors.background) {
            Column(Modifier.padding(24.dp)) {
                InsetGroup(Modifier.testTag("t.group")) { Text("appearance", Modifier.padding(16.dp)) }
                Box(Modifier.height(16.dp))
                ThemeCard(Themes.MOCHI, selected = false, onPick = {}, modifier = Modifier.testTag("t.card"))
                Box(Modifier.height(16.dp))
                SearchPill("", {}, Modifier.testTag("t.search"))
                Box(Modifier.height(16.dp))
                // a trust ladder card's corner (TrustLadderViews, ExpertViews: themeCorners on the card radius)
                Box(Modifier.fillMaxWidth().height(40.dp).background(TeemoonColors.groupedCard, themeCorners(12.dp)).testTag("t.trust"))
            }
        } } }
        val failures = mutableListOf<String>()
        for (t in listOfNotNull(ai.teemoon.app.AxisThemes.NAP_CAT_SQUARE, ai.teemoon.app.LaterInTests.coconutCan, Themes.TEEMOON)) for (d in listOf(true, false)) {
            rule.runOnIdle { theme = t; dark = d }; rule.waitForIdle()
            val square = t.shape.corners == ai.teemoon.app.Corners.SQUARE
            for ((tag, inset) in listOf("t.group" to 16f, "t.card" to 0f, "t.search" to 0f, "t.trust" to 0f)) {
                val img = rule.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().asAndroidBitmap()
                val px = (inset * rule.density.density).toInt()
                // the corner pixel against the piece's own fill a few pixels in from its edge, on its top row's middle
                val corner = img.getPixel(px + 1, 1); val fill = img.getPixel(img.width / 2, 1)
                val same = kotlin.math.abs(android.graphics.Color.red(corner) - android.graphics.Color.red(fill)) + kotlin.math.abs(android.graphics.Color.green(corner) - android.graphics.Color.green(fill)) + kotlin.math.abs(android.graphics.Color.blue(corner) - android.graphics.Color.blue(fill)) < 24
                if (same != square) failures += "${t.name} ${if (d) "dark" else "light"} $tag: the corner is ${if (same) "square" else "round"}"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
