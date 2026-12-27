// Round 3 (kit sendgate 0.9.10, the iOS repo, an earlier commit): the session's one value is blockFraming; another listed enclave's unbound mismatch is unconfirmed too.
//  (1.2.2), kit sendgate 0.9.9 `unboundRunningRule` and its seven `unbound/` vectors (the iOS repo, an earlier commit).
// Android's counterpart of iOS teemoonTests/UnboundRunningGateTests.swift (iOS v1.3.0), written from handoff/108-android.md: the Swift file was not read here.
//
// protects: one unbound-log rule on both platforms (the )
//
// The rule (2026-12-16): a running file that doesn't hash to what an UNBOUND action log says ran blocks the send, as iOS does, and the
// reason says the evidence is unconfirmed, not that verification failed. A forged unbound log can at worst cause a refusal, never a send to
// an enclave nobody confirmed. Android 1.2.1 never fetched or hash-checked the running files of a log that wasn't bound, so it could not find
// the mismatch and the send went out; and SendGateRuleTest set its mismatches on a scope it made itself, past NearTrustScope.from(), which is
// why no test saw the missing fetch.
//
// So nothing here makes a scope. Each vector is a report (no compose-manager quote for `binding: notBound`; the live log and quote with Intel
// unreachable for `binding: unchecked`) and a fetcher that answers as the handoff's table says (UnboundRunningEvidence); the session runs its
// own DCAP step, its own compose-file pass and NearTrustScope.from(), and the gate is read.
package ai.teemoon.confidential

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

