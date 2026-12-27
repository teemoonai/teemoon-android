// android-first: iOS port pending (1.2.2)
//
// The security review of the 1.2.2 add forms (2026-12-22): where a key on a form may go, when it may be saved, and what the
// footer says about it. Each case here failed before its fix.
package ai.teemoon.providers

import ai.teemoon.providers.AddEditProviderModel.ConnState
import ai.teemoon.providers.AddEditProviderModel.CustomStart
import ai.teemoon.providers.AddEditProviderModel.Mode
import ai.teemoon.providers.HostKeyWire.Companion.listing
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddFormsKeyReviewTest {
    private class Store(override var providers: List<Provider> = emptyList(), val saved: Map<String, String> = emptyMap()) : AddEditProviderModel.Store {
        override var currentProviderID: String? = null
        val keys = HashMap<String, String>()
        override fun credential(provider: Provider) = keys[provider.id] ?: ""
        override fun credential(endpoint: String): String? = saved[endpoint]
        override fun addProvider(provider: Provider): String { providers = providers + provider; return provider.id }
        override fun updateProvider(provider: Provider) { providers = providers.map { if (it.id == provider.id) provider else it } }
        override fun removeProvider(provider: Provider) {}
        override fun setCredential(apiKey: String, providerID: String) { keys[providerID] = apiKey }
    }

    /** Every list request: the base asked and the key it carried. */
    private val listed = ArrayList<Pair<String, String>>()
    private fun catalog(answer: () -> EndpointModelCatalog.ProbeResult) = HostKeyWire(emptyMap()).catalog.copy(
        detectKind = { LocalServerKind.UNKNOWN }).listing { _, base, key -> listed += base to key; answer() }
    private fun connected(vararg ids: String) = EndpointModelCatalog.ProbeResult.Connected(ids.map { KnownModel(it, it, "", "") })
    private fun failed(kind: EndpointModelCatalog.FailureKind) = EndpointModelCatalog.ProbeResult.Failed(kind)
    private fun form(start: CustomStart, store: Store = Store(), answer: () -> EndpointModelCatalog.ProbeResult = { connected("m1") }) =
        AddEditProviderModel(Mode.Add, startsCustom = true, customStart = start).apply { this.store = store; probeCatalog = catalog(answer); loadInitialValues() }

    // A saved key a suggestion brought

    private val box = Provider(id = "box", name = "box", endpoint = "http://192.168.1.5:8000/v1/chat/completions", model = "m", requiresAPIKey = true)
    private fun withSavedBox(start: CustomStart = CustomStart.COMPUTER) = form(start, Store(listOf(box), mapOf(box.endpoint to "saved-box-key")))

    /**
     * Picking a saved address brings its saved key onto the form (the computer form keeps the key under "advanced", closed).
     * It was that server's key: an address edited to another server asked it with the first one's key.
     */
    @Test fun aSavedKeyASuggestionBroughtDoesNotFollowTheAddressToAnotherServer() = runBlocking {
        val f = withSavedBox()
        f.endpointEdited("192.168")
        f.applySuggestion(f.endpointSuggestions.single())
        assertEquals("saved-box-key", f.apiKey)
        f.endpointEdited("192.168.1.9:8000/v1/chat/completions")
        assertEquals("another host: the saved key stays behind", "", f.apiKey)
        f.probe(userInitiated = true)
        assertEquals(listOf("http://192.168.1.9:8000/v1" to ""), listed)
    }

    /** protects: a setup's own saved key goes only to its server: an edited address is not asked with it before the save, to another own machine it follows on that tap, and it is back when the address is (2026-12-27). */
    @Test fun aSetupsSavedKeyDoesNotFollowTheAddressByItself(): Unit = runBlocking {
        fun edit() = Store(listOf(box)).let { s -> s.keys["box"] = "saved-box-key"; AddEditProviderModel(Mode.Edit(box)).apply { store = s; probeCatalog = catalog { connected("m") }.copy(checkWireKey = { _, _ -> 400 to ByteArray(0) }, checkModels = { _, _, _ -> connected("m") }); loadInitialValues() } }
        val f = edit(); assertEquals("saved-box-key", f.apiKey)
        for (to in listOf("192.168.1.9:8000/v1", "evil.example/v1", "192.168.1.5:9000/v1")) { f.endpointEdited(to); assertEquals(to, "", f.apiKey); f.probe(userInitiated = true) }
        assertTrue("$listed", listed.all { it.second.isEmpty() }); f.endpointEdited("192.168.1.5:8000/v1"); assertEquals("the address is back, and so is its key", "saved-box-key", f.apiKey)
        listed.clear(); f.endpointEdited("192.168.1.9:8000/v1"); assertTrue(f.saveChecked()); assertEquals("saved-box-key", (f.store as Store).keys["box"])
        edit().also { it.endpointEdited("http://192.168.1.9:8000/v1"); it.enterKey("typed-one"); assertTrue(it.save()); assertEquals("the user's own", "typed-one", (it.store as Store).keys["box"]) }
        edit().also { it.endpointEdited("https://llm.example.org/v1"); assertFalse(it.saveChecked()); assertEquals("nothing is lost", "saved-box-key", (it.store as Store).keys["box"]) }
    }

    @Test fun anotherPortOrSchemeIsAnotherServerToo() {
        val port = withSavedBox(); port.endpointEdited("192.168"); port.applySuggestion(port.endpointSuggestions.single())
        port.endpointEdited("192.168.1.5:9000/v1/chat/completions")
        assertEquals("", port.apiKey)
        val scheme = withSavedBox(CustomStart.CLOUD_KEY); scheme.endpointEdited("192.168"); scheme.applySuggestion(scheme.endpointSuggestions.single())
        assertEquals("saved-box-key", scheme.apiKey)
        scheme.switchScheme(EndpointScheme.HTTPS)
        assertEquals("", scheme.apiKey)
    }

    @Test fun theBroughtKeyStaysWhileTheServerIsTheSameAndATypedKeyAlways() = runBlocking {
        val f = withSavedBox(); f.endpointEdited("192.168"); f.applySuggestion(f.endpointSuggestions.single())
        f.endpointEdited("192.168.1.5:8000/v1")
        assertEquals("the same server, another path", "saved-box-key", f.apiKey)
        f.probe(userInitiated = true)
        assertEquals(listOf("http://192.168.1.5:8000/v1" to "saved-box-key"), listed)
        // a key the user typed is theirs to send where they type
        val typed = withSavedBox(); typed.apiKey = "typed-here"
        typed.endpointEdited("192.168"); typed.applySuggestion(typed.endpointSuggestions.single())
        assertEquals("never overwritten", "typed-here", typed.apiKey)
        typed.endpointEdited("192.168.1.9:8000"); assertEquals("typed-here", typed.apiKey)
        // and one typed over the brought key is the user's too
        val over = withSavedBox(); over.endpointEdited("192.168"); over.applySuggestion(over.endpointSuggestions.single())
        over.apiKey = "another-key"; over.endpointEdited("192.168.1.9:8000"); assertEquals("another-key", over.apiKey)
    }

    // Save without checking

    /** "save without checking" is for a key nobody answered about. Once the server has refused it, it is not offered and does not save. */
    @Test fun aKeyTheServerRefusedIsNotSavedUnchecked() = runBlocking {
        var answer: EndpointModelCatalog.ProbeResult = connected("m1")
        val f = form(CustomStart.CLOUD_KEY) { answer }
        f.endpointEdited("api.example.com/v1"); f.apiKey = "token-0123456789"; f.probe(userInitiated = true)
        assertEquals(ConnState.Connected, f.conn)
        answer = failed(EndpointModelCatalog.FailureKind.OFFLINE)
        assertFalse("the check is offline: nothing is saved", f.saveChecked())
        assertTrue(f.couldNotCheckKey); assertTrue(f.canSaveUnchecked)
        answer = failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)
        f.probe(userInitiated = true)
        assertTrue(f.keyRefused)
        assertFalse("refused is not unchecked", f.couldNotCheckKey); assertFalse(f.canSaveUnchecked)
        assertFalse(f.saveWithoutChecking())
        assertTrue((f.store as Store).providers.isEmpty()); assertTrue((f.store as Store).keys.isEmpty())
    }

    // The footer

    /** "stored in the android keystore" was said under a key the server had just refused, and under one that couldn't be checked. */
    @Test fun theFooterNeverSaysStoredWhenNothingWas() = runBlocking {
        val refused = form(CustomStart.COMPUTER) { failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED) }
        refused.endpointEdited("192.168.1.20"); refused.apiKey = "wrong-token"; refused.probe(userInitiated = true)
        assertTrue(refused.keyRefused)
        assertEquals("nothing was saved. this key was sent only to 192.168.1.20.", refused.keyFooter)
        assertFalse(refused.addressFooter.contains("stored"))

        var answer: EndpointModelCatalog.ProbeResult = connected("m1")
        val unchecked = form(CustomStart.CLOUD_KEY) { answer }
        unchecked.endpointEdited("api.example.com/v1"); unchecked.apiKey = "token-0123456789"; unchecked.probe(userInitiated = true)
        answer = failed(EndpointModelCatalog.FailureKind.OFFLINE)
        assertFalse(unchecked.saveChecked()); assertTrue(unchecked.couldNotCheckKey)
        assertEquals("nothing was saved. this key was sent only to api.example.com.", unchecked.keyFooter)
        unchecked.apiKey = "token-0123456789-fixed"
        assertEquals("an edited key is a new one", "encrypted by the Android keystore. sent only to api.example.com.", unchecked.keyFooter)
    }

    // An address with a name and password in it

    /** `name:password@host` has a colon and no port: the engine's port was not added (port 80 was asked), and a pick cut the address to `name`. */
    @Test fun aColonBeforeTheHostIsNotAPort() {
        val f = form(CustomStart.COMPUTER)
        f.endpointEdited("me:secret@192.168.1.20")
        assertEquals(11434, f.filledPort)
        assertEquals("192.168.1.20", f.fullEndpointURL!!.host); assertEquals(11434, f.fullEndpointURL!!.port)
        f.pickEngine(ComputerEngine.LM_STUDIO)
        assertEquals("me:secret@192.168.1.20", f.endpointHost); assertEquals(1234, f.fullEndpointURL!!.port)
        val typed = form(CustomStart.COMPUTER)
        typed.endpointEdited("me:secret@192.168.1.20:9999"); assertNull(typed.filledPort)
        typed.pickEngine(ComputerEngine.LM_STUDIO)
        assertEquals("the typed port gives way, the host stays", "me:secret@192.168.1.20", typed.endpointHost)
        assertEquals("192.168.1.20", typed.fullEndpointURL!!.host); assertEquals(1234, typed.fullEndpointURL!!.port)
    }
}
