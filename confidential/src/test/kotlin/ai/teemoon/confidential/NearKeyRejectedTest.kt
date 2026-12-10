// Android-first (1.1.2, the maintainer via pm 2026-11-26: "a bad near.ai key looks like a trust failure"); iOS does the same fix in parallel.
//
// With a bad near.ai key the gateway answers 401 to /attestation/report (served only to an authenticated key, SelfVerifyScript.kt)
// and to the enclave list, the direct host still serves the model's key, and the send asked "couldn't load near.ai's list of
// enclaves … retry verification": a retry that can never pass and never names the key. A 401/403 on either fetch is now its own
// typed reason (AttestationFetchFailure.KEY_REJECTED); a 5xx, a 404 or a thrown transport error keep today's list-failed ask.
package ai.teemoon.confidential

import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.io.IOException
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class NearKeyRejectedTest {
    @After fun down() { NearAIModelCatalog.tierListSeenOverride = null; NearAIModelCatalog.resetTierCache() }

    private val gateway = "https://cloud-api.near.ai/v1"
    private val model = "zai-org/GLM-5.1-FP8"
    private val directBase: suspend (String) -> String? = { "https://glm-5-1.completions.near.ai/v1" }
    private val keyHex = "ab".repeat(32)
    private val ed25519Report = """{"model_name":"$model","signing_public_key":"$keyHex","nvidia_payload":"{\"arch\":\"HOPPER\"}","info":{"os_image_hash":"hash-model-os"}}"""

    /** Everything on the gateway host answers [status]; the direct host serves the model's key, as in the field. */
    private fun gatewayAnswers(status: Int): AttestationHttp = { url, _ ->
        if (url.startsWith(gateway)) status to """{"error":{"message":"Invalid API key"}}""".encodeToByteArray() else 200 to ed25519Report.encodeToByteArray()
    }

    // MARK: the mapping

    @Test fun a401Or403IsTheKeyRejected() {
        assertEquals(AttestationFetchFailure.KEY_REJECTED, AttestationFetchFailure.of(401))
        assertEquals(AttestationFetchFailure.KEY_REJECTED, AttestationFetchFailure.of(403))
    }

    @Test fun otherStatusesAreNotAboutTheKey() {
        for (s in listOf(400, 404, 429, 500, 502, 503)) assertEquals("$s", AttestationFetchFailure.UNAVAILABLE, AttestationFetchFailure.of(s))
    }

    /** iOS AttestationFetchFailure(status:keyed:) (iOS v1.2.0); sendgate.json 0.8.0 control/gateway-401-without-key. */
    @Test fun onlyAKeyedRequestCanHaveItsKeyRejected() {
        assertEquals(AttestationFetchFailure.KEY_REJECTED, AttestationFetchFailure.of(401, keyed = true))
        assertEquals(AttestationFetchFailure.KEY_REJECTED, AttestationFetchFailure.of(403, keyed = true))
        for (s in listOf(401, 403, 404, 500)) assertEquals("keyless $s", AttestationFetchFailure.UNAVAILABLE, AttestationFetchFailure.of(s, keyed = false))
        for (s in listOf(404, 429, 500)) assertEquals("keyed $s", AttestationFetchFailure.UNAVAILABLE, AttestationFetchFailure.of(s, keyed = true))
    }

    @Test fun aThrownErrorIsOnlyARejectionWhenItSaysSo() {
        assertEquals(AttestationFetchFailure.KEY_REJECTED, AttestationFetchFailure.of(AttestationKeyRejected(401)))
        assertEquals(AttestationFetchFailure.UNAVAILABLE, AttestationFetchFailure.of(IOException("timeout")))
    }

    // MARK: the legs

    @Test fun theGatewayLegReportsA401() = runTest {
        val seen = ArrayList<Int>()
        assertEquals(null, AttestationService.fetchGatewayAttestation(gateway, "sk-bad", gatewayAnswers(401), onRejected = { seen += it }))
        assertEquals(listOf(401), seen)
    }

    @Test fun theListLegReportsA403() = runTest {
        val seen = ArrayList<Int>()
        assertEquals(null, AttestationService.fetchCandidateList(gateway, model, "sk-bad", gatewayAnswers(403), onRejected = { seen += it }))
        assertEquals(listOf(403), seen)
    }

    @Test fun aServerErrorOrATransportErrorIsNoRejection() = runTest {
        val seen = ArrayList<Int>()
        AttestationService.fetchGatewayAttestation(gateway, "sk", gatewayAnswers(500), onRejected = { seen += it })
        AttestationService.fetchCandidateList(gateway, model, "sk", gatewayAnswers(503), onRejected = { seen += it })
        val down: AttestationHttp = { _, _ -> throw IOException("offline") }
        AttestationService.fetchGatewayAttestation(gateway, "sk", down, onRejected = { seen += it })
        AttestationService.fetchCandidateList(gateway, model, "sk", down, onRejected = { seen += it })
        assertEquals(emptyList<Int>(), seen)
    }

    // MARK: the record

    @Test fun aRejectedKeyMarksTheRecord() = runTest {
        for (status in listOf(401, 403)) {
            val record = AttestationService.fetch(gateway, "sk-bad", model, "p", null, http = gatewayAnswers(status), directBase = directBase)
            assertTrue("$status", record.keyRejected)
            assertTrue("$status: the list still did not load", record.modelCandidatesListFailed)
        }
    }

    @Test fun aFinalNon401IsTodaysListFailure() = runTest {
        val record = AttestationService.fetch(gateway, "sk", model, "p", null, http = gatewayAnswers(404), directBase = directBase)
        assertFalse(record.keyRejected)
        assertTrue(record.modelCandidatesListFailed)
    }

    /** No key, no claim about one: a keyless 401 is a missing key, and keeps today's path (AttestationLegIndependenceTest). */
    @Test fun aKeylessFetchIsNeverARejectedKey() = runTest {
        val record = AttestationService.fetch(gateway, "", model, "p", null, http = gatewayAnswers(401), directBase = directBase)
        assertFalse(record.keyRejected)
    }

    @Test fun noEvidenceAndARejectedKeyThrowsTheTypedError() = runTest {
        val all401: AttestationHttp = { _, _ -> 401 to ByteArray(0) }
        try {
            AttestationService.fetch(gateway, "sk-bad", model, "p", null, http = all401, directBase = directBase)
            fail("no evidence must throw")
        } catch (e: AttestationKeyRejected) { assertEquals(401, e.status) }
    }

    // MARK: the session

    private fun session(scope: kotlinx.coroutines.CoroutineScope, fetchRecord: suspend (String, String, String, String, String) -> AttestationRecord): ConfidentialSession {
        val near = Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = model)
        NearAIModelCatalog.recordTiers(mapOf(model.lowercase() to NearAIModelCatalog.Confidentiality.TEE_OWN))
        return ConfidentialSession(scope, { near }, credentialFor = { "sk-bad" }, services = ConfidentialSession.Services(
            directBase = { "https://model.example" }, verifyManifests = null, fetchModelLayerManifest = null, verifyDcap = null, verifyNras = null, verifyTls = null,
            tierDeadlineMs = null, fetchRecord = fetchRecord), sealedModels = SealedModels(InMemorySealedModelStore()))
    }

    @Test fun aRecordWithARejectedKeyBlocksWithItsOwnReason() = runTest {
        val s = session(this) { _, _, _, _, _ -> AttestationRecord.preview.copy(model = model, modelCandidates = null, modelCandidatesListFailed = true, keyRejected = true) }
        s.refreshAttestation(keepExisting = true); advanceUntilIdle()
        assertNotNull(s.attestation)
        assertTrue(s.keyRejectedAsks)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertEquals(TrustScopeText.KeyRejected.REASON, s.e2eeDegradedReason)
        assertFalse("a rejected key is not tamper", s.degradeIsHardFailure)
        assertEquals(AttestationState.DEGRADED, s.attestationState)
    }

    @Test fun aThrownRejectionBlocksWithItsOwnReason() = runTest {
        val s = session(this) { _, _, _, _, _ -> throw AttestationKeyRejected(401) }
        s.refreshAttestation(keepExisting = true); advanceUntilIdle()
        assertTrue(s.attestationKeyRejected)
        assertTrue(s.keyRejectedAsks)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertEquals(TrustScopeText.KeyRejected.REASON, s.e2eeDegradedReason)
    }

    @Test fun anOutageKeepsTodaysPath() = runTest {
        val s = session(this) { _, _, _, _, _ -> throw IOException("Attestation fetch failed: no evidence") }
        s.refreshAttestation(keepExisting = true); advanceUntilIdle()
        assertFalse(s.attestationKeyRejected)
        assertFalse(s.keyRejectedAsks)
        assertEquals("couldn't reach the attestation server.", s.e2eeDegradedReason)
        val listFailed = session(this) { _, _, _, _, _ -> AttestationRecord.preview.copy(model = model, modelCandidates = null, modelCandidatesListFailed = true) }
        listFailed.refreshAttestation(keepExisting = true); advanceUntilIdle()
        assertFalse(listFailed.keyRejectedAsks)
        assertTrue(listFailed.enclaveListFailedAsks)
    }

    /** A later refresh with a key near.ai accepts clears the state: the rejection belongs to one fetch, never the session. */
    @Test fun aGoodFetchClearsTheRejection() = runTest {
        var reject = true
        val s = session(this) { _, _, _, _, _ -> if (reject) throw AttestationKeyRejected(401) else AttestationRecord.preview.copy(model = model) }
        s.refreshAttestation(keepExisting = true); advanceUntilIdle()
        assertTrue(s.keyRejectedAsks)
        reject = false
        s.refreshAttestation(keepExisting = true); advanceUntilIdle()
        assertFalse(s.attestationKeyRejected)
        assertFalse(s.keyRejectedAsks)
    }
}