class UnboundRunningGateTest {
    @Before fun offline() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        // anything asked outside a vector's own fetcher fails here, never on the network
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
    }

    private val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/sendgate.json")!!.reader().readText()).jsonObject
    private val unbound = kit.getValue("vectors").jsonArray.map { it.jsonObject }.filter { it.name.startsWith("unbound/") }
    private val gate = SendGateRuleTest().also { it.offline() }

    private val JsonObject.name: String get() = getValue("name").jsonPrimitive.content
    private val JsonObject.change: Map<String, String> get() = getValue("change").jsonObject.mapValues { it.value.jsonPrimitive.content }

    /** One word per pair, as the kit's `running` values name them. */
    private fun word(c: ComposeFileCheck) = when (c) {
        ComposeFileCheck.Matches -> "verified"; is ComposeFileCheck.Mismatch -> "mismatch"; ComposeFileCheck.Unpublished -> "unpublished"
        ComposeFileCheck.Inconclusive -> "inconclusive"; ComposeFileCheck.NotFetched -> "notFetched"; ComposeFileCheck.Checking -> "checking"
    }

    /** The vector's session and the evidence it was built from: the report and the fetcher, through the session's own pass. */
    private fun built(v: JsonObject): Pair<ConfidentialSession, UnboundRunningEvidence> {
        val s = gate.sessionWith(v.change)
        val e = gate.lastEvidence ?: throw AssertionError("${v.name}: its scope was not built from a report and a fetcher")
        assertEquals("${v.name}: no scope is set by the test", null, s.nearScopeOverride)
        return s to e
    }

    /** Every `unbound/` vector, through the report, the fetcher and NearTrustScope.from(): its policy, its alert and the reason line it pins. */
    @Test fun everyUnboundVectorGivesItsGateThroughTheScopeBuilder() {
        assertEquals("kit 0.9.9's unbound/ vectors", 7, unbound.size)
        val wrong = mutableListOf<String>()
        for (v in unbound) {
            val (s, _) = built(v)
            // the report really gives the binding the vector names
            val binding = s.nearScope!!.deployLogBinding
            val named = if (v.change["binding"] == "unchecked") binding == DeployLogBinding.Unchecked else binding is DeployLogBinding.NotBound
            if (!named) wrong += "${v.name}: the report's binding is $binding"
            assertEquals("${v.name}: the boot log replays, so nothing else can block", BootLogReplay.Matches, s.nearScope!!.bootLogReplay)
            val got = "${gate.policyName(s.sendPolicy)}/${gate.alert(s)}"
            val want = "${v.getValue("policy").jsonPrimitive.content}/${v.getValue("alert").jsonPrimitive.content}"
            if (got != want) wrong += "${v.name}: $got, kit $want"
            v["reasonLine"]?.jsonPrimitive?.content?.let { if (it != s.e2eeDegradedReason) wrong += "${v.name} reason: ${s.e2eeDegradedReason}, kit $it" }
        }
        assertTrue("${wrong.size} red:\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }

    /**
     * The comparison runs whatever the log's binding is: the files the unbound log names are asked for (only near.ai's compose-files repo), and
     * the scope carries each one's outcome, the one the vector's `running` names. The pair cap is the bound log's: an eleventh file's pair is not compared.
     * What needs the bind stays behind it: no running row is shown, no chat path is walked, no body is read for one.
     */
    @Test fun anUnboundLogsRunningFilesAreFetchedAndCompared() {
        val wrong = mutableListOf<String>()
        for (v in unbound) {
            val (s, e) = built(v)
            val scope = s.nearScope!!
            val checks = scope.composeFiles.map { word(it.check) }
            val want = when (val running = e.running) {
                null -> emptyList()
                "notFetched" -> List(ComposeFiles.CAP) { "unpublished" } + "notFetched"
                else -> listOf(running)
            }
            if (v.change["binding"] == "unchecked") {
                // the live log: every pair up to the cap was fetched and none hashes to its pin
                if (checks.count { it == "mismatch" } != minOf(checks.size, ComposeFiles.CAP) || checks.isEmpty()) wrong += "${v.name}: compared $checks"
            } else if (checks.sorted() != want.sorted()) wrong += "${v.name}: compared $checks, the fetcher's answers give $want"
            if (e.running != null && e.asked.isEmpty()) wrong += "${v.name}: no file was asked for"
            // Audit round 3, L7 item 4 ("an eleventh file is not fetched" was said and not asserted). What holds: the cap is the PAIRS'. Every
            // whole file is asked for once, for its service names (ComposeFiles' rule A: the walk reads them), so the eleventh is asked for
            // too; it is its PAIR that is not compared — its row reads notFetched above, and it neither ends nor creates a block.
            if (e.running == "notFetched" && e.asked.size != ComposeFiles.CAP + 1) wrong += "${v.name}: ${e.asked.size} files were asked for, the log names ${ComposeFiles.CAP + 1}"
            if (e.running == null && e.asked.isNotEmpty()) wrong += "${v.name}: an empty log asked for ${e.asked}"
            if (!e.asked.all { it.startsWith("https://raw.githubusercontent.com/$MODEL_COMPOSE_REPO/") }) wrong += "${v.name}: asked outside near.ai's compose-files repo: ${e.asked}"
            if (e.asked.toSet().size != e.asked.size) wrong += "${v.name}: a file was asked for twice: ${e.asked}"
            // bound-only, as before: the sheet's rows, the chat path and its bodies
            if (scope.runningServices.isNotEmpty() || scope.chatPath != null || scope.runningImages != null) wrong += "${v.name}: an unbound log's rows or path were read as proven"
            if (s.composeBodies.isNotEmpty()) wrong += "${v.name}: a chat-path body was read for an unbound log"
            if (s.composeFilesRunning || s.chatPathWalking) wrong += "${v.name}: the pass is still running"
        }
        assertTrue("${wrong.size} red:\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }

    private fun named(name: String) = unbound.first { it.name == name }

    /**
     * Kit `ask: unconfirmed`: exactly the two mismatch vectors block on unconfirmed evidence alone, which is what the ask reads
     * (ConfidentialSession.blockFraming, E2EEAsk.make's framing; the ask's words are app SendGateChoicesKitTest).
     * The block itself is the ordinary one: hard, no way to send anyway.
     */
    @Test fun theMismatchVectorsBlockOnUnconfirmedEvidenceAlone() {
        for (v in unbound) {
            val (s, _) = built(v)
            val wants = v["ask"]?.jsonPrimitive?.content == "unconfirmed"
            assertEquals("${v.name}: unconfirmed evidence", wants, s.blockFraming == BlockFraming.UNCONFIRMED)
            if (wants) {
                assertTrue("${v.name}: a hard block", s.degradeIsHardFailure)
                assertEquals(v.name, TrustSendPolicy.BLOCK, s.sendPolicy)
                assertEquals(v.name, TrustSendPolicy.BLOCK, s.sendPolicyAfterConfirmations)
                assertEquals(v.name, TrustScopeText.UnboundRunning.REASON, s.e2eeDegradedReason)
                assertTrue("${v.name}: the send would not go out sealed-but-unconfirmed", !s.softButSealed)
            }
        }
    }

    /**
     * `ask: unconfirmed` holds only while the unbound running mismatch is the block's only evidence: any other evidence beside it keeps its own
     * blocked ask (kit unboundRunningRule). An outage beside it is not evidence, so the ask stays the unconfirmed one.
     */
    @Test fun otherEvidenceBesideTheUnboundMismatchKeepsItsOwnBlockedAsk() {
        val mismatch = named("unbound/running-mismatch").change
        for (other in listOf("nras" to "failed", "tls" to "failed", "dcap" to "failed", "gwTls" to "mismatch", "modelMrConfig" to "mismatch")) {
            val s = gate.sessionWith(mismatch + other)
            assertTrue("precondition, $other: the unbound mismatch is there", s.nearScope!!.runningMismatch && s.nearScope!!.deployLogBinding is DeployLogBinding.NotBound)
            assertEquals("$other", TrustSendPolicy.BLOCK, s.sendPolicy)
            assertEquals("$other: evidence, so the verification-failed ask", BlockFraming.FAILED, s.blockFraming)
            // round 3 (kit 0.9.10 beside/ rows): failed names the other evidence's own line, never the unconfirmed one
            assertTrue("$other: the reason is the other evidence's line: ${s.e2eeDegradedReason}", s.e2eeDegradedReason != null && s.e2eeDegradedReason != TrustScopeText.UnboundRunning.REASON)
        }
        for (outage in listOf("nras" to "inconclusive", "tls" to "inconclusive", "image" to "unpublished")) {
            val s = gate.sessionWith(mismatch + outage)
            assertEquals("$outage", TrustSendPolicy.BLOCK, s.sendPolicy)
            assertEquals("$outage: an outage is not evidence", BlockFraming.UNCONFIRMED, s.blockFraming)
            // round 3: an unconfirmed block carries only its own reason line
            assertEquals("$outage", TrustScopeText.UnboundRunning.REASON, s.e2eeDegradedReason)
        }
    }

    /** Against a BOUND log the same mismatch keeps the signed-log line and the verification-failed ask (kit evidence/compose-file-hash). */
    @Test fun aBoundLogsMismatchIsNeverUnconfirmed() {
        val s = gate.sessionWith(mapOf("running" to "mismatch"))
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertEquals(NearTrustScope.RECIPE_UNVERIFIED, s.e2eeDegradedReason)
        assertEquals(BlockFraming.FAILED, s.blockFraming)
    }

    /**
     * A LISTED enclave's unbound mismatch is unconfirmed evidence, on the read enclave's own listed copy and on ANOTHER listed enclave alike
     * (kit 0.9.10 listed/read-copy-unbound-mismatch, listed/other-unbound-mismatch; Android audit L4). Rewritten for round 3: it was
     * aListedCopysUnboundMismatchIsUnconfirmedOnlyOnTheReadEnclavesOwnCopy, which pinned 0.9.9's reading — another enclave's kept "an enclave
     * near.ai lists for this model failed verification." and the verification-failed ask, though no hardware confirms that enclave's log either.
     */
    @Test fun aListedEnclavesUnboundMismatchIsUnconfirmedWhicheverEnclaveItIs() {
        for (onRead in listOf(true, false)) {
            val s = gate.listedUnboundRunningMismatch(onReadInstance = onRead)
            val scopes = s.listedNearScopes!!
            assertEquals("precondition: the first listed log is bound and clean", NearTrustScope.Severity.NONE, scopes[0].severity)
            assertTrue("precondition: the second listed log is not bound (${scopes[1].deployLogBinding})", scopes[1].deployLogBinding is DeployLogBinding.NotBound)
            assertTrue("precondition: its running file was compared and mismatches", scopes[1].runningMismatch)
            assertEquals("read copy $onRead: nothing is sent", TrustSendPolicy.BLOCK, s.sendPolicy)
            assertTrue("read copy $onRead: a hard block", s.degradeIsHardFailure)
            assertEquals("read copy $onRead", BlockFraming.UNCONFIRMED, s.blockFraming)
            assertEquals("read copy $onRead", TrustScopeText.UnboundRunning.REASON, s.e2eeDegradedReason)
        }
    }

    /**
     * Not in the kit (handoff "Checks on your side"): the model recipe's pin is the action log's too, so a recipe hash mismatch under an unbound
     * log shares the unconfirmed line and ask (it blocked before 1.2.2 as well, under the verification-failed ask). Under a bound log it is the
     * signed-log line and the verification-failed ask, as before.
     */
    @Test fun aModelRecipeMismatchUnderAnUnboundLogSharesTheUnconfirmedLineAndAsk() {
        val unboundLog = gate.sessionWith(named("unbound/log-alone").change + ("recipe" to "mismatch"))
        assertTrue("precondition: not bound", unboundLog.nearScope!!.deployLogBinding is DeployLogBinding.NotBound)
        assertEquals(TrustSendPolicy.BLOCK, unboundLog.sendPolicy)
        assertEquals(TrustScopeText.UnboundRunning.REASON, unboundLog.e2eeDegradedReason)
        assertTrue(unboundLog.degradeIsHardFailure); assertEquals(BlockFraming.UNCONFIRMED, unboundLog.blockFraming)
        val boundLog = gate.sessionWith(mapOf("recipe" to "mismatch"))
        assertEquals(TrustSendPolicy.BLOCK, boundLog.sendPolicy)
        assertEquals(NearTrustScope.RECIPE_UNVERIFIED, boundLog.e2eeDegradedReason)
        assertEquals(BlockFraming.FAILED, boundLog.blockFraming)
    }

    /**
     * protects: one unbound-log rule on both platforms (the ), round 3 F1 (kit unboundCasesRule `known` + `after`: "Only
     * verified ends the block; nothing else ever does"): what ends a mismatch already found, and what never does. The kit's refresh rows run
     * the session; this is the rule itself (ConfidentialSession.stillKnown), cell by cell, with the cases a row can't reach: logs that name
     * nothing, a file past the pair cap, a list that didn't load.
     */
    @Test fun aKnownMismatchIsEndedOnlyByAFreshComparisonThatMatches() {
        fun pair(commit: String, check: ComposeFileCheck) = ComposeFilePair(commit, "f", "s", null, listOf("proxy"), check)
        fun scope(vararg pairs: ComposeFilePair) = NearTrustScope(DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_LOG), BootLogReplay.Matches, null, emptyList(),
            LauncherIndex.NotChecked, composeFiles = pairs.toList())
        val bad = ComposeFileCheck.Mismatch("0".repeat(64))
        val a = KnownFile("a", "f", "s")
        val known = ConfidentialSession.stillKnown(emptySet(), listOf(scope(pair("a", bad))), everyLogSeen = true)
        assertEquals("a mismatch a scope shows is known", setOf(a), known)
        val never = mapOf(
            "no scope at all" to emptyList(),
            "the logs name nothing" to listOf(scope()),
            "the comparison is still out" to listOf(scope(pair("b", ComposeFileCheck.Checking))),
            "the fetch failed" to listOf(scope(pair("b", ComposeFileCheck.Inconclusive))),
            "the file is not published" to listOf(scope(pair("b", ComposeFileCheck.Unpublished))),
            "the file is past the pair cap" to listOf(scope(pair("b", ComposeFileCheck.NotFetched))),
            "one file matched and another wasn't read" to listOf(scope(pair("b", ComposeFileCheck.Matches)), scope(pair("c", ComposeFileCheck.Inconclusive))),
            "the same file, not read this time" to listOf(scope(pair("a", ComposeFileCheck.Inconclusive))),
            "the same file matches in one log and not in another" to listOf(scope(pair("a", ComposeFileCheck.Matches)), scope(pair("a", ComposeFileCheck.Checking))),
        )
        for ((what, scopes) in never) assertEquals(what, known, ConfidentialSession.stillKnown(known, scopes, everyLogSeen = true))
        assertEquals("every log seen matched, but the list didn't load", known, ConfidentialSession.stillKnown(known, listOf(scope(pair("b", ComposeFileCheck.Matches))), everyLogSeen = false))
        // what ends it: the file hashes to its pin now; or no log names it and everything they name was read and matched
        assertEquals(emptySet<KnownFile>(), ConfidentialSession.stillKnown(known, listOf(scope(pair("a", ComposeFileCheck.Matches), pair("c", ComposeFileCheck.Inconclusive))), everyLogSeen = true))
        assertEquals(emptySet<KnownFile>(), ConfidentialSession.stillKnown(known, listOf(scope(pair("b", ComposeFileCheck.Matches))), everyLogSeen = true))
        // another file found beside it: both are known
        assertEquals(setOf(a, KnownFile("b", "f", "s")), ConfidentialSession.stillKnown(known, listOf(scope(pair("b", bad))), everyLogSeen = true))
    }
}
