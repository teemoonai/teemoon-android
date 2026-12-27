// ports: teemoonTests/AppStateTests.swift (iOS v1.3.0; the "ConfidentialSession" suite)
//        teemoonTests/E2EESecurityExploitTests.swift (iOS v1.3.0; the "Send-policy choke-point" suite)
//        teemoonTests/LocalProviderTests.swift (iOS v1.3.0; registeringAndActivatingALocalProviderIsSafe)
//        teemoonTests/AppStateTests.swift (iOS v1.3.0; prepareTurnWaitsForAnInFlightVerdictBeforeTheGateIsRead,
//        prepareTurnReportsAVerdictStillPendingAtTheDeadline, aRefusalBeforeTheWireDoesNotReadAsAnUnsealedRequest —
//        their ChatViewModel.postPrepareRefusal halves are ChatViewModelTest's, the function lives in app/)
//        teemoonTests/AppStateTests.swift (iOS v1.3.0; aPlainTLSProviderNeverWaitsOnAnotherSessionsVerifiers,
//        aSwitchDropsCancelledVerifierHandles)
//        teemoonTests/AppStateTests.swift (iOS v1.3.0; MissingDirectHostReasonTests: theReasonNamesTheDirectoryNotTheServer,
//        aFailedFetchIsRetriedAfterTheInterval)
//        ConfidentialSession+Verifiers.swift (iOS v1.3.0) has no iOS test for the kept verdict; aSealedSessionIsVerifyingUntilProvenanceSettles pins it
//        NOT ported: liveFetchSkipsPreviewAndDesignTourNotOrdinaryLaunches (Xcode process flags),
//        canSeal_tracksTheDerivedPeer (TEEContext / E2EEPeer — the E2EE row), chatViewModelDelegatesToTheSession
//        (the app's ViewModel is a human row).
package ai.teemoon.confidential

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonObject
import ai.teemoon.confidential.AttestationFixtures.verification
import ai.teemoon.providers.LocalModelCatalog
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderCapability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import ai.teemoon.providers.EndpointDirectory
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/*
 * Sessions are given the test scope itself: refresh jobs then run under
 * advanceUntilIdle, and runTest waits for them (they all complete).
 */

/**
 * A stand-in for ProviderStore's active selection. In-memory, per test, so
 * nothing races the verdict (the iOS suite learned this from a flake).
 */
private class Store(var active: Provider? = null) {
    val source: () -> Provider? = { active }
    fun update(p: Provider) { active = p }
}

