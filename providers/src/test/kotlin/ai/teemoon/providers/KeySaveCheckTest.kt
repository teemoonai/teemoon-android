// Android-first (1.1.2, the maintainer via pm 2026-11-26: "keys save unchecked"). A key the form had already called "key rejected" saved
// anyway, and the failure surfaced at the first send as a developer card. Save now asks the provider's own list once, on the
// endpoints the form's "fetch models" already calls (no new destination): a 401/403 keeps the form open and the key unsaved.
package ai.teemoon.providers

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeySaveCheckTest {
    private class FakeStore : AddEditProviderModel.Store {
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

    /** Every list call is recorded; [models] answers `{base}/models`, [validate] answers a preset's key endpoint. */
    private class Wire(
        val models: suspend () -> EndpointModelCatalog.ProbeResult = { EndpointModelCatalog.ProbeResult.Connected(listOf(KnownModel("m", "m", "", ""))) },
        val validate: suspend () -> ProviderKeyValidator.ValidationResult = { ProviderKeyValidator.ValidationResult.SUCCESS },
        val report: suspend () -> Int = { 200 },
    ) {
        val modelCalls = ArrayList<Pair<String, String>>(); val validateCalls = ArrayList<ProviderKeyValidator.Endpoint>()
        val reportCalls = ArrayList<Pair<String, Map<String, String>>>()
        val catalog = EndpointProbe.Catalog(
            detectKind = { LocalServerKind.UNKNOWN },
            listOllama = { EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING) },
            listLMStudio = { EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING) },
            liveCatalog = { _, _, _, _ -> error("the save check never lists through the adapters") },
            loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() },
            validateKey = { _, e -> validateCalls += e; validate() },
            checkModels = { base, key, _ -> modelCalls += base to key; models() },
            checkAttestation = { url, headers -> reportCalls += url to headers; report() })
    }

    private fun form(preset: Provider, key: String, wire: Wire, store: FakeStore = FakeStore()) =
        AddEditProviderModel(AddEditProviderModel.Mode.Add, initialPreset = preset).apply {
            this.store = store; probeCatalog = wire.catalog; loadInitialValues(); apiKey = key
            if (model.isBlank()) model = "some-model"
        }

    private val rejected = EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)

    @Test fun aRejectedKeyIsNotSavedAndTheFormSaysSo() = runBlocking {
        for (preset in listOf(Provider.fireworks, Provider.grok)) {
            val store = FakeStore(); val wire = Wire(models = { rejected })
            val f = form(preset, "bad-key", wire, store)
            assertFalse(preset.name, f.saveChecked())
            assertEquals(preset.name, emptyList<Provider>(), store.providers)
            assertTrue(preset.name, store.keys.isEmpty())
            assertEquals(preset.name, AddEditProviderModel.ConnState.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED), f.conn)
            assertEquals(preset.name, EndpointProbe.failureMessage(EndpointModelCatalog.FailureKind.UNAUTHORIZED), f.keyFieldError)
            assertEquals(preset.name, 1, f.keyFocusRequest)
            assertEquals(preset.name, 1, wire.modelCalls.size)
        }
    }

    /** The same endpoint the form's "fetch models" lists: the base the probe uses, never a new host. */
    @Test fun theCheckAsksTheFormsOwnBase() = runBlocking {
        val fw = Wire()
        assertTrue(form(Provider.fireworks, "fw-key", fw).saveChecked())
        assertEquals(listOf("https://api.fireworks.ai/inference/v1" to "fw-key"), fw.modelCalls)
    }

    /** OpenRouter's /models answers 200 to any bearer; its form already asks /auth/key, so the check does too. */
    @Test fun openRouterAsksItsKeyEndpoint() = runBlocking {
        val store = FakeStore(); val wire = Wire(validate = { ProviderKeyValidator.ValidationResult.UNAUTHORIZED })
        val f = form(Provider.openRouter, "sk-or-bad", wire, store)
        assertFalse(f.saveChecked())
        assertTrue(store.keys.isEmpty())
        assertEquals(listOf(ProviderKeyValidator.Endpoint.OPEN_ROUTER), wire.validateCalls)
        assertTrue("no /models call for OpenRouter", wire.modelCalls.isEmpty())
    }

    @Test fun anAcceptedKeySavesWithNoNotice() = runBlocking {
        val store = FakeStore(); val f = form(Provider.fireworks, "fw-good", Wire(), store)
        assertTrue(f.saveChecked())
        assertEquals("fw-good", store.keys.values.single())
        assertNull(f.keyUncheckedNotice)
        assertNull(f.keyFieldError)
    }

    /** Offline, a timeout, a 5xx, a rate limit: nothing is known about the key, so it saves, and the form says it wasn't checked. */
    @Test fun aNetworkFailureSavesAndSaysItWasNotChecked() = runBlocking {
        val unknowns = listOf(EndpointModelCatalog.FailureKind.OFFLINE, EndpointModelCatalog.FailureKind.NOTHING_LISTENING, EndpointModelCatalog.FailureKind.RATE_LIMITED, EndpointModelCatalog.FailureKind.BAD_RESPONSE)
        for (kind in unknowns) {
            val store = FakeStore(); val f = form(Provider.fireworks, "fw-key", Wire(models = { EndpointModelCatalog.ProbeResult.Failed(kind) }), store)
            assertTrue("$kind", f.saveChecked())
            assertEquals("$kind", "fw-key", store.keys.values.single())
            assertEquals("$kind", AddEditProviderModel.KeySaveCopy.UNCHECKED, f.keyUncheckedNotice)
        }
        // the seam threw (a timeout surfaces as a thrown IOException on some paths)
        val store = FakeStore(); val f = form(Provider.fireworks, "fw-key", Wire(models = { throw IOException("timeout") }), store)
        assertTrue(f.saveChecked())
        assertEquals(AddEditProviderModel.KeySaveCopy.UNCHECKED, f.keyUncheckedNotice)
        val or = FakeStore(); val o = form(Provider.openRouter, "sk-or", Wire(validate = { ProviderKeyValidator.ValidationResult.OTHER_FAILURE }), or)
        assertTrue(o.saveChecked())
        assertEquals(AddEditProviderModel.KeySaveCopy.UNCHECKED, o.keyUncheckedNotice)
    }

    /**
     * #66 (onboarding map 2026-12-14; pm scope change the same day): a 402 used to count as accepted silently, so a key on an
     * account with no credit saved and failed at the first send. The key is real and the user may be about to add credit, so it
     * SAVES, and the form says plainly that messages will fail until they do (OpenRouter: a zero balance still allows free
     * models; a 402 is a NEGATIVE balance, which blocks everything). On every check that can see one: the generic /models,
     * OpenRouter's /auth/key, near.ai's attestation report. Android-first.
     */
    @Test fun noCreditSavesWithAWarning() = runBlocking {
        val noCredit = EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.PAYMENT_REQUIRED)
        val cases = listOf(
            form(Provider.fireworks, "fw-key", Wire(models = { noCredit }), FakeStore()),
            form(Provider.grok, "xai-key", Wire(models = { noCredit }), FakeStore()),
            form(Provider.openRouter, "sk-or", Wire(validate = { ProviderKeyValidator.ValidationResult.PAYMENT_REQUIRED }), FakeStore()),
            form(Provider.nearAI, "sk-near", Wire(report = { 402 }), FakeStore()),
        )
        for (f in cases) {
            val label = f.name; val key = f.apiKey
            assertTrue(label, f.saveChecked())
            assertEquals(label, key, (f.store as FakeStore).keys.values.single())
            assertEquals(label, AddEditProviderModel.KeySaveCopy.NO_CREDIT, f.keyUncheckedNotice)
            assertEquals(label, AddEditProviderModel.KeySaveCopy.NO_CREDIT_TITLE, f.keyNoticeTitle)
            assertNull(label, f.keyFieldError)
        }
    }

    /** #66, final wording (the maintainer 2026-12-16; iOS KeySaveCheckTests.theNoCreditCopyIsFinal (iOS v1.2.1)): no hedge — a 402 means messages fail. */
    @Test fun theNoCreditCopyIsFinal() {
        assertEquals("key saved, no credit", AddEditProviderModel.KeySaveCopy.NO_CREDIT_TITLE)
        assertEquals("this account is out of credit, so messages will fail until you add credit with the provider.", AddEditProviderModel.KeySaveCopy.NO_CREDIT)
    }

    /** The "not checked" alert keeps its approved title; only the 402 warning has its own. */
    @Test fun theUncheckedAlertKeepsItsTitle() = runBlocking {
        val f = form(Provider.fireworks, "fw-key", Wire(models = { EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.OFFLINE) }))
        assertTrue(f.saveChecked())
        assertEquals(AddEditProviderModel.KeySaveCopy.UNCHECKED_TITLE, f.keyNoticeTitle)
        val n = form(Provider.nvidia, "nvapi-x", Wire())
        assertTrue(n.saveChecked())
        assertEquals(AddEditProviderModel.KeySaveCopy.UNCHECKED_TITLE, n.keyNoticeTitle)
    }

    /**
     * No /models to ask (Brave Answers' fixed model, whose only check is a paid search), no key, a detected Ollama: no call.
     * #66: Brave saves unchecked SAYING so — it used to save silently, and a typo surfaced only at the first send.
     */
    @Test fun skippedSetupsSaveWithoutACall() = runBlocking {
        val brave = Wire(); val b = form(Provider.braveAnswers, "brave-key", brave)
        assertTrue(b.saveChecked())
        assertTrue(brave.modelCalls.isEmpty() && brave.validateCalls.isEmpty())
        assertEquals(AddEditProviderModel.KeySaveCopy.UNCHECKED, b.keyUncheckedNotice)

        val keyless = Wire()
        val k = AddEditProviderModel(AddEditProviderModel.Mode.Add).apply { store = FakeStore(); probeCatalog = keyless.catalog; scheme = EndpointScheme.HTTP; endpointHost = "192.168.1.9:1234/v1"; name = "box"; model = "qwen" }
        assertTrue(k.saveChecked())
        assertTrue(keyless.modelCalls.isEmpty())

        val ollama = Wire()
        val o = AddEditProviderModel(AddEditProviderModel.Mode.Add).apply { store = FakeStore(); probeCatalog = ollama.catalog; scheme = EndpointScheme.HTTP; endpointHost = "192.168.1.9:11434"; name = "box"; model = "gemma"; apiKey = "anything"; localKind = LocalServerKind.OLLAMA }
        assertTrue(o.saveChecked())
        assertTrue(ollama.modelCalls.isEmpty())
    }

    /** A key edited while its check was out is not the key that was checked: nothing saves on the stale answer. */
    @Test fun anEditDuringTheCheckSavesNothing() = runBlocking {
        val store = FakeStore()
        lateinit var f: AddEditProviderModel
        val wire = Wire(models = { f.apiKey = "fw-edited"; EndpointModelCatalog.ProbeResult.Connected(listOf(KnownModel("m", "m", "", ""))) })
        f = form(Provider.fireworks, "fw-first", wire, store)
        assertFalse(f.saveChecked())
        assertTrue(store.keys.isEmpty())
    }

    /** The existing refusals still come first and cost no call: an invalid form, a required key left blank. */
    @Test fun theExistingRefusalsComeFirst() = runBlocking {
        val wire = Wire()
        val blank = form(Provider.fireworks, "", wire)
        assertFalse(blank.saveChecked())
        assertTrue(blank.keyFieldError!!.startsWith("enter your"))
        assertTrue(wire.modelCalls.isEmpty())
    }

    /**
     * near.ai's /v1/models answers 200 to a bad key and to none (probed 2026-11-26), so it can't vouch for a key. Its check is the
     * authenticated attestation report the app already fetches (same host and path, 401 to a bad key): never /models.
     */
    @Test fun nearAIChecksTheAttestationReportNeverModels() = runBlocking {
        val wire = Wire()
        val f = form(Provider.nearAI, "sk-near", wire)
        assertTrue(f.saveChecked())
        assertTrue("near.ai's /models accepts any key", wire.modelCalls.isEmpty())
        val (url, headers) = wire.reportCalls.single()
        assertTrue(url, url.startsWith("https://cloud-api.near.ai/v1/attestation/report?"))
        assertTrue(url, url.contains("model=" + java.net.URLEncoder.encode(f.model, "UTF-8")))
        assertEquals("Bearer sk-near", headers["Authorization"])
    }

    @Test fun nearAIRejectingTheKeyRefusesTheSave() = runBlocking {
        for (status in listOf(401, 403)) {
            val store = FakeStore(); val f = form(Provider.nearAI, "sk-bad", Wire(report = { status }), store)
            assertFalse("$status", f.saveChecked())
            assertTrue("$status", store.keys.isEmpty())
            assertEquals("$status", AddEditProviderModel.ConnState.Failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED), f.conn)
        }
        for (status in listOf(500, 503)) {
            val store = FakeStore(); val f = form(Provider.nearAI, "sk", Wire(report = { status }), store)
            assertTrue("$status", f.saveChecked())
            assertEquals("$status", AddEditProviderModel.KeySaveCopy.UNCHECKED, f.keyUncheckedNotice)
        }
        val store = FakeStore(); val f = form(Provider.nearAI, "sk", Wire(report = { throw IOException("offline") }), store)
        assertTrue(f.saveChecked())
        assertEquals(AddEditProviderModel.KeySaveCopy.UNCHECKED, f.keyUncheckedNotice)
    }

    /**
     * NVIDIA's /v1/models answers 200 to a bad key (probed 2026-11-26): a /models check there always passes, so there is none.
     * NVIDIA saves like a provider without a check. Adding one back would pass every key and claim it was checked.
     */
    @Test fun nvidiaHasNoCheck() = runBlocking {
        val wire = Wire(models = { rejected })
        val store = FakeStore(); val f = form(Provider.nvidia, "nvapi-anything", wire, store)
        assertTrue(f.saveChecked())
        assertTrue(wire.modelCalls.isEmpty() && wire.validateCalls.isEmpty() && wire.reportCalls.isEmpty())
        // #66: it saves, and says it wasn't checked — the alert a network failure shows, never a silent pass
        assertEquals(AddEditProviderModel.KeySaveCopy.UNCHECKED, f.keyUncheckedNotice)
        assertEquals("nvapi-anything", store.keys.values.single())
    }

    /**
     * Brave's "test connection" IS an authenticated check (a user-initiated, paid search). A key it just accepted saves with no
     * "not checked" alert and no second search; the same key after an edit is a different key and gets the alert.
     */
    @Test fun braveTestedThisKeySavesWithoutTheAlert() = runBlocking {
        val wire = Wire()
        val f = form(Provider.braveAnswers, "brave-key", wire)
        f.probe(userInitiated = true)
        assertEquals(listOf(ProviderKeyValidator.Endpoint.BRAVE_SEARCH), wire.validateCalls)
        assertTrue(f.saveChecked())
        assertNull(f.keyUncheckedNotice)
        assertEquals("save makes no second paid search", 1, wire.validateCalls.size)

        val edited = form(Provider.braveAnswers, "brave-key", Wire())
        edited.probe(userInitiated = true)
        edited.apiKey = "brave-key-2"
        assertTrue(edited.saveChecked())
        assertEquals(AddEditProviderModel.KeySaveCopy.UNCHECKED, edited.keyUncheckedNotice)

        val refused = form(Provider.braveAnswers, "brave-bad", Wire(validate = { ProviderKeyValidator.ValidationResult.UNAUTHORIZED }))
        refused.probe(userInitiated = true)
        assertTrue(refused.saveChecked())
        assertEquals("a test that failed confirms nothing", AddEditProviderModel.KeySaveCopy.UNCHECKED, refused.keyUncheckedNotice)
    }
}
