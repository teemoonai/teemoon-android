// ports: teemoonTests/ChatPathUntraceableTests.swift (iOS v1.2.1; 1.2.1 audit FIX 2, pm 2026-12-16): the rollup half of each case —
//        orange hero, orange lock, AmbiguousPathCopy. The trace half (which records are untraceable) is confidential ChatPathUntraceableTest.
//
// The audit's scenario: a near.ai node whose recipe page is LEAKS and service-scoped, its log unbound, its boot log present (no hard break),
// showed a green hero and lock with the not-reviewed text; 1.2.0 showed orange and the finding. Rule: only a path this attempt will still
// trace is pending; one this record can't be traced from counts the path-scoped finding, as 1.2.0 did. formal: UntraceableShowsFinding.
//
// Round 3 (iOS, audit of record M1): aRunningRevisionsLeaksPageCountsOnAPathThisRecordCantTrace and aPendingPathAddsNoRunningRevisionsPage,
// against a REAL scope read from the live glm-5.3-flash GPU-node report (confidential's fixtures/nearai-trust) with its quote removed, so the
// running sources are whatever the scope itself names, never handed in. iOS builds its unbound scope by hand; LockScopeKitTest hands the
// sources in, which is how the kit's untraceable-path vectors passed while an unbound log named nothing as running.
//
// Inputs: ChatPathPendingRollupTest's shape, the pack-small-models recipe page (LEAKS, scoped to FLUX). Fixtures are inline, never under conformance/.
package ai.teemoon.app

