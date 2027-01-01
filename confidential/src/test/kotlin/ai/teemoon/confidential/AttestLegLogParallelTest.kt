// The attest head start (bd52951, collateral disk 6168769) merged with the leg log
// (a7b5f04c1). No Swift source of its own: it pins what the merge must keep from both sides.
//
// The head start moves the enclave list off the end of the fetch (asked the moment the model key arrives) and starts the TLS probe beside
// the fetch. The leg log records every fetch leg while a FetchLegLog is bound, and its typed TLS seam (checkTls) is the one the
// app wires. A naive merge takes the head start's lines as written: the list then rides the unwrapped client and is never recorded, and the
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
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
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
