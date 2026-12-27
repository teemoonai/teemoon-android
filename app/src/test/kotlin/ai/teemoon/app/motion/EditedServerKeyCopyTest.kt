// android-first: iOS port pending (1.2.2)
//
// protects: a saved setup's key can be copied from its edit form. The full form had the copy button beside the eye; when a custom
// server's edit became the custom server form (the maintainer's call, 2026-12-22) the button was left behind (the independent review
// of that change). Its behaviour is the old one: the key goes to the clipboard marked sensitive, and the button shows a checkmark.
package ai.teemoon.app.motion

import ai.teemoon.app.AddEditProviderScreen
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.AddEditProviderModel.CustomStart
import ai.teemoon.providers.AddEditProviderModel.Form
import ai.teemoon.providers.AddEditProviderModel.Mode
import ai.teemoon.providers.Provider
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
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
@Config(qualifiers = "w411dp-h915dp-xhdpi", application = android.app.Application::class)
class EditedServerKeyCopyTest {
    @get:Rule val rule = createComposeRule()

    private class Store(override var providers: List<Provider>, val key: String) : AddEditProviderModel.Store {
        override var currentProviderID: String? = null
        override fun credential(provider: Provider) = key
        override fun credential(endpoint: String): String? = null
        override fun addProvider(provider: Provider): String = provider.id
        override fun updateProvider(provider: Provider) {}
        override fun removeProvider(provider: Provider) {}
        override fun setCredential(apiKey: String, providerID: String) {}
    }

    private fun show(model: AddEditProviderModel) { rule.setContent { TeemoonTheme(dark = false) { AddEditProviderScreen(model, onDone = {}, focusOnOpen = false) } }; rule.mainClock.advanceTimeBy(1_000) }
    private fun tag(t: String) = rule.onAllNodesWithTag(t, useUnmergedTree = true).fetchSemanticsNodes().size

    @Test fun aSavedCustomServersKeyIsCopiedFromItsEditForm() {
        val saved = Provider(id = "p", name = "gateway", endpoint = "https://gw.example.com/v1/messages", model = "m1")
        val model = AddEditProviderModel(Mode.Edit(saved)).apply { store = Store(listOf(saved), KEY); loadInitialValues() }
        assertEquals("precondition: the custom server form", Form.CUSTOM_SERVER, model.form)
        show(model)
        rule.onNodeWithTag("key.copy", useUnmergedTree = true).performClick(); rule.mainClock.advanceTimeBy(100)
        val clip = ApplicationProvider.getApplicationContext<Context>().getSystemService(ClipboardManager::class.java).primaryClip!!
        assertEquals(KEY, clip.getItemAt(0).text.toString())
        assertTrue("marked sensitive, as every copied key is", clip.description.extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
    }

    /** A key being typed into a new server's form is not a saved one: paste and the eye, as before. */
    @Test fun anAddFormOffersNoCopy() {
        val model = AddEditProviderModel(Mode.Add, startsCustom = true, customStart = CustomStart.CLOUD_KEY).apply { store = Store(emptyList(), ""); loadInitialValues(); enterKey(KEY) }
        show(model)
        assertEquals(1, tag("key.field")); assertEquals(0, tag("key.copy"))
    }

    private companion object { const val KEY = "server-key-0123456789" }
}
