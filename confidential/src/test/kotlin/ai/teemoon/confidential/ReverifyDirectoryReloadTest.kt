// ports: teemoonTests (iOS port pending (1.2.2); cause 2: a user re-verify, or a refetch replacing a record with no
//        GPU-node report, reloads near.ai's endpoint directory first; the TLS head start waits for that reload)
//
// : the directory (model → direct host) was cached for an hour and a re-verify read the same cache, so the GPU leg kept
// asking a host near.ai no longer served the model from. A record with no GPU-node report is the sign of exactly that.
package ai.teemoon.confidential

import org.junit.After
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class ReverifyDirectoryReloadTest {
    // : a fallback to a live client fails the test (testFixtures NoNetwork)
    @After fun noNetwork() = NoNetwork.check()
    @Before fun offline() {
        NoNetwork.install()
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.recordTiers(mapOf("nearai/tier-list-seen-by-tests" to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
    }

    private val provider = Provider(id = "p-near", name = "near.ai", endpoint = "https://completions.near.ai/v1", model = "zai-org/GLM-5.1-FP8")
    private val clock: Instant = Instant.now()
    private val steps = mutableListOf<String>()
    private var withGpuReport = true
    private var reloadGate: CompletableDeferred<Unit>? = null

    private fun record(model: String) = AttestationRecord.preview.copy(providerID = "p-near", model = model, fetchedAt = clock,
        gpuNodeReport = if (withGpuReport) JsonObject(emptyMap()) else null)

    private fun session(scope: CoroutineScope) = ConfidentialSession(scope, { provider }, credentialFor = { "" }, warn = {},
        sealedModels = SealedModels(InMemorySealedModelStore()),
        services = ConfidentialSession.Services(
            directBase = { steps += "directBase"; "https://gpu.invalid/v1" },
            reloadDirectory = { steps += "reload"; reloadGate?.await() },
            fetchRecord = { _, _, model, _, _ -> steps += "fetch"; record(model) },
            verifyDcap = { awaitCancellation() }, verifyNras = { _, _ -> awaitCancellation() },
            verifyTls = { steps += "tls"; awaitCancellation() }, now = { clock }))

    @Test fun aReverifyReloadsTheDirectoryBeforeItsFetch() = runTest {
        val s = session(this); runCurrent()
        assertEquals("the launch fetch reads the cached directory", "directBase", steps.first())
        steps.clear()
        s.reverify(); runCurrent()
        assertEquals(listOf("reload", "directBase"), steps.take(2))
        assertEquals(1, steps.count { it == "fetch" })
        s.clearDerivedState(resetCounts = true)
    }

    @Test fun theSendAsksRetryIsAUserReverifyToo() = runTest {
        val s = session(this); runCurrent(); steps.clear()
        s.retryVerification(); runCurrent()
        assertEquals("reload", steps.firstOrNull())
        s.clearDerivedState(resetCounts = true)
    }

    @Test fun aRefetchReplacingARecordWithNoGpuReportReloads() = runTest {
        withGpuReport = false
        val s = session(this); runCurrent(); steps.clear()
        s.refreshAttestation(keepExisting = true); runCurrent()
        assertEquals("reload", steps.firstOrNull())
        s.clearDerivedState(resetCounts = true)
    }

    @Test fun aRefetchReplacingARecordWithAGpuReportKeepsTheCache() = runTest {
        val s = session(this); runCurrent(); steps.clear()
        s.refreshAttestation(keepExisting = true); runCurrent()
        assertEquals(0, steps.count { it == "reload" })
        s.clearDerivedState(resetCounts = true)
    }

    @Test fun theFirstFetchKeepsTheCache() = runTest {
        withGpuReport = false
        session(this).also { runCurrent() }.clearDerivedState(resetCounts = true)
        assertEquals("no record is being replaced", 0, steps.count { it == "reload" })
    }

    @Test fun theTlsHeadStartWaitsForTheReload() = runTest {
        val s = session(this); runCurrent(); steps.clear()
        reloadGate = CompletableDeferred()
        s.reverify(); runCurrent()
        assertEquals("the probe or the fetch ran on the old directory", listOf("reload"), steps)
        reloadGate!!.complete(Unit); runCurrent()
        assertEquals(listOf("reload", "directBase"), steps.take(2))
        assertEquals(1, steps.count { it == "tls" })
        s.clearDerivedState(resetCounts = true)
    }
}
