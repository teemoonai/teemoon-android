// android-first: iOS port pending (1.2.2)
//
// The second security review of the add and key forms (2026-12-22), item 10: a test's stand-in key must never reach a real
// provider. A seeded launch replaced only near.ai's save check, and only when a journey asked: the send-time key card,
// "autodetect keys" and every other provider's form asked the live wire with whatever the journey typed.
package ai.teemoon.app

import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.AddKeysModel
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.EndpointProbe
import ai.teemoon.providers.KeyFixModel
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.LocalServerKind
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderKeyValidator
import ai.teemoon.providers.ServerApi
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyCheckWireTest {
    private val root = File("src/main/kotlin/ai/teemoon/app/MainActivity.kt").readLines()

    /**
     * Everything the app shows that checks a key takes its wire from AppState (the live one; a seeded launch's own): the add and
     * edit forms, the send-time key card, "autodetect keys". One built without it asks the live wire in a journey too.
     */
    @Test fun everyKeyCheckOnScreenTakesTheAppsWire() {
        val forms = root.filter { it.contains("AddEditProviderModel(AddEditProviderModel.Mode.") }
        assertEquals("the add form and the edit form", 2, forms.size)
        // the constructor call runs over a line or three; the wire is set in its `also`
        for (line in forms) { val at = root.indexOf(line)
            assertTrue("a form asks the live wire: ${line.trim().take(90)}", root.subList(at, at + 3).any { it.contains("it.probeCatalog = app.probeCatalog()") }) }
        val card = root.single { it.contains("KeyFixModel(kind") }
        assertTrue("the send-time key card asks the live wire", card.contains("KeyFixModel(kind, it, app.probeCatalog())"))
        // the found keys' page makes its model from AppState, whose wire is the default; the app never passes another
        assertTrue("autodetect keys asks the live wire", root.single { it.contains("FoundKeys(") }.contains("{ FoundKeys(app) }"))
        val page = File("src/main/kotlin/ai/teemoon/app/AddKeysScreen.kt").readLines()
        assertTrue(page.single { it.contains("class FoundKeys(") }.contains("catalog: EndpointProbe.Catalog = app.probeCatalog()"))
        assertTrue(page.single { it.contains("= AddKeysModel(") }.contains("AddKeysModel(catalog)"))
    }

    // The seeded launch's wire (UiTestKeyWire, src/seeding)

    /** The live wire, recording what reached it. Everything it is asked says "yes": a stand-in key that got here would be saved. */
    private val reached = ArrayList<String>()
    private val yes = EndpointModelCatalog.ProbeResult.Connected(listOf(KnownModel("m", "m", "", "")))
    private val live = EndpointProbe.Catalog(
        detectKind = { reached += "kind $it"; LocalServerKind.UNKNOWN }, listOllama = { reached += "ollama $it"; yes }, listLMStudio = { reached += "lm studio $it"; yes },
        liveCatalog = { _, base, _, _ -> reached += "list $base"; yes }, loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() },
        validateKey = { _, e -> reached += "validate $e"; ProviderKeyValidator.ValidationResult.SUCCESS }, checkModels = { base, _, _ -> reached += "check $base"; yes },
        checkAttestation = { url, _ -> reached += "report $url"; 200 }, checkKeyStatus = { url, _ -> reached += "status $url"; 200 }, checkMessagesKey = { url, _ -> reached += "messages $url"; 200 },
        checkWireKey = { url, _ -> reached += "wire $url"; 400 to ByteArray(0) },
        askServer = { base, _, known, header -> reached += "server $base"; ServerApi.Answer(known, header, yes) })

    private class FormStore : AddEditProviderModel.Store {
        override var providers: List<Provider> = emptyList()
        override var currentProviderID: String? = null
        val keys = HashMap<String, String>()
        override fun credential(provider: Provider) = keys[provider.id] ?: ""
        override fun credential(endpoint: String): String? = null
        override fun addProvider(provider: Provider): String { providers = providers + provider; return provider.id }
        override fun updateProvider(provider: Provider) {}
        override fun removeProvider(provider: Provider) {}
        override fun setCredential(apiKey: String, providerID: String) { keys[providerID] = apiKey }
    }
    private fun form(preset: Provider, wire: EndpointProbe.Catalog, store: FormStore = FormStore()) =
        AddEditProviderModel(AddEditProviderModel.Mode.Add, initialKey = "uitest-${preset.id}-key-0123456789", initialPreset = preset).apply { this.store = store; probeCatalog = wire; loadInitialValues() }

    /** Every provider with a key check, its form's save and its model list: the journey's key is refused, and nothing reached the wire. */
    @Test fun aSeededLaunchsKeyNeverReachesAProvider() = runBlocking {
        val wire = UiTestKeyWire.catalog(live, nearStatus = null, liveRun = false)
        for (preset in listOf(Provider.nearAI, Provider.fireworks, Provider.grok, Provider.openRouter)) {
            val store = FormStore(); val f = form(preset, wire, store)
            assertFalse(preset.name, f.saveChecked())
            assertTrue("${preset.name}: a stand-in key was saved", store.providers.isEmpty() && store.keys.isEmpty())
            // near.ai's list is UiTestModelsFixture's fixed body, whose rows look up near.ai's public endpoints directory (no key):
            // not asked on the JVM, where no test resolves a live host
            if (preset.id != Provider.nearAI.id) { f.probe(userInitiated = true); f.startingModelDoor()?.liveLoader?.invoke() }
        }
        // a custom server, which is asked its own way
        val custom = AddEditProviderModel(AddEditProviderModel.Mode.Add, startsCustom = true, customStart = AddEditProviderModel.CustomStart.CLOUD_KEY)
            .apply { store = FormStore(); probeCatalog = wire; loadInitialValues(); endpointEdited("api.example.com/v1"); enterKey("uitest-custom-key"); name = "x"; model = "m" }
        custom.probe(userInitiated = true); assertTrue(custom.keyRefused); assertFalse(custom.saveChecked())
        // the send-time key card
        val card = KeyFixModel(KeyFixModel.Kind.REJECTED, Provider.fireworks.copy(id = "fw"), wire).also { it.key = "uitest-fireworks-key" }
        val cardStore = object : KeyFixModel.Store {
            val saved = ArrayList<String>()
            override fun setCredential(apiKey: String, providerID: String) { saved += apiKey }
            override val currentProviderID: String? = "fw"
            override fun activeKeyChanged() {}
            override fun stands(provider: Provider) = true
        }
        assertFalse(card.save(cardStore)); assertTrue(card.rejected); assertTrue(cardStore.saved.isEmpty())
        // autodetect keys
        val several = AddKeysModel(wire).also { it.store = object : AddKeysModel.Store { override fun credential(endpoint: String): String? = null; override fun connect(preset: Provider, apiKey: String) {} } }
        several.paste("OPENROUTER_API_KEY=sk-or-v1-0a1b2c3d4e5f60718293a4b5c6d7e8f9\nFIREWORKS_API_KEY=fw_TESTtestTESTtest0123456789ab\n")
        assertEquals(2, several.rows.size)
        several.checkAll()
        assertEquals("both refused: none is left to save", 0, several.saveCount)
        assertEquals("a stand-in key reached a provider", emptyList<String>(), reached)
    }

    /** near.ai's save check is answered with the journey's seeded status, still without the wire. */
    @Test fun aSeededNearAIStatusAnswersItsCheck() = runBlocking {
        val store = FormStore(); val f = form(Provider.nearAI, UiTestKeyWire.catalog(live, nearStatus = 200, liveRun = false), store)
        assertTrue(f.saveChecked()); assertEquals(1, store.providers.size)
        assertEquals(emptyList<String>(), reached)
    }

    /** The journey's own server (the fake SSE server on loopback, a home box) is asked as ever. */
    @Test fun aPrivateHostIsTheJourneysOwnServer() = runBlocking {
        val f = AddEditProviderModel(AddEditProviderModel.Mode.Add, startsCustom = true, customStart = AddEditProviderModel.CustomStart.COMPUTER).apply {
            store = FormStore(); probeCatalog = UiTestKeyWire.catalog(live, nearStatus = null, liveRun = false); loadInitialValues() }
        f.endpointEdited("127.0.0.1:8099/v1"); f.apiKey = "uitest-bad-key"; f.probe(userInitiated = true)
        assertEquals(AddEditProviderModel.ConnState.Connected, f.conn)
        assertTrue(f.saveChecked())
        // a typed key is also tried on the server's send path (SaveKeyProbe.wireKeyCheck), by "connect" and by the save
        assertEquals(listOf("kind http://127.0.0.1:8099/v1", "list http://127.0.0.1:8099/v1", "wire http://127.0.0.1:8099/v1/chat/completions", "check http://127.0.0.1:8099/v1", "wire http://127.0.0.1:8099/v1/chat/completions"), reached)
    }

    /** The live suite types real keys on purpose: its wire is the live one, with only a seeded near.ai status in the way. */
    @Test fun theLiveSuiteKeepsTheLiveWire() = runBlocking {
        assertTrue(form(Provider.fireworks, UiTestKeyWire.catalog(live, nearStatus = null, liveRun = true)).saveChecked())
        assertEquals(listOf("check https://api.fireworks.ai/inference/v1"), reached)
        reached.clear()
        assertTrue(form(Provider.nearAI, UiTestKeyWire.catalog(live, nearStatus = 200, liveRun = true)).saveChecked())
        assertEquals(emptyList<String>(), reached)
    }
}
