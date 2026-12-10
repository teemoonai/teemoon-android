// ports: teemoon/Views/Settings/AddEditProviderModel.swift (iOS v1.2.0; 1.1.2: "a key changed on the active setup re-attests with the new key")
//
// iOS's save stored the setup (updateProvider, which re-attests) BEFORE the key, so the re-attest after "fix key" asked near.ai
// with the rejected key again and the fix-key ask came straight back; d439d534 re-attests once more after the key is stored.
// Android's AppState.providerStore re-attests in setCredential, after storeCredential, and refreshAttestation cancels the
// in-flight refresh updateProvider started, so the refresh that lands reads the new key. Green on arrival: this pins it, and
// the control below is iOS's old order, which the same assertions catch.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.EndpointProbe
import ai.teemoon.providers.LocalServerKind
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderKeyValidator
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FixKeyReattestTest {
    @After fun down() { NearAIModelCatalog.tierListSeenOverride = null; NearAIModelCatalog.resetTierCache() }

    private val model = "zai-org/FIX-KEY-PROBE"
    private val near = Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = model)

    /**
     * AppState.providerStore's re-attest rule: updateProvider and setCredential each re-attest when the setup is the active one,
     * setCredential after the key is stored. [refreshAfterKey] false is iOS before d439d534: only the setup's store re-attests.
     */
    private class Store(val session: () -> ConfidentialSession, start: Provider, val refreshAfterKey: Boolean) : AddEditProviderModel.Store {
        override var providers: List<Provider> = listOf(start)
        override var currentProviderID: String? = start.id
        val keys = hashMapOf(start.id to "sk-old")
        override fun credential(provider: Provider) = keys[provider.id] ?: ""
        override fun credential(endpoint: String): String? = null
        override fun addProvider(provider: Provider): String = error("the fix-key form edits")
        override fun updateProvider(provider: Provider) {
            providers = providers.map { if (it.id == provider.id) provider else it }
            if (currentProviderID == provider.id) session().refreshAttestation()
        }
        override fun removeProvider(provider: Provider) = error("the fix-key form edits")
        override fun setCredential(apiKey: String, providerID: String) {
            keys[providerID] = apiKey
            if (refreshAfterKey && currentProviderID == providerID) session().refreshAttestation()
        }
    }

    /** The keys near.ai was asked with, in order; it rejects sk-old (AttestationRecord.keyRejected, as AttestationService.fetch leaves it). */
    private class Run(val session: ConfidentialSession, val store: Store, val fetched: List<String>)

    private fun TestScope.run(refreshAfterKey: Boolean): Run {
        NearAIModelCatalog.recordTiers(mapOf(model.lowercase() to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val fetched = ArrayList<String>()
        lateinit var s: ConfidentialSession
        val store = Store({ s }, near, refreshAfterKey)
        s = ConfidentialSession(this, { store.providers.first() }, credentialFor = store::credential,
            services = ConfidentialSession.Services(directBase = { "https://model.example" }, verifyManifests = null, fetchModelLayerManifest = null,
                verifyDcap = null, verifyNras = null, verifyTls = null, tierDeadlineMs = null, now = { AttestationRecord.preview.fetchedAt },
                fetchRecord = { _, key, m, providerID, _ ->
                    fetched += key
                    AttestationRecord.preview.copy(providerID = providerID, model = m, modelCandidates = null, keyRejected = key == "sk-old")
                }),
            sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        return Run(s, store, fetched)
    }

    /** The form "fix key" opens (MainActivity Route.EditPlace: Mode.Edit over app.providerStore), near.ai's save check answering 200. */
    private fun form(store: Store) = AddEditProviderModel(AddEditProviderModel.Mode.Edit(near)).apply {
        this.store = store
        probeCatalog = EndpointProbe.Catalog(
            detectKind = { LocalServerKind.UNKNOWN },
            listOllama = { EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING) },
            listLMStudio = { EndpointModelCatalog.ProbeResult.Failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING) },
            liveCatalog = { _, _, _, _ -> error("not listed") }, loadedOllama = { emptySet() }, loadedLMStudio = { emptySet() },
            validateKey = { _, _ -> ProviderKeyValidator.ValidationResult.SUCCESS },
            checkModels = { _, _, _ -> error("near.ai's check is its attestation report") },
            checkAttestation = { _, headers -> if (headers["Authorization"] == "Bearer sk-new") 200 else 401 })
        loadInitialValues()
    }

    @Test fun aKeyFixedInTheFormReattestsWithTheNewKey() = runTest {
        val r = run(refreshAfterKey = true)
        r.session.refreshAttestation(); advanceUntilIdle()
        assertTrue("near.ai rejected the old key: the fix-key ask", r.session.keyRejectedAsks)

        val f = form(r.store)
        assertEquals("the form opens on the stored key", "sk-old", f.apiKey)
        f.apiKey = "sk-new"
        assertTrue(f.saveChecked())
        advanceUntilIdle()

        assertEquals("the key is stored", "sk-new", r.store.keys[near.id])
        assertEquals("after the save near.ai is asked once, with the new key", listOf("sk-old", "sk-new"), r.fetched)
        assertFalse("the record that landed was asked with the new key", r.session.attestation?.keyRejected == true)
        assertFalse("the fix-key ask is gone", r.session.keyRejectedAsks)
    }

    /** iOS's order before d439d534: the only re-attest reads the key before it is stored. The assertions above would be red. */
    @Test fun controlReattestingBeforeTheKeyIsStoredAsksWithTheOldKey() = runTest {
        val r = run(refreshAfterKey = false)
        r.session.refreshAttestation(); advanceUntilIdle()
        val f = form(r.store)
        f.apiKey = "sk-new"
        assertTrue(f.saveChecked())
        advanceUntilIdle()
        assertEquals(listOf("sk-old", "sk-old"), r.fetched)
        assertTrue(r.session.keyRejectedAsks)
    }
}
