// android-only: the send glide's stall after a stale record's refetch (2026-12-23; SendGlideJankTest, two main-thread messages of 56 to 63 ms in
// every active send). The adopt wrote the new record's scopes before it had settled the held one, and derived them over no compose files
// while the held digests stay: so the held record's scopes, then the new one's, were derived inside reads on the main thread. And each write
// was announced by itself, to a collector that runs inside it: the send's gate watch read the new record beside the old verdict.
// Held here, as a count: one derivation per published state, none in a read, and a read that finds no matching scopes waits.
package ai.teemoon.confidential

import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class ScopesAtAdoptionTest {
    private val provenance = ProvenanceService.default
    @After fun down() { ProvenanceService.default = provenance; NearAIModelCatalog.resetTierCache() }

    private fun fixture(n: String) = kotlinx.serialization.json.Json.parseToJsonElement(javaClass.getResource("/fixtures/nearai-trust/$n")!!.readText()).jsonObject
    private val report = fixture("glm-5-3-flash-gpu04-5f7ebd85-2026-10-30T2241Z.json")
    private val nonce = fixture("expected.json").getValue("request_nonce_sent").jsonPrimitive.content
    private val ok = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
    private val preview = AttestationRecord.preview
    private val near = Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model)
    private fun record(at: Instant, report: JsonObject = this.report) = preview.copy(fetchedAt = at, gpuNodeReport = report, gpuNonce = nonce,
        gpuIntelQuote = report.getValue("intel_quote").jsonPrimitive.content)

    private var now: Instant = Instant.parse("2026-12-23T10:00:00Z")
    private var derivedOnRead = 0
    private var derived = 0

    /** The app's wiring: the derivations on a dispatcher of their own. */
    private fun TestScope.session(fetch: suspend () -> AttestationRecord, dcap: suspend () -> RecordDcapVerification = { RecordDcapVerification(manager = ok) }, live: Boolean = true): ConfidentialSession {
        NearAIModelCatalog.recordTiers(mapOf(near.model.lowercase() to NearAIModelCatalog.Confidentiality.TEE_OWN))
        ProvenanceService.default = ProvenanceService(http = { _, _ -> ProvenanceResponse(200, emptyMap(), "x".toByteArray()) },
            io = StandardTestDispatcher(testScheduler))
        val services = ConfidentialSession.Services(directBase = { "https://node.example" }, fetchRecord = { _, _, _, _, _ -> fetch() }, verifyDcap = { dcap() }, verifyManifests = null,
            skipLiveAttestation = !live, tierDeadlineMs = null, now = { now }, bootClockMs = { now.toEpochMilli() }, monotonicMs = { 0L }, offMainWork = StandardTestDispatcher(testScheduler))
        return ConfidentialSession(CoroutineScope(coroutineContext), { near }, credentialFor = { "sk-fake-0" }, services = services, sealedModels = SealedModels(InMemorySealedModelStore()))
            .also { it.onScopesDerived = { read -> if (read) derivedOnRead++ else derived++ } }
    }

    /** What the gate watch and the screen read, inside the write that announces a change, as Dispatchers.Main.immediate does. */
    private fun TestScope.watch(s: ConfidentialSession, also: () -> Unit = {}) = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
        s.changes.collect { s.nearScope; s.listedNearScopes; s.sendPolicy; s.sendPending; s.e2eeDegradedReason; s.chatPathTrace; also() }
    }

    @Test fun aStaleRecordsRefetchDerivesOncePerPublishedStateAndNeverInARead() = runTest {
        val s = session({ record(now) })
        advanceUntilIdle()
        assertEquals("precondition: (a) bound the log", DeployLogBinding.Bound, s.nearScope?.deployLogBinding)
        assertTrue("precondition: digests are held", s.composeFileFetches.isNotEmpty())
        val first = s.attestation
        var intelAnswers = 0
        watch(s) { if (s.attestation !== first && s.dcapVerification != null) intelAnswers++ }
        derived = 0; derivedOnRead = 0
        now = now.plusSeconds(3_661)
        s.refreshAttestationIfStale()
        advanceUntilIdle()
        assertTrue("precondition: a new record was adopted and checked", s.attestation !== first && intelAnswers > 0 && !s.composeFilesRunning)
        assertEquals("the scopes were derived inside a read", 0, derivedOnRead)
        // the adopt's, Intel's answer's, and the compose pass's one publish (every digest held: the bodies alone)
        assertEquals("derivations for one adopted record", 3, derived)
    }

    /** No reader sees the new record beside what was found for the one before it. */
    @Test fun noReadMixesTheNewRecordWithTheOldOnesVerdict() = runTest {
        val s = session({ record(now) })
        advanceUntilIdle()
        val first = s.attestation; val firstDcap = s.dcapVerification; val firstScope = s.nearScope
        val mixed = ArrayList<String>()
        watch(s) {
            if (s.attestation === first) return@watch
            if (s.dcapVerification === firstDcap && firstDcap != null) mixed += "the old verdict"
            if (s.nearScope === firstScope) mixed += "the old scopes"
            if (s.dcapVerification == null && !s.sendPending) mixed += "nothing pending"
        }
        now = now.plusSeconds(3_661)
        s.refreshAttestationIfStale()
        advanceUntilIdle()
        assertNotNull(firstDcap)
        assertEquals("what a read found beside the new record", emptyList<String>(), mixed)
    }

    /** A compose batch that lands while the new record's scopes are derived is in them: the read after the adopt still finds a match. */
    @Test fun digestsThatLandDuringTheDerivationAreInIt() = runTest {
        val s = session({ record(now) })
        advanceUntilIdle()
        val first = s.attestation
        now = now.plusSeconds(3_661)
        var landed = false
        s.onScopesDerived = { read -> if (read) derivedOnRead++ else { derived++; if (!landed) { landed = true; s.composeFileFetches = s.composeFileFetches + (("f".repeat(40) to "late.yaml") to ComposeFileFetch.Digest("0".repeat(64))) } } }
        derivedOnRead = 0
        watch(s)
        s.refreshAttestationIfStale()
        advanceUntilIdle()
        assertTrue(landed && s.attestation !== first)
        assertTrue("the digest is kept", ("f".repeat(40) to "late.yaml") in s.composeFileFetches)
        assertFalse(s.sendPending)
        assertEquals(0, derivedOnRead)
    }

    /**
     * A writer that publishes no scopes (none in the app): the read between is "still checking", never the older scopes and never a pass, and
     * the state it ends in is the new record's own. The new record's action log is not what its manager's quote signs: a hard break.
     */
    @Test fun aReadWithNoMatchingScopesWaitsAndNeverFallsBack() = runTest {
        val s = session({ error("not asked") }, live = false)
        s.attestation = record(now); s.dcapVerification = RecordDcapVerification(manager = ok)
        s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
        assertTrue("written past the session's own steps: the first read waits", s.sendPending)
        advanceUntilIdle()
        assertEquals(DeployLogBinding.Bound, s.nearScope?.deployLogBinding)
        assertFalse("precondition: nothing is pending", s.sendPending)
        val passed = s.sendPolicy
        assertEquals("precondition: the held record sends", TrustSendPolicy.ALLOW, passed)

        val cm = report.getValue("compose_manager_attestation").jsonObject
        val actions = JsonArray(cm.getValue("actions").jsonArray.map { JsonObject(it.jsonObject + ("tag" to JsonPrimitive("other"))) })
        derived = 0; derivedOnRead = 0
        s.attestation = record(now.plusSeconds(1), JsonObject(report + ("compose_manager_attestation" to JsonObject(cm + ("actions" to actions)))))
        assertNull("the older scopes under the new record", s.nearScope)
        assertTrue("the send waits", s.sendPending)
        assertEquals(AttestationState.VERIFYING, s.attestationState)
        assertEquals(PathTrace.Pending, s.chatPathTrace)
        runCurrent(); advanceUntilIdle()
        assertTrue("the new record's own scopes block", s.nearScope?.severity == NearTrustScope.Severity.HARD)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertFalse(s.sendPending)
        assertEquals("derived once, not in a read", 1 to 0, derived to derivedOnRead)
    }
}
