// android-only: iOS port pending (1.2.2) (an Anthropic key is recognised like the others, the maintainer's call, 2026-12-20)
//
// An entry of the shared table since 2026-12-23 (keyproviders.json, `onlyItsPrefixes`): sk-ant- and ANTHROPIC_API_KEY / ANTHROPIC_KEY /
// CLAUDE_API_KEY name it, and a bare sk- under one of those names is a mismatch. A detected Anthropic key
// is saved as a custom server there, in no list (the maintainer's call, 2026-12-22), and is checked on the Messages models list (x-api-key + anthropic-version, as
// AnthropicAdapter sends it); detection itself sends nothing.
package ai.teemoon.providers

import ai.teemoon.providers.HostKeyWire.Companion.ANT
import ai.teemoon.providers.HostKeyWire.Companion.OR1
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnthropicKeyDetectTest {
    private class FormStore : AddEditProviderModel.Store {
        override var providers: List<Provider> = emptyList()
        override var currentProviderID: String? = null
        val keys = HashMap<String, String>()
        override fun credential(provider: Provider) = keys[provider.id] ?: ""
        override fun credential(endpoint: String): String? = null
        override fun addProvider(provider: Provider): String { providers = providers + provider; return provider.id }
        override fun updateProvider(provider: Provider) { providers = providers.map { if (it.id == provider.id) provider else it } }
        override fun removeProvider(provider: Provider) { providers = providers.filterNot { it.id == provider.id } }
        override fun setCredential(apiKey: String, providerID: String) { keys[providerID] = apiKey }
    }

    private val proj = "sk-proj-TESTtestTESTtest0123456789abcdefABCDEF"

    private val anthropic = KeyServer.anthropic

    @Test fun theAnthropicEntryIsSavedAsTheAnthropicSetup() {
        assertEquals("anthropic", anthropic.label)
        assertEquals(Provider.anthropic, anthropic.destination(anthropic.addresses.single()).provider())
        assertTrue("it is no preset", KeyService.entries.none { it.word == "anthropic" })
    }

    @Test fun thePrefixVectors() {
        assertEquals(KeyPrefix.Guess.Server(anthropic), KeyPrefix.guess(ANT))
        assertEquals("sk-proj- is openai's alone", KeyPrefix.Guess.Server(KeyServer.named("OPENAI_API_KEY")!!), KeyPrefix.guess(proj))
        assertEquals(KeyPrefix.Guess.Service(KeyService.OPEN_ROUTER), KeyPrefix.guess(OR1))
    }

    @Test fun theEnvNamesSayAnthropic() {
        for (name in listOf("ANTHROPIC_API_KEY", "ANTHROPIC_KEY", "CLAUDE_API_KEY"))
            assertEquals(name, listOf(KeyPaste.Found(ANT, name, KeyPaste.Found.Verdict.Server(anthropic))), KeyPaste.parse("$name=$ANT\n").found)
    }

    @Test fun anAnthropicNameOnAnotherPrefixIsAMismatch() {
        val found = KeyPaste.parse("ANTHROPIC_API_KEY=$OR1\n").found.single()
        assertEquals(KeyPaste.Found.Verdict.Mismatch(KeyPrefix.Guess.Service(KeyService.OPEN_ROUTER)), found.verdict)
    }

    /** The one-key field knows the presets only: an Anthropic key goes to an address the user types, and to no preset by hand. */
    @Test fun theOneKeyFieldOffersAnAnthropicKeyNoPreset() {
        val e = AddKeyEntry().also { it.key = "  $ANT\n" }
        assertEquals(AddKeyEntry.State.Unrecognised, e.state); assertEquals(listOf(AddKeyEntry.Choice.OtherCompatible), e.changeChoices)
        e.choose(AddKeyEntry.Choice.Service(KeyService.NEAR_AI)); assertEquals(null, e.destination)
    }

    @Test fun severalKeysCheckAnAnthropicKeyOnTheMessagesListAndSaveItOnTheAnthropicPreset() = runBlocking {
        val wire = HostKeyWire(HostKeyWire.allWork + ("api.anthropic.com" to 200))
        val store = AddKeysModelTest.Store()
        val m = AddKeysModel(wire.catalog).also { it.store = store }
        m.paste("ANTHROPIC_API_KEY=$ANT\nOPENROUTER_API_KEY=$OR1\n")
        assertTrue("detection never sends a key", wire.asked.isEmpty())
        assertEquals("anthropic", m.rows.first { it.found.key == ANT }.placeName)
        m.checkAll()
        val antAsks = wire.asked.filter { it.key == ANT }
        // the check, then the accepted key's own list for the model it starts with (anAutodetectedAnthropicKeyIsSavedWithAModelFromItsOwnList)
        assertEquals("its own provider only, at one address", List(2) { HostKeyWire.Asked("api.anthropic.com", "/v1/models", ANT) }, antAsks)
        val h = wire.keyStatusHeaders.single()
        assertEquals(ANT, h["x-api-key"])
        assertEquals(AnthropicAdapter.headers(ANT), h)
        assertFalse("never Bearer", h.containsKey("Authorization"))
        assertEquals(AddKeysModel.Check.Works, m.rows.first { it.found.key == ANT }.check)
        assertEquals(2, m.checkAndSave())
        assertEquals(ANT, store.keys[Provider.anthropic.endpoint])
        assertEquals(OR1, store.keys[Provider.openRouter.endpoint])
    }

    /**
     * protects: rule A, "a pasted sk-ant- key or ANTHROPIC_API_KEY is still recognised, and is saved as a custom server at Anthropic's
     * address, labelled anthropic" (the maintainer's rules, 2026-12-22; the independent review of that change). Anthropic's address has
     * no compiled model, and "autodetect keys" saved the setup with none: at first run the save ended in a chat whose place had no
     * model to send to. The key's own list names the model it starts with; a key that replaces a saved one brings none, so the
     * setup keeps the model it was running (ProviderHealing.addProvider).
     */
    @Test fun anAutodetectedAnthropicKeyIsSavedWithAModelFromItsOwnList() = runBlocking {
        data class Listed(val base: String, val key: String, val known: Provider.WireFormat?, val header: String?)
        val listed = ArrayList<Listed>()
        val models = EndpointModelCatalog.ProbeResult.Connected(listOf(KnownModel("claude-newest", "Claude Newest", "anthropic", ""), KnownModel("claude-older", "Claude Older", "anthropic", "")))
        fun wire(status: Int) = HostKeyWire(HostKeyWire.allWork + ("api.anthropic.com" to status)).catalog.copy(
            askServer = { base, key, known, header -> listed += Listed(base, key, known, header); ServerApi.Answer(Provider.WireFormat.ANTHROPIC_MESSAGES, null, models) })
        class Saved(var existing: String? = null) : AddKeysModel.Store {
            val setups = ArrayList<Pair<Provider, String>>()
            override fun credential(endpoint: String) = existing.takeIf { endpoint == Provider.anthropic.endpoint }
            override fun connect(preset: Provider, apiKey: String) { setups += preset to apiKey }
        }
        val store = Saved()
        val m = AddKeysModel(wire(200)).also { it.store = store }
        m.paste("ANTHROPIC_API_KEY=$ANT\n"); m.checkAll()
        assertEquals(1, m.checkAndSave())
        val (setup, key) = store.setups.single()
        assertEquals(listOf("anthropic", "https://api.anthropic.com/v1/messages", "claude-newest", ANT), listOf(setup.name, setup.endpoint, setup.model, key))
        assertEquals("the list is its own address's, asked as its sends ask", listOf(Listed("https://api.anthropic.com/v1", ANT, Provider.WireFormat.ANTHROPIC_MESSAGES, null)), listed)

        // a refused key lists nothing
        listed.clear()
        AddKeysModel(wire(401)).also { it.store = Saved(); it.paste("$ANT\n"); it.checkAll() }
        assertTrue(listed.isEmpty())

        // replacing a saved key: the setup's own model stays, so the key brings none
        val replacing = Saved(existing = "sk-ant-api03-the-old-key-0123456789")
        val r = AddKeysModel(wire(200)).also { it.store = replacing }
        r.paste("$ANT\n"); r.checkAll(); r.decideReplace(r.rows.single().id, true)
        assertEquals(1, r.checkAndSave()); assertEquals("", replacing.setups.single().first.model)
    }

    @Test fun aRejectedAnthropicKeyIsNotSaved() = runBlocking {
        val wire = HostKeyWire(mapOf("api.anthropic.com" to 401))
        val store = AddKeysModelTest.Store()
        val m = AddKeysModel(wire.catalog).also { it.store = store }
        m.paste("$ANT\n")
        m.checkAll()
        assertEquals(AddKeysModel.Check.Rejected, m.rows.single().check)
        assertEquals(0, m.checkAndSave())
        assertTrue(store.keys.isEmpty())
    }

    // keypaste 0.2.0: an Anthropic key is never asked about and never reaches near.ai's attestation check, whatever name it
    // was pasted under. Its "change" list is anthropic and "another openai-compatible server" (an endpoint the user types)
    // only — never near.ai, another named provider or the web-search key (security review M1, the maintainer's call, 2026-12-20).
    @Test fun skAntIsAnthropicNeverNearAI() = runBlocking {
        for (k in listOf(ANT, "sk-ant-", "  $ANT\n")) {
            assertEquals(k, KeyPrefix.Guess.Server(anthropic), KeyPrefix.guess(k))
            assertFalse(k, AddKeyEntry().also { it.key = k }.state == AddKeyEntry.State.AskSK)
        }
        assertEquals("sk-an is not sk-ant-", KeyPrefix.Guess.AskSK, KeyPrefix.guess("sk-an"))
        // pasted under a near.ai name it is a mismatch: no service, so neither checked nor saved anywhere
        val wire = HostKeyWire(HostKeyWire.allWork + ("api.anthropic.com" to 200))
        val store = AddKeysModelTest.Store()
        val m = AddKeysModel(wire.catalog).also { it.store = store }
        m.paste("NEAR_AI_API_KEY=$ANT\nMY_LLM_KEY=$ANT\n")
        val row = m.rows.single()
        assertEquals(KeyPaste.Found.Verdict.Mismatch(KeyPrefix.Guess.Server(anthropic)), row.found.verdict)
        assertEquals(null, row.service)
        m.checkAll()
        assertEquals(AddKeysModel.Check.Mismatch, m.rows.single().check)
        assertEquals(0, m.checkAndSave())
        assertTrue("an Anthropic key never reaches near.ai", wire.asked.none { it.host == "cloud-api.near.ai" })
        assertTrue(store.keys.isEmpty())
        // bare or under an unknown name it is Anthropic's, and only api.anthropic.com is asked
        val wire2 = HostKeyWire(HostKeyWire.allWork + ("api.anthropic.com" to 200))
        val m2 = AddKeysModel(wire2.catalog).also { it.store = AddKeysModelTest.Store() }
        m2.paste("MY_LLM_KEY=$ANT\n")
        assertEquals("anthropic", m2.rows.single().placeName)
        m2.checkAll()
        assertEquals(setOf("api.anthropic.com"), wire2.asked.map { it.host }.toSet())
    }

    @Test fun addSeveralKeysNamesTheEnvVariablesAnthropic() {
        val m = AddKeysModel(HostKeyWire(emptyMap()).catalog)
        m.paste("export ANTHROPIC_API_KEY=$ANT\n")
        val row = m.rows.single()
        assertEquals("ANTHROPIC_API_KEY", row.found.name)
        assertEquals("anthropic", row.placeName)
        // an anthropic name on a bare sk- key is a mismatch, not near.ai
        val bad = KeyPaste.parse("ANTHROPIC_KEY=${HostKeyWire.NEAR}\n").found.single()
        assertEquals(KeyPaste.Found.Verdict.Mismatch(KeyPrefix.Guess.AskSK), bad.verdict)
    }

    // ---- security review, round 2 (the maintainer's call, 2026-12-20) ----

    /** M1: a definite prefix is never offered another named provider or the web-search key by hand. */
    @Test fun aDefinitePrefixChangesOnlyToItsOwnServiceOrATypedEndpoint() {
        val definite = mapOf(OR1 to KeyService.OPEN_ROUTER, HostKeyWire.XAI to KeyService.GROK,
            "nvapi-TESTtestTESTtest0123456789" to KeyService.NVIDIA, "fw_TESTtestTESTtest0123456789" to KeyService.FIREWORKS)
        for ((k, svc) in definite) {
            val e = AddKeyEntry().also { it.key = k }
            assertEquals(k, listOf(AddKeyEntry.Choice.Service(svc), AddKeyEntry.Choice.OtherCompatible), e.changeChoices)
            for (other in KeyService.entries - svc) {
                e.choose(AddKeyEntry.Choice.Service(other))
                assertEquals("$k never goes to ${other.word}", AddKeyEntry.State.LooksLike(svc), e.state)
                assertEquals(k, svc.host, e.destinationHost)
            }
            e.choose(AddKeyEntry.Choice.OtherCompatible)
            assertEquals(AddKeyEntry.Choice.OtherCompatible, e.destination)
        }
        // bare sk- and BSA keep asking, and keep the full list of what is offered
        assertEquals("another known provider's key goes only to an address the user types", listOf(AddKeyEntry.Choice.OtherCompatible), AddKeyEntry().also { it.key = proj }.changeChoices)
        for (k in listOf(HostKeyWire.NEAR, "BSAtestTESTtestTEST0123456789")) {
            val e = AddKeyEntry().also { it.key = k }
            assertEquals(k, KeyService.entries.map { AddKeyEntry.Choice.Service(it) } + AddKeyEntry.Choice.OtherCompatible, e.changeChoices)
        }
    }

    /** M3: a cancelled probe does not leave the connection row on "testing". */
    @Test fun aCancelledProbeGoesBackToIdle() = runBlocking {
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val f = AddEditProviderModel(AddEditProviderModel.Mode.Add, initialKey = HostKeyWire.FW, initialPreset = Provider.fireworks).apply {
            store = FormStore(); loadInitialValues()
            probeCatalog = HostKeyWire(emptyMap()).catalog.copy(liveCatalog = { _, _, _, _ -> started.complete(Unit); kotlinx.coroutines.awaitCancellation() })
        }
        val job = launch { f.probe() }
        started.await()
        assertEquals(AddEditProviderModel.ConnState.Testing, f.conn)
        job.cancelAndJoin()
        assertEquals(AddEditProviderModel.ConnState.Idle, f.conn)
    }
}
