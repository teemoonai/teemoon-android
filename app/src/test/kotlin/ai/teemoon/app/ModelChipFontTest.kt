// The composer's model chip reads in the composer's face (the maintainer 2026-12-01: "is the model text on the composer a different
// font than the rest of the composer? i thought it used to be the same"). It was: the light themes drew the model's name
// in monospace (Lift's mono line), teemoon dark in the body face. the review's spec: the model chip uses the theme's body face at
// the "web" chip's weight and size, in every theme and mode. Monospace stays on developer readouts only.
package ai.teemoon.app

import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h915dp-xxhdpi", application = android.app.Application::class)
class ModelChipFontTest {
    @get:Rule val rule = createComposeRule()

    private fun SemanticsNode.style(): TextStyle {
        val out = mutableListOf<TextLayoutResult>()
        check(config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)) { "no text layout on $this" }
        return out.single().layoutInput.style
    }

    @Test fun theModelChipIsInTheWebChipsFaceInEveryThemeAndMode() {
        var case by mutableStateOf(Themes.all.first() to true)
        rule.setContent { TeemoonTheme(theme = case.first, dark = case.second) { Row {
            WhereChip(model = "gemma 4 e2b", place = "phone", locality = WhereLocality.PHONE, onClick = {})
            WebSearchChip(WebSearchChipState.OFF, onClick = {})
        } } }
        val wrong = Themes.all.flatMap { t -> listOf(true, false).map { t to it } }.mapNotNull { c ->
            case = c; rule.waitForIdle()
            val model = rule.onNode(hasTestTag("chip.model"), useUnmergedTree = true).fetchSemanticsNode().style()
            val web = rule.onNode(hasText("web") and hasAnyAncestor(hasTestTag("chat.webSearchChip")), useUnmergedTree = true).fetchSemanticsNode().style()
            val got = Triple(model.fontFamily, model.fontWeight, model.fontSize)
            val want = Triple(web.fontFamily, web.fontWeight, web.fontSize)
            "${c.first.id.stored} ${if (c.second) "dark" else "light"}: model $got, web $want".takeIf { got != want }
        }
        assertEquals("the model chip's family, weight and size differ from the web chip's", emptyList<String>(), wrong)
    }
}
