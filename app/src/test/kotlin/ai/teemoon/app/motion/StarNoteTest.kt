// protects: the star's note over a model list is a note like the one under the paste card: its size and quiet ink, in every theme, light and dark, and
// it starts where the rows' words do (the maintainer, 2026-12-27). Robolectric, so it lives in the motion package (its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.GroupedPage
import ai.teemoon.app.KeyPasteCard
import ai.teemoon.app.ModelBrowserScreen
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.Themes
import ai.teemoon.providers.FirstRunScreensCopy
import ai.teemoon.providers.KeyAddCopy
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.ModelBrowserDoor
import ai.teemoon.providers.ModelStars
import ai.teemoon.providers.Provider
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h900dp-xhdpi", application = android.app.Application::class)
class StarNoteTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun theStarNoteIsTheNoteUnderThePasteCard() {
        val setup = Provider.fireworks.copy(id = "fw", model = "model-a"); val door = ModelBrowserDoor(models = listOf("model-a", "model-b").map { KnownModel(it, it, "v", "") }, stars = ModelStars.hooks("fw", { listOf(setup) }, {}))
        var look by mutableStateOf(Themes.all.first() to false); var browser by mutableStateOf(true)
        rule.setContent { key(look, browser) { TeemoonTheme(theme = look.first, dark = look.second) {
            if (browser) ModelBrowserScreen(door, onSelect = {}, onCancel = {}, selectedModel = "") else GroupedPage { KeyPasteCard({}) }
        } } }
        /** Size, line height, face, weight, ink and where it starts. */
        fun note(text: String): List<Any?> { rule.waitForIdle(); val n = rule.onNode(hasText(text), useUnmergedTree = true).fetchSemanticsNode(); val out = ArrayList<TextLayoutResult>()
            n.config[SemanticsActions.GetTextLayoutResult].action!!(out); return out.single().layoutInput.style.let { listOf(it.fontSize, it.lineHeight, it.fontFamily, it.fontWeight, it.color, n.positionInRoot.x) } }
        for (theme in Themes.all) for (dark in listOf(false, true)) { val name = "${theme.id} ${if (dark) "dark" else "light"}"
            rule.runOnIdle { look = theme to dark; browser = true }; val star = note(KeyAddCopy.STAR_NOTE); val row = note("model-b").last()
            rule.runOnIdle { browser = false }; assertEquals(name, note(FirstRunScreensCopy.CHECKS_KEYS), star); assertEquals("$name: with the rows", row, star.last())
        }
    }
}
