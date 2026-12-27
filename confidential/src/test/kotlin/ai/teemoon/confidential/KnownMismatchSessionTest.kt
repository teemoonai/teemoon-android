//  round 4 (kit sendgate 0.9.11; Android audit round 3: M1, L2, L3, L4, L7). Android's counterpart of iOS's round 4 tests, written from
// handoff/108/108-android.md: the Swift was not read here. android-only where it says so (the publish window and the adopt-time settle: iOS has neither).
package ai.teemoon.confidential

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * protects: one unbound-log rule on both platforms (the ), round 4. The kit's rows are SendGateRuleTest's; these are the
 * cells and the windows a row can't reach: what a relaunch finds before any record, what a switch leaves in the store, the two ways a
 * known mismatch ends and the binding each needs, a mismatch fetched but not yet published, and a refresh settled before Intel answers.
 * Every session goes through adopt(), the refresh itself; the fetcher is UnboundRunningEvidence's and no request leaves the JVM.
 */
class KnownMismatchSessionTest {
    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
    private val record = AttestationRecord.preview
    private val provider = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
    private val before = ProvenanceService.default

    @Before fun tier() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf(provider.model to NearAIModelCatalog.Confidentiality.TEE_OWN))
    }
    @After fun putBack() { ProvenanceService.default = before }

    /** A session driven through adopt(); [store] is what outlives it. */
    private inner class Stage(val store: KnownMismatchStore = InMemoryKnownMismatchStore(), clock: (() -> Long)? = null, val active: () -> Provider? = { provider }) {
        val seam = UnboundRunningEvidence.Seam()
        var layer: (suspend () -> ModelLayerFetch)? = null
        val session = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { active() },
            services = ConfidentialSession.Services(skipLiveAttestation = true, now = { record.fetchedAt }, verifyDcap = seam.verifyDcap,
                fetchModelLayerManifest = { _, _, _ -> layer?.invoke() ?: ModelLayerFetch.FetchFailed },
                verifyManifests = { ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList()) },
                knownMismatches = store, monotonicMs = clock ?: { System.nanoTime() / 1_000_000 }),
            sealedModels = SealedModels(InMemorySealedModelStore()))
        private var adopted = 0
        fun adopt(e: UnboundRunningEvidence) {
            ProvenanceService.default = e.service
            seam.answer = RecordDcapVerification(gateway = upToDate, model = upToDate, gpu = upToDate, manager = e.manager)
            session.adopt(e.on(record.copy(fetchedAt = record.fetchedAt.plusSeconds(adopted.toLong())).let { if (layer == null) it.copy(modelComposeCommit = null) else it }), provider)
            adopted += 1
            session.lastRequestUsedE2EE = true; session.gpuAttestation = NrasVerification.Verified; session.tlsAttestation = TlsAttestation.Verified
        }
    }

    private fun notBound(running: String, firstFile: Int = 0, hold: CompletableDeferred<Unit>? = null, count: Int? = null, holdFrom: Int = 0) =
        UnboundRunningEvidence.build(mapOf("binding" to "notBound", "running" to running), firstFile = firstFile, hold = hold, count = count, holdFrom = holdFrom)
    private fun bound(hold: CompletableDeferred<Unit>? = null) = UnboundRunningEvidence.build(mapOf("binding" to "bound", "running" to "mismatch"), hold = hold)
    private val contextKey = "${provider.id}|${provider.model}"

    /**
     * Android audit round 3, M1: the known mismatch lived in memory only, so a process death ended the block. After a restart the first
     * gate read already blocks — with no record yet, and with near.ai unreachable — and never asks "send anyway". A provider or model
     * switch leaves it in the store (kit sendgate 0.9.13, round 5 M1), so the next launch still knows it. Rewritten for 0.9.13: it ended
     * with "a switch drops it from the store too, so the next launch knows nothing" (…AndASwitchDropsItFromTheStore).
     */
    @Test fun aKnownMismatchBlocksAfterARestartBeforeAnyRecordAndASwitchLeavesItInTheStore() {
        val first = Stage()
        first.adopt(notBound("mismatch"))
        assertEquals(TrustSendPolicy.BLOCK, first.session.sendPolicy)
        assertEquals("the finding is in the store, with the binding of the log that found it", listOf(false), first.store.load(contextKey).files.map { it.bound })

        // the app is opened again: a new session, no record, the fetch not back
        val relaunched = Stage(first.store).session
        assertNull("precondition: no record", relaunched.attestation)
        assertEquals("the first gate read", TrustSendPolicy.BLOCK, relaunched.sendPolicy)
        assertEquals(TrustSendPolicy.BLOCK, relaunched.sendPolicyAfterConfirmations)
        assertEquals("never 'verifying', whose timeout offers send anyway", AttestationState.DEGRADED, relaunched.attestationState)
        assertEquals(BlockFraming.UNCONFIRMED, relaunched.blockFraming)
        assertEquals(TrustScopeText.UnboundRunning.REASON, relaunched.e2eeDegradedReason)
        // near.ai unreachable on relaunch: still the block, never the soft "couldn't reach" ask
        relaunched.attestationFetchFailed = true
        assertEquals(TrustSendPolicy.BLOCK, relaunched.sendPolicy)
        assertTrue(relaunched.degradeIsHardFailure)
        assertEquals(TrustScopeText.UnboundRunning.REASON, relaunched.e2eeDegradedReason)

        // a bound log's finding is a failed block after the restart too, with the signed-log line
        val signed = Stage(); signed.adopt(bound())
        assertTrue("precondition: found under a bound log", signed.store.load(contextKey).files.let { it.isNotEmpty() && it.all { f -> f.bound } })
        val signedAgain = Stage(signed.store).session
        assertEquals(TrustSendPolicy.BLOCK, signedAgain.sendPolicy)
        assertEquals(BlockFraming.FAILED, signedAgain.blockFraming)
        assertEquals(NearTrustScope.RECIPE_UNVERIFIED, signedAgain.e2eeDegradedReason)

        // another provider or model knows nothing of it
        val other = provider.copy(model = "z-ai/another-model")
        NearAIModelCatalog.recordTiers(mapOf(other.model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        assertFalse(Stage(first.store, active = { other }).session.knownMismatchStands)

        // the switch: what was known stays in the store, so the next launch still knows it
        val stored = first.store.load(contextKey)
        first.session.clearDerivedState(resetCounts = true)
        assertEquals("the switch deleted nothing", stored, first.store.load(contextKey))
        val afterSwitch = Stage(first.store).session
        assertTrue(afterSwitch.knownMismatchStands)
        assertEquals(TrustSendPolicy.BLOCK, afterSwitch.sendPolicy)
    }

    /**
     * The first refresh after launch is not a switch: refreshAttestation's context goes from none to this provider and model, and what
     * the store holds for it must stand. A real switch (another model) takes the context that is left out of memory and leaves it stored,
     * and switching back restores it (kit sendgate 0.9.13 `switch/away-and-back-restores`, round 5 M1). Rewritten for 0.9.13: it was
     * …AndARealSwitchDropsIt, which pinned the earlier call that a switch away and back ends the block.
     */
    @Test fun theFirstRefreshAfterLaunchKeepsWhatTheStoreHoldsAndASwitchAwayAndBackRestoresIt() {
        val store = InMemoryKnownMismatchStore()
        val file = KnownFile("a".repeat(40), "prod/a.yaml", "1".repeat(64), bound = false)
        store.save(contextKey, KnownMismatches(setOf(file), KnownRecipe(bound = false)))
        var active = provider
        val other = provider.copy(model = "z-ai/another-model")
        NearAIModelCatalog.recordTiers(mapOf(other.model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        // the live fetch answers nothing here: only the context bookkeeping of refreshAttestation runs
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { active },
            services = ConfidentialSession.Services(directBase = { CompletableDeferred<String?>().await() }, fetchRecord = null, knownMismatches = store),
            sealedModels = SealedModels(InMemorySealedModelStore()))
        s.refreshAttestation()
        assertTrue("launch: the stored mismatch stands", s.knownMismatchStands)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertTrue("the recipe's too", s.modelComposeIntegrityFailed && s.recipeMismatchCarried)
        assertEquals(KnownMismatches(setOf(file), KnownRecipe(bound = false)), store.load(contextKey))
        s.refreshAttestation(keepExisting = true)
        assertTrue("a re-verify of the same context keeps it", s.knownMismatchStands)
        // the model is switched: the other model knows nothing, and the context left stays stored
        active = other
        s.refreshAttestation()
        assertFalse(s.knownMismatchStands)
        assertFalse(s.modelComposeIntegrityFailed)
        assertEquals(KnownMismatches(setOf(file), KnownRecipe(bound = false)), store.load(contextKey))
        assertTrue(store.load("${other.id}|${other.model}").isEmpty)
        // and switching back restores the block, the recipe's too
        active = provider
        s.refreshAttestation()
        assertTrue(s.knownMismatchStands)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertTrue(s.modelComposeIntegrityFailed && s.recipeMismatchCarried)
    }

    /**
     * Kit 0.9.11 "Ending needs evidence as strong as the finding", cell by cell (KnownMismatches.stillKnown): a bound log's finding is
     * ended only by bound logs, rows past the cap neither end nor create a block, and a list that failed is not every log seen.
     */
    @Test fun endingAKnownMismatchNeedsEvidenceAsStrongAsTheFinding() {
        fun pair(commit: String, check: ComposeFileCheck, sha: String = "s") = ComposeFilePair(commit, "f", sha, null, listOf("proxy"), check)
        fun scope(isBound: Boolean, vararg pairs: ComposeFilePair) = NearTrustScope(if (isBound) DeployLogBinding.Bound else DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_LOG),
            BootLogReplay.Matches, null, emptyList(), LauncherIndex.NotChecked, composeFiles = pairs.toList())
        val bad = ComposeFileCheck.Mismatch("0".repeat(64)); val ok = ComposeFileCheck.Matches
        fun settle(known: Set<KnownFile>, vararg scopes: NearTrustScope, everyLogSeen: Boolean = true) = KnownMismatches.stillKnown(known, scopes.toList(), everyLogSeen)
        val none = emptySet<KnownFile>()

        // the finding carries the binding of the log that found it; found under both, it is bound
        val weak = settle(none, scope(false, pair("a", bad))); val strong = settle(none, scope(true, pair("a", bad)))
        assertEquals(setOf(KnownFile("a", "f", "s", bound = false)), weak)
        assertEquals(setOf(KnownFile("a", "f", "s", bound = true)), strong)
        assertEquals(strong, settle(none, scope(false, pair("a", bad)), scope(true, pair("a", bad))))
        assertEquals("a weaker log showing it again never makes it weaker", strong, settle(strong, scope(false, pair("a", bad))))
        assertEquals("a bound log showing it makes it bound", strong, settle(weak, scope(true, pair("a", bad))))

        // (b) no log names it: an unbound finding ends under any logs that were all read and matched; a bound one only under bound logs
        assertEquals(none, settle(weak, scope(false, pair("b", ok))))
        assertEquals(none, settle(weak, scope(true, pair("b", ok))))
        assertEquals("refresh/weaker-log-does-not-end", strong, settle(strong, scope(false, pair("b", ok))))
        assertEquals("one of the logs is not bound", strong, settle(strong, scope(true, pair("b", ok)), scope(false, pair("c", ok))))
        assertEquals("a record with no quote and no rows beside a bound log", strong, settle(strong, scope(true, pair("b", ok)), scope(false)))
        assertEquals(none, settle(strong, scope(true, pair("b", ok))))
        assertEquals(none, settle(strong, scope(true, pair("b", ok)), scope(true, pair("c", ok))))

        // rows past the 10-source cap neither end a block nor create one
        val pastCap = ComposeFileCheck.NotFetched
        assertEquals("refresh/not-named-past-cap-ends", none, settle(weak, scope(false, pair("b", ok), pair("c", pastCap))))
        assertEquals("only rows past the cap: nothing was read, nothing ends", weak, settle(weak, scope(false, pair("c", pastCap))))
        assertEquals("refresh/named-past-cap-stays", weak, settle(weak, scope(false, pair("b", ok), pair("a", pastCap))))
        assertEquals("a row past the cap creates nothing", none, settle(none, scope(false, pair("a", pastCap))))

        // item 0: a list that failed or is absent is not every log seen, so not being named ends nothing; that same file matching still does
        assertEquals("refresh/list-failed-does-not-end", weak, settle(weak, scope(true, pair("b", ok)), everyLogSeen = false))
        assertEquals(none, settle(weak, scope(true, pair("a", ok)), everyLogSeen = false))

        // (a) that same file, fetched now, matches. For a bound finding: the same pin met, or a bound log naming it; never an unbound log's other pin
        assertEquals(none, settle(weak, scope(false, pair("a", ok, sha = "another-pin"))))
        assertEquals(none, settle(strong, scope(false, pair("a", ok))))
        assertEquals(none, settle(strong, scope(true, pair("a", ok, sha = "another-pin"))))
        assertEquals("an unbound log pins another hash for the same file", strong, settle(strong, scope(false, pair("a", ok, sha = "another-pin"))))
    }

    /**
     * Android audit round 3, L2 (android-only: iOS notes a landed mismatch in the same turn that writes the rows). The pass publishes what
     * it fetched at most every 250 ms. A mismatching digest fetched inside that window was lost when a refresh adopted a record whose log
     * names another file: the fetcher had found it, the session never knew, and the send went out.
     */
    @Test fun aMismatchFetchedButNotYetPublishedIsKnownWhenARefreshLandsFirst() {
        val never = CompletableDeferred<Unit>()
        // the clock stands still: nothing is published between two files of one stage
        val stage = Stage(clock = { 0L })
        // two files: the first answers (other bytes than its pin), the second never does, so the stage's publish never comes
        val e = notBound("mismatch", count = 2, hold = never, holdFrom = 1)
        stage.adopt(e)
        val s = stage.session
        assertEquals("precondition: one file fetched, the other still out: ${e.asked}", 2, e.asked.size)
        assertTrue("precondition: the fetched digest is not published", s.composeFileFetches.isEmpty() && !s.nearScope!!.runningMismatch)
        assertEquals("the mismatch is known from the moment it is fetched", TrustSendPolicy.BLOCK, s.sendPolicy)
        // the refresh: a record whose log names another file, its own comparison still out
        stage.adopt(notBound("verified", firstFile = 5, hold = never))
        assertEquals("the refresh did not forget it", TrustSendPolicy.BLOCK, s.sendPolicy)
        assertEquals(BlockFraming.UNCONFIRMED, s.blockFraming)
        assertEquals(1, stage.store.load(contextKey).files.size)
    }

    /**
     * Kit 0.9.11 "rows past the cap neither end nor create a block", through the session's own pass: the oldest of eleven files doesn't
     * hash to its pin. Its whole file is fetched (every whole file is, for its service names), but its pair is past the 10-source cap and
     * is not compared, so nothing blocks and nothing is known — the fetch-time note (audit L2) notes only what the scope would show.
     */
    @Test fun aMismatchingFilePastTheCapCreatesNoBlock() {
        val stage = Stage()
        val e = UnboundRunningEvidence.build(mapOf("binding" to "notBound", "running" to "verified"), count = ComposeFiles.CAP + 1, otherBytesFor = setOf(0))
        stage.adopt(e)
        val rows = stage.session.nearScope!!.composeFiles
        assertEquals("precondition: ten rows match and the oldest is past the cap", ComposeFiles.CAP to 1,
            rows.count { it.check == ComposeFileCheck.Matches } to rows.count { it.check == ComposeFileCheck.NotFetched })
        assertEquals("precondition: its file was fetched all the same", ComposeFiles.CAP + 1, e.asked.size)
        assertEquals(TrustSendPolicy.ALLOW, stage.session.sendPolicy)
        assertTrue("nothing is known", stage.store.load(contextKey).isEmpty)
        // the same file within the cap is a block: the control
        val within = Stage()
        within.adopt(UnboundRunningEvidence.build(mapOf("binding" to "notBound", "running" to "verified"), count = ComposeFiles.CAP, otherBytesFor = setOf(0)))
        assertEquals(TrustSendPolicy.BLOCK, within.session.sendPolicy)
    }

    /**
     * Android audit round 3, L4 (android-only: on iOS the known set changes only in the comparison task, which awaits the read scope).
     * adopt put the new record in place and only then settled what was known, with the OLD record's verdict from Intel still in hand. A
     * refreshed log naming only files whose digests were already held and matching ended the block before Intel had answered for it; until
     * that answer the state read "verifying", whose timeout offers "send anyway", where the kit's in-flight rows want a block.
     */
    @Test fun aRefreshNeverEndsAKnownMismatchBeforeIntelAnswersForTheNewRecord() {
        val stage = Stage(); val s = stage.session
        // file 1 is read and matches: its digest is held from here on (a file at a commit never changes)
        stage.adopt(notBound("verified", firstFile = 1))
        assertEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
        // file 0 doesn't hash to its pin
        stage.adopt(notBound("mismatch", firstFile = 0))
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        // the refresh names file 1 again, and Intel has not answered for this record
        stage.seam.hold = CompletableDeferred()
        stage.adopt(notBound("verified", firstFile = 1))
        assertTrue("precondition: Intel's answer is out", s.dcapPending)
        assertEquals("still blocked while Intel is out", TrustSendPolicy.BLOCK, s.sendPolicy)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicyAfterConfirmations)
        assertEquals(BlockFraming.CHECKING, s.blockFraming)
        assertFalse("the store still holds it", stage.store.load(contextKey).isEmpty)
        // Intel answers: the log no longer names file 0 and everything it names was read and matched
        stage.seam.hold!!.complete(Unit)
        assertEquals(TrustSendPolicy.ALLOW, s.sendPolicy)
        assertTrue(stage.store.load(contextKey).isEmpty)
    }

    /**
     * The recipe's known mismatch (kit 0.9.11): it is stored with the running files, a file too large to read never ends it, and it is its
     * own row on the trust sheet until this record's comparison finds it again or ends it. Audit L3 for the recipe: found under a bound log,
     * a match under a log no hardware confirms does not end it.
     */
    @Test fun aKnownRecipeMismatchIsStoredHasItsOwnRowAndEndsOnlyOnAsStrongAMatch() {
        val mismatch: suspend () -> ModelLayerFetch = { ModelLayerFetch.HashMismatch("a".repeat(64), "b".repeat(64)) }
        val verified: suspend () -> ModelLayerFetch = { ModelLayerFetch.Verified("services:\n  proxy:\n    image: nearaidev/vllm-proxy\n") }
        // found under a log no hardware confirms
        val stage = Stage(); val s = stage.session
        stage.layer = mismatch
        stage.adopt(UnboundRunningEvidence.build(mapOf("binding" to "notBound")))
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertEquals(KnownRecipe(bound = false), stage.store.load(contextKey).recipe)
        assertFalse("this record's own comparison found it: the ordinary mismatch row", s.recipeMismatchCarried)
        assertEquals(RecipeRow(BlockFraming.UNCONFIRMED, knownMismatch = false), s.recipeRow)
        // too large to read on the refresh: the block stands, as its own row
        stage.layer = { ModelLayerFetch.TooLarge }
        stage.adopt(UnboundRunningEvidence.build(mapOf("binding" to "notBound")))
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertEquals("the verdict that stands", ModelLayerVerification.HASH_MISMATCH, s.modelLayerVerification)
        assertTrue(s.recipeMismatchCarried)
        assertEquals(TrustScopeText.UnboundRunning.RECIPE_KNOWN_MISMATCH, s.recipeRow.mismatchText)
        // after a restart too
        val again = Stage(stage.store)
        assertTrue(again.session.modelComposeIntegrityFailed && again.session.recipeMismatchCarried)
        assertEquals(TrustSendPolicy.BLOCK, again.session.sendPolicy)
        // a fresh comparison that matches ends it, in memory and in the store
        again.layer = verified
        again.adopt(UnboundRunningEvidence.build(mapOf("binding" to "notBound")))
        assertEquals(TrustSendPolicy.ALLOW, again.session.sendPolicy)
        assertNull(again.store.load(contextKey).recipe)

        // with nothing known, a recipe too large to read is its own verdict and allows (kit recipe/too-large)
        val large = Stage(); large.layer = { ModelLayerFetch.TooLarge }
        large.adopt(UnboundRunningEvidence.build(mapOf("binding" to "notBound", "running" to "verified")))
        assertEquals(ModelLayerVerification.TOO_LARGE, large.session.modelLayerVerification)
        assertFalse(large.session.modelComposeIntegrityFailed)
        assertTrue(large.store.load(contextKey).isEmpty)

        // found under the bound live log (its files held: only the recipe is compared here)
        val never = CompletableDeferred<Unit>()
        val strong = Stage(); strong.layer = mismatch
        strong.adopt(UnboundRunningEvidence.build(mapOf("binding" to "bound"), hold = never))
        assertEquals("precondition: bound", DeployLogBinding.Bound, strong.session.nearScope!!.deployLogBinding)
        assertEquals(KnownRecipe(bound = true), strong.store.load(contextKey).recipe)
        assertEquals(BlockFraming.FAILED, strong.session.blockFraming)
        // the refresh has no compose-manager quote, and its recipe matches: weaker evidence, the block stands
        strong.layer = verified
        strong.adopt(UnboundRunningEvidence.build(mapOf("binding" to "notBound")))
        assertEquals("a match under an unbound log does not end a bound log's finding", TrustSendPolicy.BLOCK, strong.session.sendPolicy)
        assertTrue(strong.session.recipeMismatchCarried)
        // a match under a bound log does
        strong.adopt(UnboundRunningEvidence.build(mapOf("binding" to "bound"), hold = never))
        assertEquals(TrustSendPolicy.ALLOW, strong.session.sendPolicy)
        assertTrue(strong.store.load(contextKey).isEmpty)
    }
}
