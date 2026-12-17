// Android merge of backlog #52 (perf/121-attest-latency bd52951, perf/121-collateral-disk 6168769) onto backlog #10 part 2
// (line/121 a7b5f04c1). No Swift source of its own: it pins what the merge must keep from both sides.
//
// #52 moves the enclave list off the end of the fetch (asked the moment the model key arrives) and starts the TLS probe beside
// the fetch. #10 part 2 records every fetch leg while a FetchLegLog is bound, and its typed TLS seam (checkTls) is the one the
// app wires. A naive merge takes #52's lines as written: the list then rides the unwrapped client and is never recorded, and the
// head start keys on the legacy verifyTls seam, so the app never gets one. Both tests fail on that merge.
package ai.teemoon.confidential

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AttestLegLogParallelTest {
    @Before fun offline() {
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.recordTiers(mapOf("nearai/tier-list-seen-by-tests" to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") }, upgradeAttempted = HashSet(), sleepMs = {})
    }

    /**
     * Every leg of a recorded fetch is in its log, the list included, now that the list is asked beside the gateway (#52):
     * the gateway's answer is held until the list has been asked, so the list must be both parallel and recorded.
     */
    @Test fun everyLegIsRecordedWhenTheListIsAskedBesideTheGateway() = runBlocking {
        val r = LiveGlm53Reports.load()
        val asked = AttestAsked()
        val http: AttestationHttp = { url, headers ->
            // the list is the ed25519 ask that carries x-no-aliasing (ModelCandidates 1.1.2); the model leg's does not
            val isList = headers.keys.any { it.equals("x-no-aliasing", ignoreCase = true) }
            val isModel = !isList && "signing_algo=ed25519" in url
            val isGateway = !isModel && !isList && url.startsWith(LiveGlm53Reports.GATEWAY)
            when {
                isList -> { asked.note("list"); 200 to r.gpu.toString().toByteArray() }
                isGateway -> { asked.note(if (asked.waitFor("list")) "overlapped" else "serial"); 200 to r.gateway.toString().toByteArray() }
                isModel -> 200 to r.model.toString().toByteArray()
                else -> 200 to r.gpu.toString().toByteArray()
            }
        }
        val log = FetchLegLog()
        val record = withContext(log) {
            AttestationService.fetch(LiveGlm53Reports.GATEWAY, "", LiveGlm53Reports.MODEL, "p", LiveGlm53Reports.NODE, http = http,
                directBase = { LiveGlm53Reports.NODE }, now = { Instant.ofEpochSecond(1_762_600_000) })
        }
        assertNotNull("precondition: the model key arrived, so the list was owed", record.modelEd25519PubKey)
        assertEquals("the list is asked beside the gateway, not after it (#52)", 1, asked.count("overlapped"))
        val values = record.fetchValues!!
        for (leg in listOf(VerifyLeg.Gateway, VerifyLeg.Model, VerifyLeg.GpuNode, VerifyLeg.EnclaveList))
            assertTrue("$leg recorded: $values", values.legs(leg).any { it.status == TransportStatus.Http(200) })
        assertEquals(log.snapshot, values)
    }

    /** The app wires only the typed seam: the head start runs through it, and its probe values land as they would at adopt. */
    @Test fun theTypedSeamGetsTheHeadStartAndKeepsItsProbeValues() = runTest {
        val asked = AttestAsked()
        val probe = TlsProbeCheck(TlsProbeOutcome.Verified, fingerprint = "aa", liveSPKI = "aa", status = TransportStatus.Http(200), host = "model-node.example")
        val s = ConfidentialSession(this,
            { Provider(id = "p-near", name = "near.ai", endpoint = "https://completions.near.ai/v1", model = "zai-org/GLM-5.1-FP8") },
            credentialFor = { "" }, warn = {}, sealedModels = SealedModels(InMemorySealedModelStore()),
            services = ConfidentialSession.Services(directBase = { "https://model-node.example/v1" },
                fetchRecord = { _, _, model, providerID, _ ->
                    asked.note(if (asked.waitFor("probe")) "overlapped" else "serial")
                    AttestationRecord.preview.copy(providerID = providerID, model = model)
                },
                verifyDcap = { awaitCancellation() }, verifyNras = { _, _ -> awaitCancellation() },
                checkTls = { asked.note("probe"); probe }))
        advanceTimeBy(3_000); runCurrent()
        assertEquals("the probe ran beside the fetch", 1, asked.count("overlapped"))
        assertEquals("adopt took the head start; it did not probe again", 1, asked.count("probe"))
        assertEquals(probe.verification, s.tlsAttestation)
        assertEquals(probe, s.verifyValues.tlsProbe)
        s.clearDerivedState(resetCounts = true)
    }
}
