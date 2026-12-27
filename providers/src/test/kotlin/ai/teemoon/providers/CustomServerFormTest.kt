// android-first: iOS port pending (1.2.2)
//
// Anthropic is not a listed provider, and the custom server form takes either API without asking (the maintainer's call, 2026-12-22).
// The form's rules, over a fake wire; what goes out on a real one is inference's CustomServerApiWireTest.
package ai.teemoon.providers

import ai.teemoon.providers.AddEditProviderModel.CustomStart
import ai.teemoon.providers.AddEditProviderModel.Form
import ai.teemoon.providers.AddEditProviderModel.Mode
import ai.teemoon.providers.HostKeyWire.Companion.ANT
import ai.teemoon.providers.Provider.WireFormat
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CustomServerFormTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Store(override var providers: List<Provider> = emptyList(), val keys: HashMap<String, String> = HashMap()) : AddEditProviderModel.Store {
        override var currentProviderID: String? = null
        override fun credential(provider: Provider) = keys[provider.id] ?: ""
        override fun credential(endpoint: String): String? = null
        override fun addProvider(provider: Provider): String { providers = providers + provider; return provider.id }
        override fun updateProvider(provider: Provider) { providers = providers.map { if (it.id == provider.id) provider else it } }
        override fun removeProvider(provider: Provider) {}
        override fun setCredential(apiKey: String, providerID: String) { keys[providerID] = apiKey }
    }

    /** One ask of a custom server: its base, its key, what was already known, and the header tried first. */
    private data class Ask(val base: String, val key: String, val known: WireFormat?, val header: String?)
    private val asks = ArrayList<Ask>()
    private val rows = EndpointModelCatalog.ProbeResult.Connected(listOf(KnownModel("m1", "m1", "", "")))
    private fun failed(kind: EndpointModelCatalog.FailureKind) = EndpointModelCatalog.ProbeResult.Failed(kind)
    private fun wire(answer: (Ask) -> ServerApi.Answer) = HostKeyWire(emptyMap()).catalog.copy(
        askServer = { base, key, known, header -> Ask(base, key, known, header).let { asks += it; answer(it) } })
    private fun says(api: WireFormat, header: String? = null) = { _: Ask -> ServerApi.Answer(api, header, rows) }

    private fun form(mode: Mode = Mode.Add, store: Store = Store(), answer: (Ask) -> ServerApi.Answer = says(WireFormat.OPENAI_CHAT)) =
        AddEditProviderModel(mode, startsCustom = true, customStart = CustomStart.CLOUD_KEY).apply { this.store = store; probeCatalog = wire(answer); loadInitialValues() }
    private val AddEditProviderModel.saved get() = (store as Store).providers.single()

    // Anthropic is in no list, and still known

    @Test fun anthropicIsInNoListToPickFrom() {
        assertTrue(Provider.presets.none { it.name.contains("anthropic", ignoreCase = true) || Provider.isAnthropicHost(Provider.parsedHost(it.endpoint)) })
        assertFalse(FirstRunScreensCopy.CLOUD_ROW_CAPTION.contains("anthropic"))
        assertTrue(AddKeyEntry.allChoices.none { it is AddKeyEntry.Choice.Service && it.service.word == "anthropic" })
        assertEquals("near.ai, grok, openrouter and more", FirstRunScreensCopy.CLOUD_ROW_CAPTION)
    }

    @Test fun anAnthropicKeyFillsInItsAddressOnlyWhileThereIsNone() = runBlocking {
        for (pasted in listOf(ANT, "ANTHROPIC_API_KEY=$ANT", "export ANTHROPIC_API_KEY=\"$ANT\"\n")) {
            val f = form(); f.paste(pasted)
            assertEquals(pasted, "api.anthropic.com/v1/messages", f.endpointHost); assertEquals(EndpointScheme.HTTPS, f.scheme)
            assertEquals(pasted, ANT, f.apiKey); assertEquals("anthropic", f.name)
            assertTrue("filled in, never asked", asks.isEmpty())
            f.probe(userInitiated = true); assertTrue(f.saveChecked())
            assertEquals("https://api.anthropic.com/v1/messages", f.saved.endpoint); assertEquals("anthropic", f.saved.name)
            assertEquals(setOf("https://api.anthropic.com/v1"), asks.map { it.base }.toSet()); asks.clear()
        }
        val typed = form(); typed.endpointEdited("api.example.com/v1"); typed.paste(ANT)
        assertEquals("an address the user typed is theirs", "api.example.com/v1", typed.endpointHost)
        val other = form(); other.paste(HostKeyWire.OR1); assertEquals("only an anthropic key", "", other.endpointHost); assertEquals(HostKeyWire.OR1, other.apiKey)
        val computer = AddEditProviderModel(Mode.Add, startsCustom = true).apply { store = Store(); loadInitialValues() }
        computer.paste(ANT); assertEquals("only this form", "", computer.endpointHost)
    }

    /** The config a beta wrote from its "Anthropic" preset, read from disk: it answers as before, and is edited in the custom server form. */
    @Test fun aSetupSavedFromTheBetasPresetKeepsWorkingAndOpensInTheCustomServerForm() = runBlocking {
        val file = File(tmp.root, "providers.json").apply { writeText("""{"version":2,"servers":[{"id":"ant","name":"Anthropic","endpoint":"https://api.anthropic.com/v1/messages",
            "kind":"openaiCompatible","requiresAPIKey":true,"supportsModelBrowsing":true,"activeModelID":"claude-opus-5-5"}],
            "equipped":[{"id":"r1","serverID":"ant","modelID":"claude-opus-5-5","addedAt":1},{"id":"r2","serverID":"ant","modelID":"claude-haiku-5-5","addedAt":2}],"currentEquippedID":"r1"}""") }
        val config = ConfigStore(file); assertTrue(config.load() is ConfigLoad.Ok)
        val p = config.snapshot.providers.single()
        assertEquals("the chats' place", "ant" to "claude-opus-5-5", config.snapshot.selectedProviderId to p.model)
        assertEquals("https://api.anthropic.com/v1/messages", p.chatCompletionsUrl); assertEquals(WireFormat.ANTHROPIC_MESSAGES, p.wireFormat)
        assertEquals("anthropic", p.canonicalName); assertNull(p.apiChoice)
        assertEquals("its key page is still one tap away", Provider.anthropic.signupURL, p.consoleURL)
        val policy = WhereGetPolicy(null, listOf(p), true, emptyMap(), { "k" }, { "k" })
        assertTrue("its models can still be browsed, from its own row", policy.canBrowse(p) && policy.isCustom(p))

        val store = Store(listOf(p), hashMapOf("ant" to ANT))
        val f = form(Mode.Edit(p), store, says(WireFormat.ANTHROPIC_MESSAGES))
        assertEquals(Form.CUSTOM_SERVER, f.form)
        assertEquals(listOf("Anthropic", "api.anthropic.com/v1/messages", ANT, "claude-opus-5-5"), listOf(f.name, f.endpointHost, f.apiKey, f.model))
        assertTrue("its key is still needed", f.also { it.apiKey = "" }.missingRequiredKey); f.apiKey = ANT
        assertTrue(f.saveChecked())
        assertEquals("an unchanged save changes nothing", p, f.saved.copy(equippedModels = p.equippedModels)); assertEquals(ANT, store.keys["ant"])
        // autodetect replacing its key keeps the model it was running
        val replaced = ProviderHealing.addProvider(listOf(p), Provider.anthropic.copy(id = "new"), "ant").providers.single()
        assertEquals("ant" to "claude-opus-5-5", replaced.id to replaced.model); assertEquals(p.equipped, replaced.equipped)
    }

    /**
     * protects: "none may lose its key or model, or silently change the API it sends with" (the maintainer's rules for this change,
     * 2026-12-22), for every shape a 1.2.1 or 1.2.2 beta install can hold besides the beta's preset above: a custom server at Anthropic's
     * address, 1.2.1's `api.anthropic.com/v1/chat/completions` (chat completions with Bearer, which the beta's host rule had turned
     * into Messages), a config with no `apiChoice`, and one whose word this build does not know. Read from disk, then opened and saved
     * unchanged in the form.
     */
    @Test fun everyStoredShapeKeepsItsKeyItsModelAndItsApi() = runBlocking {
        data class Shape(val what: String, val endpoint: String, val extra: String, val wire: WireFormat, val url: String)
        for (shape in listOf(
            Shape("a custom server at anthropic's address", "https://api.anthropic.com/v1/messages", "", WireFormat.ANTHROPIC_MESSAGES, "https://api.anthropic.com/v1/messages"),
            Shape("1.2.1's anthropic address", "https://api.anthropic.com/v1/chat/completions", "", WireFormat.OPENAI_CHAT, "https://api.anthropic.com/v1/chat/completions"),
            Shape("a gateway found to speak chat completions", "https://gw.example.com/v1/chat/completions", "", WireFormat.OPENAI_CHAT, "https://gw.example.com/v1/chat/completions"),
            Shape("a gateway on messages", "https://gw.example.com/v1/messages", "", WireFormat.ANTHROPIC_MESSAGES, "https://gw.example.com/v1/messages"),
            Shape("a word this build does not know", "https://gw.example.com/v1/chat/completions", ""","apiChoice":"responses"""", WireFormat.OPENAI_CHAT, "https://gw.example.com/v1/chat/completions"),
            Shape("a choice", "https://api.anthropic.com/v1/chat/completions", ""","apiChoice":"chat-completions"""", WireFormat.OPENAI_CHAT, "https://api.anthropic.com/v1/chat/completions"),
        )) {
            val file = File(tmp.root, "${shape.what.hashCode()}.json").apply { writeText("""{"version":2,"servers":[{"id":"s","name":"mine","endpoint":"${shape.endpoint}",
                "kind":"openaiCompatible","requiresAPIKey":true,"activeModelID":"model-a"${shape.extra}}],
                "equipped":[{"id":"r1","serverID":"s","modelID":"model-a","addedAt":1},{"id":"r2","serverID":"s","modelID":"model-b","addedAt":2}],"currentEquippedID":"r1"}""") }
            val config = ConfigStore(file); assertTrue(shape.what, config.load() is ConfigLoad.Ok)
            val p = config.snapshot.providers.single()
            assertEquals(shape.what, shape.wire, p.wireFormat); assertEquals(shape.what, shape.url, p.chatCompletionsUrl)
            assertEquals(shape.what, "model-a", p.model); assertEquals(shape.what, listOf("model-a", "model-b"), p.equipped); assertNull(shape.what, p.authHeaderName)
            // written back untouched, the word on disk is the word that was there
            config.save(config.snapshot); assertEquals(shape.what, p, ConfigStore(file).also { it.load() }.snapshot.providers.single())

            val store = Store(listOf(p), hashMapOf("s" to "the-key")); asks.clear()
            val f = form(Mode.Edit(p), store) { ServerApi.Answer(it.known, it.header, rows) }
            assertEquals(shape.what, Form.CUSTOM_SERVER, f.form)
            assertEquals(shape.what, listOf("the-key", "model-a"), listOf(f.apiKey, f.model)); assertEquals(shape.what, shape.wire, f.resolvedApi)
            assertTrue(shape.what, f.saveChecked())
            assertEquals("${shape.what}: the check asked in its own api", listOf(shape.wire), asks.map { it.known })
            val saved = f.saved
            assertEquals(shape.what, listOf(shape.endpoint, "model-a", null), listOf(saved.endpoint, saved.model, saved.authHeaderName)); assertEquals(shape.what, "the-key", store.keys["s"])
            assertEquals("${shape.what}: only a word this build knows is kept by a save from the form", ServerApi.raw(ServerApi.chosen(p.apiChoice)), saved.apiChoice)
        }
    }

    // Which API

    @Test fun nothingIsAskedWhileTheAddressIsTyped() {
        val f = form(); f.enterKey("server-key")
        "https://api.example.com/v1/messages".indices.forEach { f.endpointEdited("https://api.example.com/v1/messages".take(it + 1)) }
        f.switchScheme(EndpointScheme.HTTP); f.chooseApi(WireFormat.OPENAI_CHAT)
        assertTrue(asks.isEmpty())
    }

    /** "advanced" is automatic until it is told otherwise, and the choice is what is asked, saved and shown again. */
    @Test fun theChoiceWinsAndIsSaved() = runBlocking {
        val f = form(answer = says(WireFormat.ANTHROPIC_MESSAGES)); f.endpointEdited("api.example.com/v1"); f.enterKey("server-key")
        assertNull(f.apiChoice); assertNull("nothing found yet", f.resolvedApi)
        f.probe(userInitiated = true)
        assertNull("still automatic", f.apiChoice); assertEquals(WireFormat.ANTHROPIC_MESSAGES, f.resolvedApi)
        f.chooseApi(WireFormat.OPENAI_CHAT)
        assertEquals("https://api.example.com/v1/chat/completions", f.savedEndpoint)
        f.probeCatalog = wire(says(WireFormat.OPENAI_CHAT)); asks.clear()
        assertTrue(f.saveChecked())
        assertEquals("the check asks in the chosen api", listOf(WireFormat.OPENAI_CHAT), asks.map { it.known })
        val config = ConfigStore(File(tmp.root, "c.json")); config.save(ConfigSnapshot(listOf(f.saved), f.saved.id))
        val back = ConfigStore(File(tmp.root, "c.json")).also { it.load() }.snapshot.providers.single()
        assertEquals(ServerApi.CHAT_COMPLETIONS, back.apiChoice); assertEquals(WireFormat.OPENAI_CHAT, back.wireFormat)
        val edit = form(Mode.Edit(back), Store(listOf(back)))
        assertEquals(Form.CUSTOM_SERVER, edit.form); assertEquals(WireFormat.OPENAI_CHAT, edit.apiChoice)
        edit.chooseApi(null); assertEquals("automatic again: the saved address says it", WireFormat.OPENAI_CHAT, edit.resolvedApi)
        assertNull("a word this build doesn't know is automatic", ServerApi.chosen("responses"))
    }

    /** What one server was found to speak, and the header it took the key in, are never another's. */
    @Test fun anotherAddressForgetsTheApiAndTheHeader() = runBlocking {
        val f = form(answer = says(WireFormat.OPENAI_CHAT, header = "x-api-key")); f.endpointEdited("api.example.com/v1"); f.enterKey("server-key")
        f.probe(userInitiated = true); assertEquals("x-api-key", f.authHeaderName)
        f.endpointEdited("other.example.com/v1")
        assertNull(f.resolvedApi); assertEquals("", f.authHeaderName)
        f.probe(userInitiated = true); assertNull("asked afresh", asks.last().header); assertNull(asks.last().known)
        assertTrue(f.saveChecked()); assertEquals("the save check starts from what connect found", "x-api-key", asks.last().header)
        assertEquals("x-api-key", f.saved.authHeaderName)
    }

    /**
     * protects: "a key a server refused is never saved in another header because its model list is open to anyone" (known when
     * "autodetect keys" got its guard, 2026-12-22; the form had none). The real [ServerApi.ask] asks; only its fetch is answered here.
     */
    @Test fun aKeyRefusedAsBearerIsNotSavedByAnOpenListInTheOtherHeader() = runBlocking {
        val list = """{"object":"list","data":[{"id":"m1"}]}"""
        val sent = ArrayList<Map<String, String>>()
        fun over(answer: (Map<String, String>) -> Int) = HostKeyWire(emptyMap()).catalog.copy(askServer = { base, key, known, header ->
            ServerApi.ask(base, key, known, header) { _, headers, _ -> sent += headers; answer(headers).let { it to (if (it == 200) list else "{}").toByteArray() } } })
        fun custom(answer: (Map<String, String>) -> Int) = AddEditProviderModel(Mode.Add, startsCustom = true, customStart = CustomStart.CLOUD_KEY).apply {
            store = Store(); probeCatalog = over(answer); loadInitialValues(); endpointEdited("api.example.com/v1"); enterKey("server-key"); model = "m1" }
        // refuses the key where it reads one, lists for anyone else
        val open = custom { if ("Authorization" in it) 401 else 200 }
        open.probe(userInitiated = true); assertEquals("connect: the refusal stands", "", open.authHeaderName)
        assertFalse("the refused key was saved", open.saveChecked()); assertTrue("a setup was saved", (open.store as Store).providers.isEmpty()); assertEquals("", open.authHeaderName)
        assertTrue("the key went out in two headers and no more: $sent", sent.count { it.values.any { v -> "server-key" in v } } <= 4)
        // a server that takes x-api-key and refuses a request with no key is still saved in that header
        val real = custom { if (it.keys.any { k -> k.equals("x-api-key", true) }) 200 else 401 }
        real.probe(userInitiated = true); assertEquals("x-api-key", real.authHeaderName)
        assertTrue("a key taken as x-api-key was not saved: ${real.keyFieldError} ${real.conn}", real.saveChecked()); assertEquals("x-api-key", real.saved.authHeaderName)
    }

    /**
     * protects: hand check g (the 1.2.2 emulator run, 2026-12-22): a custom server whose model list is open to anyone said
     * "connected." for the key `bad` and saved it; the first send met a 401. After an accepted list the form POSTs `{}` once to the
     * setup's own chat path with the headers a send carries: a 401 refuses the key, anything else but a 403 is as before (KeyCheckAtTheSendAddressTest).
     * Never for a known provider, never without a key.
     */
    @Test fun aWrongKeyOnAServerWithAnOpenListIsRefusedByItsChatPath() = runBlocking {
        fun custom(status: Int, api: WireFormat = WireFormat.OPENAI_CHAT, header: String? = null, address: String = "api.example.com/v1", key: String = "bad"): Pair<AddEditProviderModel, HostKeyWire> {
            val w = HostKeyWire(emptyMap()).apply { wireStatus = { status } }
            val f = AddEditProviderModel(Mode.Add, startsCustom = true, customStart = CustomStart.CLOUD_KEY).apply {
                store = Store(); probeCatalog = w.catalog.copy(askServer = { _, _, _, _ -> ServerApi.Answer(api, header, rows) }); loadInitialValues()
                endpointEdited(address); if (key.isNotEmpty()) enterKey(key); name = "x"; model = "m1" }
            return f to w
        }
        for (refused in listOf(401)) {
            val (f, w) = custom(refused)
            assertFalse("$refused: a refused key was saved", f.saveChecked()); assertTrue((f.store as Store).providers.isEmpty())
            assertEquals("$refused: the form's own line", EndpointProbe.failureMessage(EndpointModelCatalog.FailureKind.UNAUTHORIZED), f.keyFieldError)
            assertEquals(listOf("https://api.example.com/v1/chat/completions" to mapOf("Authorization" to "Bearer bad")), w.wirePosts)
        }
        for (taken in listOf(400, 422, 404, 500, 307)) {
            val (f, w) = custom(taken)
            assertTrue("$taken: saved as before", f.saveChecked()); assertEquals(1, w.wirePosts.size)
        }
        // Messages: its own path and its own headers; a key the list took under another header goes out under that header
        val (m, mw) = custom(401, api = WireFormat.ANTHROPIC_MESSAGES)
        assertFalse(m.saveChecked())
        assertEquals(listOf("https://api.example.com/v1/messages" to mapOf("anthropic-version" to AnthropicAdapter.VERSION, "x-api-key" to "bad")), mw.wirePosts)
        val (h, hw) = custom(400, header = "x-api-key")
        assertTrue(h.saveChecked()); assertEquals(mapOf("x-api-key" to "bad"), hw.wirePosts.single().second)
        // never without a key, never for a known provider
        val (none, nw) = custom(401, key = ""); none.saveChecked(); assertTrue(nw.wirePosts.isEmpty())
        val known = Provider.presets.mapNotNull { Provider.parsedHost(it.endpoint) }.first { EndpointModelCatalog.Source.resolve(it) == EndpointModelCatalog.Source.GENERIC }
        assertFalse("a known host is checked here: $known", SaveKeyProbe.checksWire(known))
        assertTrue(SaveKeyProbe.checksWire("10.0.2.2")); assertTrue(SaveKeyProbe.checksWire("api.example.com"))
    }

    /** An edit that moves the address and is saved without "connect" still finds out, with a key or without one. */
    @Test fun aSaveNobodyConnectedForStillFindsTheApi() = runBlocking {
        for (key in listOf("server-key", "")) {
            val p = Provider(id = "p", name = "gateway", endpoint = "https://api.example.com/v1/chat/completions", model = "m1", requiresAPIKey = key.isNotEmpty())
            val f = form(Mode.Edit(p), Store(listOf(p), hashMapOf("p" to key)), says(WireFormat.ANTHROPIC_MESSAGES))
            f.endpointEdited("gw.example.com/v1"); if (key.isNotEmpty()) f.enterKey(key); assertEquals("an edit keeps its model", "m1", f.model)
            assertTrue(f.saveChecked())
            assertEquals(listOf<WireFormat?>(null), asks.map { it.known }); asks.clear()
            assertEquals("https://gw.example.com/v1/messages", f.saved.endpoint)
        }
        val wantsKey = form { ServerApi.Answer(null, null, failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)) }
        wantsKey.endpointEdited("api.example.com/v1"); wantsKey.name = "x"; wantsKey.model = "m1"
        assertFalse(wantsKey.saveChecked()); assertTrue(wantsKey.missingRequiredKey); assertTrue((wantsKey.store as Store).providers.isEmpty())
    }

    /**
     * A key, address or choice changed while the save's check is out is not what was checked; a form that was left saves nothing.
     *
     * protects: rule B, "the check, the saved setup and the first send all use the same API", and rule C, "after leaving by back, swipe or
     * save, a check that answers late saves nothing" (the maintainer's rules, 2026-12-22; the independent review of that change). A path
     * typed onto the same base while the check was out (`/v1` to `/v1/messages`) saved a Messages setup on a chat-completions check, and
     * a form left and shown again before its check answered saved behind the back that left it.
     */
    @Test fun aSaveCheckAnsweringForSomethingElseSavesNothing() = runBlocking {
        val changes = mapOf<String, (AddEditProviderModel) -> Unit>("key" to { it.enterKey("another") }, "address" to { it.endpointEdited("other.example.com/v1") },
            "choice" to { it.chooseApi(WireFormat.ANTHROPIC_MESSAGES) }, "left" to { it.leave() },
            "another api's path on the same base" to { it.endpointEdited("api.example.com/v1/messages"); it.name = "x"; it.model = "m1" },
            "left, then shown again" to { it.leave(); it.returned() })
        for ((what, change) in changes) {
            lateinit var f: AddEditProviderModel
            f = form { change(f); ServerApi.Answer(WireFormat.OPENAI_CHAT, "x-api-key", rows) }
            f.endpointEdited("api.example.com/v1"); f.enterKey("server-key"); f.name = "x"; f.model = "m1"
            assertFalse(what, f.saveChecked())
            assertTrue(what, (f.store as Store).providers.isEmpty() && (f.store as Store).keys.isEmpty()); assertEquals("$what: nothing is learned from it", "", f.authHeaderName)
        }
    }

    /**
     * protects: rule B, "the check, the saved setup and the first send all use the same API" (the maintainer's rules, 2026-12-22; the
     * independent review of that change). "connect" answering for `/v1` after the address became `/v1/messages` (one base) filled the
     * form with that answer's header and called it connected.
     */
    @Test fun aConnectAnsweringForAnotherPathIsNotThisAddresss() = runBlocking {
        lateinit var f: AddEditProviderModel
        f = form { f.endpointEdited("api.example.com/v1/messages"); ServerApi.Answer(WireFormat.OPENAI_CHAT, "x-api-key", rows) }
        f.endpointEdited("api.example.com/v1"); f.enterKey("server-key")
        f.probe(userInitiated = true)
        assertEquals("", f.authHeaderName); assertFalse(f.conn == AddEditProviderModel.ConnState.Connected); assertTrue(f.fetchedModels.isEmpty())
    }

    /** near.ai typed into this form is what it was: its own list and its own key check, no choice, and Messages only by its address. */
    @Test fun nearAIIsUntouched() = runBlocking {
        for ((typed, saved) in listOf("cloud-api.near.ai/v1" to "https://cloud-api.near.ai/v1/chat/completions", "cloud-api.near.ai/v1/messages" to "https://cloud-api.near.ai/v1/messages")) {
            val f = form(); f.endpointEdited("api.example.com/v1"); f.chooseApi(WireFormat.ANTHROPIC_MESSAGES)
            f.endpointEdited(typed)
            assertFalse(f.offersApiChoice); assertEquals("a choice made for another server is not near.ai's", saved, f.savedEndpoint)
            f.enterKey("sk-near"); f.name = "near"; f.model = "m"
            f.probeCatalog = f.probeCatalog.copy(checkAttestation = { _, _ -> 200 }, checkMessagesKey = { _, _ -> 400 })
            assertTrue(f.saveChecked()); assertTrue("never asked as a custom server", asks.isEmpty()); assertNull(f.saved.apiChoice)
        }
        assertEquals(Form.FULL, AddEditProviderModel(Mode.Edit(Provider.nearAI.copy(id = "n", endpoint = "https://cloud-api.near.ai/v1/messages"))).form)
    }

    /** A saved Messages server's list is asked as its sends are, wherever it is asked from. */
    @Test fun aSavedMessagesServersListIsAskedWithItsOwnHeader() = runBlocking {
        val asked = ArrayList<EndpointModelCatalog.Source>()
        val lists = LiveCatalogStore(tmp.newFolder(), list = { source, _, _, _ -> asked += source; rows })
        for (path in listOf("messages", "chat/completions"))
            lists.refresh(Provider(id = path, name = "x", endpoint = "https://gw.example.com/v1/$path", model = "m"), "k", maxAgeMs = 0)
        assertEquals(listOf(EndpointModelCatalog.Source.ANTHROPIC, EndpointModelCatalog.Source.GENERIC), asked)
    }

    /** protects: the form guesses no model (the maintainer, 2026-12-26): save waits for a pick and no line says so; a setup saved with none can still be edited. */
    @Test fun aServerWithSeveralModelsWaitsForAPick() = runBlocking {
        val several = EndpointModelCatalog.ProbeResult.Connected(listOf("m1", "m2").map { KnownModel(it, it, "", "") })
        val f = form { ServerApi.Answer(WireFormat.OPENAI_CHAT, null, several) }; f.endpointEdited("api.example.com/v1"); f.enterKey("server-key"); f.probe(userInitiated = true)
        assertEquals("", f.model); assertFalse(f.canTapSave); assertNull(f.whySaveIsGrey); assertEquals("choose a model for ${f.name} before saving", f.saveHint)
        f.model = "m2"; assertTrue(f.canTapSave); assertNull(f.saveHint); assertTrue(f.saveChecked()); assertEquals("m2", f.saved.model)
        val bare = Provider("bare", "mine", "https://api.example.com/v1/chat/completions", "", requiresAPIKey = true)
        val edit = form(Mode.Edit(bare), Store(listOf(bare), hashMapOf("bare" to "old-key"))); assertTrue("its key and address can be changed", edit.isValid)
    }
}