import ai.teemoon.confidential.AmbiguousPathCopy
import ai.teemoon.confidential.AttestationSummary
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.BootLogReplay
import ai.teemoon.confidential.ChatPath
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.DeployLog
import ai.teemoon.confidential.DeployLogBinding
import ai.teemoon.confidential.EverydayAuditState
import ai.teemoon.confidential.LauncherIndex
import ai.teemoon.confidential.MODEL_COMPOSE_REPO
import ai.teemoon.confidential.ModelCandidates
import ai.teemoon.confidential.NearTrustScope
import ai.teemoon.confidential.PathTrace
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.RunningService
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ChatPathUntraceableRollupTest {
    private val host = "glm-5-3-flash.completions.near.ai"
    private val pack = DeployLog.Source("c0ffee", "prod/pack-small-models.yaml", "a08263aa" + "00".repeat(28))
    private val flux = "model-sg-flux2-klein-4b-tp1"
    private val palettes = Themes.all.flatMap { listOf(it.palette(false), it.palette(true)) }

    private fun page(url: String) = AuditIndex.pagePath(url)!!
    private fun fresh(index: AuditIndex.Index) = AuditIndex(fixedIndex = index, fetch = { AuditIndex.Reply(304, ByteArray(0)) }, nowMs = { 1_000L }).also { runBlocking { it.refresh() } }

    /** The node's recipe page for [source]: [cls], recipe exposure, services [FLUX]. */
    private fun audit(cls: String = "leaks", source: DeployLog.Source = pack): Pair<AuditIndex, String> {
        val base = AuditIndex.Index(schema = 1, images = emptyMap(), manifests = mapOf("$MODEL_COMPOSE_REPO/${source.file}" to listOf(source.fileSha256)), measured = emptyList())
        val recipe = AuditIndex(fixedIndex = base).manifestAuditURL(source.file, source.fileSha256)!!
        return fresh(base.copy(verdictClass = mapOf(page(recipe) to cls),
            exposure = mapOf(page(recipe) to AuditIndex.Exposure("flux logs prompts", scopeKind = "recipe", services = listOf(flux))))) to recipe
    }

    /** The read enclave's rollup over the FLUX-scoped recipe page, as ChatPathPendingRollupTest builds it. */
    private fun rollup(trace: PathTrace, cls: String = "leaks"): ModelNodeAudit {
        val (audit, recipe) = audit(cls)
        return nodeAuditRollup(listOf(recipe), covered = true, trace = trace, runningSources = emptyList(), wholeHost = false, composeManager = null, audit = audit)
    }

    /** Orange plus the finding, never green: the hero, the title lock over a verified chip, and the everyday sentence. */
    private fun expectWarning(r: ModelNodeAudit, why: String) {
        assertEquals("$why: the path-scoped LEAKS page applies", EverydayAuditState.LEAKS, r.state)
        assertEquals("$why: the honest line, never a sibling's sentence", AmbiguousPathCopy.FINDING, r.leaksExposure)
        val hero = heroTone(AttestationSummary.HeaderSeverity.OK, r.state)
        assertEquals("$why: the hero is orange", TrustTone.ADVISORY, hero)
        for (p in palettes) assertEquals("$why: the lock is orange", Palette.warningMark.of(p.dark), TitleLockTint.of(TrustTone.OK, hero, p))
    }

    private fun scope(binding: DeployLogBinding, boot: BootLogReplay = BootLogReplay.Matches, running: List<RunningService> = emptyList()) =
        NearTrustScope(binding, boot, null, running, LauncherIndex.NotChecked)

    // MARK: the audit's scenario

    /** Unbound log, boot present, a LEAKS service-scoped recipe page: the warning hero and lock, not green. */
    @Test fun anUnboundLogWithItsBootLogPresentShowsTheFinding() {
        val s = scope(DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_LOG))
        assertEquals("precondition: nothing blocks, so only the audit row can colour the hero", false, s.severity == NearTrustScope.Severity.HARD)
        // even while the session's other fetches run: an unbound log is never walked
        expectWarning(rollup(s.pathTrace(host, walking = true)), "unbound log")
    }

    // MARK: which pages reach the rollup (round 3, audit of record M1)

    private fun resource(name: String) = Json.parseToJsonElement(File("../confidential/src/test/resources/fixtures/nearai-trust/$name").readText()).jsonObject
    private val report = resource("glm-5-3-flash-gpu04-5f7ebd85-2026-10-30T2241Z.json")
    private val ok = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")

    /** The live report with [edit] applied to its compose_manager_attestation, through (a) and (b); no file is fetched (nothing here touches the network). */
    private fun liveScope(edit: (JsonObject) -> JsonObject = { it }): NearTrustScope =
        NearTrustScope.fromDcap(JsonObject(report + ("compose_manager_attestation" to edit(report.getValue("compose_manager_attestation").jsonObject))),
            resource("expected.json").getValue("request_nonce_sent").jsonPrimitive.content, report.getValue("intel_quote").jsonPrimitive.content, ok, ok, emptyMap(), emptyMap(), host)

    /** A revision the live log names as running, read from the BOUND report: the page the finding is on. */
    private fun aRunningRevision(): DeployLog.Source = liveScope().also { assertEquals("precondition: the live report binds its log", DeployLogBinding.Bound, it.deployLogBinding) }
        .runningSources.first { it.fileSha256.isNotEmpty() }

    /**
     * The read enclave's rollup as modelNodeAudit feeds it: the scope's own running sources, and none of the enclave's own pages is the
     * finding (its recipe card can name another revision, or none).
     */
    private fun rollupFromRunning(scope: NearTrustScope, trace: PathTrace, leaking: DeployLog.Source): ModelNodeAudit =
        nodeAuditRollup(emptyList(), covered = true, trace = trace, runningSources = scope.runningSources, wholeHost = false, composeManager = null, audit = audit(source = leaking).first)

    /**
     * Kit sendgate 0.9.7 untraceable-path vectors: an untraceable path is walked as an ambiguous one, so every running revision's page
     * counts. `rollup` above hands the page in itself and so never asked this; here the unbound scope must still name what runs.
     */
    @Test fun aRunningRevisionsLeaksPageCountsOnAPathThisRecordCantTrace() {
        val leaking = aRunningRevision()
        val s = liveScope { JsonObject(it - "quote") }
        assertTrue("precondition: unbound log (${s.deployLogBinding})", s.deployLogBinding is DeployLogBinding.NotBound)
        assertEquals("precondition: boot log present", BootLogReplay.Matches, s.bootLogReplay)
        assertNotEquals("precondition: nothing blocks", NearTrustScope.Severity.HARD, s.severity)
        val trace = s.pathTrace(host, walking = true)
        assertEquals("precondition: an unbound log is never walked", PathTrace.Untraceable, trace)
        expectWarning(rollupFromRunning(s, trace, leaking), "unbound log, the finding on a running revision")
        val ambiguous = rollupFromRunning(s, PathTrace.Traced(ChatPath.Result.Ambiguous("several server blocks match")), leaking)
        assertEquals("as an ambiguous path reads", EverydayAuditState.LEAKS, ambiguous.state)
        assertEquals(AmbiguousPathCopy.FINDING, ambiguous.leaksExposure)
    }

    /** Pending adds no running revision's page: the walk this attempt still runs decides which apply. */
    @Test fun aPendingPathAddsNoRunningRevisionsPage() {
        val leaking = aRunningRevision()
        val s = liveScope()
        assertTrue("precondition: the bound log names the revision as running", leaking in s.runningSources)
        assertEquals("bound with a host, (c) in flight", PathTrace.Pending, s.pathTrace(host, walking = true))
        val r = rollupFromRunning(s, PathTrace.Pending, leaking)
        assertNotEquals("pending: no finding yet", EverydayAuditState.LEAKS, r.state)
        assertNull(r.leaksExposure)
        assertEquals(TrustTone.OK, heroTone(AttestationSummary.HeaderSeverity.OK, r.state))
    }

    // MARK: one per permanent-null cause

    @Test fun theUnboundLogCause() {
        expectWarning(rollup(scope(DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_LOG)).pathTrace(host, walking = true)), "notBound")
        expectWarning(rollup(scope(DeployLogBinding.Unchecked).pathTrace(host, walking = true)), "unchecked")
    }

    /** No actions: NearTrustScope.from binds nothing and walks nothing (ChatPathUntraceableTest.noActionsInTheReportCause), the same trace. */
    @Test fun noActionsInTheReportCause() = expectWarning(rollup(PathTrace.Untraceable), "no actions")

    @Test fun noGPUNodeHostCause() = expectWarning(rollup(scope(DeployLogBinding.Bound).pathTrace(null, walking = true)), "no gpuNodeHost")

    /** A listed enclave with no report: its measured compose's page is LEAKS and scoped to FLUX, and it counts on a host that can't be traced. */
    @Test fun aListedEnclaveWithNoReportCause() {
        val compose = "a1".repeat(32); val os = "05".repeat(32)
        val enclave = ModelCandidates.Enclave("i-a1", compose, "app", null, null, ModelCandidates.Result.Clean, osImageHash = os)
        val ok = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
        val scope = ModelCandidates.trustScopes(ModelCandidates.Listed(listOf(enclave)), RecordDcapVerification(listed = listOf(ok), listedManagers = listOf(null)), host = host).single()
        assertNull(scope.chatPath)
        val base = AuditIndex.Index(schema = 1, images = emptyMap(), manifests = emptyMap(), measured = listOf(compose), os = listOf(os))
        val bare = AuditIndex(fixedIndex = base)
        val measured = page(bare.measuredAuditURL(compose)!!)
        val audit = fresh(base.copy(verdictClass = mapOf(measured to "leaks", page(bare.osAuditURL(os)!!) to "qualified-pass"),
            exposure = mapOf(measured to AuditIndex.Exposure("the FLUX service logs every prompt.", scopeKind = "recipe", services = listOf("model-flux")))))
        val r = listedAuditState(enclave, scope, host, walking = true, audit = audit)
        assertEquals("the unread listed enclave hides no finding", EverydayAuditState.LEAKS, r.state)
        assertEquals(AmbiguousPathCopy.FINDING, r.leaksExposure)
        assertEquals(TrustTone.ADVISORY, heroTone(AttestationSummary.HeaderSeverity.OK, r.state))
    }

    /** No GPU-node report: the session's trace (ChatPathUntraceableTest.aRecordWithNoNodeReportNeverTraces) is untraceable, and it counts. */
    @Test fun aRecordWithNoNodeReportNeverTraces() = expectWarning(rollup(PathTrace.Untraceable), "no node report")

    /** COMPROMISABLE counts too: the caveat, orange, on a path that can't be traced (kit sendgate 0.9.7 untraceable-path). */
    @Test fun anUntraceablePathCountsACompromisablePageToo() {
        val r = rollup(PathTrace.Untraceable, cls = "compromisable")
        assertEquals(EverydayAuditState.REVIEWED_WITH_CAVEAT, r.state)
        assertEquals(TrustTone.ADVISORY, heroTone(AttestationSummary.HeaderSeverity.OK, r.state))
    }

    // MARK: audit F2 (android-only)

    /** A bound log with a host whose running files GitHub never served: pending while the fetch runs, the finding once it has failed. */
    @Test fun aFailedFetchShowsTheFindingOnceNothingIsInFlight() {
        val running = listOf(RunningService("nginx", pack.file, pack.fileSha256, pack.commit, null, null))
        val s = scope(DeployLogBinding.Bound, running = running)
        assertNull("precondition: no body landed, no path", s.chatPath)
        val inFlight = rollup(s.pathTrace(host, walking = true))
        assertEquals("in flight: a gap, not a finding", EverydayAuditState.INCOMPLETE, inFlight.state)
        assertNull(inFlight.leaksExposure)
        expectWarning(rollup(s.pathTrace(host, walking = false)), "the fetch failed")
    }

    // MARK: pending stays pending

    /** A bound log with a host, (c) not back yet: this attempt walks it, so it is pending (0336c7a's behaviour). */
    @Test fun aBoundLogWithAHostIsPendingUntilTheWalkAnswers() {
        val r = rollup(scope(DeployLogBinding.Bound).pathTrace(host, walking = true))
        assertEquals("pending: a gap, not a finding", EverydayAuditState.INCOMPLETE, r.state)
        assertNull(r.leaksExposure)
        assertEquals(TrustTone.OK, heroTone(AttestationSummary.HeaderSeverity.OK, r.state))
        val ambiguous = ChatPath.Result.Ambiguous("several server blocks match")
        expectWarning(rollup(scope(DeployLogBinding.Bound).copy(chatPath = ambiguous).pathTrace(host, walking = true)), "traced, ambiguous")
    }
}
