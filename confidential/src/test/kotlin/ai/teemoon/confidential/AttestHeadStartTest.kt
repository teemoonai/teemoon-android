// ports: teemoonTests/AttestHeadStartTests.swift (iOS v1.3.0; : RefreshOnReturnTests, TLSHeadStartTests)
//
// : the refetch a send would start, started on return to the app or a share; the TLS probe started beside
// the record fetch. The gate still reads both only once their record is adopted (AttestLatencyTest).
package ai.teemoon.confidential

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private fun nearProvider() = Provider(id = "p-near", name = "near.ai", endpoint = "https://completions.near.ai/v1", model = "zai-org/GLM-5.1-FP8")

private fun session(scope: CoroutineScope, services: ConfidentialSession.Services) =
    ConfidentialSession(scope, { nearProvider() }, credentialFor = { "" }, services = services, warn = {},
        sealedModels = SealedModels(InMemorySealedModelStore()))

private fun offlineCatalog() {
    NearAIModelCatalog.resetTierCache()
    NearAIModelCatalog.recordTiers(mapOf("nearai/tier-list-seen-by-tests" to NearAIModelCatalog.Confidentiality.TEE_OWN))
    NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
    ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
}

// MARK: - (a) a return to the app starts the refetch the send would have started

class RefreshOnReturnTest {
    @Before fun offline() = offlineCatalog()

    private var clock: Instant = Instant.now()
    private var fetches = 0
    private var fetch: suspend (String) -> AttestationRecord = { model -> AttestationRecord.preview.copy(providerID = "p-near", model = model, fetchedAt = clock) }

    private fun services(bootClockMs: () -> Long = { 0L }) = ConfidentialSession.Services(directBase = { "https://glm-5-1.completions.near.ai/v1" }, bootClockMs = bootClockMs,
        fetchRecord = { _, _, model, _, _ -> fetches++; fetch(model) },
        verifyDcap = { awaitCancellation() }, verifyNras = { _, _ -> awaitCancellation() }, verifyTls = { awaitCancellation() },
        now = { clock })

    @Test fun aStaleRecordIsRefetchedOnReturn() = runTest {
        val s = session(this, services())
        runCurrent()
        assertNotNull(s.attestation); assertFalse(s.attestationFetchInFlight); assertEquals(1, fetches)
        s.refreshOnReturn(); runCurrent()
        assertEquals("a fresh record is not refetched", 1, fetches)

        clock = clock.plusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 1)
        fetch = { model -> delay(300); AttestationRecord.preview.copy(providerID = "p-near", model = model, fetchedAt = clock) }
        s.refreshOnReturn(); runCurrent()
        assertEquals("the return asked near.ai, so the send need not", 2, fetches)
        s.refreshOnReturn(); runCurrent()
        assertEquals("a fetch in flight is not asked again on top", 2, fetches)
        advanceTimeBy(400); runCurrent()
        assertNotNull(s.attestation)
        s.clearDerivedState(resetCounts = true)
    }

    // protects: "within an hour of a passing check, opening the app or sending does not check again" (docs/SDK_ADOPTION.md, section 1), and that
    // the hour is an hour on both clocks: a wall clock set back does not make an old record young
    @Test fun aRecordIsKeptForAnHourOnBothClocks() = runTest {
        val start = clock; var boot = 0L
        val s = session(this, services { boot })
        runCurrent(); assertEquals(1, fetches)
        fun at(wallMinutes: Long, bootMinutes: Long = wallMinutes) { clock = start.plusSeconds(wallMinutes * 60); boot = bootMinutes * 60_000 }
        suspend fun checks(what: String, expected: Int) { s.refreshOnReturn(); runCurrent(); s.prepareTurn(); runCurrent(); assertEquals(what, expected, fetches) }
        at(59); checks("59 minutes: neither a return nor a send checks again", 1)
        at(61); checks("61 minutes: one check, for the return and the send", 2)
        val second = boot
        clock = start.minusSeconds(3_600); boot = second + 61 * 60_000
        checks("the wall clock set back, an hour on the other one", 3)
        s.clearDerivedState(resetCounts = true)
    }

    /** A record whose key is missing is asked again on return, as the send's refreshAttestationIfStale would. */
    @Test fun aRecordWithoutAKeyIsRefetchedOnReturn() = runTest {
        fetch = { model -> AttestationRecord.preview.copy(providerID = "p-near", model = model, fetchedAt = clock, modelEd25519PubKey = null) }
        val s = session(this, services())
        runCurrent()
        assertEquals(1, fetches)
        s.refreshOnReturn(); runCurrent()
        assertEquals(2, fetches)
        s.clearDerivedState(resetCounts = true)
    }

    /** With no record the return keeps refetchUnavailable's rule: only a failed fetch is asked again. */
    @Test fun noRecordKeepsTheFailedFetchRule() = runTest {
        fetch = { throw IOException("Unable to resolve host") }
        val s = session(this, services())
        runCurrent()
        assertTrue(s.attestationFetchFailed); assertFalse(s.attestationFetchInFlight)
        val failed = fetches
        fetch = { model -> delay(300); AttestationRecord.preview.copy(providerID = "p-near", model = model, fetchedAt = clock) }
        s.refreshOnReturn(); runCurrent()
        assertEquals(failed + 1, fetches)
        s.refreshOnReturn(); runCurrent()
        assertEquals("in flight: not asked again", failed + 1, fetches)
        advanceTimeBy(400); runCurrent()
        assertNotNull(s.attestation)
        s.clearDerivedState(resetCounts = true)
    }
}

