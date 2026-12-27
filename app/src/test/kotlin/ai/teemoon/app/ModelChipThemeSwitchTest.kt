// protects: the model chip's words follow a switch of theme or of light and dark while the chat stays on screen (the
// 1.2.2 device pictures, looked at 2026-12-25: unfolded, the model's name kept the old mode's colour and was all but invisible until a relaunch).
// Read from the pixels, not from the text layout: the layout was right, the drawing was the old one.
package ai.teemoon.app

import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w800dp-h600dp-xxhdpi", application = android.app.Application::class)
class ModelChipThemeSwitchTest {
    @get:Rule val rule = createComposeRule()

    private data class Look(val theme: ThemeSpec, val dark: Boolean) {
        val palette get() = theme.palette(dark)
        override fun toString() = "${theme.id.stored} ${if (dark) "dark" else "light"}"
    }
    private val teemoon = Themes.TEEMOON
    // two themes with one body face: the words keep their size, so nothing but the colour asks for a new drawing
    private val mochi = Themes.MOCHI
    private val pond = Themes.POND

    /** The tagged words' ink: the drawn colour furthest from the ground they sit on (the commonest colour of their frame). */
    private fun ink(tag: String): Color {
        val px = rule.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().toPixelMap()
        val all = (0 until px.width).flatMap { x -> (0 until px.height).map { y -> px[x, y] } }
        val ground = all.groupingBy { it }.eachCount().maxBy { it.value }.key
        return all.maxBy { far(it, ground) }
    }
    private fun far(a: Color, b: Color) = abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue)

    /** One chip, kept alive through [looks]: after each switch, [tag]'s words are drawn in [want] of the look on screen. */
    private fun follows(looks: List<Look>, tag: String, want: (TeemoonPalette) -> Color, chip: @Composable () -> Unit) {
        var look by mutableStateOf(looks.first())
        rule.setContent { TeemoonTheme(theme = look.theme, dark = look.dark) { Box(Modifier.width(400.dp).background(TeemoonColors.background)) { chip() } } }
        val wrong = looks.mapNotNull { l ->
            look = l; rule.waitForIdle()
            val got = ink(tag)
            val theirs = want(l.palette)
            "$l: drawn #%08X, the theme's #%08X".format(got.toArgb(), theirs.toArgb()).takeIf { far(got, theirs) > 0.06f }
        }
        assertEquals("$tag kept a colour of the look before", emptyList<String>(), wrong)
    }

    /** The unfolded phone's slim row: the name cut in the middle. */
    private fun slim(vararg looks: Look) = follows(looks.toList(), "chip.model", { it.label }) {
        WhereChip("glm-5.1", "near.ai", WhereLocality.CLOUD, onClick = {}, drawsPlace = false, cutsMiddle = true)
    }

    @Test fun theNameFollowsLightToDark() = slim(Look(teemoon, false), Look(teemoon, true))
    @Test fun theNameFollowsDarkToLight() = slim(Look(teemoon, true), Look(teemoon, false))
    @Test fun theNameFollowsAnotherThemesDarkToLight() = slim(Look(mochi, true), Look(mochi, false))
    @Test fun theNameFollowsAThemeChange() = slim(Look(mochi, false), Look(pond, false), Look(teemoon, false), Look(mochi, false))
    @Test fun theNameFollowsAThemeChangeInTheDark() = slim(Look(mochi, true), Look(pond, true), Look(teemoon, true), Look(mochi, true))

    /** The folded phone's card in light: the end cut. */
    @Test fun theCardsNameFollowsAThemeChangeInLight() = follows(listOf(Look(mochi, false), Look(pond, false), Look(teemoon, false)), "chip.model", { it.label }) {
        WhereChip("glm-5.1", "near.ai", WhereLocality.CLOUD, onClick = {})
    }

    /** A parked download's words beside the name. */
    @Test fun theParkedDownloadsWordsFollowASwitch() = follows(listOf(Look(teemoon, false), Look(teemoon, true), Look(mochi, true), Look(pond, true), Look(pond, false)), "chip.status", { it.secondaryLabel }) {
        WhereChip("gemma 4 e2b", "phone", WhereLocality.PHONE, onClick = {}, progress = 0.4, progressLabel = "waiting for wi-fi", cutsMiddle = true)
    }
}
