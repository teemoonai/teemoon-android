// ports: teemoonTests/AnthropicMessagesProviderTests.swift @ iOS port pending (1.2.2)
//
//  (1.2.2): which setups speak the Messages wire, and what every trust surface says about them. near.ai serves
// Claude over /v1/messages in "confidential non-TEE mode": plain TLS, `x-serving-provider: non-attested` on every reply
// (conformance/anthropic-wire-via-nearai-nontee). Over this wire nothing is sealed or attested, near.ai included, so no surface
// may say end-to-end encrypted, show its tier tags or a lock — even though near.ai's gateway signs the relayed bytes. Also the
// key's save check and the model list from /v1/models (no compiled catalogue).
package ai.teemoon.providers

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnthropicMessagesProviderTest {
    private fun setup(endpoint: String, model: String = "claude-opus-5-5") = Provider(id = "s", name = "setup", endpoint = endpoint, model = model)

    /** An id near.ai has not tiered yet: on the chat wire that alone attests (unknown is held to the attested path). */
    private val untieredNearAIModel = "zai-org/teemoon-untiered-test-model"

    // MARK: which wire

    @Test fun messagesEndpoints() {
        for ((endpoint, base) in listOf(
            "https://api.anthropic.com/v1/messages" to "https://api.anthropic.com/v1",
            "https://api.anthropic.com/v1" to "https://api.anthropic.com/v1",
            "https://api.anthropic.com" to "https://api.anthropic.com/v1",
            "https://cloud-api.near.ai/v1/messages" to "https://cloud-api.near.ai/v1",
            "https://cloud-api.near.ai/v1/messages/" to "https://cloud-api.near.ai/v1",
            "https://openrouter.ai/api/v1/messages" to "https://openrouter.ai/api/v1",
        )) {
            val p = setup(endpoint)
            assertEquals(endpoint, Provider.WireFormat.ANTHROPIC_MESSAGES, p.wireFormat)
            assertEquals(endpoint, base, p.openAIBaseUrl)
            assertEquals("$endpoint: a turn posts to the base's /messages", "$base/messages", p.chatCompletionsUrl)
        }
    }

    @Test fun everyOtherSetupStaysOpenAICompatible() {
        // a path that says chat completions is chat completions, on Anthropic's host too (the maintainer's order, 2026-12-22)
        for (endpoint in listOf("https://api.anthropic.com/v1/chat/completions", "https://cloud-api.near.ai/v1", "https://cloud-api.near.ai/v1/chat/completions", "https://openrouter.ai/api/v1",
            "https://api.fireworks.ai/inference/v1/chat/completions", "http://100.100.1.2:11434/v1")) {
            val p = setup(endpoint)
            assertEquals(endpoint, Provider.WireFormat.OPENAI_CHAT, p.wireFormat)
            assertTrue(endpoint, p.chatCompletionsUrl.endsWith("/chat/completions"))
        }
        for (preset in Provider.presets) assertEquals(preset.name, Provider.WireFormat.OPENAI_CHAT, preset.wireFormat)
    }

    // MARK: trust: plain TLS, near.ai included

    @Test fun nearAIsMessagesWireIsNeverAttestedOrEncrypted() {
        val chat = setup("https://cloud-api.near.ai/v1", model = untieredNearAIModel)
        val messages = setup("https://cloud-api.near.ai/v1/messages", model = untieredNearAIModel)
        assertTrue("control: the same model on the chat wire attests", ProviderCapability.ATTESTATION in chat.capabilities)
        assertFalse(ProviderCapability.ATTESTATION in messages.capabilities)
        assertFalse(ProviderCapability.END_TO_END_ENCRYPTION in messages.capabilities)
        assertFalse(messages.claimsEndToEndEncryption)
        assertTrue("still near.ai: its incident and exposure notices still apply", messages.isNearAI)
        val nonTee = setup("https://cloud-api.near.ai/v1/messages", model = "anthropic/claude-haiku-5-5")
        assertFalse(ProviderCapability.ATTESTATION in nonTee.capabilities); assertFalse(nonTee.claimsEndToEndEncryption)
        // An own-fleet model near.ai HAS tiered: still plain over this wire.
        NearAIModelCatalog.recordTiers(mapOf("zai-org/teemoon-own-fleet-test" to NearAIModelCatalog.Confidentiality.TEE_OWN))
        try {
            val ownFleet = setup("https://cloud-api.near.ai/v1/messages", model = "zai-org/teemoon-own-fleet-test")
            assertTrue("control", setup("https://cloud-api.near.ai/v1", model = "zai-org/teemoon-own-fleet-test").claimsEndToEndEncryption)
            assertFalse(ownFleet.claimsEndToEndEncryption)
            assertTrue(ownFleet.capabilities.none { it == ProviderCapability.ATTESTATION || it == ProviderCapability.END_TO_END_ENCRYPTION })
        } finally { NearAIModelCatalog.resetTierCache() }
    }

    @Test fun anthropicsOwnHostClaimsNothing() {
        val p = setup("https://api.anthropic.com/v1/messages")
        assertTrue(p.capabilities.none { it == ProviderCapability.ATTESTATION || it == ProviderCapability.END_TO_END_ENCRYPTION })
        assertFalse(p.claimsEndToEndEncryption)
    }

    /** The static trust label: "encrypted in transit only" (SettingsScreen's copyLine), never attested, on every Messages host. */
    @Test fun theTrustLabelIsPlainTLS() {
        for (endpoint in listOf("https://api.anthropic.com/v1/messages", "https://cloud-api.near.ai/v1/messages", "https://openrouter.ai/api/v1/messages"))
            assertEquals(endpoint, TrustLabel.TLS_ONLY, setup(endpoint, model = untieredNearAIModel).trustLabel())
    }

    /** The Where row, the chip caption, the e2ee badge and the disclosure: the surfaces that carry the claim. */
    @Test fun everyTrustSurfaceSaysNotEndToEndEncrypted() {
        val nearai = setup("https://cloud-api.near.ai/v1/messages", model = untieredNearAIModel)
        assertTrue(WhereProviderPresentation.placeCaption(nearai), WhereProviderPresentation.placeCaption(nearai).endsWith("· not end-to-end encrypted"))
        assertFalse(WhereProviderPresentation.placeCaption(nearai).contains("· end-to-end encrypted"))
        assertFalse("near.ai's per-model tiers don't apply here", WhereProviderPresentation.showsConfidentialityTags(nearai))
        assertTrue(WhereProviderPresentation.showsConfidentialityTags(setup("https://cloud-api.near.ai/v1", model = untieredNearAIModel)))

        val anthropic = setup("https://api.anthropic.com/v1/messages")
        val policy = WhereGetPolicy(filter = null, providers = listOf(anthropic, nearai), networkSatisfied = true, home = emptyMap(),
            credentialFor = { "" }, credentialForEndpoint = { "" })
        assertTrue(policy.readyCaption(anthropic), policy.readyCaption(anthropic)!!.endsWith("· not end-to-end encrypted"))
        assertFalse(policy.readyCaption(nearai)!!.contains("· end-to-end encrypted"))
        // The Where row's e2ee badge and the send disclosure both read claimsEndToEndEncryption.
        for (p in listOf(anthropic, nearai)) {
            assertFalse("the e2ee badge", p.claimsEndToEndEncryption)
            assertEquals("the send's disclosure tier: a plain cloud's", DisclosurePolicy.Tier.MINIMISED,
                DisclosurePolicy.of(WhereLocality.of(p), sealed = p.claimsEndToEndEncryption).tier)
        }
    }

    /** A saved near.ai row says "end-to-end encrypted" for an own-fleet model; read over this wire it says nothing. */
    @Test fun aSavedRowsTierNoteIsDroppedOverThisWire() {
        val row = KnownModel(id = "zai-org/GLM-5", displayName = "GLM 5", vendor = "zai", price = "", confidentialityNote = "end-to-end encrypted")
        assertNull(LiveCatalogStore.asServed(listOf(row), setup("https://cloud-api.near.ai/v1/messages")).single().confidentialityNote)
        assertEquals("end-to-end encrypted", LiveCatalogStore.asServed(listOf(row), setup("https://cloud-api.near.ai/v1")).single().confidentialityNote)
    }

    // MARK: the key's save check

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

    private class KeyWire(val status: Int) {
        val requests = ArrayList<Pair<String, Map<String, String>>>()
        val catalog = EndpointProbe.Catalog(
            checkWireKey = { _, _ -> 400 to ByteArray(0) },
            detectKind = { LocalServerKind.UNKNOWN },
            listOllama = { EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.OFFLINE) },
            listLMStudio = { EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.OFFLINE) },
            liveCatalog = { _, _, _, _ -> EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.OFFLINE) },
            loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() },
            validateKey = { _, _ -> ProviderKeyValidator.ValidationResult.OTHER_FAILURE },
            checkModels = { _, _, _ -> error("a Messages key is never checked as Bearer against the generic /models") },
            checkAttestation = { _, _ -> error("not near.ai's attestation report") },
            checkKeyStatus = { url, headers -> requests += url to headers; status },
        )
    }

    private fun anthropicForm(wire: KeyWire, store: FakeStore, key: String = "sk-ant-bad") = AddEditProviderModel(AddEditProviderModel.Mode.Add).apply {
        this.store = store; probeCatalog = wire.catalog
        scheme = EndpointScheme.HTTPS; endpointHost = "api.anthropic.com/v1/messages"; model = "claude-opus-5-5"; name = "anthropic"; apiKey = key
    }

    @Test fun aMessagesKeyRejectedOnSaveIsNotStored() = runBlocking {
        val wire = KeyWire(401); val store = FakeStore()
        assertFalse(anthropicForm(wire, store).saveChecked())
        assertTrue(store.providers.isEmpty())
        val (url, headers) = wire.requests.single()
        assertEquals("one request, to the provider being saved", "https://api.anthropic.com/v1/models?limit=1000", url)
        assertEquals("sk-ant-bad", headers["x-api-key"])
        assertEquals(AnthropicAdapter.VERSION, headers["anthropic-version"])
        assertNull("the key goes to Anthropic only, as x-api-key", headers["Authorization"])
    }

    @Test fun aMessagesKeyTheListAcceptsSavesOnItsOwnPath() = runBlocking {
        val wire = KeyWire(200); val store = FakeStore()
        assertTrue(anthropicForm(wire, store, key = "sk-ant-good").saveChecked())
        assertEquals("https://api.anthropic.com/v1/messages", store.providers.single().endpoint)
        assertFalse(anthropicForm(KeyWire(200), FakeStore(), key = "k").also { it.saveChecked() }.couldNotCheckKey)
        assertTrue("an overloaded list says nothing about the key", anthropicForm(KeyWire(529), FakeStore(), key = "k").also { assertFalse(it.saveChecked()) }.couldNotCheckKey)
    }

    /** The saved endpoint is the only record of the wire: it keeps /messages, and the probe lists /v1/models. */
    @Test fun theFormSavesTheWiresOwnPath() {
        for ((typed, saved, probed) in listOf(
            Triple("cloud-api.near.ai/v1/messages", "https://cloud-api.near.ai/v1/messages", "https://cloud-api.near.ai/v1"),
            Triple("api.anthropic.com", "https://api.anthropic.com/v1/messages", "https://api.anthropic.com/v1"),
            Triple("api.fireworks.ai/inference/v1", "https://api.fireworks.ai/inference/v1/chat/completions", "https://api.fireworks.ai/inference/v1"),
        )) {
            val form = AddEditProviderModel(AddEditProviderModel.Mode.Add).apply { scheme = EndpointScheme.HTTPS; endpointHost = typed }
            assertEquals(typed, saved, form.savedEndpoint)
            assertEquals(typed, probed, form.probeBaseURL)
        }
    }

    // MARK: models from /v1/models

    @Test fun modelsComeFromTheLivePagedList() = runBlocking {
        val page1 = """
        {"data":[{"type":"model","id":"claude-opus-5-5","display_name":"Claude Opus 5.5","created_at":"2026-10-01T00:00:00Z",
          "max_input_tokens":1000000,"max_tokens":128000,
          "capabilities":{"image_input":{"supported":true},"thinking":{"supported":true,"types":{"adaptive":{"supported":true}}}}},
         {"type":"model","id":"claude-old-1","display_name":"Old","lifecycle":"retired"}],
         "has_more":true,"first_id":"claude-opus-5-5","last_id":"claude-old-1"}
        """
        val page2 = """
        {"data":[{"type":"model","id":"claude-haiku-4-5","display_name":"Claude Haiku 4.5","max_input_tokens":200000,
          "capabilities":{"image_input":{"supported":false},"thinking":{"supported":true,"types":{"adaptive":{"supported":false}}}},
          "lifecycle":{"status":"deprecated"}}],
         "has_more":false,"first_id":"claude-haiku-4-5","last_id":"claude-haiku-4-5"}
        """
        val pages = ArrayDeque(listOf(page1, page2))
        val sent = ArrayList<Pair<String, Map<String, String>>>()
        val result = AnthropicAdapter.listModels("https://api.anthropic.com/v1", "sk-ant") { url, headers, _ ->
            sent += url to headers; 200 to pages.removeFirst().toByteArray()
        }
        val models = (result as EndpointModelCatalog.ProbeResult.Connected).models
        assertEquals("a retired model is never offered", listOf("claude-opus-5-5", "claude-haiku-4-5"), models.map { it.id })
        assertEquals("Claude Opus 5.5", models[0].displayName)
        assertEquals(setOf(ModelCapability.TOOLS, ModelCapability.VISION, ModelCapability.THINKING), models[0].capabilities)
        assertEquals(128_000, models[0].maxOutputTokens)
        assertTrue(models[0].contextWindow.isNotEmpty())
        assertEquals("no adaptive support: thinking is omitted for it", setOf(ModelCapability.TOOLS), models[1].capabilities)
        assertEquals(listOf("https://api.anthropic.com/v1/models?limit=1000", "https://api.anthropic.com/v1/models?limit=1000&after_id=claude-old-1"), sent.map { it.first })
        assertTrue(sent.all { (_, h) -> h["x-api-key"] == "sk-ant" && h["anthropic-version"] == AnthropicAdapter.VERSION && h["Authorization"] == null })
    }

    @Test fun aRejectedListIsAFailureNotAnEmptyCatalogue() = runBlocking {
        val result = AnthropicAdapter.listModels("https://api.anthropic.com/v1", "bad") { _, _, _ ->
            401 to """{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}""".toByteArray()
        }
        assertEquals(EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED), result)
    }

    @Test fun anthropicsHostListsThroughItsOwnAdapter() {
        assertEquals(EndpointModelCatalog.Source.ANTHROPIC, EndpointModelCatalog.Source.resolve("api.anthropic.com"))
        assertEquals("near.ai's Messages setup lists via near.ai", EndpointModelCatalog.Source.NEAR_AI, EndpointModelCatalog.Source.resolve("cloud-api.near.ai"))
        assertFalse("one account's list: stored under that key only", LiveCatalogStore.listIsPublic(EndpointModelCatalog.Source.ANTHROPIC))
        assertEquals(EndpointModelCatalog.Source.ANTHROPIC, WhereProviderPresentation.liveCatalogSource(setup("https://api.anthropic.com/v1/messages")))
    }

    /** The live list routes to the adapter: /v1/models with x-api-key, never the generic Bearer probe. */
    @Test fun theLiveCatalogRoutesAnthropicToItsAdapter() = runBlocking {
        val sent = ArrayList<Pair<String, Map<String, String>>>()
        val result = ModelCatalog.liveCatalog(EndpointModelCatalog.Source.ANTHROPIC, "https://api.anthropic.com/v1", "sk-ant") { url, headers, _ ->
            sent += url to headers; 200 to """{"data":[{"type":"model","id":"claude-opus-5-5"}],"has_more":false}""".toByteArray()
        }
        assertEquals(listOf("claude-opus-5-5"), (result as EndpointModelCatalog.ProbeResult.Connected).models.map { it.id })
        assertEquals("https://api.anthropic.com/v1/models?limit=1000", sent.single().first)
        assertEquals("sk-ant", sent.single().second["x-api-key"])
    }
}
