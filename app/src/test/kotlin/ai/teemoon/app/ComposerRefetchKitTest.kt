// ports: teemoonTests/KeyRejectedTests.swift (iOS v1.3.0; theRule over the composer vectors; ComposerRefetchBeforeAskTests.theFirstTapOnlineGetsTheFixKeyAsk)
//
// sendgate.json 0.9.1 `sendRefetch` vectors with a `gate` (the composer's confirm/block tap), run through the composer's seam:
// ChatViewModel.sendRefetchPort → SendRefetchGate.first, over a real ConfidentialSession in the vector's state.
package ai.teemoon.app

import ai.teemoon.chat.SendPrep
import ai.teemoon.confidential.AttestationKeyRejected
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.InMemorySealedModelStore
import ai.teemoon.confidential.SealedModels
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ComposerRefetchKitTest {
    private val dispatcher = UnconfinedTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher) }
    @After fun down() { Dispatchers.resetMain(); NearAIModelCatalog.tierListSeenOverride = null; NearAIModelCatalog.resetTierCache() }

    private val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/sendgate.json")!!.reader().readText()).jsonObject
    private val model = "zai-org/COMPOSER-REFETCH-PROBE"
    private val near = Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = model)

    @Test fun everyComposerVectorRunsThroughTheTap() = runTest(dispatcher) {
        val composer = kit.getValue("sendRefetch").jsonArray.map { it.jsonObject }.filter { "gate" in it }
        assertEquals(2, composer.size)
        NearAIModelCatalog.recordTiers(mapOf(model.lowercase() to NearAIModelCatalog.Confidentiality.TEE_OWN))
        for (v in composer) {
            val name = v.getValue("name").jsonPrimitive.content
            val now = Instant.parse("2026-11-27T05:00:00Z")
            var fetches = 0
            val s = ConfidentialSession(this, { near }, credentialFor = { "sk-fake-0" }, services = ConfidentialSession.Services(
                directBase = { "https://model.example" }, verifyManifests = null, fetchModelLayerManifest = null, verifyDcap = null, verifyNras = null,
                verifyTls = null, tierDeadlineMs = null, now = { now },
                fetchRecord = { _, _, _, _, _ -> fetches += 1; throw AttestationKeyRejected(401) }), sealedModels = SealedModels(InMemorySealedModelStore()))
            advanceUntilIdle(); fetches = 0   // the session's own first refresh, before the vector's state
            // the vector's state: no record, the last fetch's answer, and when it was asked
            val last = v.getValue("lastFetch").jsonPrimitive.content
            s.attestationFetchFailed = last != "none"
            s.attestationKeyRejected = last == "keyRejected"
            s.attestationAttemptedAt = now.minusSeconds(v.getValue("secondsSinceAttempt").jsonPrimitive.double.toLong())
            val gate = v.getValue("gate").jsonPrimitive.content
            assertEquals("$name: the composer's gate", gate, s.sendPolicyAfterConfirmations.name.lowercase())
            val vm = ChatViewModel(provider = { near }, session = s)
            val refetchGate = SendRefetchGate(this, vm.sendRefetchPort())
            val prep = if (gate == "block") SendPrep.BLOCKED_E2EE else SendPrep.CONFIRM_E2EE
            val reread = ArrayList<TrustSendPolicy>()
            val waits = refetchGate.first(prep, refetched = false, tap = { vm.draftTap("hello", emptyList()) }, retireHeldRetry = {}) { reread += it }
            advanceUntilIdle()
            val refetch = v.getValue("refetch").jsonPrimitive.boolean
            assertEquals("$name: refetch", refetch, waits)
            assertEquals("$name: near.ai asked again", if (refetch) 1 else 0, fetches)
            // a refetch re-reads the gate once: near.ai rejected the key, so it is the block (fix key)
            if (refetch) assertEquals(name, listOf(TrustSendPolicy.BLOCK), reread) else assertTrue(name, reread.isEmpty())
        }
    }
}
