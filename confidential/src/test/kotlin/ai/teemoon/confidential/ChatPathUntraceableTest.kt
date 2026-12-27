// ports: teemoonTests/ChatPathUntraceableTests.swift (iOS v1.3.0; 1.2.1 audit FIX 2, 2026-12-16): the trace half of each case —
//        anUnboundLogWithItsBootLogPresentShowsTheFinding, theUnboundLogCause, noActionsInTheReportCause, noGPUNodeHostCause,
//        aListedEnclaveWithNoReportCause, aRecordWithNoNodeReportNeverTraces, aBoundLogWithAHostIsPendingUntilTheWalkAnswers,
//        theSessionsTraceFollowsItsScope. The rollup half (orange hero, orange lock, AmbiguousPathCopy) is app ChatPathUntraceableRollupTest:
//        Android's rollup lives in :app.
//
// 0336c7a made the rollup read every null chatPath as "not traced yet", so a path-scoped LEAKS or COMPROMISABLE page became a gap, which
// never demotes the hero or the lock. But null is often permanent: the action log isn't bound (only a bound log is walked), the report has no
// compose_manager_attestation.actions, the record has no gpuNodeHost, a listed enclave has no report, the record has no node report. Rule:
// only a path this attempt will still trace is PathTrace.Pending; one this record can't be traced from is PathTrace.Untraceable.
//
// android-only (1.2.1 audit F2): aFailedGitHubFetchIsUntraceableNotPending. Android's runningSection says null while no running body has
// landed; a fetch that failed for every body left it null for good, so LEAKS read INCOMPLETE forever. iOS waits only while the fetch is in flight.
//
// Inputs: the live glm-5.3-flash GPU-node report in conformance/nearai-trust. Every fetch goes to a fake transport: no network.
package ai.teemoon.confidential

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ChatPathUntraceableTest {
    private val host = "glm-5-3-flash.completions.near.ai"
    private val ok = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")

    private fun resource(name: String) = Json.parseToJsonElement(javaClass.getResource("/fixtures/nearai-trust/$name")!!.readText()).jsonObject
    private val report = resource("glm-5-3-flash-gpu04-5f7ebd85-2026-10-30T2241Z.json")
    private val nonce = resource("expected.json").getValue("request_nonce_sent").jsonPrimitive.content
    private val cm = report.getValue("compose_manager_attestation").jsonObject
    private val nodeQuote = report.getValue("intel_quote").jsonPrimitive.content

    @Before fun offline() {
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
    }

    /** The live report with [edit] applied to its compose_manager_attestation, through (a) and (b), no file fetched. */
    private fun scope(host: String?, edit: (JsonObject) -> JsonObject = { it }): NearTrustScope =
        NearTrustScope.fromDcap(JsonObject(report + ("compose_manager_attestation" to edit(cm))), nonce, nodeQuote, ok, ok, emptyMap(), emptyMap(), host)

    private fun session(scope: CoroutineScope, services: ConfidentialSession.Services = ConfidentialSession.Services(skipLiveAttestation = true)): ConfidentialSession {
        val preview = AttestationRecord.preview
        val p = Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model)
        return ConfidentialSession(scope, { p }, credentialFor = { "" }, services = services, sealedModels = SealedModels(InMemorySealedModelStore()))
    }

    // MARK: the audit's scenario

    /** Unbound log, boot present: nothing blocks, the log is never walked, and the trace says so even while the session's fetches run. */
    @Test fun anUnboundLogWithItsBootLogPresentShowsTheFinding() {
        val s = scope(host) { JsonObject(it - "quote") }
        assertTrue("precondition: unbound log (${s.deployLogBinding})", s.deployLogBinding is DeployLogBinding.NotBound)
        assertEquals("precondition: boot log present", BootLogReplay.Matches, s.bootLogReplay)
        assertTrue("precondition: nothing blocks, so only the audit row can colour the hero", s.severity != NearTrustScope.Severity.HARD)
        assertNull("only a bound log is walked", s.chatPath)
        assertEquals("an unbound log is never walked in this attempt", PathTrace.Untraceable, s.pathTrace(host, walking = true))
    }

    /**
     * Round 3 (iOS, audit of record M1): an unbound log still names what runs (iOS TrustScope.running reads names and hashes whatever
     * (a) said; only the walk needs the bind), so the rollup's untraceable walk has every running revision's page to add. Android-only shape:
     * the rows sit in [NearTrustScope.unboundRunning]. The sheet still reads none of them: no running row, no path, no image.
     *
     * Rewritten for (1.2.2, kit sendgate 0.9.9; was anUnboundLogStillNamesWhatRunsForTheRollupOnly, which pinned 1.2.1: no pair, no
     * hash check, and a file that doesn't hash to the log's pin couldn't break an unbound scope). One rule on both platforms now: the unbound
     * log's files are compared with the bound log's pairs, and a mismatch is a hard break with the unconfirmed line, never the signed-log one.
     * protects: one unbound-log rule on both platforms (the )
     */
    @Test fun anUnboundLogStillNamesWhatRunsAndItsFilesAreCompared() {
        val bound = scope(host)
        val unbound = scope(host) { JsonObject(it - "quote") }
        assertTrue("precondition: the bound log names running revisions", bound.runningSources.isNotEmpty())
        assertTrue("a bound log's rows are its own", bound.unboundRunning.isEmpty())
        assertEquals("the same revisions, read off the unbound log", bound.runningSources.toSet(), unbound.runningSources.toSet())
        assertEquals(bound.runningServices.map { it.service to it.file }, unbound.unboundRunning.map { it.service to it.file })
        // what the sheet reads is as it was: nothing from a log no hardware confirms
        assertTrue(unbound.runningServices.isEmpty()); assertTrue(unbound.activeRunning.isEmpty())
        assertNull(unbound.chatPath); assertNull(unbound.runningImages)
        // the files to fetch and the pairs to compare are the bound log's: the same whole files, the same pairs, the same cap
        assertTrue("precondition: the bound log has pairs", bound.composeFiles.isNotEmpty())
        assertEquals(bound.wholeFileSources, unbound.wholeFileSources)
        assertEquals(bound.composeFiles.map { it.key to it.fileSHA256 }, unbound.composeFiles.map { it.key to it.fileSHA256 })
        assertEquals(ComposeFiles.toFetch(bound.runningServices), ComposeFiles.toFetch(unbound.comparedRunning))
        // nothing fetched yet: not bound is soft, as before, and nothing is a break
        assertEquals(NearTrustScope.Severity.SOFT, unbound.severity)
        assertNull(unbound.hardBreakReason)
        // a body that doesn't hash to the log's pin is evidence under either log; what it is called depends on the bind
        val pair = ComposeFiles.toFetch(bound.runningServices).first()
        val wrong = mapOf(pair to ComposeFileFetch.Digest("00".repeat(32)))
        fun with(edit: (JsonObject) -> JsonObject) = NearTrustScope.fromDcap(JsonObject(report + ("compose_manager_attestation" to edit(cm))), nonce, nodeQuote, ok, ok, wrong, emptyMap(), host)
        val boundWrong = with { it }; val unboundWrong = with { JsonObject(it - "quote") }
        assertEquals("the mismatch blocks on the bound log", NearTrustScope.Severity.HARD, boundWrong.severity)
        assertEquals(NearTrustScope.RECIPE_UNVERIFIED, boundWrong.hardBreakReason)
        assertEquals("a bound log's mismatch is never the unconfirmed kind", NearTrustScope.Severity.HARD, boundWrong.severity(countUnconfirmedRunning = false))
        assertEquals("the mismatch blocks on the unbound log too (backlog #108)", NearTrustScope.Severity.HARD, unboundWrong.severity)
        assertEquals("unconfirmed, never the signed-log line", TrustScopeText.UnboundRunning.REASON, unboundWrong.hardBreakReason)
        assertEquals("it is the unbound scope's only break", NearTrustScope.Severity.SOFT, unboundWrong.severity(countUnconfirmedRunning = false))
        // no actions: nothing to name
        assertTrue(scope(host) { JsonObject(it - "actions") }.runningSources.isEmpty())
    }

    // MARK: one per permanent-null cause

    /** NearTrustScope.from: the running section and the path are read only from a bound log. */
    @Test fun theUnboundLogCause() {
        val unbound = NearTrustScope(DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_LOG), BootLogReplay.Matches, null, emptyList(), LauncherIndex.NotChecked)
        assertEquals(PathTrace.Untraceable, unbound.pathTrace(host, walking = true))
        val noNodeQuote = unbound.copy(deployLogBinding = DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_NODE_QUOTE))
        assertEquals(PathTrace.Untraceable, noNodeQuote.pathTrace(host, walking = true))
        val unchecked = unbound.copy(deployLogBinding = DeployLogBinding.Unchecked)
        assertEquals("Intel unreachable: (c) reads no file bodies either", PathTrace.Untraceable, unchecked.pathTrace(host, walking = true))
        val mismatch = unbound.copy(deployLogBinding = DeployLogBinding.Mismatch(DeployLogBinding.Check.ACTIONS_HASH))
        assertEquals(PathTrace.Untraceable, mismatch.pathTrace(host, walking = true))
    }

    /** No compose_manager_attestation.actions: no log to bind or walk. */
    @Test fun noActionsInTheReportCause() {
        val s = scope(host) { JsonObject(it - "actions") }
        assertNull(s.chatPath)
        assertTrue("no log: nothing to walk", s.runningServices.isEmpty())
        assertEquals(PathTrace.Untraceable, s.pathTrace(host, walking = true))
    }

    /** The record's gpuNodeHost is what the walk starts from; no host, no walk, even on a bound log. */
    @Test fun noGPUNodeHostCause() {
        val s = scope(null)
        assertEquals("precondition: the live report binds its log", DeployLogBinding.Bound, s.deployLogBinding)
        assertNull("no host to start the walk from", s.chatPath)
        assertEquals(PathTrace.Untraceable, s.pathTrace(null, walking = true))
    }

    /** ModelCandidates.trustScopes: a listed enclave with no report gets an unread scope that (c) never walks. */
    @Test fun aListedEnclaveWithNoReportCause() {
        val enclave = ModelCandidates.Enclave("i-a1", "a1".repeat(32), "app", null, null, ModelCandidates.Result.Clean)
        val scopes = ModelCandidates.trustScopes(ModelCandidates.Listed(listOf(enclave)), RecordDcapVerification(listed = listOf(ok), listedManagers = listOf(null)), host = host)
        assertNull(scopes.single().chatPath)
        assertEquals(PathTrace.Untraceable, scopes.single().pathTrace(host, walking = true))
    }

    /** No GPU-node report or quote: the session has no read trust scope, so it is never traced. */
    @Test fun aRecordWithNoNodeReportNeverTraces() = runTest {
        val s = session(this)
        s.attestation = AttestationRecord.preview.copy(gpuNodeHost = host, gpuNodeReport = null, gpuIntelQuote = null)
        assertNull("precondition: no read scope", s.nearScope)
        assertEquals(PathTrace.Untraceable, s.chatPathTrace)
    }

    // MARK: pending stays pending

    /** A bound log with a host, (c) not back yet: this attempt walks it, so it is pending (0336c7a's behaviour). */
    @Test fun aBoundLogWithAHostIsPendingUntilTheWalkAnswers() {
        val bound = NearTrustScope(DeployLogBinding.Bound, BootLogReplay.Matches, null, emptyList(), LauncherIndex.NotChecked)
        assertEquals(PathTrace.Pending, bound.pathTrace(host, walking = true))
        // (a) still waits on Intel's verdict for the manager quote: this attempt may yet bind and walk it
        val checking = bound.copy(deployLogBinding = DeployLogBinding.NotBound(DeployLogBinding.Reason.CHECKING))
        assertEquals(PathTrace.Pending, checking.pathTrace(host, walking = true))
        assertEquals("Intel never asked or never answering: not pending", PathTrace.Untraceable, checking.pathTrace(host, walking = false))
        val ambiguous = ChatPath.Result.Ambiguous("several server blocks match")
        assertEquals(PathTrace.Traced(ambiguous), bound.copy(chatPath = ambiguous).pathTrace(host, walking = true))
        val path = ChatPath.Result.Path(emptyList())
        assertEquals("a traced path stays traced", PathTrace.Traced(path), bound.copy(chatPath = path).pathTrace(null, walking = false))
    }

    /** The session: a scope its fetches may still trace is pending; otherwise its own trace. */
    @Test fun theSessionsTraceFollowsItsScope() = runTest {
        val s = session(this)
        s.attestation = AttestationRecord.preview.copy(gpuNodeHost = host)
        s.nearScopeOverride = NearTrustScope(DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_LOG), BootLogReplay.Matches, null, emptyList(), LauncherIndex.NotChecked)
        assertEquals("unbound: never walked", PathTrace.Untraceable, s.chatPathTrace)
        val ambiguous = ChatPath.Result.Ambiguous("several server blocks match")
        s.nearScopeOverride = s.nearScopeOverride!!.copy(chatPath = ambiguous)
        assertEquals(PathTrace.Traced(ambiguous), s.chatPathTrace)
    }

    // MARK: audit F2 (android-only)

    private fun recordWithTheLiveReport() = AttestationRecord.preview.copy(gpuNodeHost = host, gpuNodeReport = report, gpuNonce = nonce, gpuIntelQuote = nodeQuote)

    /**
     * Intel's answer in flight, then GitHub's: pending both times. GitHub then fails every fetch: no running body ever lands, the path
     * stays null, and it is untraceable, not pending. Before the fix it read pending for good, so a path-scoped LEAKS page stayed a gap.
     */
    @Test fun aFailedGitHubFetchIsUntraceableNotPending() = runTest {
        val intel = CompletableDeferred<Unit>(); val github = CompletableDeferred<Unit>()
        val asked = java.util.concurrent.atomic.AtomicInteger()
        ProvenanceService.default = ProvenanceService(http = { _, _ -> github.await(); asked.incrementAndGet(); throw IOException("github unreachable") }, io = StandardTestDispatcher(testScheduler))
        val record = recordWithTheLiveReport()
        val s = session(this, ConfidentialSession.Services(skipLiveAttestation = true, verifyDcap = { intel.await(); RecordDcapVerification(manager = ok) }, monotonicMs = { 0L }))
        s.attestation = record
        s.verifyDcap(record)
        advanceUntilIdle()
        assertEquals("(a) waits on Intel: this attempt may still bind and walk the log", PathTrace.Pending, s.chatPathTrace)

        intel.complete(Unit); advanceUntilIdle()
        assertEquals("precondition: (a) bound the log", DeployLogBinding.Bound, s.nearScope?.deployLogBinding)
        assertTrue("precondition: the pass waits on GitHub", s.composeFilesRunning)
        assertEquals("the fetch is in flight: pending", PathTrace.Pending, s.chatPathTrace)

        val before = s.changes.value
        github.complete(Unit); advanceUntilIdle()
        assertTrue("precondition: GitHub was asked and failed (${asked.get()})", asked.get() > 0)
        assertFalse(s.composeFilesRunning)
        assertTrue("precondition: the log names running revisions", s.nearScope!!.runningServices.any { ChatPath.sourceOf(it) != null })
        assertNull("no body landed: nothing was traced", s.nearScope!!.chatPath)
        assertFalse(s.chatPathWalking)
        assertEquals("the fetch failed: never pending again in this attempt", PathTrace.Untraceable, s.chatPathTrace)
        assertTrue("the end of the pending window is a change the UI re-reads on", s.changes.value > before)
    }

    /** The same pass with GitHub answering files that are not the pinned ones: no body is kept, and the path is not left pending either. */
    @Test fun aFetchThatAnswersTheWrongFilesIsNotLeftPending() = runTest {
        ProvenanceService.default = ProvenanceService(http = { _, _ -> ProvenanceResponse(200, emptyMap(), "x".toByteArray()) }, io = StandardTestDispatcher(testScheduler))
        val record = recordWithTheLiveReport()
        val s = session(this, ConfidentialSession.Services(skipLiveAttestation = true, verifyDcap = { RecordDcapVerification(manager = ok) }, monotonicMs = { 0L }))
        s.attestation = record
        s.verifyDcap(record)
        advanceUntilIdle()
        assertFalse(s.composeFilesRunning)
        assertFalse(s.chatPathWalking)
        assertTrue("never pending once the pass has ended (${s.chatPathTrace})", s.chatPathTrace != PathTrace.Pending)
    }

    /** A switch drops the pass: nothing of the old record reads as still walking. */
    @Test fun aSwitchEndsTheWalk() = runTest {
        val github = CompletableDeferred<Unit>()
        ProvenanceService.default = ProvenanceService(http = { _, _ -> github.await(); throw IOException("github unreachable") }, io = StandardTestDispatcher(testScheduler))
        val record = recordWithTheLiveReport()
        val s = session(this, ConfidentialSession.Services(skipLiveAttestation = true, verifyDcap = { RecordDcapVerification(manager = ok) }, monotonicMs = { 0L }))
        s.attestation = record
        s.verifyDcap(record)
        advanceUntilIdle()
        assertTrue("precondition", s.chatPathWalking)
        s.clearDerivedState(resetCounts = true)
        assertFalse(s.chatPathWalking)
        github.complete(Unit); advanceUntilIdle()
        assertFalse(s.chatPathWalking)
    }
}
