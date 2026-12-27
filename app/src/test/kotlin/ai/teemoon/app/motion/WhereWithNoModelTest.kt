// protects: a saved setup with no model is in the where sheet's list, "choose a model", and opens its models; the sheet never says "no setups yet"
// over it, and the chip names its provider once (the maintainer, 2026-12-26).
// Robolectric, so it lives in the motion package (its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.WhereChip
import ai.teemoon.app.WhereSheet
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereGetPolicy
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h1400dp-xhdpi", application = android.app.Application::class)
class WhereWithNoModelTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val bare = Provider("bare", "openai", "https://api.openai.com/v1/chat/completions", "", requiresAPIKey = true)
    private fun count(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    @Test fun theSetupIsInTheListAndOpensItsModels() {
        val did = ArrayList<String>(); var key by mutableStateOf("sk")
        rule.setContent { TeemoonTheme(dark = false) { WhereSheet(providers = listOf(bare), selectedId = "bare", problem = null, onSelect = { did += "select" }, onBack = {}, hasKey = { key.isNotEmpty() },
            onEdit = { did += "edit $it" }, onBrowse = { did += "browse $it" }, policyFor = { f -> WhereGetPolicy(f, listOf(bare), true, emptyMap(), { key }, { "" }) }) } }
        rule.waitForIdle(); assertEquals(0, count("no setups yet")); assertEquals(1, count("choose a model")); assertEquals(1, count("openai"))
        rule.onNodeWithTag("where.chooseModel.bare").performScrollTo().performClick(); assertEquals(listOf("browse bare"), did)
        rule.runOnIdle { key = "" }; rule.onNodeWithTag("where.chooseModel.bare").performScrollTo().performClick(); assertEquals("no key, no list: the key first", "edit bare", did.last())
    }

    @Test fun theChipNamesTheProviderOnce() {
        rule.setContent { TeemoonTheme(dark = false) { Column { WhereChip("openai", "openai", WhereLocality.CLOUD, onClick = {}); WhereChip("grok 4.7", "grok", WhereLocality.CLOUD, onClick = {}) } } }
        rule.waitForIdle(); val said = rule.onAllNodes(androidx.compose.ui.test.hasClickAction()).fetchSemanticsNodes().map { it.config[SemanticsProperties.ContentDescription].single() }
        assertEquals(listOf("openai", "grok 4.7 · grok"), said); assertEquals(1, rule.onAllNodes(hasText("openai", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
