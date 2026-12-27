// android leads (1.1.2 trust UI): the everyday slot, the incident across the rungs, the hero tint, the confirmed delete.
// 2A's "who can read your message" tests left with 2A on 2026-11-28 (the planning notes).
package ai.teemoon.app

import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.TrustClaim
import ai.teemoon.confidential.TrustVerdict
import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.EverydayAuditState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch

class ExpertPresentationTest {
    private val f = TrustUi112Fixtures

    private var directory: ai.teemoon.providers.EndpointDirectory? = null

    @org.junit.Before fun offline() {
        directory = ai.teemoon.providers.NearAIModelCatalog.endpointDirectory
        ai.teemoon.providers.NearAIModelCatalog.resetTierCache()
        ai.teemoon.providers.NearAIModelCatalog.endpointDirectory = ai.teemoon.providers.EndpointDirectory(fetch = { null })
        ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf((ai.teemoon.confidential.AttestationRecord.preview.model ?: ai.teemoon.providers.Provider.nearAI.model) to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_OWN))
        ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = true
    }
    /**
     * Put back what [offline] changed (lows4, item 3): the tier recorded here (the preview model as TEE_OWN) stayed in the
     * process-wide catalog cache, and a class run after this one in the same JVM (HeldSendRulesTest's near.ai asks) saw a
     * confidential model and raised no ask.
     */
    @org.junit.After fun reset() {
        ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = null
        ai.teemoon.providers.NearAIModelCatalog.resetTierCache()
        directory?.let { ai.teemoon.providers.NearAIModelCatalog.endpointDirectory = it }
    }

    /**
     * iOS (TrustLadderView+Hero): the encryption target's detail gains a second line, "encryption · near.ai E2EE v3"
     * (the planning notes, 2026-11-29), only after a sealed send and only on the expert chain.
     */
    @Test fun theTargetNodeCarriesTheVersionLineOnlyAfterASealedSend() {
        fun target(version: String?): ChainNode {
            val (s, p) = f.settled()
            s.lastSealedE2EEVersion = version
            return trustSnapshot(s, p, audit = f.audit()).expertNodes.single { it.id == "target" }
        }
        val before = target(null)
        assertTrue(before.detail, !before.detail.contains("near.ai E2EE"))
        val after = target("3")
        assertEquals(before.detail + "\nencryption · near.ai E2EE v3", after.detail)
        assertEquals("the value row beside it is unchanged", before.value, after.value)
        assertEquals("the everyday rung is unchanged", before.everydayDetail, after.everydayDetail)
    }

    /** A LEAKS review on the chat path is the everyday slot's warning. */
    @Test fun aLeakingReaderIsTheEverydayWarning() {
        val s = f.snapshot(leak = true, incidents = false)
        assertEquals("audit", s.verdict.everydayFoot!!.id)
        assertEquals(TrustClaim.Status.ALERT, s.verdict.everydayFoot!!.status)
        // and the clean build points to the expert view
        assertEquals("pointer", f.snapshot(incidents = false).verdict.everydayFoot!!.id)
        assertEquals(TrustClaim.Status.ALERT, TrustVerdict.make(TrustVerdict.Input(attestationState = AttestationState.OK, auditState = EverydayAuditState.REVIEWED_WITH_CAVEAT)).everydayFoot!!.status)
    }

    /** 3A / Q1 from the production snapshot: the card and the slot during the warning; the expert row alone after it; the hero green throughout (it was orange only during). */
    @Test fun theIncidentAcrossTheRungs() {
        val during = f.snapshot()
        assertEquals(TrustUi112Fixtures.PAGE, during.everydayIncident!!.page)
        assertEquals("shown once: the card holds the incident, the slot keeps the pointer (audit 2026-11-26)", "pointer", during.verdict.everydayFoot!!.id)
        assertEquals("the card carries it; the hero stays the record's green (backlog #8, the maintainer 2026-12-12: informational; was ADVISORY)", TrustTone.OK, during.heroTone)
        assertEquals("the key sentence stays (3A)", "encrypted to ${during.modelName}'s enclave key", during.verdict.heroTitle)
        val after = f.snapshot(now = TrustUi112Fixtures.AFTER)
        assertEquals(null, after.everydayIncident)
        assertEquals(1, after.incidents.size)
        assertEquals("pointer", after.verdict.everydayFoot!!.id)
        assertEquals(TrustTone.OK, after.heroTone)
    }

    /** An open incident (window.to null) warns on every rung: the card and band, the expert row (the maintainer's rule); the shield no longer turns orange. */
    @Test fun anOpenIncidentReachesEveryView() {
        val open = AuditIndex(fixedIndex = f.audit().index!!.copy(incidents = AuditIndex.Incidents(mapOf("incidents/open.md" to f.incident.copy(status = "open", window = AuditIndex.Incident.Window("2026-11-20", null))))))
        val (s, p) = f.settled()
        val snap = trustSnapshot(s, p, audit = open)
        assertEquals(listOf("incidents/open.md"), snap.incidents.map { it.page })
        assertTrue(snap.everydayIncident!!.open)
        assertEquals("near.ai incident, since 20 november", ai.teemoon.confidential.IncidentNoticeCopy.title(snap.everydayIncident!!))
        assertEquals("open: the hero stays the record's green (backlog #8, the maintainer 2026-12-12: informational; was ADVISORY)", TrustTone.OK, snap.heroTone)
        assertEquals("pointer", snap.verdict.everydayFoot!!.id)
    }

    /** "delete these chats": open turns told first, then every store delete off the main thread, in the confirm's order. */
    @Test fun deleteManyRunsOnIo() = kotlinx.coroutines.runBlocking {
        val events = mutableListOf<String>()
        val io = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "io-test") }
        val dispatcher = io.asCoroutineDispatcher()
        val caller = Thread.currentThread().name
        ExposureDelete.run(listOf("t3", "t4"), tellOpen = { events += "tell:$it@" + (Thread.currentThread().name == caller) },
            delete = { events += "delete:$it@" + Thread.currentThread().name.substringBefore(" @") }, io = dispatcher)
        io.shutdown()
        assertEquals(listOf("tell:t3@true", "tell:t4@true", "delete:t3@io-test", "delete:t4@io-test"), events)
    }

    /**
     * lows2, INFO: a delete that fails mid-list. The chats it never reached (and the failed one, still stored) are handed
     * back before the error goes on, so the caller lifts their "being deleted" mark: they can send again without a relaunch.
     * The ones that landed stay marked; the error is not swallowed.
     */
    @Test fun aFailedDeleteHandsBackTheChatsStillStored() = kotlinx.coroutines.test.runTest {
        val gone = mutableSetOf<String>(); var survived: Set<String>? = null
        val thrown = runCatching {
            ExposureDelete.run(listOf("t1", "t2", "t3"), tellOpen = {}, delete = { id -> if (id == "t2") throw IllegalStateException("disk full"); gone += id },
                io = kotlinx.coroutines.Dispatchers.Unconfined, stillStored = { it !in gone }, survived = { survived = it })
        }.exceptionOrNull()
        assertEquals("disk full", thrown?.message)
        assertEquals(setOf("t1"), gone)
        assertEquals(setOf("t2", "t3"), survived)
    }

    /**
     * lows3, item 4: a multi-delete that fails mid-list still hands the caller the chats that DID go ([deleted]), before
     * the error goes on, so their holds are forgotten and an open deleted chat is replaced; a clean run hands back every one.
     */
    @Test fun aFailedDeleteStillHandsBackTheChatsThatWent() = kotlinx.coroutines.test.runTest {
        val gone = mutableSetOf<String>(); var deleted: Set<String>? = null; var survived: Set<String>? = null
        val thrown = runCatching {
            ExposureDelete.run(listOf("t1", "t2", "t3"), tellOpen = {}, delete = { id -> if (id == "t2") throw IllegalStateException("disk full"); gone += id },
                io = kotlinx.coroutines.Dispatchers.Unconfined, stillStored = { it !in gone }, survived = { survived = it }, deleted = { deleted = it })
        }.exceptionOrNull()
        assertEquals("disk full", thrown?.message)
        assertEquals(setOf("t1"), deleted)
        assertEquals(setOf("t2", "t3"), survived)
        var all: Set<String>? = null
        ExposureDelete.run(listOf("t4", "t5"), tellOpen = {}, delete = {}, io = kotlinx.coroutines.Dispatchers.Unconfined, deleted = { all = it })
        assertEquals(setOf("t4", "t5"), all)
    }

    /**
     * lows4, item 2: a multi-delete CANCELLED mid-list (the screen left, the scope ended) still hands the caller the chats
     * already deleted ([deleted]) — their holds and marks forgotten — before the cancellation goes on.
     */
    @Test fun aCancelledDeleteStillHandsBackTheChatsThatWent() = kotlinx.coroutines.test.runTest {
        val gone = mutableSetOf<String>(); var deleted: Set<String>? = null
        val reachedT2 = kotlinx.coroutines.CompletableDeferred<Unit>()
        val job = launch {
            ExposureDelete.run(listOf("t1", "t2", "t3"), tellOpen = {},
                delete = { id -> if (id == "t2") { reachedT2.complete(Unit); kotlinx.coroutines.awaitCancellation() }; gone += id },
                io = kotlinx.coroutines.Dispatchers.Unconfined, stillStored = { it !in gone }, deleted = { deleted = it })
        }
        reachedT2.await()
        job.cancel(); job.join()
        assertTrue("the control: cancelled, not completed", job.isCancelled)
        assertEquals(setOf("t1"), gone)
        assertEquals("the chat already deleted is handed back", setOf("t1"), deleted)
    }

    /** The hero shield is orange for a COMPROMISABLE review, green over a clean seal (coordinator 2026-11-26), an open incident or not (the maintainer 2026-12-12: informational). */
    @Test fun theHeroTintPerState() {
        val ok = ai.teemoon.confidential.AttestationSummary.HeaderSeverity.OK
        assertEquals("COMPROMISABLE", TrustTone.ADVISORY, heroTone(ok, EverydayAuditState.REVIEWED_WITH_CAVEAT))
        assertEquals("LEAKS", TrustTone.ADVISORY, heroTone(ok, EverydayAuditState.LEAKS))
        assertEquals("clean", TrustTone.OK, heroTone(ok, EverydayAuditState.REVIEWED))
        assertEquals(TrustTone.OK, heroTone(ok, EverydayAuditState.INCOMPLETE))
        assertEquals("a failure stays red", TrustTone.FAILED, heroTone(ai.teemoon.confidential.AttestationSummary.HeaderSeverity.FAILED, EverydayAuditState.REVIEWED_WITH_CAVEAT))
        // an open incident is everyday by construction: through the production snapshot, its shield stays the record's green (it was orange until )
        val open = AuditIndex(fixedIndex = f.audit().index!!.copy(incidents = AuditIndex.Incidents(mapOf("incidents/open.md" to f.incident.copy(status = "open", window = AuditIndex.Incident.Window("2026-11-20", null))))))
        val (s, p) = f.settled(TrustUi112Fixtures.AFTER)
        assertEquals(TrustTone.OK, trustSnapshot(s, p, audit = open).heroTone)
    }

    /**
     * iOS (wording go: the maintainer 2026-12-06 in review, private notes): the everyday sealed step names the version
     * actually sent (ConfidentialSession.lastSealedE2EEVersion), "...using near.ai's encryption (v<N>).", never "latest";
     * nothing when no version is known.
     */
    @Test fun theEverydaySealedStepNamesTheVersionSent() {
        fun sealed(version: String?) = f.snapshot(incidents = false, sealedVersion = version).verdict.everydayLadder.single { it.id == "sealed" }.detail
        val model = f.snapshot(incidents = false).modelName
        for (version in listOf("3", "4", "2")) {
            val d = sealed(version)
            assertTrue("$version: $d", d.startsWith("your phone locks each message to $model's key using near.ai's encryption (v$version) before sending it."))
            assertTrue(d, !d.contains("latest"))
        }
        for (version in listOf(null, "", "x")) {
            val d = sealed(version)
            assertTrue("$version: $d", d.startsWith("your phone locks each message to $model's key before sending it."))
            assertTrue("$version: $d", !d.contains("encryption ("))
        }
    }
}
