// android-first: iOS port pending (1.2.2)
//
// The add forms of 1.2.2 (the maintainer's call, 2026-12-22): a known provider asks for its key first, a computer and a custom
// server for an address; what is under "advanced" never hides the host a key goes to or the http warning. Words are DRAFT.
package ai.teemoon.providers

import ai.teemoon.providers.AddEditProviderModel.ConnState
import ai.teemoon.providers.AddEditProviderModel.CustomStart
import ai.teemoon.providers.AddEditProviderModel.Form
import ai.teemoon.providers.AddEditProviderModel.Mode
import ai.teemoon.providers.HostKeyWire.Companion.listing
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddFormsTest {
    private class Store : AddEditProviderModel.Store {
        override var providers: List<Provider> = emptyList()
        override var currentProviderID: String? = null
        val keys = HashMap<String, String>()
        override fun credential(provider: Provider) = keys[provider.id] ?: ""
        override fun credential(endpoint: String): String? = null
        override fun addProvider(provider: Provider): String { providers = providers + provider; return provider.id }
        override fun updateProvider(provider: Provider) { providers = providers.map { if (it.id == provider.id) provider else it } }
        override fun removeProvider(provider: Provider) {}
        override fun setCredential(apiKey: String, providerID: String) { keys[providerID] = apiKey }
    }
    private val listed = ArrayList<Pair<String?, String>>()
    private fun catalog(answer: EndpointModelCatalog.ProbeResult) = HostKeyWire(emptyMap()).catalog.copy(
        detectKind = { LocalServerKind.UNKNOWN }).listing { host, _, key -> listed += host to key; answer }
    private fun connected(vararg ids: String) = EndpointModelCatalog.ProbeResult.Connected(ids.map { KnownModel(it, it, "", "") })
    private fun failed(kind: EndpointModelCatalog.FailureKind) = EndpointModelCatalog.ProbeResult.Failed(kind)

    private fun key(preset: Provider) = AddEditProviderModel(Mode.Add, initialPreset = preset).apply { store = Store(); loadInitialValues() }
    private fun custom(answer: EndpointModelCatalog.ProbeResult = connected("m1"), start: CustomStart = CustomStart.CLOUD_KEY) =
        AddEditProviderModel(Mode.Add, startsCustom = true, customStart = start).apply { store = Store(); probeCatalog = catalog(answer); loadInitialValues() }

    @Test fun eachAddHasItsOwnFormAndAnEditKeepsTheFullOne() {
        assertEquals(Form.PROVIDER_KEY, key(Provider.nearAI).form)
        assertEquals(Form.COMPUTER, custom(start = CustomStart.COMPUTER).form)
        assertEquals(Form.CUSTOM_SERVER, custom().form)
        assertEquals("custom server", CustomStart.CLOUD_KEY.title)
        for (p in Provider.presets + Provider(id = "box", name = "box", endpoint = "http://192.168.1.20:11434/v1", model = "m", requiresAPIKey = false))
            assertEquals(p.name, Form.FULL, AddEditProviderModel(Mode.Edit(p)).form)
    }

    // The key form

    @Test fun theFooterNamesTheOneHostTheKeyGoesTo() {
        val f = key(Provider.nearAI)
        assertEquals("encrypted by the Android keystore. sent only to cloud-api.near.ai.", f.keyFooter)
        f.endpointEdited("glm.completions.near.ai/v1/chat/completions")
        assertEquals("changed under advanced, said on the main form", "encrypted by the Android keystore. sent only to glm.completions.near.ai.", f.keyFooter)
        for (p in Provider.presets) assertTrue(p.name, key(p).keyFooter.endsWith("sent only to ${Provider.parsedHost(p.endpoint)}."))
    }

    @Test fun saveWaitsForTheKey() {
        val f = key(Provider.nearAI)
        assertFalse(f.canTapSave); f.apiKey = "  "; assertFalse(f.canTapSave)
        f.apiKey = "sk-0123456789abcdef0123456789"; assertTrue(f.canTapSave)
    }

    @Test fun aRejectedKeyIsOneMessageAndSaysNothingWasSaved() = runBlocking {
        val f = key(Provider.nearAI).apply { probeCatalog = HostKeyWire(emptyMap()).catalog.copy(checkAttestation = { _, _ -> 401 }); apiKey = "sk-bad0123456789abcdef0123" }
        assertFalse(f.saveChecked())
        assertTrue(f.showsRejectedChecklist)
        assertEquals("near.ai rejected this key", KeyAddCopy.rejectedTitle(f.providerWord))
        assertEquals("check that you copied the full near.ai key and that it's still active.", f.rejectedTips)
        assertEquals("nothing was saved. this key was sent only to cloud-api.near.ai.", f.keyFooter)
        assertTrue((f.store as Store).keys.isEmpty())
        assertNull("not said twice", f.connectFailure)
    }

    @Test fun theArticleFitsTheName() {
        assertEquals("get a near.ai key", FirstRunScreensCopy.getKey("near.ai")); assertEquals("get an anthropic key", FirstRunScreensCopy.getKey("anthropic")); assertEquals("get an nvidia key", FirstRunScreensCopy.getKey("nvidia")); assertEquals("get an openrouter key", FirstRunScreensCopy.getKey("openrouter"))
    }

    @Test fun everyKeyedProviderOpensItsOwnKeyPage() {
        Provider.presets.forEach { p -> assertNotNull("${p.name}: its key page", key(p).providerConsoleURL) }
    }

    @Test fun theModelRowNamesTheStartingModel() {
        val f = key(Provider.nearAI)
        assertTrue(f.showsStartingModel); assertEquals("a name, not an id, before any list has answered", "deepseek v4.1 flash 1214", f.startingModelName)
        assertEquals("kimi k3", key(Provider.fireworks).startingModelName)
        f.pickStartingModel(KnownModel("deepseek-ai/deepseek-v4", "DeepSeek V4", "", ""))
        assertEquals("deepseek v4", f.startingModelName); assertEquals("deepseek-ai/deepseek-v4", f.model)
        assertFalse("a fixed answer has no model to pick", key(Provider.braveAnswers).showsStartingModel)
    }

    /** The browser asks with the typed key, its own provider only; nothing reaches the saved lists until the form is saved. */
    @Test fun theModelBrowserAsksThisProviderAndRecordsNothing() = runBlocking {
        val f = key(Provider.fireworks).apply { probeCatalog = catalog(connected("a", "b")); apiKey = "fw_TESTtestTESTtest0123456789ab" }
        val door = f.startingModelDoor()!!
        assertTrue(listed.isEmpty())
        assertEquals(listOf("a", "b"), door.liveLoader!!()!!.map { it.id })
        assertEquals(listOf<Pair<String?, String>>("api.fireworks.ai" to "fw_TESTtestTESTtest0123456789ab"), listed)
        assertEquals("the form holds it, for its save", listOf("a", "b"), f.fetchedModels.map { it.id })
        assertNotNull(f.startingModelName)
        for (p in listOf(Provider.nearAI, Provider.grok, Provider.anthropic)) assertEquals("the form's list is titled with its provider", p.name.lowercase(), key(p).startingModelDoor()?.title)
        assertTrue("near.ai's tiers show", key(Provider.nearAI).startingModelDoor()!!.showsConfidentialityTags)
        assertFalse("and an unknown id is never offered there", key(Provider.nearAI).startingModelDoor()!!.allowsCustomID)
    }

    // Connect a computer

    @Test fun theHttpWarningStaysWhileItIsHttp() {
        val f = custom(start = CustomStart.COMPUTER)
        val warning = "HTTP isn't encrypted. use it only on a trusted network."
        assertEquals(warning, f.addressFooter)
        f.endpointEdited("192.168.1.20"); f.localKind = LocalServerKind.OLLAMA; f.fetchedModels = listOf(KnownModel("m", "m", "", "")); f.conn = ConnState.Connected
        assertEquals("connected to ollama.\n$warning", f.addressFooter)
        f.apiKey = "secret-token"
        assertEquals("connected to ollama.\n$warning\nencrypted by the Android keystore. sent only to 192.168.1.20.", f.addressFooter)
        f.switchScheme(EndpointScheme.HTTPS)
        assertEquals("encrypted by the Android keystore. sent only to 192.168.1.20.", f.addressFooter)
    }

    @Test fun anotherAddressForgetsWhatTheLastOneAnswered() = runBlocking {
        val f = custom(connected("gemma4:e4b"), CustomStart.COMPUTER)
        f.endpointEdited("192.168.1.20"); f.probe(userInitiated = true)
        assertEquals("gemma4:e4b", f.model); assertTrue(f.canTapSave)
        f.endpointEdited("192.168.1.21")
        assertEquals(ConnState.Idle, f.conn); assertTrue(f.fetchedModels.isEmpty()); assertEquals("", f.model); assertFalse(f.canTapSave)
        f.probe(userInitiated = true); f.pickEngine(ComputerEngine.LM_STUDIO)
        assertEquals("another port is another server", ConnState.Idle, f.conn); assertFalse(f.canTapSave)
    }

    @Test fun aServerThatWantsAKeySaysSo() = runBlocking {
        val f = custom(failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED), CustomStart.COMPUTER)
        f.endpointEdited("192.168.1.20"); f.probe(userInitiated = true)
        assertTrue(f.serverNeedsKey); assertNull(f.connectFailure)
        f.apiKey = "wrong-token"; f.probe(userInitiated = true)
        assertFalse(f.serverNeedsKey); assertTrue(f.keyRefused); assertNull(f.connectFailure)
    }

    @Test fun aServerWithNoModelListTakesOneByHand() = runBlocking {
        val f = custom(failed(EndpointModelCatalog.FailureKind.NO_MODELS_ENDPOINT))
        f.endpointEdited("api.example.com/v1"); assertFalse(f.asksForModelByHand)
        f.probe(userInitiated = true)
        assertTrue(f.asksForModelByHand); assertNotNull(f.connectFailure)
        val g = custom(failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING), CustomStart.COMPUTER)
        g.endpointEdited("192.168.1.20"); g.probe(userInitiated = true)
        assertFalse("nothing is there to have a model", g.asksForModelByHand)
    }

    // Custom server

    @Test fun aCustomServerMayTakeNoKeyAndStaysSoWhenEdited() = runBlocking {
        val f = custom()
        assertEquals("any server with an OpenAI-style or Anthropic-style API.", f.addressFooter)
        f.endpointEdited("api.example.com/v1"); f.probe(userInitiated = true)
        assertFalse(f.missingRequiredKey); assertTrue(f.canTapSave); assertTrue(f.saveChecked())
        val saved = (f.store as Store).providers.single()
        assertFalse(saved.requiresAPIKey)
        val edit = AddEditProviderModel(Mode.Edit(saved)).apply { store = f.store; loadInitialValues() }
        assertFalse("its own save must not refuse it", edit.missingRequiredKey); assertTrue(edit.save())
        edit.apiKey = "added-later"; assertTrue(edit.requiresAPIKey)
    }

    @Test fun aKnownProvidersHostStillNeedsItsKeyHoweverItIsTyped() = runBlocking {
        for (typed in listOf("cloud-api.near.ai/v1", "cloud-api.near.ai/v1/messages", "api.x.ai/v1", "https://api.fireworks.ai/inference/v1")) {
            val f = custom(); f.endpointEdited(typed); f.name = "x"; f.model = "m"
            assertTrue(typed, f.missingRequiredKey); assertFalse(typed, f.save()); assertTrue(typed, (f.store as Store).providers.isEmpty())
        }
        val needs = custom(failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)); needs.endpointEdited("api.example.com/v1"); needs.probe(userInitiated = true)
        assertTrue("it said so", needs.missingRequiredKey)
    }

    /** At rest a key is its first few and last four characters; a short one shows none. */
    @Test fun theMask() {
        assertEquals("sk-9f2…c81a", KeyMask.masked("sk-9f2TESTtestTESTtestTESTc81a"))
        assertEquals("••••••••", KeyMask.masked("sk-9f2c81a12"))
        assertEquals("a 20-character key is not half shown", "…c81a", KeyMask.masked("sk-9f2TESTtestTEc81a"))
        assertEquals("•••", KeyMask.masked("abc")); assertEquals("", KeyMask.masked(""))
    }
}
