// protects: a model list goes back one page, never out of the app (the maintainer, 2026-12-26): to the key form that opened it, and to the where sheet.
// Robolectric, so it lives in the motion package (its own JVM, never beside Paparazzi).
package ai.teemoon.app.motion

import ai.teemoon.app.AddEditProviderScreen
import ai.teemoon.app.ModelBrowserScreen
import ai.teemoon.app.Route
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.routeParent
import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.EndpointModelCatalog.ProbeResult
import ai.teemoon.providers.EndpointProbe
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.LocalServerKind
import ai.teemoon.providers.ModelBrowserDoor
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderKeyValidator
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h740dp-xhdpi", application = android.app.Application::class)
class ModelListBackTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val models = listOf("model-a", "model-b").map { KnownModel(it, it, "v", "") }
    private fun back() { rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }
    private fun listIsUp() = rule.onAllNodes(hasText("search models", substring = true)).fetchSemanticsNodes().isNotEmpty()

    @Test fun fromTheKeyFormBackIsTheForm() {
        val list = ProbeResult.Connected(models); var hosts = 0
        val catalog = EndpointProbe.Catalog(detectKind = { LocalServerKind.UNKNOWN }, listOllama = { list }, listLMStudio = { list }, liveCatalog = { _, _, _, _ -> list }, loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() },
            validateKey = { _, _ -> ProviderKeyValidator.ValidationResult.SUCCESS }, checkModels = { _, _, _ -> list }, checkAttestation = { _, _ -> 200 }, checkWireKey = { _, _ -> 400 to ByteArray(0) })
        val model = AddEditProviderModel(AddEditProviderModel.Mode.Add, initialKey = "sk-or-v1-0a1b2c3d4e5f60718293a4b5c6d7e8f9", initialPreset = Provider.openRouter).also { it.probeCatalog = catalog }
        rule.setContent { TeemoonTheme(dark = false) { BackHandler { hosts++ }; AddEditProviderScreen(model, onDone = {}, focusOnOpen = false) } }
        kotlinx.coroutines.runBlocking { model.probe(userInitiated = true) }; rule.waitForIdle()
        rule.onNodeWithTag("form.startingModel").performScrollTo().performClick(); rule.waitForIdle(); assertTrue(listIsUp())
        back(); assertFalse(listIsUp()); rule.onNodeWithTag("form.startingModel").assertExists(); assertEquals("the list's own back, not the form's", 0, hosts)
        back(); assertEquals("then the form's", 1, hosts)
    }

    @Test fun fromTheWhereSheetBackIsTheWhereSheet() {
        var route by mutableStateOf<Route>(Route.Browse("p"))
        rule.setContent { TeemoonTheme(dark = false) {
            BackHandler { routeParent(route, false, { Route.Where }, { null })?.let { route = it } }   // as MainActivity's
            if (route is Route.Browse) ModelBrowserScreen(ModelBrowserDoor(models = models, title = "mine"), selectedModel = "", onSelect = {}, onCancel = {})
        } }
        rule.onNodeWithText("model-b").performTouchInput { longClick() }; rule.waitForIdle(); rule.onNodeWithText("model info").performClick(); rule.waitForIdle()
        back(); assertTrue("a model's card is a page of the list", route is Route.Browse && listIsUp())
        back(); assertEquals(Route.Where, route)
        assertEquals("the trust sheet's picker", Route.Trust, routeParent(Route.Browse("p", encryptedOnly = true), false, { Route.Where }, { null }))
    }
}