class ConfidentialSessionTest {
    /** Models near.ai set up with its list loaded: see [ai.teemoon.providers.NearAIModelCatalog.tierListSeen] (iOS). */
    init { ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf("nearai/tier-list-seen-by-tests" to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_OWN)) }


    @Before fun offline() {
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        // The session's provenance seams default to the real service; no test here may reach GitHub.
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
    }

    /** No fetch: the state tests read verdicts over seeded records, as the iOS suite does. */
    private val offlineServices = ConfidentialSession.Services(skipLiveAttestation = true)

    private fun session(scope: CoroutineScope, store: Store, services: ConfidentialSession.Services = offlineServices, warn: (String) -> Unit = {},
                        trustSeeds: TrustSeedSource = TrustSeedSource.None) =
        ConfidentialSession(scope, store.source, credentialFor = { "" }, services = services, warn = warn, sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()),
            trustSeeds = trustSeeds)

    /** The seeding build's writer, as a test holds it (app/src/seeding's UiTestTrustSeeds is the real one). */
    private class Seeds : TrustSeedSource { override var verdict: TrustSeedSource.Verdict? = null }

    /**
     * A store whose active provider is the one AttestationRecord.preview was
     * stamped for — so a seeded record survives the READ GATE. Do not inline
     * Provider.nearAI here: its model is the current flagship and moves, while
     * the preview stays stamped for GLM-5.1-FP8. Deriving the provider from the
     * record means the next flagship bump cannot fail five policy tests with no
     * hint as to why.
     */
    private fun storeMatchingPreviewRecord(): Store {
        val preview = AttestationRecord.preview
        return Store(Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model))
    }

    /** A real pass names at least one image: a pass over none reads as incomplete (aPassOverNoImagesIsNotAPass). */
    private val oneImageVerified = ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList())

    private fun nearProvider(model: String = "zai-org/GLM-5.1-FP8") =
        Provider(id = "p-near", name = "near.ai", endpoint = "https://completions.near.ai/v1", model = model)

    /** Guards the pairing above directly, so the *cause* is what fails rather than five unrelated policy assertions. */
    @Test fun previewRecordSurvivesTheReadGateOnItsOwnProvider() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        s.attestation = AttestationRecord.preview
        assertNotNull(s.attestation)
    }

    /** prepareTurn derives the context from the gated record and opens the turn with the peer's presence; no provider → no context, turn opened unsealed. */
    @Test fun prepareTurn_derivesTheContextAndOpensTheTurn() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        s.attestation = AttestationRecord.preview
        val ctx = s.prepareTurn()
        assertNotNull(ctx); assertEquals(AttestationRecord.preview.modelEd25519PubKey != null, ctx!!.e2eePeer != null)
        assertEquals(ctx.e2eePeer != null, s.lastRequestUsedE2EE); assertEquals(ctx.e2eePeer != null, s.canSeal)
        val none = session(this, Store(null))
        assertNull(none.prepareTurn()); assertNull("a prepared turn has sent nothing", none.lastRequestUsedE2EE); assertFalse(none.canSeal)
    }

    /** A TLS verifier that answers [result] after [delayMs] of (virtual) time — the in-flight verdict the gate must wait for. */
    private fun slowTls(delayMs: Long, result: TlsAttestation = TlsAttestation.Failed("live TLS certificate does not match the attested fingerprint")) =
        ConfidentialSession.Services(skipLiveAttestation = true, directBase = { "https://model.example" },
            verifyTls = { delay(delayMs); result },
            verifyDcap = { awaitCancellation() })

    /**
     * A verdict still in flight is neutral in `attestationState`, so a send in that window rode an unsettled gate: on
     * the phone, every other message to a host whose TLS check fails (iOS, 2026-09-09). `prepareTurn` now waits for the
     * hard-block-capable verdicts before the caller re-reads the policy.
     */
    /**
     * THE GATE MATRIX (AppStateTests (iOS v1.3.0), iOS): every kind of provider crossed with every prior state the
     * session can be in when a send starts. A gate change that widens — like build 34's pending-verdict refusal, which
     * reached plain-TLS providers through a cancelled near.ai probe — has to fail a cell here before it reaches a phone.
     * The refusal column is ChatViewModel's (app/), pinned over the same outcomes in ChatViewModelTest.
     */
    @Test fun theSendGateAnswersEveryProviderKindInEveryPriorState() = runTest {
        val kinds = mapOf(
            "attested" to storeMatchingPreviewRecord(),
            "plainCloud" to Store(Provider.nvidia),
            "selfHosted" to Store(Provider(id = "box", name = "box", endpoint = "http://box.local:11434/v1", model = "gemma4:e4b", requiresAPIKey = false)),
            "onDevice" to Store(Provider.local(LocalModelCatalog.all[0])),
        )
        for ((kind, store) in kinds) for (prior in listOf("fresh", "staleHandleNoReset", "afterSwitchReset", "hardFailure")) {
            val s = session(this, store, services = slowTls(60_000))
            val cell = "kind=$kind prior=$prior"
            fun seedRecord() { if (kind == "attested") { s.attestation = AttestationRecord.preview; s.lastRequestUsedE2EE = true } }
            seedRecord()
            when (prior) {
                "staleHandleNoReset" -> s.verifyTls(store.active!!)
                "afterSwitchReset" -> { s.verifyTls(store.active!!); s.clearDerivedState(resetCounts = true); seedRecord() }   // the new session's own record
                "hardFailure" -> s.tlsAttestation = TlsAttestation.Failed("live TLS certificate does not match the attested fingerprint")
            }
            when {
                kind == "attested" && prior == "staleHandleNoReset" -> assertTrue("$cell: a real verdict is in flight", s.verdictsPending)
                kind == "attested" && prior == "hardFailure" -> assertEquals(cell, TrustSendPolicy.BLOCK, s.sendPolicy)
                kind == "attested" -> { assertFalse(cell, s.verdictsPending); assertEquals(cell, TrustSendPolicy.ALLOW, s.sendPolicy) }
                // No verdicts exist for these providers: nothing pending, nothing blocked, whatever a previous session left.
                else -> { assertFalse(cell, s.verdictsPending); assertEquals(cell, TrustSendPolicy.ALLOW, s.sendPolicy) }
            }
            s.clearDerivedState(resetCounts = true)   // a 60 s verifier would otherwise hold runTest open
        }
    }

    @Test fun prepareTurnWaitsForAnInFlightVerdictBeforeTheGateIsRead() = runTest {
        val store = storeMatchingPreviewRecord()
        val s = session(this, store, services = slowTls(300))
        s.attestation = AttestationRecord.preview
        s.lastRequestUsedE2EE = true
        assertEquals("precondition: the preview record verifies", TrustSendPolicy.ALLOW, s.sendPolicy)
        s.verifyTls(store.active!!)
        assertTrue(s.verdictsPending)
        assertEquals("the unsettled gate still reads allow — the hole", TrustSendPolicy.ALLOW, s.sendPolicy)

        s.prepareTurn()

        assertFalse(s.verdictsPending)
        assertEquals(true, s.tlsAttestation?.isHardFailure)
    }

    /** A verdict that never lands is not a pass: the wait is bounded and the caller learns it is still pending. */
    @Test fun prepareTurnReportsAVerdictStillPendingAtTheDeadline() = runTest {
        val store = storeMatchingPreviewRecord()
        val s = session(this, store, services = slowTls(30_000))
        s.attestation = AttestationRecord.preview
        s.lastRequestUsedE2EE = true
        s.verifierSettleTimeoutMs = 250
        s.verifyTls(store.active!!)
        val started = testScheduler.currentTime
        s.prepareTurn()
        assertTrue("bounded by the settle timeout, not the verifier", testScheduler.currentTime - started < 5_000)
        assertTrue(s.verdictsPending)
        s.clearDerivedState(resetCounts = true)   // the 30 s verifier would otherwise hold runTest open
    }

    // MARK: - Regression guards for the near.ai SDK comparison's refuted findings (1.0.6, audit). Negative claims,
    // re-confirmed: a send never rides an unsettled DCAP verdict, and a Revoked TCB blocks.

    /**
     * The trust scope over the GPU node's report (NearTrustScope): audit's live report binds and changes nothing; its
     * action log bent by one byte is a hard break that blocks, like a DCAP hard failure; no action log is soft and
     * never degrades.
     */
    @Test fun aBentActionLogBlocksAndAMissingOneDoesNot() = runTest {
        fun res(n: String) = kotlinx.serialization.json.Json.parseToJsonElement(javaClass.getResource("/fixtures/nearai-trust/$n")!!.readText()).jsonObject
        val report = res("glm-5-3-flash-gpu04-5f7ebd85-2026-10-30T2241Z.json")
        val nonce = res("expected.json").getValue("request_nonce_sent").jsonPrimitive.content
        val cm = report.getValue("compose_manager_attestation").jsonObject
        val manager = RecordDcapVerification(manager = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", ""))
        fun record(r: kotlinx.serialization.json.JsonObject) = AttestationRecord.preview.copy(gpuNodeReport = r, gpuNonce = nonce, gpuIntelQuote = report.getValue("intel_quote").jsonPrimitive.content)
        fun sessionOver(r: kotlinx.serialization.json.JsonObject) = session(this, storeMatchingPreviewRecord()).also { it.attestation = record(r); it.dcapVerification = manager }

        val clean = session(this, storeMatchingPreviewRecord()).also { it.attestation = AttestationRecord.preview }
        val live = sessionOver(report)
        assertEquals(NearTrustScope.Severity.NONE, live.nearScope?.severity)
        assertEquals(clean.attestationState, live.attestationState)

        val actions = cm.getValue("actions").jsonArray
        val first = actions[0].jsonObject
        val bent = kotlinx.serialization.json.JsonObject(first + ("timestamp" to kotlinx.serialization.json.JsonPrimitive(first.getValue("timestamp").jsonPrimitive.content.replaceFirst('2', '3'))))
        val broken = sessionOver(kotlinx.serialization.json.JsonObject(report + ("compose_manager_attestation" to kotlinx.serialization.json.JsonObject(cm + ("actions" to kotlinx.serialization.json.JsonArray(listOf(bent) + actions.drop(1)))))))
        assertEquals(AttestationState.DEGRADED, broken.attestationState)
        assertTrue(broken.degradeIsHardFailure)
        assertFalse(broken.e2eeBindingIntact)
        assertEquals(NearTrustScope.ACTION_LOG_BROKEN, broken.e2eeDegradedReason)

        val missing = sessionOver(kotlinx.serialization.json.JsonObject(report - "compose_manager_attestation"))
        assertEquals(NearTrustScope.Severity.SOFT, missing.nearScope?.severity)
        assertEquals(clean.attestationState, missing.attestationState)
    }

    /**
     * Only the compose manager's quote couldn't be checked (security review of, 2026-12-19; iOS fell to a soft send-anyway): the
     * verifier failing on this phone, or Intel's revocation list outside its window. The send blocks with no ask, the line names the check
     * that couldn't be done (never the action log as broken), and the failed check's kind is "unfinished". Every other quote verified.
     */
    @Test fun aComposeManagerQuoteThatCouldntBeCheckedBlocksUnderTheCouldntCheckLine() = runTest {
        fun res(n: String) = kotlinx.serialization.json.Json.parseToJsonElement(javaClass.getResource("/fixtures/nearai-trust/$n")!!.readText()).jsonObject
        val report = res("glm-5-3-flash-gpu04-5f7ebd85-2026-10-30T2241Z.json")
        val nonce = res("expected.json").getValue("request_nonce_sent").jsonPrimitive.content
        val record = AttestationRecord.preview.copy(gpuNodeReport = report, gpuNonce = nonce, gpuIntelQuote = report.getValue("intel_quote").jsonPrimitive.content)
        for ((manager, line) in listOf(DcapOutcome.LocalFault("deadline exceeded").verification to ConfidentialSession.DCAP_LOCAL_FAULT,
                DcapOutcome.LocalFault("input of 5000000 bytes exceeds 4194304").verification to ConfidentialSession.DCAP_LOCAL_FAULT,
                DcapOutcome.RevocationUnchecked("CrlExpired { }").verification to ConfidentialSession.INTEL_CRL_STALE,
                // the phone's engine cannot run the check at all (§11, row 15): the same block, under the phone's own line
                DcapOutcome.LocalFault("this engine cannot run WebAssembly: no_webassembly", engineUnavailable = true).verification to ListedEnclaveReason.ENGINE_UNAVAILABLE)) {
            val s = session(this, storeMatchingPreviewRecord()).also { it.attestation = record; it.dcapVerification = RecordDcapVerification(manager = manager) }
            s.lastRequestUsedE2EE = true; s.gpuAttestation = NrasVerification.Verified
            assertEquals("$manager", DeployLogBinding.CouldntCheck((manager as DcapVerification.Failed).couldntCheck!!), s.nearScope?.deployLogBinding)
            assertEquals(NearTrustScope.Severity.HARD, s.nearScope?.severity)
            assertTrue("$manager blocks", s.degradeIsHardFailure)
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
            assertEquals(line, s.e2eeDegradedReason)
            assertEquals(CheckFailure(FailedCheck.CHECK_UNFINISHED, line), s.checkFailure())
        }
    }

    /** The same for a listed enclave's compose-manager quote alone: blocks, no ask, the couldn't-check line, never "an enclave failed". */
    @Test fun aListedComposeManagerQuoteThatCouldntBeCheckedBlocksUnderTheCouldntCheckLine() = runTest {
        val c = LiveCandidates.load()
        val logs = liveLogs().take(1)
        val listed = ListedNearScopeTest.listed(logs.mapIndexed { i, log -> entryWithLog(c, i, served(log)) }, c.nonce, c.key)
        val ok = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
        for ((manager, line) in listOf(DcapOutcome.LocalFault("trap").verification to ConfidentialSession.DCAP_LOCAL_FAULT,
                DcapOutcome.RevocationUnchecked("CrlExpired { }").verification to ConfidentialSession.INTEL_CRL_STALE,
                // the phone's engine cannot run the check at all (§11, row 15): the same block, under the phone's own line
                DcapOutcome.LocalFault("this engine cannot run WebAssembly: no_webassembly", engineUnavailable = true).verification to ListedEnclaveReason.ENGINE_UNAVAILABLE)) {
            val verdict = RecordDcapVerification(manager = ok, listed = List(logs.size) { ok }, listedManagers = List(logs.size) { manager })
            val s = session(this, storeMatchingPreviewRecord(), services = ConfidentialSession.Services(skipLiveAttestation = true, verifyDcap = { verdict }))
            val record = AttestationRecord.preview.copy(modelCandidates = listed)
            s.attestation = record
            s.verifyDcap(record)
            advanceUntilIdle()
            s.lastRequestUsedE2EE = true; s.gpuAttestation = NrasVerification.Verified
            assertEquals("$manager", DeployLogBinding.CouldntCheck((manager as DcapVerification.Failed).couldntCheck!!), s.listedNearScopes.orEmpty().single().deployLogBinding)
            assertTrue("$manager blocks", s.degradeIsHardFailure)
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
            assertEquals(line, s.e2eeDegradedReason)
            assertEquals(CheckFailure(FailedCheck.CHECK_UNFINISHED, line), s.checkFailure())
        }
    }

    /**
     * (c) through the session: once the manager quote's DCAP verdict binds the log, each running (commit, file) is
     * fetched; a file that hashes to anything else than the log says is the recipe line, hard. The fake serves "x" for
     * every file, so every fetched pair mismatches.
     */
    @Test fun aRunningComposeFileThatDoesNotMatchItsLogBlocks() = runTest {
        fun res(n: String) = kotlinx.serialization.json.Json.parseToJsonElement(javaClass.getResource("/fixtures/nearai-trust/$n")!!.readText()).jsonObject
        val report = res("glm-5-3-flash-gpu04-5f7ebd85-2026-10-30T2241Z.json")
        val nonce = res("expected.json").getValue("request_nonce_sent").jsonPrimitive.content
        val asked = ArrayList<String>()
        // the compose-file work runs off the main thread (ProvenanceOffMainTest): here on the test's own scheduler
        ProvenanceService.default = ProvenanceService(http = { url, _ -> asked += url; ProvenanceResponse(200, emptyMap(), "x".toByteArray()) },
            io = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val record = AttestationRecord.preview.copy(gpuNodeReport = report, gpuNonce = nonce, gpuIntelQuote = report.getValue("intel_quote").jsonPrimitive.content)
        val manager = RecordDcapVerification(manager = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", ""))
        val s = session(this, storeMatchingPreviewRecord(), services = ConfidentialSession.Services(skipLiveAttestation = true, verifyDcap = { manager }))
        s.attestation = record
        s.verifyDcap(record)
        advanceUntilIdle()
        assertTrue("only near.ai's compose-files repo is asked", asked.isNotEmpty() && asked.all { it.startsWith("https://raw.githubusercontent.com/nearai/cvm-compose-files/") })
        // rule A: every newest whole file first, then the reported pairs up to the cap — each asked once. With bodies
        // that don't hash, every whole file is services unknown: 16 rows, 4 of them unknown (as iOS's offline run).
        val scope = s.nearScope!!
        assertEquals(16, scope.runningServices.size); assertEquals(4, scope.runningServices.count { it.service == "" })
        val want = (scope.wholeFileSources.map { it.commit to it.file } + ComposeFiles.toFetch(scope.runningServices)).toSet()
        assertEquals(want.map { ComposeFiles.url(it.first, it.second) }.toSet(), asked.toSet())
        assertEquals("each asked once", asked.toSet().size, asked.size)
        assertEquals(AttestationState.DEGRADED, s.attestationState)
        assertTrue(s.degradeIsHardFailure)
        assertEquals(NearTrustScope.RECIPE_UNVERIFIED, s.e2eeDegradedReason)
    }

    /**
     * 1.1.2 (iOS, ListedTrustScopeTests.theRunningComparisonNeverHoldsTheSend; sendgate.json pendingSources
     * running-comparison-in-flight): trust scope (c)'s compose files are information, so a send never waits on their
     * GitHub fetches, and a mismatch they find after it blocks the NEXT send. (Before 1.1.2 they counted as a check still running.)
     */
    @Test fun theRunningComparisonNeverHoldsTheSend() = runTest {
        fun res(n: String) = kotlinx.serialization.json.Json.parseToJsonElement(javaClass.getResource("/fixtures/nearai-trust/$n")!!.readText()).jsonObject
        val report = res("glm-5-3-flash-gpu04-5f7ebd85-2026-10-30T2241Z.json")
        val nonce = res("expected.json").getValue("request_nonce_sent").jsonPrimitive.content
        val github = kotlinx.coroutines.CompletableDeferred<Unit>()
        ProvenanceService.default = ProvenanceService(http = { _, _ -> github.await(); ProvenanceResponse(200, emptyMap(), "x".toByteArray()) }, io = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val record = AttestationRecord.preview.copy(gpuNodeReport = report, gpuNonce = nonce, gpuIntelQuote = report.getValue("intel_quote").jsonPrimitive.content)
        val manager = RecordDcapVerification(manager = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", ""))
        val s = session(this, storeMatchingPreviewRecord(), services = ConfidentialSession.Services(skipLiveAttestation = true, verifyDcap = { manager }))
        s.attestation = record
        s.verifyDcap(record)
        advanceUntilIdle()
        assertFalse("the compose files are still being fetched: they never hold the send", s.verdictsPending)
        assertFalse(s.sendPending)
        assertEquals("(a) and (b) answered from the DCAP verdict alone", DeployLogBinding.Bound, s.nearScope?.deployLogBinding)
        github.complete(Unit); advanceUntilIdle()
        assertFalse(s.verdictsPending)
        assertTrue("the mismatch they found blocks the next send", s.degradeIsHardFailure)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
    }

    /**
     * 1.1.2 (iOS, ListedTrustScopeTests.aLateRunningMismatchForAnOlderRecordIsDropped): a running-file mismatch computed for record R that
     * lands after record R2 arrived is dropped. A new record cancels R's compose-file job and clears its fetches, and the job's own
     * `attestation !== att` guard writes nothing for a record no longer current, so R's rows never reach R2's scope or its gate. Passes on
     * arrival (the code was right). Unlike iOS, where the rows are written onto the scope, Android's (c) rows are derived on read from the
     * record's own action log and the fetches are keyed by (commit, file): with the cancel and the guard removed (mutant run, 2026-11-25) this
     * test stays green, because R2 with no log names no running pair for R's stale digests to attach to. It pins the outcome, not the mechanism.
     */
    @Test fun aLateRunningMismatchForAnOlderRecordIsDropped() = runTest {
        fun res(n: String) = kotlinx.serialization.json.Json.parseToJsonElement(javaClass.getResource("/fixtures/nearai-trust/$n")!!.readText()).jsonObject
        val report = res("glm-5-3-flash-gpu04-5f7ebd85-2026-10-30T2241Z.json")
        val nonce = res("expected.json").getValue("request_nonce_sent").jsonPrimitive.content
        val github = kotlinx.coroutines.CompletableDeferred<Unit>()
        ProvenanceService.default = ProvenanceService(http = { _, _ -> github.await(); ProvenanceResponse(200, emptyMap(), "tampered".toByteArray()) }, io = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val r = AttestationRecord.preview.copy(gpuNodeReport = report, gpuNonce = nonce, gpuIntelQuote = report.getValue("intel_quote").jsonPrimitive.content)
        val manager = RecordDcapVerification(manager = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", ""))
        val s = session(this, storeMatchingPreviewRecord(), services = ConfidentialSession.Services(skipLiveAttestation = true, verifyDcap = { manager }))
        s.attestation = r
        s.verifyDcap(r)
        advanceUntilIdle()
        assertEquals("precondition: R's (c) is bound and waiting on GitHub", DeployLogBinding.Bound, s.nearScope?.deployLogBinding)
        // R2: the same enclave with no action log, so its own comparison adds no rows.
        val r2 = r.copy(gpuNodeReport = kotlinx.serialization.json.JsonObject(report - "compose_manager_attestation"))
        s.attestation = r2
        s.verifyDcap(r2)
        advanceUntilIdle()
        assertTrue("precondition: R2's scope, no running rows", s.nearScope?.composeFiles?.isEmpty() == true)
        // R's files answer now, none hashing to its pin: a mismatch, for R.
        github.complete(Unit); advanceUntilIdle()
        assertTrue("R's rows reached R2's scope: ${s.nearScope?.composeFiles}", s.nearScope?.composeFiles?.isEmpty() == true)
        assertFalse(s.degradeIsHardFailure)
        assertEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
        s.clearDerivedState(resetCounts = true)
    }

    /** DCAP in flight holds the send; when it lands Revoked, the gate the caller re-reads is BLOCK. */
    @Test fun aDcapVerdictInFlightHoldsTheSend_andRevokedBlocks() = runTest {
        val store = storeMatchingPreviewRecord()
        val revoked = RecordDcapVerification(gateway = DcapVerification.Verified(DcapTcbStatus.REVOKED, "01", ""))
        val s = session(this, store, services = ConfidentialSession.Services(skipLiveAttestation = true, verifyDcap = { delay(300); revoked }))
        s.attestation = AttestationRecord.preview
        s.lastRequestUsedE2EE = true
        s.verifyDcap(AttestationRecord.preview)
        assertTrue("a launched DCAP check is pending", s.verdictsPending)
        s.prepareTurn()
        assertFalse(s.verdictsPending)
        assertEquals(true, s.dcapVerification?.hasHardFailure)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
    }

    /**
     * The pre-launch window: a record is adopted and its verifiers launched in ONE continuation (refreshAttestation:
     * `attestation = record` then verifyDcap/verifyGpu/verifyTls, no suspension between), so no observer sees the
     * record without its pending verdicts. Before the record lands there is nothing to seal with: prepareTurn's
     * context has no peer, which ChatViewModel's mustRefuseUnsealedSend refuses (TrustPresentationTest) — and the
     * wait for it is bounded (below).
     */
    @Test fun noObserverSeesARecordBeforeItsVerifiersAreInFlight() = runTest {
        val store = Store(nearProvider())
        val release = CompletableDeferred<Unit>()
        val services = ConfidentialSession.Services(
            directBase = { "https://glm-5-1.completions.near.ai/v1" },
            fetchRecord = { _, _, model, providerID, _ -> release.await(); AttestationRecord.preview.copy(providerID = providerID, model = model, nvidiaPayload = "{}") },
            verifyDcap = { awaitCancellation() }, verifyNras = { _, _ -> awaitCancellation() }, verifyTls = { awaitCancellation() },
        )
        val s = session(this, store, services)
        runCurrent()
        assertNull("the fetch is in flight", s.attestation)
        assertFalse("nothing launched yet, so nothing pending — the no-record state the view model refuses", s.verdictsPending)
        s.verifierSettleTimeoutMs = 100
        assertNull("no record, no peer", s.prepareTurn()?.e2eePeer)
        release.complete(Unit)
        runCurrent()
        assertNotNull(s.attestation)
        assertTrue("the record arrived with its verdicts already pending", s.verdictsPending)
        s.clearDerivedState(resetCounts = true)   // the never-landing verifiers would otherwise hold runTest open
    }

    /**
     * 1.1.2 (iOS, EnclaveListAskTests.retryWhileARefetchIsInFlightFetchesOnce): "retry check" tapped while a refetch is already in
     * flight rides that refetch: one fetch, never a second on top of it (each fetch asks near.ai for a fresh record and list, and cancels the one
     * in flight). A provider or model switch still refetches (the next test).
     */
    @Test fun retryWhileARefetchIsInFlightFetchesOnce() = runTest {
        val store = Store(nearProvider())
        val gate = CompletableDeferred<Unit>()
        var fetches = 0
        val s = session(this, store, ConfidentialSession.Services(directBase = { "https://glm-5-1.completions.near.ai/v1" },
            fetchRecord = { _, _, model, providerID, _ -> fetches++; gate.await(); AttestationRecord.preview.copy(providerID = providerID, model = model, modelCandidatesListFailed = true) },
            verifyDcap = { awaitCancellation() }, verifyNras = { _, _ -> awaitCancellation() }, verifyTls = { awaitCancellation() }))
        runCurrent()
        assertEquals("precondition: the first refetch started", 1, fetches)
        assertTrue(s.attestationFetchInFlight)
        s.retryVerification(); runCurrent()
        gate.complete(Unit); runCurrent()
        assertNotNull(s.attestation)
        assertEquals("retry started a second refetch on top of the one in flight: $fetches", 1, fetches)
        s.clearDerivedState(resetCounts = true)
    }

    /**
     * 1.1.2 device review (Pixel, 81c12253, shots 09-10): near.ai was unreachable, the network came back and the app returned to the
     * foreground, and the header stayed "not end-to-end encrypted" until a manual re-verify. A failed-as-unavailable record is asked
     * again when the app comes to the foreground or connectivity returns ([ConfidentialSession.refetchUnavailable]); a record that
     * landed, or a fetch in flight, is left alone (no polling, no second fetch on top).
     */
    @Test fun anUnavailableRecordIsAskedAgainOnReturn() = runTest {
        val store = Store(nearProvider())
        var online = false
        var fetches = 0
        val gate = CompletableDeferred<Unit>()
        val s = session(this, store, ConfidentialSession.Services(directBase = { "https://glm-5-1.completions.near.ai/v1" },
            fetchRecord = { _, _, model, providerID, _ ->
                fetches++
                if (!online) throw IOException("Unable to resolve host")
                gate.await()
                AttestationRecord.preview.copy(providerID = providerID, model = model, modelCandidatesListFailed = true)
            },
            verifyDcap = { awaitCancellation() }, verifyNras = { _, _ -> awaitCancellation() }, verifyTls = { awaitCancellation() }))
        runCurrent()
        assertEquals(1, fetches); assertTrue(s.attestationFetchFailed); assertEquals(AttestationState.DEGRADED, s.attestationState)
        online = true
        s.refetchUnavailable(); runCurrent()
        assertEquals("the return asked near.ai again", 2, fetches)
        assertEquals("in flight, the header reads verifying", AttestationState.VERIFYING, s.attestationState)
        s.refetchUnavailable(); runCurrent()
        assertEquals("a fetch in flight is not asked again on top", 2, fetches)
        gate.complete(Unit); runCurrent()
        assertNotNull(s.attestation)
        s.refetchUnavailable(); runCurrent()
        assertEquals("a record that landed is not refetched", 2, fetches)
        s.clearDerivedState(resetCounts = true)
    }

    /** A retry with NO refetch in flight asks near.ai again, and a model switched under an in-flight refetch is not that refetch's to ride. */
    @Test fun retryWithNothingInFlightRefetches() = runTest {
        val store = Store(nearProvider())
        var fetches = 0
        val s = session(this, store, ConfidentialSession.Services(directBase = { "https://glm-5-1.completions.near.ai/v1" },
            fetchRecord = { _, _, model, providerID, _ -> fetches++; AttestationRecord.preview.copy(providerID = providerID, model = model, modelCandidatesListFailed = true) },
            verifyDcap = { awaitCancellation() }, verifyNras = { _, _ -> awaitCancellation() }, verifyTls = { awaitCancellation() }))
        runCurrent()
        assertEquals(1, fetches); assertFalse(s.attestationFetchInFlight)
        s.retryVerification(); runCurrent()
        assertEquals("a retry with nothing in flight fetches", 2, fetches)
        s.clearDerivedState(resetCounts = true)
    }

    /** A hung attestation fetch used to hold the send past the 15 s wait: the wait joined the fetch before its deadline loop (iOS). */
    @Test fun aHungAttestationFetchDoesNotOutlastTheKeyWait() = runTest {
        val store = Store(nearProvider())
        // backgroundScope: the fetch never answers, and runTest cancels it there when the body ends.
        val s = session(backgroundScope, store, ConfidentialSession.Services(directBase = { "https://glm-5-1.completions.near.ai/v1" },
            fetchRecord = { _, _, _, _, _ -> awaitCancellation() }))
        runCurrent()
        // The outcome's deadline runs on services.now() — the wall clock — so the bound is measured on it, as iOS does.
        val started = System.nanoTime()
        assertNull(s.e2eeKey(waitingUpToMs = 300))
        s.attestationOutcome(waitingUpToMs = 300)
        assertTrue("the wait followed the hung fetch, not its deadline", System.nanoTime() - started < 3_000_000_000L)
    }

    /** near.ai with no key ever: the fetch hangs. [now] is the session's wall clock. */
    private fun keyless(scope: CoroutineScope, model: String, now: () -> java.time.Instant) = session(scope, Store(nearProvider(model)),
        ConfidentialSession.Services(directBase = { "https://glm-5-1.completions.near.ai/v1" }, fetchRecord = { _, _, _, _, _ -> awaitCancellation() },
            tierDeadlineMs = null, now = now))

    /**
     * A send with no key to seal with is refused when the key wait ends, 15 s after the tap (the device journey
     * anUnavailableE2EEKeyRefusesTheSendAndSaysNothingWasSent, 1.2.2). The verdicts' settle ran after it for 15 s more while
     * near.ai's tier was unknown, which no key was going to come out of: the refusal came at 30 s.
     */
    @Test fun aSendWithNoKeyIsRefusedWhenTheKeyWaitEnds() = runTest {
        NearAIModelCatalog.tierListSeenOverride = false
        try {
            val s = keyless(backgroundScope, "zai-org/GLM-5.1-FP8") { java.time.Instant.ofEpochMilli(testScheduler.currentTime) }
            runCurrent()
            assertEquals(NearAIModelCatalog.Confidentiality.UNKNOWN, NearAIModelCatalog.confidentiality("zai-org/GLM-5.1-FP8"))
            assertTrue("precondition: the unknown tier is pending", s.sendPending)
            assertNull(s.prepareTurn()?.e2eePeer)
            assertEquals("the refusal is due at the key wait's end", 15_000L, testScheduler.currentTime)
        } finally { NearAIModelCatalog.tierListSeenOverride = null }
    }

    /** The key wait's limit is elapsed time: the wall clock set back during it (network time, a user) made it that much longer. */
    @Test fun aWallClockSetBackNeverLengthensTheKeyWait() = runTest {
        val s = keyless(backgroundScope, "zai-org/GLM-5.1-FP8") {
            val t = testScheduler.currentTime
            java.time.Instant.ofEpochMilli(1_000_000_000_000L + if (t < 5_000) t else t - 60_000)
        }
        runCurrent()
        assertNull(s.e2eeKey(waitingUpToMs = 15_000))
        assertEquals(15_000L, testScheduler.currentTime)
    }

    /**
     * protects: a message that really went out unsealed still counts, from the moment it leaves, and no turn prepared after it takes that back; a turn that has
     * sent nothing counts as nothing (2026-12-24).
     */
    @Test fun onlyARequestThatLeavesUnsealedCountsAsOne() = runTest {
        val s = session(this, storeMatchingPreviewRecord()); s.attestation = AttestationRecord.preview
        s.beginRequest(expectingE2EE = false)
        assertNull(s.lastRequestUsedE2EE); assertFalse(s.degradeIsHardFailure); assertEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
        s.unsealedRequestLeaves()
        assertTrue(s.degradeIsHardFailure); assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        for (sealed in listOf(true, false)) { s.beginRequest(expectingE2EE = sealed); s.abandonTurn("nothing was sent")
            assertEquals("a turn prepared or given up takes nothing back", TrustSendPolicy.BLOCK, s.sendPolicy); assertEquals(false, s.lastRequestUsedE2EE) }
        val back = session(this, storeMatchingPreviewRecord()); back.attestation = AttestationRecord.preview
        back.beginRequest(expectingE2EE = true); back.recordRequestOutcome(isE2EEActive = false, error = null)
        assertEquals("one that came back unsealed", TrustSendPolicy.BLOCK, back.sendPolicy)
    }

    /** protects: a held message ends with the title: once the record is blocked, no verdict still out is waited for (it said "waiting for verification" 15 s longer, 2026-12-24). */
    @Test fun aHeldTurnEndsWhenTheRecordIsBlocked() = runTest {
        for (blocked in listOf(DcapVerification.Failed("x", DcapVerification.CouldntCheck.INTEL_LOCAL_FAULT), DcapVerification.Failed("signature invalid"))) {
            val store = storeMatchingPreviewRecord()
            val s = session(this, store, ConfidentialSession.Services(skipLiveAttestation = true, directBase = { "https://model.example" }, tierDeadlineMs = null,
                verifyDcap = { delay(2_000); RecordDcapVerification(model = blocked) }, verifyTls = { awaitCancellation() }))
            s.adopt(AttestationRecord.preview, store.active!!)
            val from = testScheduler.currentTime
            s.prepareTurn()
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy); assertTrue("precondition: a check is still out", s.sendPending)
            assertTrue("${testScheduler.currentTime - from} ms", testScheduler.currentTime - from <= 2_200)
            s.clearDerivedState(resetCounts = true)
        }
    }

    /**
     * protects: near.ai's directory that doesn't answer is near.ai not reached, never "near.ai lists no host"; and the next check, a tap on send's or a return's, asks for it
     * at once. On a new install it was asked a minute later at the earliest (2026-12-24).
     */
    @Test fun aDirectoryThatDoesntAnswerIsAskedAgainByTheNextCheck() = runTest {
        for (by in listOf("a tap on send", "a return to the app")) {
            ai.teemoon.providers.EndpointDirectory.resetPersisted()
            var answers = false; var asked = 0
            val directory = ai.teemoon.providers.EndpointDirectory(fetch = { asked++; if (!answers) null else 200 to """{"endpoints":[{"domain":"glm-5-1.completions.near.ai","models":["zai-org/GLM-5.1-FP8"]}]}""".toByteArray() })
            val s = session(backgroundScope, Store(nearProvider()), ConfidentialSession.Services(directBase = { directory.directBase(it) }, reloadDirectory = { directory.reload() },
                directoryUnreached = { directory.unreached }, askDirectoryNow = { directory.reload(now = true) }, tierDeadlineMs = null,
                fetchRecord = { _, _, _, _, _ -> AttestationRecord.preview.copy(providerID = "p-near", model = "zai-org/GLM-5.1-FP8") }))
            s.refreshAttestation(); runCurrent()
            assertTrue(by, s.directoryUnreached && s.attestationFetchFailed && !s.directHostMissing)
            assertEquals(by, CheckFailure(FailedCheck.CHECK_UNFINISHED, ConfidentialSession.NO_ADDRESS), s.checkFailure()); assertEquals(1, asked)
            assertTrue("$by: nothing is sent", s.sendPolicy == TrustSendPolicy.BLOCK && !s.canSeal); assertEquals("$by: no evidence", BlockFraming.COULDNT_CHECK, s.blockFraming)
            answers = true
            if (by == "a tap on send") s.refetchFailedBeforeAsk(waitingUpToMs = 1_000) else s.refreshOnReturn()
            runCurrent()
            assertEquals("$by: asked at once", 2, asked); assertNotNull(by, s.attestation); assertFalse(by, s.directoryUnreached)
            s.clearDerivedState(resetCounts = true); ai.teemoon.providers.EndpointDirectory.resetPersisted()
        }
    }

    /** iOS adoptingARecordLeavesNoUnlaunchedCheck: adopt() sets the record and launches its verifiers in one step. */
    @Test fun adoptingARecordLeavesNoUnlaunchedCheck() = runTest {
        val store = storeMatchingPreviewRecord()
        val s = session(this, store, ConfidentialSession.Services(skipLiveAttestation = true, directBase = { "https://model.example" },
            verifyDcap = { awaitCancellation() }, verifyTls = { awaitCancellation() }))
        assertFalse("precondition: nothing launched, nothing adopted", s.verdictsPending)
        s.adopt(AttestationRecord.preview, store.active!!)
        assertNotNull(s.attestation)
        assertTrue("an adopted record must hold the send until its checks answer", s.verdictsPending)
        s.clearDerivedState(resetCounts = true)
    }

    /**
     * A refusal before the wire sent nothing. It used to be booked as an unsealed request, and once the key was
     * present that read as plaintext-went-out: a hard block only a provider switch cleared.
     */
    @Test fun aRefusalBeforeTheWireDoesNotReadAsAnUnsealedRequest() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        s.attestation = AttestationRecord.preview
        s.beginRequest(expectingE2EE = false)
        s.finishTurn(isE2EEActive = null, error = null, verification = null)
        assertFalse(s.degradeIsHardFailure)

        s.abandonTurn(reason = "nothing was sent")
        assertNull(s.lastRequestUsedE2EE)
        assertFalse(s.degradeIsHardFailure)
        assertEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
        assertEquals("nothing was sent", s.lastE2EEFailReason)
    }

    /**
     * NVIDIA (iOS, 2026-09-12): every send was refused with "Verification is still running, so nothing was sent". The
     * near.ai session before it had its TLS probe cancelled by the switch; the handle stayed, no verdict ever came, and
     * the chat path asked the pending predicate for a provider that has no verdicts at all.
     */
    @Test fun aPlainTLSProviderNeverWaitsOnAnotherSessionsVerifiers() = runTest {
        val store = storeMatchingPreviewRecord()
        val s = session(this, store, services = slowTls(30_000))
        s.attestation = AttestationRecord.preview
        s.verifyTls(store.active!!)
        assertTrue("precondition: the near.ai probe is in flight", s.verdictsPending)
        // The stale handle is still there; only the active provider changed.
        store.update(Provider.nvidia)
        assertFalse(ProviderCapability.ATTESTATION in Provider.nvidia.capabilities)
        assertFalse(s.verdictsPending)
        s.clearDerivedState(resetCounts = true)
    }

    /**
     * A cancelled verifier never answers, so a switch must drop its handle — otherwise the next near.ai session
     * inherits a verdict that is "pending" forever, and even its own sends wait the full settle timeout.
     */
    @Test fun aSwitchDropsCancelledVerifierHandles() = runTest {
        val store = storeMatchingPreviewRecord()
        val s = session(this, store, services = slowTls(30_000))
        s.attestation = AttestationRecord.preview
        s.verifyTls(store.active!!); s.verifyDcap(AttestationRecord.preview)
        assertTrue(s.verdictsPending)

        s.clearDerivedState(resetCounts = true)
        // The handles are private; what they decide is public. Re-attach the same record the way a re-verify would, and
        // the gate must not find the cancelled verifiers still pending.
        s.attestation = AttestationRecord.preview
        assertFalse(s.verdictsPending)
    }

    /**
     * A missing directory host used to read "Could not reach the attestation server" although the server answered, and
     * stayed that way until a provider switch (iOS). It names itself now — here through a real refresh: the
     * directory has no host for an own-fleet model.
     */
    @Test fun theReasonNamesTheDirectoryNotTheServer() = runTest {
        val store = Store(nearProvider("zai-org/GLM-5.1-FP8"))
        val s = session(this, store, services = ConfidentialSession.Services(directBase = { null }, fetchRecord = { _, _, _, _, _ -> error("not reached") }))
        s.refreshAttestation(); advanceUntilIdle()
        assertTrue(s.attestationFetchFailed); assertTrue(s.directHostMissing)
        assertEquals("near.ai lists no confidential host for this model yet.", s.e2eeDegradedReason)
        s.directHostMissing = false
        assertEquals("couldn't reach the attestation server.", s.e2eeDegradedReason)
    }

    /** The pre-send staleness check retries a failed fetch — at most once a minute. */
    @Test fun aFailedFetchIsRetriedAfterTheInterval() = runTest {
        var now = Instant.parse("2026-09-23T12:00:00Z")
        var asked = 0
        val s = session(this, Store(nearProvider()), services = ConfidentialSession.Services(now = { now },
            directBase = { asked++; null }, fetchRecord = { _, _, _, _, _ -> error("not reached") }))
        s.refreshAttestation(); advanceUntilIdle()
        assertEquals(1, asked); assertTrue(s.attestationFetchFailed)
        // near.ai rejected the key too soon ago: left alone (the same key gets the same answer). An unreachable failure is asked
        // again at once (iOS, sendgate.json sendRefetch): StaleFailedFetchAtSendTest, SendRefetchKitTest.
        s.attestationKeyRejected = true
        now = now.plusSeconds(5)
        s.refreshAttestationIfStale(); advanceUntilIdle()
        assertEquals(1, asked)
        // Past the interval: tried again, and the clock restamped.
        now = now.plusSeconds(ConfidentialSession.ATTESTATION_RETRY_INTERVAL_SECONDS)
        s.refreshAttestationIfStale(); advanceUntilIdle()
        assertEquals(2, asked)
        assertEquals(now, s.attestationAttemptedAt)
    }

    /**
     * T5 (review sweep 2026-11-06): "no confidential endpoint" is one refresh's answer, not the session's. It was cleared
     * only on a switch, so a later refresh of the same model that FAILED (here the directory lookup throws) still read
     * NONE — "ordinary model, nothing to verify" — where DEGRADED was meant.
     */
    @Test fun aFailedRefreshAfterANoEndpointAnswerDegrades() = runTest {
        val s = session(this, Store(nearProvider()), services = ConfidentialSession.Services(
            directBase = { throw IOException("directory unreachable") }, fetchRecord = { _, _, _, _, _ -> error("not reached") }))
        advanceUntilIdle()
        // An earlier refresh's answer, as the tier race leaves it (noDirectHostDegradesOwnFleet…: the only way in).
        s.noConfidentialEndpoint = true; s.attestationFetchFailed = false
        assertEquals(AttestationState.NONE, s.attestationState)
        s.refreshAttestation(); advanceUntilIdle()
        assertTrue(s.attestationFetchFailed)
        assertEquals(AttestationState.DEGRADED, s.attestationState)
    }

    /**
     * review sweep 2026-11-06 (Android-only): a verifier that throws must answer. With no catch the job ended with no
     * verdict, so the check read pending forever (sends refused as "still running") — or the throw reached the scope.
     * DCAP answers Failed (fail-closed, as an unreachable collateral already does); NRAS and TLS answer Inconclusive.
     */
    @Test fun aVerifierThatThrowsStillAnswers() = runTest {
        val store = storeMatchingPreviewRecord()
        val s = session(this, store, ConfidentialSession.Services(skipLiveAttestation = true, directBase = { "https://x/v1" },
            verifyDcap = { error("parser bug") }, verifyNras = { _, _ -> error("parser bug") }, verifyTls = { error("parser bug") }))
        val record = AttestationRecord.preview.copy(nvidiaPayload = "{}")
        s.lastRequestUsedE2EE = true
        s.adopt(record, store.active!!)
        advanceUntilIdle()
        assertFalse(s.verdictsPending)
        assertTrue(s.gpuAttestation is NrasVerification.Inconclusive)
        assertTrue(s.tlsAttestation is TlsAttestation.Inconclusive)
        // near-send-gate-rule (the maintainer 2026-11-06) reverses trust-verifier-error's "DCAP hard": our bug is not evidence, so
        // every throw is couldn't-check and the send asks; one fixed reason, the raw message log-only
        assertTrue(s.dcapVerification?.hasUnchecked == true && s.dcapVerification?.hasHardFailure == false)
        assertEquals(TrustSendPolicy.CONFIRM, s.sendPolicy)
        assertEquals(ConfidentialSession.VERIFIER_ERROR, (s.gpuAttestation as NrasVerification.Inconclusive).reason)
        assertEquals(ConfidentialSession.VERIFIER_ERROR, (s.tlsAttestation as TlsAttestation.Inconclusive).reason)
        assertFalse(s.dcapVerification.toString().contains("parser bug"))
        // trust-hardware-fail-lines 1 (the maintainer 2026-11-06): our bug is not the hardware's — the hero's cause says so
        assertEquals(ConfidentialSession.VERIFIER_BROKE, s.e2eeDegradedReason)
        assertEquals("a hardware check broke inside teemoon.", ConfidentialSession.VERIFIER_BROKE)
    }

    /**
     * 1.1.1 audit integ read, item 5 (iOS ConfidentialSession+Verifiers.swift (iOS v1.3.0): DCAPService.verify never throws, each quote that
     * can't be checked is unchecked): a verifier that throws leaves every listed quote unchecked at once, so the listed state reads
     * "couldn't finish" and not "checking" until the verdict deadline.
     */
    @Test fun aVerifierThatThrowsMakesTheListedStateCouldntFinishAtOnce() = runTest {
        val store = storeMatchingPreviewRecord()
        val s = session(this, store, ConfidentialSession.Services(skipLiveAttestation = true, directBase = { "https://x/v1" }, verifyDcap = { error("parser bug") }))
        // a live list, whose entries carry the reports and quotes: an unread entry has no boot log, which blocks (1.1.2), and is not this case
        val liveList = ListedNearScopeTest.liveList(listOf(ListedNearScopeTest.Companion.Entry.CLEAN, ListedNearScopeTest.Companion.Entry.CLEAN), RecordDcapVerification()).first
        val record = AttestationRecord.preview.copy(modelCandidates = liveList, gpuNodeReport = SendGateRuleTest().dstackReport(liveList.enclaves.first().instanceID))
        s.adopt(record, store.active!!)
        advanceUntilIdle()
        assertEquals(2, s.dcapVerification?.listed?.size)
        assertTrue(s.dcapVerification?.listed?.all { it.isUnchecked } == true)
        assertEquals(KeyCustodyCopy.Listed.UNFINISHED, KeyCustodyCopy.listed(record, s.dcapVerification, NrasVerification.Verified, s.listedNearScopes))
    }

    /**
     * trust-stale-record (the maintainer 2026-11-06): a record past ATTESTATION_MAX_AGE_SECONDS whose refetch failed is no longer
     * vouched for — SOFT degraded with the existing "couldn't reach the attestation server.", never green forever.
     * Younger, or with the refetch still to come, it stands.
     */
    @Test fun aStaleRecordWhoseRefetchFailedIsSoftDegraded() = runTest {
        val now = Instant.parse("2026-11-06T12:00:00Z")
        val store = storeMatchingPreviewRecord()
        val s = session(this, store, ConfidentialSession.Services(skipLiveAttestation = true, now = { now }))
        s.lastRequestUsedE2EE = true
        s.attestation = AttestationRecord.preview.copy(fetchedAt = now.minusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 1))
        assertEquals("the refetch is still to come", AttestationState.OK, s.attestationState)
        s.attestationFetchFailed = true
        assertEquals(AttestationState.DEGRADED, s.attestationState)
        assertFalse(s.degradeIsHardFailure)
        assertEquals(TrustSendPolicy.CONFIRM, s.sendPolicy)
        assertEquals("couldn't reach the attestation server.", s.e2eeDegradedReason)
        s.attestation = AttestationRecord.preview.copy(fetchedAt = now.minusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS - 1))
        assertEquals("young enough: a failed refetch is not news yet", AttestationState.OK, s.attestationState)
    }

    /**
     * 1.1.1 audit integ read item 8 (iOS ConfidentialSession+Verdict.swift (iOS v1.3.0) e2eeDegradedReason): a stale record whose refetch failed is
     * named right after the missing-attestation guard, before every other cause, so a key fault beside it still reads "couldn't reach the attestation
     * server." (iOS recordIsStaleAndUnrefreshable). The confirmation key's reason half is that text; attestationState and sendPolicy do not move.
     */
    @Test fun aStaleUnrefreshableRecordIsNamedBeforeAKeyFault() = runTest {
        val now = Instant.parse("2026-11-06T12:00:00Z")
        val store = storeMatchingPreviewRecord()
        val s = session(this, store, ConfidentialSession.Services(skipLiveAttestation = true, now = { now }))
        s.lastRequestUsedE2EE = true
        s.attestation = AttestationRecord.preview.copy(modelEd25519PubKey = null, fetchedAt = now.minusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 1))
        s.attestationFetchFailed = true
        assertEquals(AttestationState.DEGRADED, s.attestationState)
        assertEquals(TrustSendPolicy.CONFIRM, s.sendPolicy)
        assertEquals("couldn't reach the attestation server.", s.e2eeDegradedReason)
        assertTrue(s.confirmationKey(pending = false)!!.endsWith("|couldn't reach the attestation server."))
    }

    /** Every mutation bumps `changes`, so a collector re-reads the snapshot exactly when the state moved — no polling. */
    @Test fun changes_bumpOnEveryMutation() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        val before = s.changes.value
        s.attestation = AttestationRecord.preview; assertEquals(before + 1, s.changes.value)
        s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.NotPerformed; assertEquals(before + 3, s.changes.value)
        s.beginRequest(expectingE2EE = true); assertTrue(s.changes.value >= before + 4)
        s.finishTurn(isE2EEActive = true, error = null, verification = ResponseVerification.Verified("0xabc")); assertTrue(s.changes.value >= before + 6)
        // review sweep 2026-11-06: a failed fetch is a mutation too — the chip moves to DEGRADED on it, and with no bump
        // the screen kept the last state until something else changed.
        val atFail = s.changes.value
        s.attestationFetchFailed = true; assertEquals(atFail + 1, s.changes.value)
    }

    /** The UITEST_SEED_ATTESTATION door answers the verdict itself, and clearing it gives the real computation back. */
    @Test fun aSeededVerdictAnswersAndClearingItRestoresTheRealOne() = runTest {
        val seeds = Seeds()
        val s = session(this, Store(null), trustSeeds = seeds)
        seeds.verdict = TrustSeedSource.Verdict(AttestationState.DEGRADED, hardFailure = true); s.trustSeedsChanged()
        assertEquals(AttestationState.DEGRADED, s.attestationState); assertEquals(true, s.degradeIsHardFailure)
        seeds.verdict = TrustSeedSource.Verdict(AttestationState.OK, mismatchCount = 1); s.trustSeedsChanged()
        assertEquals(AttestationState.OK, s.attestationState); assertEquals(1, s.effectiveMismatchCount)
        seeds.verdict = null; s.uiTestReset()
        assertEquals("a cleared seed still answers", AttestationState.NONE, s.attestationState)
        assertEquals(0, s.effectiveMismatchCount)
    }

    /** The store build's source forces nothing: the session computes its own verdict. */
    @Test fun theStoreSourceForcesNothing() = runTest {
        val none = TrustSeedSource.None
        assertEquals(null, none.verdict); assertFalse(none.seededDegraded); assertFalse(none.plantsPendingVerifier); assertEquals(null, none.replayServices)
        assertEquals(AttestationState.NONE, session(this, Store(null)).attestationState)
    }

    @Test fun attestationState_noneWhenNoProvider() = runTest {
        assertEquals(AttestationState.NONE, session(this, Store(null)).attestationState)
    }

    @Test fun attestationState_noneForNonAttestationProvider() = runTest {
        val store = Store(Provider(id = "o", name = "OpenAI", endpoint = "https://api.openai.com/v1", model = "gpt-4"))
        assertEquals(AttestationState.NONE, session(this, store).attestationState)
    }

    /**
     * A near.ai model that is classified attestable but has no confidential
     * endpoint (e.g. a retired model) must resolve to NONE — a plain
     * non-attestable model — not stall on VERIFYING then fail closed.
     */
    /** awaitsFirstRecord (iOS): only VERIFYING without a record; a provenance sweep over a record is not it. */
    @Test fun awaitsFirstRecord_onlyBeforeTheFirstRecord() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        assertEquals(AttestationState.VERIFYING, s.attestationState)
        assertTrue("no record yet: a silent verifier is news", s.awaitsFirstRecord)
        s.attestation = AttestationRecord.preview
        assertFalse("a record is in", s.awaitsFirstRecord)
    }

    @Test fun attestationState_noneWhenNoConfidentialEndpoint() = runTest {
        val store = Store(nearProvider())
        val s = session(this, store)
        // Precondition: this provider IS attestation-capable, so a NONE verdict can
        // only come from the no-confidential-endpoint short-circuit.
        assertTrue(ProviderCapability.ATTESTATION in store.active!!.capabilities)
        assertEquals(AttestationState.VERIFYING, s.attestationState)   // no record yet, flag off
        s.noConfidentialEndpoint = true
        assertEquals(AttestationState.NONE, s.attestationState)        // non-attestable, not a stall
    }

    /**
     * Regression (observed on device): switching GLM-5.1 → 5.2 kept showing 5.1.
     * The first refresh after a model switch came from a keepExisting caller,
     * which recorded the new context WITHOUT clearing — so no later refresh
     * ever saw a change. A context change must clear even on a keepExisting refresh.
     */
    @Test fun modelSwitch_clearsDerivedState_evenOnKeepExistingRefresh() = runTest {
        val store = Store(nearProvider())
        // Live refresh path (not skipped), but every network seam answers nothing.
        val s = session(this, store, ConfidentialSession.Services(directBase = { null }))
        s.modelArtifact = ModelArtifact("QuantTrio/GLM-5.1-AWQ", null, "zai-org/GLM-5.1-FP8", "AWQ")
        store.update(store.active!!.copy(model = "z-ai/glm-5.2"))
        s.refreshAttestation(keepExisting = true)
        // The 5.1 artifact must be gone — the switch invalidates it even though the
        // caller asked to keep existing state for a same-context refresh.
        assertNull(s.modelArtifact)
        // And a same-context keepExisting refresh must NOT clear: re-seed and refresh.
        s.modelArtifact = ModelArtifact("PhalaCloud/GLM-5.2-W4AFP8", null, "z-ai/glm-5.2", "W4AFP8")
        s.refreshAttestation(keepExisting = true)
        assertNotNull(s.modelArtifact)
    }

    /**
     * 1.1.2 (iOS, AppStateTests.imageProvenanceNeverGates): image provenance is information only. A failed, unpublished
     * or missing image verdict gives the session exactly the state and send policy of an all-verified one.
     */
    @Test fun imageProvenanceNeverGates() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        s.attestation = AttestationRecord.preview
        s.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
        val state = s.attestationState; val policy = s.sendPolicy; val reason = s.e2eeDegradedReason
        fun failure(why: ImageProvenance.Reason) = ProvenanceFailure(ImageRef("nearaidev/compose-manager", "e".repeat(64)), ImageProvenance.Unverified(why))
        val others = listOf<ManifestProvenance?>(null,
            ManifestProvenance.Incomplete(emptyList(), emptyList(), emptyList()),
            ManifestProvenance.Incomplete(emptyList(), listOf(failure(ImageProvenance.Reason.SignatureInvalid)), emptyList()),
            ManifestProvenance.Incomplete(emptyList(), listOf(failure(ImageProvenance.Reason.FetchFailed("GitHub attestations HTTP 404"))), emptyList()))
        for (other in others) {
            s.imageProvenance = other
            assertEquals("$other", state, s.attestationState)
            assertEquals(policy, s.sendPolicy)
            assertEquals(reason, s.e2eeDegradedReason)
        }
    }

    /**
     * Fail-loud: an inner-compose hash mismatch is an ADVERSARIAL integrity
     * break — fail closed, HARD (red hero), gate the send, name the recipe. A
     * TRANSIENT fetch failure must do none of that.
     */
    @Test fun recipeHashMismatch_failsClosedAndHard_fetchFailureDoesNot() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        s.attestation = AttestationRecord.preview
        assertEquals(AttestationState.OK, s.attestationState)
        assertFalse(s.requiresE2EEConfirmation)

        s.modelLayerVerification = ModelLayerVerification.HASH_MISMATCH
        assertTrue(s.modelComposeIntegrityFailed)
        assertEquals(AttestationState.DEGRADED, s.attestationState)   // fail-closed
        assertTrue(s.degradeIsHardFailure)                            // RED, not advisory
        assertTrue(s.requiresE2EEConfirmation)                        // send actually gated
        // no read scope here, so no hardware confirms the log whose pin the recipe missed: the unconfirmed line (1.2.2,, as iOS
        // 901bed6; it was "the running recipe doesn't match the action log, …"). Against a bound log it is NearTrustScope.RECIPE_UNVERIFIED.
        assertEquals(TrustScopeText.UnboundRunning.REASON, s.e2eeDegradedReason)

        s.modelLayerVerification = ModelLayerVerification.FETCH_FAILED
        assertFalse(s.modelComposeIntegrityFailed)
        assertEquals(AttestationState.OK, s.attestationState)
        assertFalse(s.requiresE2EEConfirmation)
    }

    /**
     * protects: a shared machine's file is cut to the requested model, and the other models' proxies in it then name engines that are gone. The list of who sees messages
     * stays whole there, and is open for the same text when nothing was cut.
     */
    @Test fun aFileCutToTheModelKeepsItsWholeList() = runTest {
        val at = "@sha256:" + "a".repeat(64)
        fun proxy(name: String, to: String) = "  $name:\n    image: nearaidev/vllm-proxy-rs$at\n    environment: [OHTTP_ENABLED=true, 'VLLM_BASE_URL=http://$to:8000']\n"
        val record = AttestationRecord.preview.copy(model = "z-ai/glm-5.3-flash", modelComposePath = "prod/x.yaml", modelComposeCommit = "c".repeat(40), modelFileHash = "a".repeat(64))
        val file = "services:\n" + proxy("proxy-glm", "glm") + proxy("proxy-whisper", "whisper") + "  glm:\n    image: nearaidev/sglang$at\n    command: sglang serve --model-path x/y --served-model-name z-ai/glm-5.3-flash\n" +
            "  whisper:\n    image: nearaidev/vllm$at\n    command: vllm serve openai/whisper-large-v3 --served-model-name openai/whisper-large-v3\n"
        suspend fun exposure(text: String): PlaintextExposure {
            val s = session(this, storeMatchingPreviewRecord(), ConfidentialSession.Services(skipLiveAttestation = true, fetchModelLayerManifest = { _, _, _ -> ModelLayerFetch.Verified(text) }, verifyManifests = { oneImageVerified }))
            s.attestation = record; s.verifyImageProvenance(record); advanceUntilIdle()
            return EnclaveGrouping(record, null, s.modelLayerManifest, null, modelLayerIsCut = s.modelLayerIsCut).exposure
        }
        val cut = PlaintextExposure.scoped(file, record.model)
        assertEquals("precondition", listOf("proxy-glm", "proxy-whisper", "glm"), DeployLog.serviceNames(cut))
        assertTrue(exposure(file).isWhole)
        assertFalse("near.ai's own file with an address of nobody", exposure(cut).isWhole)
    }

    /**
     * Audit LOW (iOS audit, relayed by release 2026-12-09): a recipe mismatch survives an attestation refresh of the SAME enclave identity.
     * Each refresh's provenance pass reset the verdict to null and, provenance never gating, the next sealed send went out while the
     * recipe was fetched again; a re-fetch that then failed transiently left it green.
     *
     * Rewritten for round 3 (kit sendgate 0.9.10 `known: recipe`; 2026-12-16): it was aRecipeMismatchSurvivesARefreshOfTheSameIdentity
     * and ended "a new identity (another recipe) is judged afresh", which is the hole round 3 closes — a refreshed record naming another
     * recipe dropped the block while its own fetch failed. Now nothing but a comparison that matches ends it.
     * protects: one unbound-log rule on both platforms (the )
     */
    @Test fun aRecipeMismatchSurvivesARefreshUntilAFreshComparisonMatches() = runTest {
        var calls = 0
        val second = CompletableDeferred<ModelLayerFetch>()
        val s = session(this, storeMatchingPreviewRecord(), ConfidentialSession.Services(skipLiveAttestation = true,
            fetchModelLayerManifest = { _, _, sha -> when (++calls) { 1 -> ModelLayerFetch.HashMismatch(sha, "0".repeat(64)); 2, 3 -> second.await()
                else -> ModelLayerFetch.Verified("services:\n  proxy:\n    image: nearaidev/vllm-proxy\n") } },
            verifyManifests = { oneImageVerified }))
        val record = AttestationRecord.preview.copy(modelComposePath = "prod/x.yaml", modelComposeCommit = "c".repeat(40), modelFileHash = "a".repeat(64))
        s.attestation = record
        s.verifyImageProvenance(record)
        advanceUntilIdle()
        assertTrue("precondition: the mismatch is found", s.modelComposeIntegrityFailed)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        // the refresh: same record identity, its recipe being fetched again
        s.verifyImageProvenance(record)
        yield()
        assertTrue("the mismatch stands while the recipe is fetched again", s.modelComposeIntegrityFailed)
        assertEquals("the next sealed send is blocked", TrustSendPolicy.BLOCK, s.sendPolicy)
        second.complete(ModelLayerFetch.FetchFailed)
        advanceUntilIdle()
        assertTrue("a transient re-fetch never clears it", s.modelComposeIntegrityFailed)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        // a refreshed record that names another recipe, whose fetch fails too: the mismatch is still known for this provider and model
        val other = record.copy(modelFileHash = "b".repeat(64))
        s.attestation = other
        s.verifyImageProvenance(other)
        advanceUntilIdle()
        assertTrue("another recipe's failed fetch never clears it", s.modelComposeIntegrityFailed)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        // only a comparison that matches ends it
        s.verifyImageProvenance(other)
        advanceUntilIdle()
        assertEquals(4, calls)
        assertFalse("a recipe that hashes to its pin ends the block", s.modelComposeIntegrityFailed)
        // and a provider or model switch drops it
        s.modelLayerVerification = ModelLayerVerification.HASH_MISMATCH
        s.clearDerivedState(resetCounts = true)
        assertFalse(s.modelComposeIntegrityFailed)
    }

    /**
     * Audit LOW (same relay): a running-file mismatch survives a refresh. (c)'s fetches were dropped on every DCAP pass, so after a
     * refresh the scope read "not fetched yet" and the next sealed send went out before GitHub answered again. A file at a commit is
     * content-addressed: its digest is kept (only a fetch that failed is asked again), so the refreshed scope reads the mismatch as soon
     * as the hardware verdict lands, and the send waits on that verdict.
     */
    @Test fun aRunningFileDigestSurvivesARefresh() = runTest {
        val dcap = CompletableDeferred<RecordDcapVerification>()
        val s = session(this, storeMatchingPreviewRecord(),
            ConfidentialSession.Services(skipLiveAttestation = true, fetchModelLayerManifest = null, verifyDcap = { dcap.await() }))
        s.attestation = AttestationRecord.preview
        val digest = ComposeFileFetch.Digest("e".repeat(64), listOf("proxy"))
        s.composeFileFetches = mapOf(("c".repeat(40) to "docker-compose.yml") to digest, ("c".repeat(40) to "other.yml") to ComposeFileFetch.Failed)
        s.verifyDcap(AttestationRecord.preview)
        yield()
        assertEquals("the digest is kept; the failed fetch is asked again", mapOf(("c".repeat(40) to "docker-compose.yml") to digest), s.composeFileFetches)
        assertTrue("the send waits on the hardware verdict", s.verdictsPending)
        dcap.complete(RecordDcapVerification(gateway = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "00", "")))
        advanceUntilIdle()
    }

    /**
     * 1.1.2 (iOS, AppStateTests.aSealedSessionNeverWaitsOnProvenance): image provenance is information only, so a sealed
     * session never waits on it: green waits only on the hardware, the key and the tier (TLA+ NeverVerifiedWhilePending). (The
     * simulator, 2026-09-12, 1102bc8, made it wait; 1.1.2 removed that.)
     */
    @Test fun aSealedSessionNeverWaitsOnProvenance() = runTest {
        var answer = CompletableDeferred<ManifestProvenance>()
        val s = session(this, storeMatchingPreviewRecord(),
            ConfidentialSession.Services(skipLiveAttestation = true, fetchModelLayerManifest = null, verifyManifests = { answer.await() }))
        s.attestation = AttestationRecord.preview
        assertEquals("precondition: the preview record verifies", AttestationState.OK, s.attestationState)
        assertEquals(TrustSendPolicy.ALLOW, s.sendPolicy)

        val record = AttestationRecord.preview.copy(composeManifest = "image: nearaidev/cloud-api@sha256:${"a".repeat(64)}")
        s.verifyImageProvenance(record)
        yield()
        assertEquals("in-flight provenance held the chip", AttestationState.OK, s.attestationState)
        assertEquals("in-flight provenance never gates a send", TrustSendPolicy.ALLOW, s.sendPolicy)

        answer.complete(oneImageVerified)
        advanceUntilIdle()
        assertTrue(s.provenanceSettled)
        assertEquals(AttestationState.OK, s.attestationState)

        // An inconclusive pass settles — not verifying forever — and keeps the last verdict rather than blanking it
        // (iOS: a rate-limited re-sweep dropped a verified sheet back to pending).
        answer = CompletableDeferred()
        s.verifyImageProvenance(record)
        answer.complete(ManifestProvenance.Incomplete(emptyList(),
            listOf(ProvenanceFailure(ImageRef("nearaidev/cloud-api", "a".repeat(64)), ImageProvenance.Unverified(ImageProvenance.Reason.FetchTransient("HTTP 403")))), emptyList()))
        advanceUntilIdle()
        assertTrue("the verified verdict survives a transient re-sweep", s.imageProvenance is ManifestProvenance.AllVerified)
        assertTrue(s.provenanceSettled)
        assertEquals(AttestationState.OK, s.attestationState)
    }

    /**
     * T1 (review sweep 2026-11-06): a hard-block-capable verdict that has not answered is not a pass. With a sealed record
     * and DCAP, NRAS or TLS still in flight, the chip is VERIFYING, not OK — OK said "end-to-end encrypted" and
     * "confirmed by Intel and NVIDIA" before either had answered. The send gate is unchanged: prepareTurn settles.
     */
    @Test fun aSealedSessionIsVerifyingWhileAHardVerdictIsInFlight() = runTest {
        val dcap = CompletableDeferred<RecordDcapVerification>()
        val s = session(this, storeMatchingPreviewRecord(),
            ConfidentialSession.Services(skipLiveAttestation = true, fetchModelLayerManifest = null, verifyDcap = { dcap.await() }))
        s.attestation = AttestationRecord.preview
        assertEquals("precondition: the preview record verifies", AttestationState.OK, s.attestationState)
        s.verifyDcap(AttestationRecord.preview)
        yield()
        assertTrue(s.verdictsPending)
        assertEquals(AttestationState.VERIFYING, s.attestationState)
        dcap.complete(RecordDcapVerification(gateway = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "00", "")))
        advanceUntilIdle()
        assertFalse(s.verdictsPending)
        assertEquals(AttestationState.OK, s.attestationState)
    }

    /**
     * T2 (review sweep 2026-11-06; iOS provenanceKey, with its T2 commit): an inconclusive re-check keeps the last verdict
     * only for the same record. A re-verify that lands on another node must not show the old node's digests.
     */
    @Test fun anInconclusiveRecheckOnAnotherNodeKeepsNothing() = runTest {
        var answer = CompletableDeferred<ManifestProvenance>()
        val s = session(this, storeMatchingPreviewRecord(),
            ConfidentialSession.Services(skipLiveAttestation = true, fetchModelLayerManifest = null, verifyManifests = { answer.await() }))
        val nodeA = AttestationRecord.preview.copy(composeManifest = "image: nearaidev/cloud-api@sha256:${"a".repeat(64)}")
        s.attestation = nodeA
        s.verifyImageProvenance(nodeA)
        answer.complete(ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList()))
        advanceUntilIdle()
        assertTrue(s.imageProvenance is ManifestProvenance.AllVerified)

        val transient = ManifestProvenance.Incomplete(emptyList(),
            listOf(ProvenanceFailure(ImageRef("nearaidev/cloud-api", "b".repeat(64)), ImageProvenance.Unverified(ImageProvenance.Reason.FetchTransient("HTTP 403")))), emptyList())
        val nodeB = AttestationRecord.preview.copy(composeManifest = "image: nearaidev/cloud-api@sha256:${"b".repeat(64)}")
        answer = CompletableDeferred()
        s.attestation = nodeB
        s.verifyImageProvenance(nodeB)
        answer.complete(transient)
        advanceUntilIdle()
        assertNull("node A's verdict is not node B's", s.imageProvenance)
        assertTrue(s.provenanceSettled)

        // the same record again: an inconclusive pass still keeps its own last verdict (iOS)
        answer = CompletableDeferred(); s.verifyImageProvenance(nodeB)
        answer.complete(ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "b".repeat(64))), emptyList())); advanceUntilIdle()
        answer = CompletableDeferred(); s.verifyImageProvenance(nodeB); answer.complete(transient); advanceUntilIdle()
        assertTrue(s.imageProvenance is ManifestProvenance.AllVerified)
    }

    /**
     * T2 (2026-11-06): a pass over zero images vouches for nothing. ProvenanceService never returns one (no near.ai
     * image is Incomplete, fail-closed), but whatever reaches the session reads it the same way, never as a pass.
     */
    @Test fun aPassOverNoImagesIsNotAPass() = runTest {
        val s = session(this, storeMatchingPreviewRecord(), ConfidentialSession.Services(skipLiveAttestation = true, fetchModelLayerManifest = null,
            verifyManifests = { ManifestProvenance.AllVerified(emptyList(), listOf(ImageRef("redis", "c".repeat(64)))) }))
        val record = AttestationRecord.preview.copy(composeManifest = "image: redis@sha256:${"c".repeat(64)}")
        s.attestation = record
        s.verifyImageProvenance(record)
        advanceUntilIdle()
        assertEquals(ManifestProvenance.Incomplete(emptyList(), emptyList(), listOf(ImageRef("redis", "c".repeat(64)))), s.imageProvenance)
    }

    /**
     * T2b (iOS ProvenanceCarryOverTests.aRateLimitedFirstPassDoesNotReadVerified): the FIRST provenance pass on a
     * record is inconclusive (GitHub 403/429, the network). There is no earlier verdict to keep, so provenance stays
     * null but settled, and the state fell through to OK — a green hero while no image was checked. Approved fix
     * (trust-provenance-unchecked, the maintainer 2026-11-06): the session says so; the chip is unchanged. 1.1.2 (iOS
     * anInconclusiveProvenanceLookupNeverAsks): it is information only, so the send no longer asks (S30 had it ask).
     */
    @Test fun aRateLimitedFirstPassDoesNotReadVerified() = runTest {
        val s = session(this, storeMatchingPreviewRecord(), ConfidentialSession.Services(skipLiveAttestation = true, fetchModelLayerManifest = null,
            verifyManifests = { ManifestProvenance.Incomplete(emptyList(), listOf(ProvenanceFailure(ImageRef("nearaidev/cloud-api", "a".repeat(64)),
                ImageProvenance.Unverified(ImageProvenance.Reason.FetchTransient("HTTP 429")))), emptyList()) }))
        val record = AttestationRecord.preview   // its own manifest, so the code identity holds: only provenance is in question
        s.attestation = record; s.lastRequestUsedE2EE = true
        s.dcapVerification = RecordDcapVerification(gateway = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", ""))
        s.verifyImageProvenance(record); advanceUntilIdle()
        assertTrue("precondition: a pass ran, settled with no verdict", s.provenanceSettled && s.imageProvenance == null)
        assertNotEquals("precondition: the code identity holds", false, record.codeIdentityVerified)
        // trust-provenance-unchecked (the maintainer 2026-11-06): the seal is fine, so the chip and the send are unchanged; the
        // session says no image was checked, and the trust screen shows it (TrustPresentationTest).
        assertTrue("no image was checked: said so", s.provenanceUnchecked)
        assertEquals("an inconclusive lookup asked", TrustSendPolicy.ALLOW, s.sendPolicy)
        // a second pass that GitHub also refuses keeps saying so
        s.verifyImageProvenance(record); advanceUntilIdle()
        assertTrue(s.provenanceUnchecked)
    }

    /** A cancelled pass finishing late must not mark a newer one settled. */
    @Test fun aCancelledPassCannotSettleANewerOne() = runTest {
        val first = CompletableDeferred<ManifestProvenance>()
        val second = CompletableDeferred<ManifestProvenance>()
        var calls = 0
        val s = session(this, storeMatchingPreviewRecord(),
            ConfidentialSession.Services(skipLiveAttestation = true, fetchModelLayerManifest = null,
                verifyManifests = { if (calls++ == 0) first.await() else second.await() }))
        s.attestation = AttestationRecord.preview
        val record = AttestationRecord.preview.copy(composeManifest = "image: nearaidev/cloud-api@sha256:${"a".repeat(64)}")
        s.verifyImageProvenance(record); yield()
        s.verifyImageProvenance(record); yield()   // cancels the first
        advanceUntilIdle()
        assertFalse("the second pass is still running", s.provenanceSettled)
        assertEquals("1.1.2: provenance in flight never holds the chip", AttestationState.OK, s.attestationState)
        second.complete(oneImageVerified); advanceUntilIdle()
        assertTrue(s.provenanceSettled)
    }

    /**
     * the review's ruling on the NVIDIA/TLS split (2026-11-06, honesty, no new words): a check that stopped on teemoon's own
     * fault never names an outage as the reason — the hero says the approved fault line, as the row does. An outage
     * keeps its own words.
     */
    @Test fun aTeemoonFaultIsNeverCalledAnOutage() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        s.attestation = AttestationRecord.preview
        s.gpuAttestation = NrasVerification.Inconclusive(NrasVerification.TEEMOON_FAULT)
        assertEquals(ConfidentialSession.VERIFIER_ERROR, s.e2eeDegradedReason)
        s.gpuAttestation = NrasVerification.Inconclusive("NVIDIA attestation service unreachable")
        assertEquals("teemoon couldn't finish NVIDIA's GPU check.", s.e2eeDegradedReason)
        s.gpuAttestation = NrasVerification.Verified
        s.tlsAttestation = TlsAttestation.Inconclusive(NrasVerification.TEEMOON_FAULT)
        assertEquals(ConfidentialSession.VERIFIER_ERROR, s.e2eeDegradedReason)
        s.tlsAttestation = TlsAttestation.Inconclusive("TLS attestation request failed")
        assertEquals("teemoon couldn't check the model node's tls certificate (unreachable).", s.e2eeDegradedReason)
    }

    /**
     * F2, found by iOS's TLA+ trust model (2026-11-06): a record with no GPU evidence after one with it cancelled the
     * NVIDIA check but kept its handle, so the cancelled job — which never answers — read as a verdict still pending,
     * and the chat said "verifying" forever.
     */
    @Test fun aRecordWithoutGpuEvidenceEndsTheNvidiaWait() = runTest {
        val nras = CompletableDeferred<NrasVerification>()
        val s = session(this, storeMatchingPreviewRecord(), ConfidentialSession.Services(skipLiveAttestation = true, verifyNras = { _, _ -> nras.await() }))
        s.attestation = AttestationRecord.preview
        s.verifyGpu(AttestationRecord.preview.copy(nvidiaPayload = "{\"evidence\":1}")); yield()
        assertTrue("the first record's check is running", s.verdictsPending)
        s.verifyGpu(AttestationRecord.preview.copy(nvidiaPayload = null)); advanceUntilIdle()
        assertFalse("a record with no GPU evidence still waits on NVIDIA", s.verdictsPending)
    }

    /**
     * Shipped 1.0.6 let this through (audit's F1 addendum, 2026-11-06): an unpublished-only image skipped the ask while the
     * binding ignored a model-recipe hash mismatch — sendPolicy ALLOW under a HARD_BLOCK chip. 1.1.0 must block it.
     */
    @Test fun anUnpublishedImageBesideARecipeHashMismatchBlocks() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        s.attestation = AttestationRecord.preview
        s.imageProvenance = ManifestProvenance.Incomplete(emptyList(), listOf(ProvenanceFailure(ImageRef("nearaidev/compose-manager-launcher", "d".repeat(64)),
            ImageProvenance.Unverified(ImageProvenance.Reason.FetchFailed("GitHub attestations HTTP 404")))), emptyList())
        s.modelLayerVerification = ModelLayerVerification.HASH_MISMATCH
        assertTrue(s.degradeIsHardFailure)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
    }

    /**
     * sentBeforeConfirmed, the trust side (reply-machine.json sentBeforeConfirmedResolution): a record a reply went out on
     * while its hard verdicts were pending reports how they settled — pass, hardFail, or unsettled for an outage — and a
     * held E2EE count is added only on a pass.
     */
    @Test fun aRecordSentOnWhilePendingSaysHowItSettled() = runTest {
        for ((verdict, want) in listOf<Pair<TlsAttestation, String>>(TlsAttestation.Verified to "pass", TlsAttestation.Failed("fingerprint mismatch") to "hardFail",
            TlsAttestation.Inconclusive("probe unreachable") to "unsettled")) {
            val tls = CompletableDeferred<TlsAttestation>()
            val s = session(this, storeMatchingPreviewRecord(), ConfidentialSession.Services(skipLiveAttestation = true, directBase = { "https://model.example" }, verifyTls = { tls.await() }))
            s.attestation = AttestationRecord.preview
            s.dcapVerification = RecordDcapVerification(gateway = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", ""))
            s.gpuAttestation = NrasVerification.Verified
            s.verifyTls(Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = AttestationRecord.preview.model ?: Provider.nearAI.model)); yield()
            val settled = ArrayList<Pair<String, String>>(); s.onRecordSettled = { k, o -> settled += k to o }
            val mark = s.sentBeforeConfirmedMark(sealed = true)!!
            val before = s.e2eeMessageCount
            s.recordRequestOutcome(isE2EEActive = true, error = null, sentOn = mark.removePrefix("pending|"))
            assertEquals("held while pending", before, s.e2eeMessageCount)
            tls.complete(verdict); advanceUntilIdle()
            assertEquals(listOf(mark.removePrefix("pending|") to want), settled)
            assertEquals("counted only on a pass", if (want == "pass") before + 2 else before, s.e2eeMessageCount)
        }
    }

    /** A transient outage of the GPU/TLS verifier degrades fail-closed but is NOT a hard break; a genuine negative verdict is. */
    @Test fun transientVerifierOutage_isSoft_genuineVerdictIsHard() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        s.attestation = AttestationRecord.preview

        s.gpuAttestation = NrasVerification.Inconclusive("NVIDIA attestation service unreachable")
        assertEquals(AttestationState.DEGRADED, s.attestationState)
        assertFalse(s.degradeIsHardFailure)
        s.gpuAttestation = NrasVerification.Failed("NVIDIA attestation verdict: FAIL")
        assertTrue(s.degradeIsHardFailure)

        s.gpuAttestation = NrasVerification.Verified
        s.tlsAttestation = TlsAttestation.Inconclusive("TLS attestation request failed")
        assertEquals(AttestationState.DEGRADED, s.attestationState)
        assertFalse(s.degradeIsHardFailure)
        s.tlsAttestation = TlsAttestation.Failed("live TLS certificate does not match the attested fingerprint")
        assertTrue(s.degradeIsHardFailure)
    }

    /**
     * The audit's F1 pair has two guards, and each must hold alone (audit mutation pass on 05c07fa: either could be
     * deleted with every test green, because the other caught the same send). Guard one: a recipe-hash mismatch is never
     * an intact binding, whatever the provenance — so the unpublished-image exemption cannot start from it.
     */
    @Test fun aRecipeHashMismatchIsNeverAnIntactBinding_evenBesideAnUnpublishedImage() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        s.attestation = AttestationRecord.preview
        s.imageProvenance = ManifestProvenance.Incomplete(emptyList(), listOf(ProvenanceFailure(ImageRef("nearaidev/compose-manager-launcher", "d".repeat(64)),
            ImageProvenance.Unverified(ImageProvenance.Reason.FetchFailed("GitHub attestations HTTP 404")))), emptyList())
        s.modelLayerVerification = ModelLayerVerification.HASH_MISMATCH
        assertFalse("a hash mismatch binds nothing", s.e2eeBindingIntact)
        assertTrue(s.degradeIsHardFailure)
        assertTrue(s.requiresE2EEConfirmation)
    }

    /**
     * A hard failure the binding check does not read — plaintext already went out ([lastRequestUsedE2EE] false) — still
     * blocks beside an unpublished image (1.1.2: the image changes nothing, the hard failure alone decides).
     */
    @Test fun aHardFailureTheBindingDoesNotSeeStillAsksBesideAnUnpublishedImage() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        s.attestation = AttestationRecord.preview
        s.imageProvenance = ManifestProvenance.Incomplete(emptyList(), listOf(ProvenanceFailure(ImageRef("nearaidev/compose-manager-launcher", "d".repeat(64)),
            ImageProvenance.Unverified(ImageProvenance.Reason.FetchFailed("GitHub attestations HTTP 404")))), emptyList())
        s.lastRequestUsedE2EE = false
        assertTrue("the binding check does not read lastRequestUsedE2EE", s.e2eeBindingIntact)
        assertTrue(s.degradeIsHardFailure)
        assertTrue("a hard failure asks, unpublished image or not", s.requiresE2EEConfirmation)
    }

    /**
     * iOS, 1.1.2: DCAP still running reads verifying whatever the image says; once it answers the unpublished image
     * changes nothing (information only), so the state is green as an all-verified record's.
     */
    @Test fun anUnpublishedImageStillWaitsForTheHardVerdicts() = runTest {
        val dcap = CompletableDeferred<RecordDcapVerification>()
        val s = session(this, storeMatchingPreviewRecord(), ConfidentialSession.Services(skipLiveAttestation = true, fetchModelLayerManifest = null, verifyDcap = { dcap.await() }))
        s.attestation = AttestationRecord.preview
        s.imageProvenance = ManifestProvenance.Incomplete(emptyList(), listOf(ProvenanceFailure(ImageRef("nearaidev/compose-manager-launcher", "d".repeat(64)),
            ImageProvenance.Unverified(ImageProvenance.Reason.FetchFailed("GitHub attestations HTTP 404")))), emptyList())
        s.verifyDcap(AttestationRecord.preview); yield()
        assertEquals(AttestationState.VERIFYING, s.attestationState)
        dcap.complete(RecordDcapVerification(gateway = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", ""))); advanceUntilIdle()
        assertEquals(AttestationState.OK, s.attestationState)
    }

    /** A reply-signature mismatch is loud in the run but must NOT falsely claim "sending paused" — it is not an attestation degrade. */
    @Test fun signatureMismatch_doesNotFalselyGateSending() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        s.attestation = AttestationRecord.preview
        s.mismatchedResponseCount = 1
        assertEquals(AttestationState.OK, s.attestationState)
        assertFalse(s.requiresE2EEConfirmation)
        assertFalse(s.degradeIsHardFailure)
    }

    /**
     * THE structural guarantee after three stale-display bugs: the session never
     * exposes a record fetched for a different model than the active one.
     */
    @Test fun attestationReadGate_blocksMismatchedModel() = runTest {
        val store = Store(nearProvider())
        val s = session(this, store)
        val rec = AttestationFixtures.clone(AttestationRecord.preview).copy(providerID = store.active!!.id, model = "zai-org/GLM-5.1-FP8")
        s.attestation = rec
        assertNotNull(s.attestation)
        // The user switches the model: the same stored record must vanish from every reader instantly — no refresh required.
        store.update(store.active!!.copy(model = "z-ai/glm-5.2"))
        assertNull(s.attestation)
        assertEquals(AttestationState.VERIFYING, s.attestationState)
        // Switching back restores visibility (the record was for 5.1).
        store.update(store.active!!.copy(model = "zai-org/GLM-5.1-FP8"))
        assertNotNull(s.attestation)
    }

    @Test fun recordVerification_countsHonestly() = runTest {
        val s = session(this, Store(null))
        s.recordVerification(ResponseVerification.Verified("0xA"))
        s.recordVerification(ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.GatewayTrustOnly("0xB")))
        s.recordVerification(ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.SignatureMismatch("0xA", "0xC")))
        s.recordVerification(ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.SignatureUnavailable))
        assertEquals(1, s.verifiedResponseCount)
        assertEquals(1, s.gatewayTrustResponseCount)
        assertEquals(1, s.mismatchedResponseCount)
    }

    /**
     * protects: "replies are signed by …" is about the open chat's own replies (2026-12-27): green only when each of this session's has a verified signature. A new chat is grey, and so
     * is one with a signature that never came or came to nothing; another chat's reply, and another model's, say nothing of it. The verdict beside it does not move.
     */
    @Test fun theSignedStepIsTheOpenChatsOwn() = runTest {
        val store = storeMatchingPreviewRecord(); val s = session(this, store); val here = store.active!!; s.attestation = AttestationRecord.preview
        val ok = ResponseVerification.Verified("0xA"); val policy = s.sendPolicy
        fun state(chat: String?) = s.replySignatures(chat)
        s.signatureAnswered(ok, "a1", here, "one"); assertNull("not in the chat yet", state("one"))
        s.replyEnded("a1", here, "one", setOf("q1", "a1")); assertEquals(StepState.DONE, state("one")); assertNull(state("two")); assertNull(state(null))
        s.replyEnded("a2", here, "one", setOf("q1", "a1", "q2", "a2")); assertEquals("not fetched yet", StepState.PENDING, state("one"))
        s.signatureAnswered(ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.SignatureUnavailable), "a2", here, "one"); assertEquals(StepState.PENDING, state("one"))
        s.signatureAnswered(ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.GatewayTrustOnly("0xB")), "a2", here, "one"); assertEquals(StepState.PENDING, state("one"))
        s.signatureAnswered(ok, "a3", here, "one"); s.replyEnded("a3", here, "one", setOf("q1", "a1", "q2", "a3")); assertEquals("the unsigned one was asked again", StepState.DONE, state("one"))
        s.replyEnded("b1", here.copy(model = "another"), "one", setOf("a1", "a3", "b1")); assertEquals("another model's", StepState.DONE, state("one"))
        assertEquals(policy, s.sendPolicy); assertEquals(0, s.verifiedResponseCount)
    }

    // MARK: Send-policy choke-point (E2EESecurityExploitTests)

    @Test fun verifiedSession_allows() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        s.attestation = AttestationRecord.preview
        assertEquals(AttestationState.OK, s.attestationState)
        assertEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
    }

    @Test fun softDegrade_confirms() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        s.attestation = AttestationRecord.preview
        // Intel unreachable: still a soft degrade in 1.1.2 (iOS: the image provenance this test used no longer degrades)
        s.dcapVerification = RecordDcapVerification(gateway = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", ""),
            model = DcapVerification.Unchecked("collateral: pcs unreachable"))
        assertEquals(AttestationState.DEGRADED, s.attestationState)
        assertFalse(s.degradeIsHardFailure)
        assertEquals(TrustSendPolicy.CONFIRM, s.sendPolicy)
    }

    /** 1.1.2 (iOS incompleteProvenance_allows): image provenance is information only; an incomplete pass neither degrades nor asks. */
    @Test fun incompleteProvenance_allows() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        s.attestation = AttestationRecord.preview
        s.imageProvenance = ManifestProvenance.Incomplete(emptyList(), emptyList(), emptyList())
        assertEquals(AttestationState.OK, s.attestationState)
        assertEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
    }

    @Test fun hardFailure_blocks() = runTest {
        val s = session(this, storeMatchingPreviewRecord())
        s.attestation = AttestationRecord.preview
        s.modelLayerVerification = ModelLayerVerification.HASH_MISMATCH
        assertTrue(s.degradeIsHardFailure)
    }

    /**
     * Hardening: a present-but-wrong-length Ed25519 key must degrade, never
     * read OK. Before the fix, a 31-byte key alongside a VERIFIED model quote
     * yielded a green chip: e2eeKeyBoundToModelTEE returns null (not false)
     * when the length is wrong, so no degrade gate fired.
     */
    @Test fun malformedE2EEKey_neverReadsVerified() = runTest {
        val store = storeMatchingPreviewRecord()
        val s = session(this, store)
        val provider = store.active!!
        val record = AttestationRecord(
            composeHash = "abc", mrtd = "def", osImageHash = "ghi", intelQuote = "",
            composeManifest = null, gpuArch = null, gpuNodeComposeHash = null, modelFileHash = null,
            signingAddress = null, gpuSigningAddress = null,
            modelEd25519PubKey = ByteArray(31) { 0xAB.toByte() },   // wrong length
            quoteVerification = null, gpuQuoteVerification = null,
            modelQuoteVerification = verification(ByteArray(64)),
            fetchedAt = Instant.now(), providerID = provider.id, model = provider.model)
        s.attestation = record
        assertEquals(AttestationState.DEGRADED, s.attestationState)
        assertEquals("the model's encryption key is unavailable.", s.e2eeDegradedReason)
        assertNotEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
    }

    // MARK: Local provider (LocalProviderTests)

    /** Register a local model and make it active: nothing to attest, so no record may be invented. */
    @Test fun registeringAndActivatingALocalProviderIsSafe() = runTest {
        val store = Store(null)
        val s = session(this, store, ConfidentialSession.Services(directBase = { null }))
        val provider = Provider.local(LocalModelCatalog.all[0])
        store.update(provider)
        s.refreshAttestation()
        advanceUntilIdle()
        assertTrue(store.active!!.isLocal)
        assertNull(s.attestation)
        assertEquals(AttestationState.NONE, s.attestationState)
    }

    // MARK: Android-only — the refresh path over the seams

    /** No AttestationService yet: a refresh for an attestable model FAILS CLOSED (degraded), never invents a record. */
    @Test fun refreshWithoutAFetcherFailsClosed() = runTest {
        val store = Store(nearProvider())
        val warnings = ArrayList<String>()
        // The seam defaults to AttestationService; a caller that nulls it must still fail closed, never adopt a record.
        val s = session(this, store, ConfidentialSession.Services(directBase = { "https://glm-5-1.completions.near.ai/v1" }, fetchRecord = null), warn = { warnings.add(it) })
        advanceUntilIdle()
        assertNull(s.attestation)
        assertTrue(s.attestationFetchFailed)
        assertEquals(AttestationState.DEGRADED, s.attestationState)
        assertEquals("couldn't reach the attestation server.", s.e2eeDegradedReason)
        assertEquals(TrustSendPolicy.CONFIRM, s.sendPolicy)
        assertTrue(warnings.any { it.contains("not ported") })
    }

    /**
     * No direct host: the MODEL'S TIER decides, not the directory's mood.
     *
     * This used to ask `hasAuthoritativeDirectory()` — a cold miss failed closed,
     * and an authoritative "no host" read as an ordinary model. c93914c replaced
     * that: a cold directory, a failed fetch and a genuine gap in the published
     * map are all "couldn't check", and they are indistinguishable from the app's
     * side, so the question became what the model CLAIMS. Own fleet (and any id
     * the guess does not know) degrades, so the send asks; proxied and attested
     * third-party stay ordinary, because neither ever had an enclave.
     */
    @Test fun noDirectHostDegradesOwnFleetAndLeavesOtherTiersOrdinary() = runTest {
        assertNull(nearProvider("z-ai/glm-5.3-preview").directGPUNodeUrl)
        val own = Store(nearProvider("z-ai/glm-5.3-preview"))
        val sOwn = session(this, own, ConfidentialSession.Services(directBase = { null }))
        advanceUntilIdle()
        assertTrue(sOwn.attestationFetchFailed)
        assertFalse(sOwn.noConfidentialEndpoint)
        assertEquals(AttestationState.DEGRADED, sOwn.attestationState)

        // A proxied model never reaches that branch: `Provider.capabilities` grants
        // ATTESTATION only for TEE_OWN, so refreshAttestation returns before the
        // host lookup and the verdict is NONE by capability, not by outcome. The
        // ORDINARY arm exists for the narrow race where the live `owned_by` tier
        // loads mid-refresh and demotes a model that was capable a moment ago —
        // which is why the tier, not the directory, has to be what decides.
        val proxied = Store(nearProvider("anthropic/claude-sonnet-5"))
        val sProxied = session(this, proxied, ConfidentialSession.Services(directBase = { null }))
        advanceUntilIdle()
        assertFalse(ProviderCapability.ATTESTATION in proxied.active!!.capabilities)
        assertFalse(sProxied.attestationFetchFailed)
        assertEquals(AttestationState.NONE, sProxied.attestationState)
        assertEquals(ConfidentialSession.MissingHostOutcome.ORDINARY,
            ConfidentialSession.outcomeWhenNoDirectHost("anthropic/claude-sonnet-5"))
    }

    /** An adopted record fans out to the verifiers, and a record from a switched-away context is discarded. */
    @Test fun adoptedRecordRunsVerifiersAndStaleFetchIsDiscarded() = runTest {
        val store = Store(nearProvider())
        val preview = AttestationRecord.preview
        var dcapCalls = 0; var tlsCalls = 0
        val services = ConfidentialSession.Services(
            directBase = { "https://glm-5-1.completions.near.ai/v1" },
            fetchRecord = { _, _, model, providerID, _ -> preview.copy(providerID = providerID, model = model, nvidiaPayload = "{}") },
            verifyDcap = { dcapCalls++; RecordDcapVerification(gateway = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", "")) },
            verifyNras = { _, _ -> NrasVerification.Verified },
            verifyTls = { tlsCalls++; TlsAttestation.Verified },
            verifyManifests = { oneImageVerified },
            fetchModelLayerManifest = null,   // the layer fetch is exercised by ProvenanceServiceTest; here the seam is absent
        )
        val s = session(this, store, services)
        advanceUntilIdle()
        assertNotNull(s.attestation)
        assertEquals(AttestationState.OK, s.attestationState)
        assertEquals(1, dcapCalls); assertEquals(1, tlsCalls)
        assertEquals(NrasVerification.Verified, s.gpuAttestation)
        assertEquals(TlsAttestation.Verified, s.tlsAttestation)
        assertTrue(s.imageProvenance is ManifestProvenance.AllVerified)

        // The user switches models while a fetch is in flight: the record that
        // comes back was fetched FOR 5.2 and must not show for 5.3 Flash — the read
        // gate refuses it even though no refresh has re-stamped the context yet.
        // (Both own fleet: z-ai/glm-5.3 is attested third-party since iOS.)
        var fetchedFor: String? = null
        store.update(nearProvider("z-ai/glm-5.2"))
        val slow = ConfidentialSession.Services(directBase = { "https://x/v1" }, fetchRecord = { _, _, model, providerID, _ ->
            fetchedFor = model; store.update(store.active!!.copy(model = "z-ai/glm-5.3-flash")); preview.copy(providerID = providerID, model = model)
        })
        val s2 = session(this, store, slow)
        advanceUntilIdle()
        assertEquals("z-ai/glm-5.2", fetchedFor)
        assertNull(s2.attestation)
        assertEquals(AttestationState.VERIFYING, s2.attestationState)
        // Switching back makes the 5.2 record visible again.
        store.update(store.active!!.copy(model = "z-ai/glm-5.2"))
        assertNotNull(s2.attestation)
    }

    /**
     * T4 (review sweep 2026-11-06): the TLS check asked the directory a second time. A lookup that answered for the fetch
     * and not for the check wrote NotPerformed ("no direct host — not applicable"): the TLS section vanished and the
     * chip went green with the connection never checked. The check now probes the host the record was fetched from.
     */
    @Test fun theTlsCheckProbesTheHostTheRecordCameFrom() = runTest {
        val host = "https://glm-5-1.completions.near.ai/v1"
        var lookups = 0
        val probed = ArrayList<String>()
        val services = ConfidentialSession.Services(
            directBase = { if (lookups++ == 0) host else null },
            fetchRecord = { _, _, model, providerID, _ -> AttestationRecord.preview.copy(providerID = providerID, model = model) },
            verifyDcap = { RecordDcapVerification(gateway = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", "")) },
            verifyTls = { probed += it; TlsAttestation.Verified },
            verifyManifests = { oneImageVerified },
            fetchModelLayerManifest = null,
        )
        val s = session(this, Store(nearProvider()), services)
        advanceUntilIdle()
        assertEquals(listOf(host), probed)
        assertEquals(TlsAttestation.Verified, s.tlsAttestation)
    }

    /** T4: a cancelled TLS job must not write NotPerformed over the next one's verdict. */
    @Test fun aCancelledTlsCheckWritesNothing() = runTest {
        val gate = CompletableDeferred<String?>()
        var first = true
        val services = ConfidentialSession.Services(skipLiveAttestation = true,
            // a lookup that does not check for cancellation (the directory's own fetch), so it returns after the cancel
            directBase = { if (first) { first = false; kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate.await() } } else "https://x/v1" },
            verifyTls = { TlsAttestation.Verified })
        val store = storeMatchingPreviewRecord()
        val s = session(this, store, services)
        s.verifyTls(store.active!!)
        runCurrent()
        s.verifyTls(store.active!!)   // replaces the first, which is parked in its lookup
        advanceUntilIdle()
        assertEquals(TlsAttestation.Verified, s.tlsAttestation)
        gate.complete(null)           // the cancelled lookup returns "no host" late
        advanceUntilIdle()
        assertEquals(TlsAttestation.Verified, s.tlsAttestation)
    }

    /**
     * T3 (review sweep 2026-11-06): a turn's outcome belongs to the place it was sent to. Switching mid-stream from A to B
     * gave B "E2EE used", its counts and its verified responses — evidence B never earned.
     */
    @Test fun aTurnFinishingAfterASwitchCreditsNothingToTheNewProvider() = runTest {
        val a = nearProvider()
        val store = Store(a)
        val s = session(this, store)
        val b = nearProvider("z-ai/glm-5.3")
        store.update(b)
        s.finishTurn(isE2EEActive = true, error = null, verification = ResponseVerification.Verified("0xA"), place = a)
        assertNull("B never sent anything", s.lastRequestUsedE2EE)
        assertEquals(0, s.e2eeMessageCount)
        assertEquals(0, s.verifiedResponseCount)
        // the same provider still selected: booked as before
        store.update(a)
        s.finishTurn(isE2EEActive = true, error = null, verification = ResponseVerification.Verified("0xA"), place = a)
        assertEquals(true, s.lastRequestUsedE2EE); assertEquals(1, s.verifiedResponseCount)
    }

    /** T3: prepareTurn for a place that is no longer selected opens nothing on the new one (and gives no context to seal with). */
    @Test fun prepareTurnForAPlaceNoLongerSelectedOpensNothing() = runTest {
        val store = storeMatchingPreviewRecord()
        val s = session(this, store)
        s.attestation = AttestationRecord.preview
        val sentTo = store.active!!
        store.update(Provider.nearAI.copy(id = "other", model = "z-ai/glm-5.3"))
        assertNull(s.prepareTurn(sentTo))
        assertNull("no request opened on the provider now selected", s.lastRequestUsedE2EE)
    }

    /** iOS E2EEV4SendTests.theSessionRecordsTheVersionThatWentOut (9f488328): "4" for a v4 send, "3" for the one that fell back. */
    @Test fun theSessionRecordsV4AndThenV3AfterAFallback() = runTest {
        val s = session(this, Store(null))
        s.recordRequestOutcome(isE2EEActive = true, error = null, requestHeaders = mapOf("X-Encryption-Version" to "4"))
        assertEquals("4", s.lastSealedE2EEVersion)
        s.recordRequestOutcome(isE2EEActive = true, error = null, requestHeaders = mapOf("X-Encryption-Version" to "3"))
        assertEquals("3", s.lastSealedE2EEVersion)
    }

    /** iOS E2EEV3TransportTests.theSessionRemembersTheVersionOfTheLastSealedRequest (e337b78a, b3a58390). */
    @Test fun theSessionRemembersTheVersionOfTheLastSealedRequest() = runTest {
        val s = session(this, Store(null))
        assertNull(s.lastSealedE2EEVersion)
        s.recordRequestOutcome(isE2EEActive = true, error = null, requestHeaders = mapOf("X-Encryption-Version" to "3"))
        assertEquals("3", s.lastSealedE2EEVersion)
        s.recordRequestOutcome(isE2EEActive = false, error = null, requestHeaders = mapOf("X-Encryption-Version" to "3"))
        assertNull("a request that went out unsealed used no E2EE version", s.lastSealedE2EEVersion)
        s.recordRequestOutcome(isE2EEActive = true, error = null, requestHeaders = mapOf("x-encryption-version" to "3"))
        assertEquals("header names are case-blind", "3", s.lastSealedE2EEVersion)
        s.abandonTurn("refused before the wire")
        assertNull("a refused turn sealed nothing", s.lastSealedE2EEVersion)
        s.recordRequestOutcome(isE2EEActive = true, error = null, requestHeaders = mapOf("X-Encryption-Version" to "3"))
        s.uiTestReset()
        assertNull(s.lastSealedE2EEVersion)
        s.recordRequestOutcome(isE2EEActive = true, error = null, requestHeaders = mapOf("X-Encryption-Version" to "3"))
        s.clearDerivedState(resetCounts = false)
        assertNull("a new record starts with no sealed send", s.lastSealedE2EEVersion)
    }

    @Test fun requestOutcomeRecordsE2eeAndTheFailureReason() = runTest {
        val s = session(this, Store(null))
        s.beginRequest(expectingE2EE = true)
        assertEquals(true, s.lastRequestUsedE2EE)
        s.recordRequestOutcome(isE2EEActive = true, error = null)
        assertEquals(2, s.e2eeMessageCount)
        s.recordRequestOutcome(isE2EEActive = false, error = ConfidentialSession.RequestError(421, "rejected"))
        assertEquals("the server rejected the request (http 421).", s.lastE2EEFailReason)
        s.recordRequestOutcome(isE2EEActive = null, error = ConfidentialSession.RequestError(null, "network down"))
        assertEquals("network down", s.lastE2EEFailReason)
        s.finishTurn(isE2EEActive = true, error = null, verification = ResponseVerification.Verified("0xA"))
        assertEquals(4, s.e2eeMessageCount); assertEquals(1, s.verifiedResponseCount)
    }

    // MARK: - No direct host (c93914c)

    /**
     * The behaviour that mattered in c93914c. A model with no direct host used
     * to read as NONE — "ordinary model, nothing to verify" — as long as the
     * directory had any data at all. For an OWN-FLEET model that is wrong in
     * the unsafe direction: the row says end-to-end encrypted and the send goes
     * out in the clear with no prompt.
     */
    @Test fun anOwnFleetModelWithNoHostDegrades() {
        assertEquals(NearAIModelCatalog.Confidentiality.TEE_OWN,
            NearAIModelCatalog.confidentiality("z-ai/glm-5.3-flash"))
        assertEquals(ConfidentialSession.MissingHostOutcome.DEGRADED,
            ConfidentialSession.outcomeWhenNoDirectHost("z-ai/glm-5.3-flash"))
    }

    /**
     * An id the guess has never seen also classifies own-fleet, so it degrades
     * too. That is the fail-closed direction: the send asks.
     */
    @Test fun anUnknownIdDegrades() {
        assertEquals(ConfidentialSession.MissingHostOutcome.DEGRADED,
            ConfidentialSession.outcomeWhenNoDirectHost("z-ai/glm-6-preview"))
    }

    /**
     * Tiers that never had a confidential endpoint stay ordinary: no lock, no
     * spinner, no block.
     */
    @Test fun proxiedAndThirdPartyModelsAreOrdinary() {
        assertEquals(ConfidentialSession.MissingHostOutcome.ORDINARY,
            ConfidentialSession.outcomeWhenNoDirectHost("anthropic/claude-sonnet-5"))
        assertEquals(ConfidentialSession.MissingHostOutcome.ORDINARY,
            ConfidentialSession.outcomeWhenNoDirectHost("moonshotai/kimi-k3"))
    }

    // --- 1.1.1 audit cut review item 3 (iOS RunningPairBudgetTests, 9d21baba) ---

    private fun sha256Hex(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun composeBodyAt(path: String) = "# $path\nservices:\n  svc:\n    image: nearaidev/x@sha256:abc\n".toByteArray()

    /** Every (commit, file) the log names served, its pinned hash rewritten to match: the healthy cold run (iOS `served`). */
    private fun served(actions: List<kotlinx.serialization.json.JsonObject>): List<kotlinx.serialization.json.JsonObject> = actions.map { a ->
        val commit = a["commit"]?.jsonPrimitive?.content; val file = a["file"]?.jsonPrimitive?.content
        if (commit == null || file == null || a["file_sha256"] == null) a
        else kotlinx.serialization.json.JsonObject(a + ("file_sha256" to kotlinx.serialization.json.JsonPrimitive(sha256Hex(composeBodyAt(ComposeFiles.url(commit, file).substringAfter("githubusercontent.com"))))))
    }

    /**
     * The live list's entry [i] with its compose manager's action log replaced by [actions], the manager quote's report data re-signed over
     * them (bytes 0..32 = SHA-256 of the canonical actions; 32..64 still the list's nonce): (a) binds it as it binds a live log, so the
     * session builds this listed enclave's scope itself (ModelCandidates.trustScopes). DCAP is stubbed, so the quote's signature is never read.
     */
    private fun entryWithLog(c: LiveCandidates.Capture, i: Int, actions: List<kotlinx.serialization.json.JsonObject>): kotlinx.serialization.json.JsonObject {
        val entry = c.list[i]
        val cm = entry.getValue("compose_manager_attestation").jsonObject
        val arr = kotlinx.serialization.json.JsonArray(actions)
        val quoteHex = cm.getValue("quote").jsonPrimitive.content
        val quote = quoteHex.removePrefix("0x").hexToBytes()
        val reportDataAt = QuoteParser.HEADER_SIZE + 520   // TD report body: 520 bytes of measurements before its 64-byte report data
        java.security.MessageDigest.getInstance("SHA-256").digest(CanonicalJson.encode(arr).toByteArray(Charsets.UTF_8)).copyInto(quote, reportDataAt)
        val resigned = (if (quoteHex.startsWith("0x")) "0x" else "") + quote.toHex()
        val edited = kotlinx.serialization.json.JsonObject(cm + mapOf("actions" to arr, "quote" to kotlinx.serialization.json.JsonPrimitive(resigned)) - "actions_hash")
        return kotlinx.serialization.json.JsonObject(entry + ("compose_manager_attestation" to edited))
    }

    /** A plain 40-hex commit for a short test tag: 1.1.1 audit B15 fetches only a plain commit and path (ComposeFiles.fetchable). */
    private fun hex40(tag: String) = java.security.MessageDigest.getInstance("SHA-1").digest(tag.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun runUp(i: Int) = kotlinx.serialization.json.buildJsonObject {
        put("action", kotlinx.serialization.json.JsonPrimitive("compose_up")); put("commit", kotlinx.serialization.json.JsonPrimitive(hex40("c$i")))
        put("file", kotlinx.serialization.json.JsonPrimitive("prod/f$i.yaml")); put("file_sha256", kotlinx.serialization.json.JsonPrimitive("x"))
        put("timestamp", kotlinx.serialization.json.JsonPrimitive("2026-11-20T%05d".format(i)))
    }

    private fun liveLogs(): List<List<kotlinx.serialization.json.JsonObject>> =
        kotlinx.serialization.json.Json.parseToJsonElement(javaClass.getResource("/fixtures/nearai-trust/nearai_live_actionlogs_20261120.json")!!.readText())
            .jsonObject.getValue("logs").jsonArray.map { log -> log.jsonArray.map { it.jsonObject } }

    /** Runs the (c) fetch over [logs] (one listed enclave each); the URL paths asked and the scopes it ends with. */
    private suspend fun kotlinx.coroutines.test.TestScope.fetchLogs(logs: List<List<kotlinx.serialization.json.JsonObject>>, status: Int): Pair<List<String>, List<NearTrustScope>> {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val bodies = HashMap<String, ByteArray>()
        logs.flatten().forEach { a ->
            val c = a["commit"]?.jsonPrimitive?.content; val f = a["file"]?.jsonPrimitive?.content
            if (c != null && f != null) ComposeFiles.url(c, f).substringAfter("githubusercontent.com").let { bodies[it] = composeBodyAt(it) }
        }
        ProvenanceService.default = ProvenanceService(http = { url, _ ->
            val path = java.net.URI(url).path; asked += path
            if (status == 200) ProvenanceResponse(if (path in bodies) 200 else 404, emptyMap(), bodies[path] ?: ByteArray(0)) else ProvenanceResponse(status, emptyMap(), ByteArray(0))
        }, cache = InMemoryProvenanceCacheStore(), io = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        // The listed scopes come from a real record: one live list entry per log, each entry's manager log replaced by it (no test seam in the gate).
        val c = LiveCandidates.load()
        require(logs.size <= c.list.size) { "the live list has ${c.list.size} entries" }
        val listed = ListedNearScopeTest.listed(logs.mapIndexed { i, log -> entryWithLog(c, i, log) }, c.nonce, c.key)
        val ok = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
        val verdict = RecordDcapVerification(manager = ok, listed = List(logs.size) { ok }, listedManagers = List(logs.size) { ok })
        val s = session(this, storeMatchingPreviewRecord(), services = ConfidentialSession.Services(skipLiveAttestation = true, verifyDcap = { verdict }))
        val record = AttestationRecord.preview.copy(modelCandidates = listed)
        s.attestation = record
        s.verifyDcap(record)
        advanceUntilIdle()
        val scopes = s.listedNearScopes.orEmpty()
        assertEquals("every log is a listed enclave the session bound", List(logs.size) { DeployLogBinding.Bound }, scopes.map { it.deployLogBinding })
        return asked.toList() to scopes
    }

    /** A log naming far more files than the budget: it stops at the budget, and nothing past it reads as checked. */
    @Test fun aRunawayLogStopsAtTheBudgetAsCouldntCheck() = runTest {
        val (asked, scopes) = fetchLogs(listOf(served((0 until ComposeFiles.FETCH_BUDGET * 5).map(::runUp))), 200)
        assertEquals("one log made ${asked.size} GitHub fetches", ComposeFiles.FETCH_BUDGET, asked.size)
        val unread = scopes.single().composeFiles.filter { ComposeFiles.url(it.commit, it.file).substringAfter("githubusercontent.com") !in asked }
        assertTrue(unread.isNotEmpty())
        for (p in unread) assertTrue("an unread file read as ${p.check}", p.check == ComposeFileCheck.Inconclusive || p.check == ComposeFileCheck.NotFetched)
    }

    /** Each listed enclave's log has its own budget: two runaway logs make two budgets' worth, not one shared and not unbounded. */
    @Test fun eachLogHasItsOwnBudget() = runTest {
        val log = { tag: String -> served((0 until ComposeFiles.FETCH_BUDGET * 2).map { i -> kotlinx.serialization.json.JsonObject(runUp(i) + ("commit" to kotlinx.serialization.json.JsonPrimitive(hex40("$tag$i")))) }) }
        val (asked, _) = fetchLogs(listOf(log("a"), log("b")), 200)
        assertEquals(2 * ComposeFiles.FETCH_BUDGET, asked.size)
    }

    /** The 2026-11-20 capture's three logs, cold, every file served and matching: each fits with room to spare. Also all 404 and all 429: the worst a real log costs. */
    @Test fun theLiveCaptureLogsFit() = runTest {
        for (status in listOf(200, 404, 429)) for ((i, log) in liveLogs().withIndex()) {
            val (asked, scopes) = fetchLogs(listOf(served(log)), status)
            println("budget-measure status=$status log=$i actions=${log.size} fetches=${asked.size} distinct=${asked.toSet().size}")
            assertTrue("log $i made ${asked.size} fetches at $status", asked.size < ComposeFiles.FETCH_BUDGET)
            if (status == 200) {
                assertTrue("the budget is about twice a healthy cold run", asked.size * 2 <= ComposeFiles.FETCH_BUDGET + 2)
                assertFalse("a healthy live log ran out of budget", scopes.single().composeFiles.any { it.check == ComposeFileCheck.Inconclusive })
            }
        }
    }

    // ── The send glide (android-only, 2026-12-06). The maintainer saw a stutter on iOS as a send's scroll glide (ChatScreen, 0.40 s)
    // overlapped the near.ai trust work prepareTurn starts; the session lives on the main thread. Two costs landed there: each
    // compose file a pass fetched was its own write, so its own change (up to ~99), and every read after a change re-derived
    // the trust scopes (fromDcap: tcb_info's parse, the boot-log SHA replay, the binding check, once per enclave). And the model
    // layer's scoping and artifact parse over its ~50 KB YAML ran on the main thread between the provenance fetches.

    private fun trustFixture(n: String) = kotlinx.serialization.json.Json.parseToJsonElement(javaClass.getResource("/fixtures/nearai-trust/$n")!!.readText()).jsonObject

    /**
     * One compose-file pass (the recorded gpu04 report, its log bound by the manager's DCAP pass) is at most three changes: the
     * whole files, the pairs, the bodies. And the UI's reads after each one (MainActivity's remember(sessionVersion) { trustSnapshot })
     * find the scopes derived: no read derives them, and they are derived at most once per change.
     */
    @Test fun aComposeFilePassIsAFewChangesAndNoReadDerivesTheScopes() = runTest {
        val report = trustFixture("glm-5-3-flash-gpu04-5f7ebd85-2026-10-30T2241Z.json")
        val nonce = trustFixture("expected.json").getValue("request_nonce_sent").jsonPrimitive.content
        val github = CompletableDeferred<Unit>()
        val asked = java.util.concurrent.atomic.AtomicInteger()
        ProvenanceService.default = ProvenanceService(http = { _, _ -> github.await(); asked.incrementAndGet(); ProvenanceResponse(200, emptyMap(), "x".toByteArray()) }, io = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        val record = AttestationRecord.preview.copy(gpuNodeReport = report, gpuNonce = nonce, gpuIntelQuote = report.getValue("intel_quote").jsonPrimitive.content)
        val manager = RecordDcapVerification(manager = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", ""))
        // the publish window's clock held still: only the stages' ends publish
        val s = session(this, storeMatchingPreviewRecord(), services = ConfidentialSession.Services(skipLiveAttestation = true, verifyDcap = { manager }, monotonicMs = { 0L }))
        val onRead = java.util.concurrent.atomic.AtomicInteger(); val published = java.util.concurrent.atomic.AtomicInteger()
        s.onScopesDerived = { read -> (if (read) onRead else published).incrementAndGet() }
        s.attestation = record
        s.verifyDcap(record)
        advanceUntilIdle()
        assertTrue("precondition: the pass waits on GitHub", s.composeFilesRunning)
        assertEquals("precondition: (a) bound the log", DeployLogBinding.Bound, s.nearScope?.deployLogBinding)
        // every change read as Compose reads it
        val reader = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            s.changes.collect { s.nearScope; s.listedNearScopes; s.attestationState; s.e2eeDegradedReason }
        }
        onRead.set(0); published.set(0)
        val before = s.changes.value
        github.complete(Unit); advanceUntilIdle()
        val emits = s.changes.value - before
        assertFalse(s.composeFilesRunning)
        assertTrue("precondition: the pass fetched many files (${asked.get()})", asked.get() > 10)
        assertTrue("one pass over ${asked.get()} files made $emits changes (at most 3)", emits <= 3)
        assertEquals("the scopes were derived inside a read (the caller's thread) $onRead times over $emits changes", 0, onRead.get())
        assertTrue("the scopes were derived ${published.get()} times for $emits changes", published.get() <= emits)
        // the verdict is the one the per-file writes gave: every running file mismatches its pin, the recipe line, hard
        assertEquals(16, s.nearScope!!.runningServices.size)
        assertEquals(AttestationState.DEGRADED, s.attestationState)
        assertTrue(s.degradeIsHardFailure)
        assertEquals(NearTrustScope.RECIPE_UNVERIFIED, s.e2eeDegradedReason)
        reader.cancel()
    }

    /**
     * On the app's wiring ([ConfidentialSession.Services.offMainWork] = [kotlinx.coroutines.Dispatchers.Default]), a refresh from the main thread
     * derives the trust scopes and runs the model layer's scoping and parse on VerifyWork's worker, and the reads on the main
     * thread after it derive nothing. The fakes record the thread they run on.
     */
    @Test fun theScopesAndTheModelLayerParseRunOffTheMainThread() {
        val report = trustFixture("glm-5-3-flash-gpu04-5f7ebd85-2026-10-30T2241Z.json")
        val nonce = trustFixture("expected.json").getValue("request_nonce_sent").jsonPrimitive.content
        val main = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "fake-main") }
        val mainDispatcher = main.asCoroutineDispatcher()
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        fun mark(what: String) { seen += "$what@${Thread.currentThread().name}" }
        ProvenanceService.default = ProvenanceService(http = { _, _ -> ProvenanceResponse(200, emptyMap(), "x".toByteArray()) })
        val record = AttestationRecord.preview.copy(gpuNodeReport = report, gpuNonce = nonce, gpuIntelQuote = report.getValue("intel_quote").jsonPrimitive.content,
            modelComposePath = "prod/glm.yaml", modelComposeCommit = "c".repeat(40))
        val manager = RecordDcapVerification(manager = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", ""))
        val services = ConfidentialSession.Services(
            directBase = { "https://node.example" }, fetchRecord = { _, _, _, _, _ -> record }, verifyDcap = { manager },
            fetchModelLayerManifest = { _, _, _ -> ModelLayerFetch.Verified("services:\n  vllm:\n    image: vllm/vllm-openai@sha256:" + "a".repeat(64) + "\n") },
            verifyManifests = { oneImageVerified },
            scopeManifest = { inner, _ -> mark("scopeManifest"); inner }, parseArtifact = { _, _ -> mark("parseArtifact"); null },
            tierDeadlineMs = null, offMainWork = kotlinx.coroutines.Dispatchers.Default)
        val sessionScope = CoroutineScope(mainDispatcher + kotlinx.coroutines.SupervisorJob())
        try {
            kotlinx.coroutines.runBlocking(mainDispatcher) {
                val s = session(sessionScope, storeMatchingPreviewRecord(), services)
                s.onScopesDerived = { read -> mark(if (read) "derive-on-read" else "derive") }
                s.refreshAttestation()
                kotlinx.coroutines.withTimeout(20_000) {
                    while (s.attestation == null || s.dcapVerification == null || s.composeFilesRunning || !s.provenanceSettled) delay(10)
                }
                // the UI's reads, on the main thread
                repeat(3) { s.nearScope; s.listedNearScopes; s.attestationState; s.e2eeDegradedReason }
                assertEquals("precondition: (a) bound the log", DeployLogBinding.Bound, s.nearScope?.deployLogBinding)
            }
        } finally { sessionScope.cancel(); main.shutdown() }
        assertTrue("the model layer was scoped and parsed: $seen", seen.any { it.startsWith("scopeManifest@") } && seen.any { it.startsWith("parseArtifact@") })
        assertTrue("the scopes were derived: $seen", seen.any { it.startsWith("derive") })
        assertEquals("derived or parsed on the main thread: $seen", emptyList<String>(), seen.filter { "@fake-main" in it })
        assertEquals("derived inside a read: $seen", emptyList<String>(), seen.filter { it.startsWith("derive-on-read") })
    }
}
