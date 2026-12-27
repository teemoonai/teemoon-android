// protects: the found page at the largest text on a narrow phone, with long names out of the text, stays inside its side margins: no card, row or
// line past them, and no word cut. Robolectric, so it lives in the motion package (its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.AddKeysScreen
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.providers.AddKeysModel
import ai.teemoon.providers.EndpointModelCatalog.FailureKind
import ai.teemoon.providers.EndpointModelCatalog.ProbeResult
import ai.teemoon.providers.EndpointProbe
import ai.teemoon.providers.KeyPaste
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.LocalServerKind
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderKeyValidator
import ai.teemoon.providers.ServerApi
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h2400dp-mdpi", fontScale = 2f, application = android.app.Application::class)
class FoundPageFitsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val k = "TESTtest01abcdef0123456789"
    private val name = "MY_COMPANYS_INTERNAL_PRODUCTION_ENVIRONMENT_LANGUAGE_MODEL_API_KEY"
    private val paste = "$name=${k}aa\nMISTRAL_API_KEY=${k}bb\nMOONSHOT_API_KEY=${k}cc\nVERYLONGCOMPANYNAMEWITHOUTASINGLEBREAK_API_KEY=${k}dd\n" +
        "ACME_API_KEY=${k}ee\nACME_BASE_URL=https://a-very-long-subdomain-name-for-a-gateway.internal-services.example.com/v1\nsk-${k}ff\n"

    @Test fun nothingLeavesTheSideMargins() = both(shown = false)
    @Test fun norWithTheKeysShown() = both(shown = true)

    private fun both(shown: Boolean) {
        val offline = ProbeResult.Failed(FailureKind.OFFLINE); val list = ProbeResult.Connected(listOf("a-vendor/a-very-long-model-name-with-its-size-and-its-date-instruct", "b").map { KnownModel(it, it, "v", "") })
        val catalog = EndpointProbe.Catalog(detectKind = { LocalServerKind.UNKNOWN }, listOllama = { offline }, listLMStudio = { offline }, liveCatalog = { _, _, _, _ -> offline }, loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() },
            validateKey = { _, _ -> ProviderKeyValidator.ValidationResult.SUCCESS }, checkModels = { _, _, _ -> offline }, checkAttestation = { _, _ -> 500 }, checkWireKey = { _, _ -> 400 to ByteArray(0) },
            askServer = { _, key, api, header -> ServerApi.Answer(api ?: Provider.WireFormat.OPENAI_CHAT, header, if (key.isEmpty()) ProbeResult.Failed(FailureKind.UNAUTHORIZED) else list) })
        val model = AddKeysModel(catalog).also { it.store = object : AddKeysModel.Store { override fun credential(endpoint: String): String? = null; override fun connect(preset: Provider, apiKey: String) {} } }
        model.apply(KeyPaste.parse(paste)); runBlocking { model.checkAll() }; model.rows.first { it.title == "mistral" }.let { model.chooseModel(it.id, it.list!!.first()) }
        rule.setContent { TeemoonTheme(dark = false) { AddKeysScreen(model, {}, {}, snapshotPaste = paste, snapshotShowKeys = shown) } }
        rule.waitForIdle(); assertEquals("the largest text", 2f, rule.density.fontScale, 0f); assertTrue("precondition: the name is a row's title, not ${model.rows.map { it.title }}", model.rows.any { it.title == name.lowercase() })
        val width = rule.activity.window.decorView.width; assertEquals(320, width)
        var rows = 0; var lines = 0
        for (n in rule.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()) {
            val tag = n.config.getOrNull(SemanticsProperties.TestTag).orEmpty(); val left = n.positionInRoot.x; val right = left + n.size.width   // unclipped
            if (tag.startsWith("addKeys.row.")) { rows++; assertEquals("the row, inside the card's own 16 on each side", 32f to 288f, left to right) }
            val text = n.config.getOrNull(SemanticsProperties.Text) ?: continue
            assertTrue("$text: $left to $right", left >= 16f && right <= 304f)
            val drawn = ArrayList<TextLayoutResult>(); n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(drawn)
            // laid out again in its room, wrapped: taller than its box, what is drawn is one line too long and cut
            for (t in drawn) { lines += t.lineCount; assertTrue("$text: ${t.multiParagraph.height} high in ${t.size.height}", t.multiParagraph.height <= t.size.height + 1f)
                for (l in 0 until t.lineCount) (t.getLineRight(l) - t.getLineLeft(l)).let { w -> assertTrue("$text, line $l: $w in ${t.size.width}", w <= t.size.width + 1f) } }
        }
        assertEquals(model.rows.size, rows); assertTrue("lines looked at: $lines", lines > 15)
    }

    /** protects: the button of a key that looks like another provider's than its address says which row it turns on, and whether it is (2026-12-27). */
    @Test fun theTurnOnButtonSaysItsRowAndItsState() {
        val model = AddKeysModel(); val text = "OPENAI_API_KEY=sk-proj-TESTtest0123456789abcdefTESTtest0123456789\nOPENAI_BASE_URL=https://llm.acme.example/v1\n"
        model.apply(KeyPaste.parse(text))
        rule.setContent { TeemoonTheme(dark = false) { AddKeysScreen(model, {}, {}, snapshotPaste = text) } }
        fun button() = rule.onNodeWithTag("addKeys.pick.0", useUnmergedTree = true).fetchSemanticsNode().config.let { it.getOrNull(SemanticsProperties.ContentDescription) to it.getOrNull(SemanticsProperties.Selected) }
        assertEquals(listOf("llm.acme.example") to false, button()); assertEquals(0, model.saveCount)
        rule.onNodeWithTag("addKeys.pick.0", useUnmergedTree = true).performClick(); rule.waitForIdle()
        assertEquals(listOf("llm.acme.example") to true, button()); assertEquals(1, model.saveCount)
    }
}