// MARK: - (b) the TLS probe runs beside the record fetch

class TlsHeadStartTest {
    @Before fun offline() = offlineCatalog()

    @Test fun theProbeStartsBeforeTheRecordLandsAndIsAdoptedOnce() = runTest {
        val asked = AttestAsked()
        val s = session(this, ConfidentialSession.Services(directBase = { "https://model-node.example/v1" },
            fetchRecord = { _, _, model, providerID, _ ->
                // The record is held until the probe has been asked: serial code would wait out the 2 s and fail below.
                val overlapped = asked.waitFor("probe")
                asked.note(if (overlapped) "overlapped" else "serial")
                AttestationRecord.preview.copy(providerID = providerID, model = model)
            },
            verifyDcap = { awaitCancellation() }, verifyNras = { _, _ -> awaitCancellation() },
            verifyTls = { asked.note("probe"); TlsAttestation.Verified }))
        runCurrent()
        assertFalse("nothing reads the probe before its record is adopted", s.tlsPending)
        assertNull(s.tlsAttestation)
        advanceTimeBy(3_000); runCurrent()
        assertEquals(1, asked.count("overlapped"))
        assertEquals(TlsAttestation.Verified, s.tlsAttestation)
        assertEquals("one probe per fetch: adopt takes the head start, it does not probe again", 1, asked.count("probe"))
        s.clearDerivedState(resetCounts = true)
    }

    /** The head start probes the host the record is fetched from (T4): never a second directory answer. */
    @Test fun theProbeAsksTheHostTheRecordWasFetchedFrom() = runTest {
        var lookups = 0
        val probed = ArrayList<String>()
        val s = session(this, ConfidentialSession.Services(directBase = { lookups++; if (lookups == 1) "https://first.example/v1" else null },
            fetchRecord = { _, _, model, providerID, _ -> AttestationRecord.preview.copy(providerID = providerID, model = model) },
            verifyDcap = { awaitCancellation() }, verifyNras = { _, _ -> awaitCancellation() },
            verifyTls = { probed.add(it); TlsAttestation.Verified }))
        advanceUntilIdle()
        assertEquals(listOf("https://first.example/v1"), probed)
        assertEquals(TlsAttestation.Verified, s.tlsAttestation)
        s.clearDerivedState(resetCounts = true)
    }

    /** A fetch that adopts no record writes no TLS verdict, as before: the head start answers nobody. */
    @Test fun aFailedFetchWritesNoTlsVerdict() = runTest {
        val s = session(this, ConfidentialSession.Services(directBase = { "https://model-node.example/v1" },
            fetchRecord = { _, _, _, _, _ -> throw IOException("Unable to resolve host") },
            verifyTls = { delay(50); TlsAttestation.Verified }))
        runCurrent()
        assertTrue(s.attestationFetchFailed)
        advanceTimeBy(200); runCurrent()
        assertFalse(s.tlsPending)
        assertNull(s.tlsAttestation)
        assertFalse(s.tlsHeadStart.isRunning)
    }

    /** A provider switched mid-fetch discards the record, and its probe with it. */
    @Test fun aDiscardedFetchCancelsItsProbe() = runTest {
        var active: Provider? = nearProvider()
        var probes = 0
        val s = ConfidentialSession(this, { active }, credentialFor = { "" }, warn = {}, sealedModels = SealedModels(InMemorySealedModelStore()),
            services = ConfidentialSession.Services(directBase = { "https://model-node.example/v1" },
                fetchRecord = { _, _, model, providerID, _ -> delay(100); AttestationRecord.preview.copy(providerID = providerID, model = model) },
                verifyTls = { delay(500); probes++; TlsAttestation.Verified }))
        runCurrent()
        assertTrue(s.tlsHeadStart.isRunning)
        active = null
        s.refreshAttestation()
        advanceUntilIdle()
        assertFalse(s.tlsHeadStart.isRunning)
        assertEquals("the switched-away probe never answered", 0, probes)
        assertNull(s.tlsAttestation)
    }

    /** A refresh for another attempt never adopts the previous attempt's probe. */
    @Test fun anotherAttemptsProbeIsNotTaken() = runTest {
        val head = TlsHeadStart(backgroundScope)
        head.start(context = "a", attempt = 1) { TlsProbeRun(TlsAttestation.Verified) }
        assertNull(head.take(context = "a", attempt = 2))
        head.start(context = "a", attempt = 2) { TlsProbeRun(TlsAttestation.Verified) }
        assertNull(head.take(context = "b", attempt = 2))
        head.start(context = "a", attempt = 3) { TlsProbeRun(TlsAttestation.Verified) }
        assertNotNull(head.take(context = "a", attempt = 3))
        assertFalse(head.isRunning)
    }
}
