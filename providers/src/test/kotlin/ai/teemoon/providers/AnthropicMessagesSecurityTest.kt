// android-side red tests for the 1.2.2 security review of (iOS port pending (1.2.2)): what the providers module must
// never do with a setup on the Messages wire. That wire is plain TLS on every host, near.ai's /v1/messages included, so:
// no "switch to an encrypted model" lands on one, no near.ai tier badge or note is drawn for one (one rule with the Where sheet),
// its key's save check speaks the wire (x-api-key + anthropic-version, never Bearer), no launch heal moves its model, and which
// wire an endpoint speaks is read strictly. Also Anthropic's own address (the maintainer's ask, 2026-12-16; in no list since 2026-12-22).
package ai.teemoon.providers

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AnthropicMessagesSecurityTest {
    private fun setup(endpoint: String, model: String = "z-ai/glm-5.3-flash", id: String = "s") =
        Provider(id = id, name = "setup", endpoint = endpoint, model = model)

    // MARK: 1. the encrypted-model paths never land on a Messages setup

    /** The trust ladder's "switch to an encrypted model" acts on near.ai's CHAT setup, never on one that posts to /v1/messages. */
    @Test fun theNearAISetupTheLadderActsOnIsNeverAMessagesOne() {
        val messages = setup("https://cloud-api.near.ai/v1/messages", id = "m")
        val chat = Provider.nearAI.copy(id = "c")
        assertEquals("the active setup is skipped when it is on the Messages wire", "c",
            ProviderHealing.nearAIProvider(listOf(messages, chat), activeId = "m")?.id)
        assertNull("only a Messages setup: none, so the ladder offers to add near.ai", ProviderHealing.nearAIProvider(listOf(messages), activeId = "m"))
        assertNull(ProviderHealing.nearAIProvider(listOf(setup("https://CLOUD-API.near.ai/V1/MESSAGES/ ", id = "u")), activeId = "u"))
    }

    /** The encrypted-only picker opened on a Messages setup lists nothing and fetches nothing: no pick can be written onto it. */
    @Test fun theEncryptedPickerOffersNothingOnAMessagesSetup() {
        val dir = kotlin.io.path.createTempDirectory("sealed-picker").toFile()
        try {
            val store = LiveCatalogStore(dir)
            val messages = setup("https://cloud-api.near.ai/v1/messages")
            NearAIModelCatalog.recordTiers(mapOf("z-ai/glm-5.3-flash" to NearAIModelCatalog.Confidentiality.TEE_OWN))
            val door = ModelBrowserDoor.encryptedPicker(messages, "k", store, refresh = { listOf(KnownModel(id = "z-ai/glm-5.3-flash", displayName = "glm", vendor = "z", price = "")) })
            assertTrue(door.models.isEmpty())
            assertNull("no live loader: nothing to pick, nothing to write", door.liveLoader)
        } finally { NearAIModelCatalog.resetTierCache(); dir.deleteRecursively() }
    }

    // MARK: 2. the editor's tier badges and notes: one rule with the Where sheet's

    private fun form(typed: String) = AddEditProviderModel(AddEditProviderModel.Mode.Add).apply { scheme = EndpointScheme.HTTPS; endpointHost = typed }

    @Test fun theEditorShowsNoNearAITiersWhileTheEndpointIsAMessagesPath() {
        for (typed in listOf("cloud-api.near.ai/v1/messages", "cloud-api.near.ai/V1/MESSAGES/", "cloud-api.near.ai/v1/messages  "))
            assertFalse(typed, form(typed).showsInlineTiers)
        assertTrue("control: near.ai's chat wire tiers", form("cloud-api.near.ai/v1").showsInlineTiers)
        for (typed in listOf("cloud-api.near.ai/v1", "cloud-api.near.ai/v1/messages", "api.anthropic.com", "openrouter.ai/api/v1")) {
            val f = form(typed)
            assertEquals("$typed: the editor and the Where sheet read one rule", WhereProviderPresentation.showsConfidentialityTags(setup(f.savedEndpoint)), f.showsInlineTiers)
            assertEquals(typed, WhereProviderPresentation.showsConfidentialityTags(f.savedEndpoint), f.showsInlineTiers)
        }
    }

    /** A probed near.ai row carries its tier note ("end-to-end encrypted"); the editor on a Messages path lists it without. */
    @Test fun theEditorDropsTierNotesOnAMessagesPath() {
        val row = KnownModel(id = "z-ai/glm-5.3-flash", displayName = "glm", vendor = "z", price = "", confidentialityNote = "end-to-end encrypted")
        val messages = form("cloud-api.near.ai/v1/messages").apply { fetchedModels = listOf(row) }
        assertTrue(messages.shownModels(showAll = true, filters = emptySet()).all { it.confidentialityNote == null })
        val chat = form("cloud-api.near.ai/v1").apply { fetchedModels = listOf(row) }
        assertEquals("end-to-end encrypted", chat.shownModels(showAll = true, filters = emptySet()).single().confidentialityNote)
    }

    // MARK: 5. the save check on a Messages host that isn't Anthropic's

    private class FakeStore : AddEditProviderModel.Store {
        override var providers: List<Provider> = emptyList()
        override var currentProviderID: String? = null
        override fun credential(provider: Provider) = ""
        override fun credential(endpoint: String): String? = null
        override fun addProvider(provider: Provider): String { providers = providers + provider; return provider.id }
        override fun updateProvider(provider: Provider) { providers = providers.map { if (it.id == provider.id) provider else it } }
        override fun removeProvider(provider: Provider) { providers = providers.filterNot { it.id == provider.id } }
        override fun setCredential(apiKey: String, providerID: String) {}
    }

    private class KeyWire(val status: Int, val openRouter: ProviderKeyValidator.ValidationResult = ProviderKeyValidator.ValidationResult.UNAUTHORIZED) {
        val requests = ArrayList<Pair<String, Map<String, String>>>()
        val posts = ArrayList<Pair<String, Map<String, String>>>()
        val validated = ArrayList<Pair<String, ProviderKeyValidator.Endpoint>>()
        val catalog = EndpointProbe.Catalog(
            checkWireKey = { _, _ -> 400 to ByteArray(0) },
            detectKind = { LocalServerKind.UNKNOWN },
            listOllama = { EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.OFFLINE) },
            listLMStudio = { EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.OFFLINE) },
            liveCatalog = { _, _, _, _ -> EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.OFFLINE) },
            loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() },
            validateKey = { key, endpoint -> validated += key to endpoint; openRouter },
            checkModels = { _, _, _ -> error("a Messages key is never checked as Bearer against the generic /models") },
            checkAttestation = { _, _ -> error("a Messages key is never sent as Bearer to near.ai's attestation report") },
            checkKeyStatus = { url, headers -> requests += url to headers; status },
            checkMessagesKey = { url, headers -> posts += url to headers; status },
        )
    }

    private fun messagesForm(typed: String, wire: KeyWire, store: FakeStore) = AddEditProviderModel(AddEditProviderModel.Mode.Add).apply {
        this.store = store; probeCatalog = wire.catalog
        scheme = EndpointScheme.HTTPS; endpointHost = typed; model = "anthropic/claude-haiku-5-5"; name = "messages"; apiKey = "sk-bad"
    }

    /** api.anthropic.com and any Messages host we have no other check for: x-api-key on /v1/models, as the catalogue asks. */
    @Test fun aMessagesKeyOnAnthropicOrAnUnknownHostIsCheckedOnItsModelsList() = runBlocking {
        for ((typed, list) in listOf(
            "api.anthropic.com/v1/messages" to "https://api.anthropic.com/v1/models?limit=1000",
            "llm.example.com/v1/messages" to "https://llm.example.com/v1/models?limit=1000",
        )) {
            val wire = KeyWire(401); val store = FakeStore()
            assertFalse("$typed: a rejected key is not stored", messagesForm(typed, wire, store).saveChecked())
            assertTrue(store.providers.isEmpty())
            val (url, headers) = wire.requests.single()
            assertEquals(typed, list, url)
            assertEquals(typed, "sk-bad", headers["x-api-key"])
            assertEquals(typed, AnthropicAdapter.VERSION, headers["anthropic-version"])
            assertNull("$typed: never Bearer", headers["Authorization"])
            assertTrue(wire.posts.isEmpty()); assertTrue(wire.validated.isEmpty())
        }
    }

    /**
     * D3 (the maintainer's process: 2026-12-18; review N2). near.ai's /v1/models answers any key, so it vouched for nothing:
     * POST the setup's own /v1/messages with `{}` and its x-api-key. 401/403 reject, 400 accepts (no model, no messages: nothing billed),
     * anything else is unchecked.
     */
    @Test fun aNearAIMessagesKeyIsCheckedByAnEmptyPostToItsMessagesURL() = runBlocking {
        for ((status, saved, unknown) in listOf(Triple(401, false, false), Triple(403, false, false), Triple(400, true, false),
            Triple(500, false, true), Triple(200, false, true), Triple(402, false, true))) {
            val wire = KeyWire(status); val store = FakeStore()
            val f = messagesForm("cloud-api.near.ai/v1/messages", wire, store)
            assertEquals("$status", saved, f.saveChecked())
            assertEquals("$status", if (saved) 1 else 0, store.providers.size)
            assertEquals("$status", unknown, f.couldNotCheckKey)
            val (url, headers) = wire.posts.single()
            assertEquals("https://cloud-api.near.ai/v1/messages", url)
            assertEquals("sk-bad", headers["x-api-key"])
            assertNull(headers["Authorization"])
            assertTrue("never its /v1/models", wire.requests.isEmpty())
        }
        val wire = KeyWire(400)
        messagesForm("glm-5-1.completions.near.ai/v1/messages", wire, FakeStore()).saveChecked()
        assertEquals("a model's direct host: its own Messages URL", "https://glm-5-1.completions.near.ai/v1/messages", wire.posts.single().first)
    }

    /** OpenRouter's Messages setup: its key is OpenRouter's key, checked as iOS checks it, Bearer on /api/v1/auth/key. */
    @Test fun anOpenRouterMessagesKeyIsCheckedOnAuthKey() = runBlocking {
        for ((result, saved) in listOf(ProviderKeyValidator.ValidationResult.UNAUTHORIZED to false, ProviderKeyValidator.ValidationResult.SUCCESS to true)) {
            val wire = KeyWire(200, openRouter = result); val store = FakeStore()
            assertEquals("$result", saved, messagesForm("openrouter.ai/api/v1/messages", wire, store).saveChecked())
            assertEquals(listOf("sk-bad" to ProviderKeyValidator.Endpoint.OPEN_ROUTER), wire.validated)
            assertTrue(wire.requests.isEmpty()); assertTrue(wire.posts.isEmpty())
        }
    }

    /** The live POST: `{}`, the key headers, and no redirect followed (a 3xx is its own answer, unchecked). */
    @Test fun theLiveMessagesKeyCheckPostsAnEmptyBodyAndFollowsNoRedirect() = runBlocking {
        val other = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())
        val first = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())
        val otherGot = java.util.concurrent.atomic.AtomicReference("")
        val firstGot = java.util.concurrent.atomic.AtomicReference("")
        val t2 = kotlin.concurrent.thread { runCatching { other.accept().use { c -> c.soTimeout = 2_000
            otherGot.set(runCatching { c.getInputStream().bufferedReader().readLine() ?: "" }.getOrDefault("")) } } }
        val t1 = kotlin.concurrent.thread { runCatching { first.accept().use { c ->
            val input = c.getInputStream(); val head = StringBuilder()
            while (!head.endsWith("\r\n\r\n")) { val b = input.read(); if (b < 0) break; head.append(b.toChar()) }
            val len = Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
            firstGot.set(head.toString() + String(input.readNBytes(len)))
            c.getOutputStream().write(("HTTP/1.1 307 Moved\r\nLocation: http://localhost:${other.localPort}/v1/messages\r\n" +
                "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray()); c.getOutputStream().flush() } } }
        val status = liveMessagesKeyCheck("http://127.0.0.1:${first.localPort}/v1/messages", AnthropicAdapter.headers("sk-live")).first
        t1.join(5_000); first.close(); t2.join(3_000); other.close()
        assertEquals(307, status)
        val got = firstGot.get()
        assertTrue(got, got.startsWith("POST /v1/messages "))
        assertTrue(got, got.contains("x-api-key: sk-live", ignoreCase = true))
        assertTrue(got, got.endsWith("\r\n\r\n{}"))
        assertEquals("the other host saw nothing", "", otherGot.get())
    }

    // MARK: 6. no retirement healing for a Messages setup

    @Test fun theLaunchHealNeverMovesAMessagesSetup() {
        val messages = setup("https://cloud-api.near.ai/v1/messages", model = "anthropic/claude-haiku-5-5")
        val heal = ProviderHealing.healRetiredNearAIModels(listOf(messages), served = listOf("z-ai/glm-5.3-flash"))
        assertEquals("its model is from near.ai's Messages list, not the chat list", listOf(messages), heal.providers)
        assertTrue(heal.moved.isEmpty()); assertTrue(heal.notices.isEmpty()); assertTrue(heal.replaced.isEmpty())
        val chat = setup("https://cloud-api.near.ai/v1/chat/completions", model = "z-ai/glm-5.2")
        assertEquals("control: the chat setup still heals", "z-ai/glm-5.3-flash",
            ProviderHealing.healRetiredNearAIModels(listOf(chat), served = listOf("z-ai/glm-5.3-flash")).providers.single().model)
    }

    // MARK: 7. Anthropic's own address

    @Test fun anthropicsAddressIsPlainTLSOnTheMessagesWireWithLiveModelsOnly() {
        val preset = Provider.anthropic
        assertEquals("anthropic", preset.name.lowercase())
        assertEquals("https://api.anthropic.com/v1/messages", preset.endpoint)
        assertEquals(Provider.WireFormat.ANTHROPIC_MESSAGES, preset.wireFormat)
        assertEquals("https://api.anthropic.com/v1", preset.openAIBaseUrl)
        assertNull("x-api-key, set by the wire itself, never a custom header", preset.authHeaderName)
        assertEquals(TrustLabel.TLS_ONLY, preset.trustLabel())
        assertTrue(preset.capabilities.none { it == ProviderCapability.ATTESTATION || it == ProviderCapability.END_TO_END_ENCRYPTION })
        assertFalse(preset.claimsEndToEndEncryption)
        assertEquals("live models only: no compiled default to fall back to", "", preset.model)
        assertTrue(preset.supportsModelBrowsing)
        assertEquals(ModelDefaultRule.First, preset.defaultModelRule)
        assertEquals(EndpointModelCatalog.Source.ANTHROPIC, WhereProviderPresentation.liveCatalogSource(preset))
        assertTrue("its list needs the key", "api.anthropic.com" in ProviderPresets.modelListRequiresKeyHosts)
        // the form a preset fills saves the Messages path and checks the key with x-api-key
        val f = AddEditProviderModel(AddEditProviderModel.Mode.Add).also { it.apply(preset) }
        assertEquals("https://api.anthropic.com/v1/messages", f.savedEndpoint)
        assertFalse(f.showsInlineTiers)
    }

    /** The host is on the app's approved list (ports.json networkDestinations, the behavior ledger's gate). */
    @Test fun anthropicsHostIsOnTheApprovedHostLedger() {
        val ports = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "ports.json") }.first { it.isFile }
        val allowed = kotlinx.serialization.json.Json.parseToJsonElement(ports.readText()).let { root ->
            (((root as kotlinx.serialization.json.JsonObject)["behaviorLedger"] as kotlinx.serialization.json.JsonObject)["networkDestinations"]
                as kotlinx.serialization.json.JsonObject)["allowed"] as kotlinx.serialization.json.JsonArray
        }.map { (it as kotlinx.serialization.json.JsonPrimitive).content }
        assertTrue("api.anthropic.com" in allowed)
    }

    // MARK: 9. which wire, read strictly

    @Test fun wireParsingIsStrict() {
        for (endpoint in listOf("https://cloud-api.near.ai/V1/MESSAGES/", "https://cloud-api.near.ai/v1/messages   ", "  https://openrouter.ai/api/v1/Messages",
            "https://api.anthropic.com", "https://api.anthropic.com/", "https://API.ANTHROPIC.COM")) {
            val p = setup(endpoint)
            assertEquals(endpoint, Provider.WireFormat.ANTHROPIC_MESSAGES, p.wireFormat)
            assertTrue("$endpoint posts to <base>/messages: ${p.chatCompletionsUrl}", p.chatCompletionsUrl.lowercase().endsWith("/v1/messages"))
            assertFalse(endpoint, p.chatCompletionsUrl.contains(' '))
        }
        assertEquals("https://api.anthropic.com/v1/messages", setup("https://api.anthropic.com").chatCompletionsUrl)
        for (endpoint in listOf("https://api.anthropic.com.evil.com", "https://api.anthropic.com.evil.com/v1", "https://api.anthropic.com.evil.com/v1/chat/completions",
            "https://api.anthropic.com@evil.com/v1", "https://evil.com/api.anthropic.com", "https://evil.com/v1/messages-archive", "https://evil.com/v1/messagesx")) {
            val p = setup(endpoint)
            assertEquals(endpoint, Provider.WireFormat.OPENAI_CHAT, p.wireFormat)
            assertTrue(endpoint, p.chatCompletionsUrl.endsWith("/chat/completions"))
        }
        // Review N4: the wire is read from OkHttp's parsed path, never the string's tail. A query or fragment is not the path; `;x` and an
        // encoded slash are part of it.
        for (endpoint in listOf("https://evil.com/chat?u=/v1/messages", "https://evil.com/chat#/v1/messages", "https://evil.com/v1/messages;x",
            "https://evil.com/v1%2Fmessages", "https://evil.com/v1%2fmessages")) {
            assertEquals(endpoint, Provider.WireFormat.OPENAI_CHAT, setup(endpoint).wireFormat)
            assertFalse(endpoint, Provider.messagesPath(endpoint))
        }
        for (endpoint in listOf("https://cloud-api.near.ai/v1/messages?x", "https://cloud-api.near.ai/v1/messages#x", "https://cloud-api.near.ai/v1/messages/?beta=1")) {
            val p = setup(endpoint)
            assertEquals(endpoint, Provider.WireFormat.ANTHROPIC_MESSAGES, p.wireFormat)
            assertEquals(endpoint, "https://cloud-api.near.ai/v1/messages", p.chatCompletionsUrl)
            assertEquals(endpoint, "https://cloud-api.near.ai/v1", p.openAIBaseUrl)
        }
        assertFalse(Provider.isAnthropicHost("api.anthropic.com.evil.com"))
        assertFalse(Provider.isAnthropicHost("evilapi.anthropic.com"))
    }
}
