// ports: teemoonTests (iOS port pending (1.2.2); cause 5: the GPU-node leg's failure kind is kept on the record —
//        unreachable, rejected(status) or misrouted — and the send gate still reads only "read report unreached")
//
// : every GPU-leg failure read as "unreachable", so a node that answered 403, or served another model, looked like an
// outage. The kind is now kept for the record's readers; the gate, its line and its choices are unchanged (sendgate.json readNodeRule).
// Every request here goes to a planted seam on `.invalid` hosts: nothing reaches the network.
package ai.teemoon.confidential

import org.junit.After
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class GpuLegFailureTest {
    // : a fallback to a live client fails the test (testFixtures NoNetwork)
    @After fun noNetwork() = NoNetwork.check()
    @Before fun offline() {
        NoNetwork.install()
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
    }

    private val gateway = "https://gateway.invalid/v1"
    private val gpu = "https://gpu.invalid/v1"

    /** The gateway answers an empty report (so a record exists); the GPU node answers [gpuAnswer]; every other leg a 404. */
    private fun record(model: String = "", gpuAnswer: () -> Pair<Int, ByteArray>): AttestationRecord = runBlocking {
        AttestationService.fetch(gateway, "k", model, "p", gpuNodeUrl = gpu, directBase = { null },
            http = { url, _ ->
                when {
                    url.startsWith(gateway) && "model=" !in url -> 200 to """{"gateway_attestation":{}}""".toByteArray()
                    url.startsWith(gpu) -> gpuAnswer()
                    else -> 404 to ByteArray(0)
                }
            })
    }

    @Test fun aServerErrorEveryTryIsUnreachable() =
        assertEquals(GpuLegFailure.Unreachable, record { 503 to ByteArray(0) }.gpuNodeFailure)

    @Test fun aTransportErrorEveryTryIsUnreachable() =
        assertEquals(GpuLegFailure.Unreachable, record { throw IOException("reset") }.gpuNodeFailure)

    @Test fun aClientErrorIsRejectedWithItsStatus() =
        assertEquals(GpuLegFailure.Rejected(403), record { 403 to ByteArray(0) }.gpuNodeFailure)

    @Test fun aNodeServingAnotherModelEveryTryIsMisrouted() {
        val r = record(model = "m/expected") { 200 to """{"model_name":"m/other"}""".toByteArray() }
        assertNull(r.gpuNodeReport)
        assertEquals(GpuLegFailure.Misrouted, r.gpuNodeFailure)
    }

    @Test fun aReportThatArrivedHasNoFailure() {
        val r = record { 200 to """{"model_name":null}""".toByteArray() }
        assertNull(r.gpuNodeFailure)
    }

    /** The gate reads only readReportUnreached: every kind gives the unreached block, line and soft (never tamper) state. */
    @Test fun theSendGateReadsOnlyUnreached() {
        val listed = ModelCandidates.Listed(List(3) { i ->
            ModelCandidates.Enclave("i$i".toByteArray().joinToString("") { "%02x".format(it) }, "c$i", "a", null, null, ModelCandidates.Result.Clean) })
        val p = Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = AttestationRecord.preview.model ?: Provider.nearAI.model)
        val answers = listOf(null, GpuLegFailure.Unreachable, GpuLegFailure.Rejected(401), GpuLegFailure.Misrouted).map { kind ->
            val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p }, services = ConfidentialSession.Services(skipLiveAttestation = true),
                sealedModels = SealedModels(InMemorySealedModelStore()))
            s.attestation = AttestationRecord.preview.copy(modelCandidates = listed, modelCandidatesListFailed = false, gpuNodeReport = null,
                gpuIntelQuote = null, fetchedAt = java.time.Instant.now(), gpuNodeFailure = kind)
            assertFalse(s.degradeIsHardFailure)
            Triple(s.sendPolicy, s.e2eeDegradedReason, s.readNodeUnreachedAsks)
        }
        assertEquals(TrustSendPolicy.BLOCK, answers.first().first)
        assertEquals("couldn't reach the attestation server.", answers.first().second)
        assertEquals("a failure kind moved the gate or its line", List(answers.size) { answers.first() }, answers)
    }
}
