// ports: teemoonTests/HeldSendTests.swift @ iOS port pending (1.2.2)
//
//  4a with the held send (round 3): sending while gemma downloads holds the message in the chat ("sends when gemma
// is ready · 37%") and it goes by itself when the file lands ("gemma is ready — sending"). The hold is persisted (a
// settings key: which messages wait for which model; the message is an ordinary saved user message), but a relaunch
// mid-download does not keep the download, so it ends the hold; only a hold whose file landed is released after one. Release goes through the ordinary retry, so the gate applies then.
// The view model half (the saved question, the release through retry, answered) is app HeldSendChatTest.
package ai.teemoon.chat

import ai.teemoon.confidential.TrustSendPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeldSendTest {
    private val gemma = "gemma-4-e2b"

    /**
     * The rows [exists] says are gone had their delete land, durably: their marks go (HeldSendMachine.forgetRows) — the only
     * way a mark leaves for its row (the maintainer's design call, 2026-12-19; the old prune by absence is gone).
     */
    private fun HeldSendMachine.deleted(threadID: String, exists: (String) -> Boolean) =
        forgetRows(threadID, markedRows()[threadID].orEmpty().filterNot(exists).toSet())
    private val short: (String) -> String = { if (it == gemma) "gemma" else HeldSendMachine.Copy.THE_MODEL }

    class MemoryStorage : HeldSendMachine.Storage {
        var value: String? = null
        override fun read() = value
        override fun write(json: String?): Boolean { value = json; return true }
    }

    private fun machine(storage: MemoryStorage = MemoryStorage()) = HeldSendMachine(storage)

    // The gate

    @Test fun aDownloadingPhoneModelHoldsInsteadOfRefusing() {
        assertEquals(SendPrep.HOLD_UNTIL_DOWNLOADED,
            SendPrep.prepare("hello", hasProvider = true, isDownloading = true, trust = TrustSendPolicy.ALLOW, canHold = true))
        assertEquals("a home pull or a stopped download still refuses as before", SendPrep.BLOCKED_DOWNLOADING,
            SendPrep.prepare("hello", hasProvider = true, isDownloading = true, trust = TrustSendPolicy.ALLOW))
        assertEquals(SendPrep.READY, SendPrep.prepare("hello", hasProvider = true, isDownloading = false, trust = TrustSendPolicy.ALLOW, canHold = true))
        assertEquals("the hold is decided before trust, as the refusal was", SendPrep.HOLD_UNTIL_DOWNLOADED,
            SendPrep.prepare("hello", hasProvider = true, isDownloading = true, trust = TrustSendPolicy.BLOCK, canHold = true))
        assertEquals("a missing key still comes first", SendPrep.BLOCKED_NO_KEY,
            SendPrep.prepare("hello", hasProvider = true, isDownloading = true, trust = TrustSendPolicy.ALLOW, hasKey = false, canHold = true))
    }

    /** Only a phone download that is running holds: a stopped one would hold forever. */
    @Test fun onlyARunningPhoneDownloadCanHold() {
        assertTrue(HeldSendMachine.canHold(Arrival("gemma 4 e2b", 0.37, Arrival.Kind.PHONE)))
        assertFalse(HeldSendMachine.canHold(Arrival("gemma 4 e2b", null, Arrival.Kind.PHONE)))
        assertFalse(HeldSendMachine.canHold(Arrival("qwen", 0.5, Arrival.Kind.HOME)))
        assertFalse(HeldSendMachine.canHold(null))
    }

    /**
     * the review's parity check (2026-12-18): the composer's question. Only a RUNNING PHONE download of a model that does not run here
     * yet may hold — never a phone model with no download (missing, or its download stopped), never a home server's pull
     * (nor its manifest step), never a model that already runs, never with no model.
     */
    @Test fun theComposerHoldsOnlyForARunningPhoneDownload() {
        val notHere: (String) -> Boolean = { false }
        assertTrue(HeldSendMachine.canHold(Arrival("gemma", 0.37, Arrival.Kind.PHONE), gemma, notHere))
        assertFalse("a phone model with no download", HeldSendMachine.canHold(null, gemma, notHere))
        assertFalse("a stopped download", HeldSendMachine.canHold(Arrival("gemma", null, Arrival.Kind.PHONE), gemma, notHere))
        assertFalse("a home server", HeldSendMachine.canHold(Arrival("qwen", 0.5, Arrival.Kind.HOME), "qwen", notHere))
        assertFalse("a home server's manifest", HeldSendMachine.canHold(Arrival("qwen", 0.5, Arrival.Kind.HOME_MANIFEST), "qwen", notHere))
        assertFalse("a model that already runs here", HeldSendMachine.canHold(Arrival("gemma", 0.37, Arrival.Kind.PHONE), gemma) { true })
        assertFalse("no model", HeldSendMachine.canHold(Arrival("gemma", 0.37, Arrival.Kind.PHONE), null, notHere))
    }

    // Holding

    @Test fun holdingRemembersTheQuestionAndSaysSo() {
        val m = machine()
        m.hold("q1", "t1", gemma)
        assertEquals("sends when gemma is ready · 37%", m.line("t1", 0.37, gemma, short))
        assertEquals("sends when gemma is ready", m.line("t1", null, gemma, short))
        assertNull(m.line("other", 0.37, gemma, short))
    }

    @Test fun aSecondSendWhileDownloadingJoinsTheHold() {
        val m = machine()
        m.hold("q1", "t1", gemma)
        m.hold("q2", "t1", gemma)
        assertEquals(listOf("q1", "q2"), m.held("t1")!!.messageIDs)
        assertEquals(1, m.all.size)
    }

    // Release

    @Test fun nothingIsReleasedUntilTheFileLands() {
        val m = machine()
        m.hold("q1", "t1", gemma)
        assertNull(m.release("t1", gemma, installed = { false }, exists = { true }))
        assertNull("the user moved to something else: the hold waits for gemma",
            m.release("t1", "another", installed = { true }, exists = { true }))
        assertNull("nothing is active", m.release("t1", null, installed = { true }, exists = { true }))
        assertNotNull(m.held("t1"))
    }

    @Test fun whenTheFileLandsTheLastHeldQuestionIsReleasedOnce() {
        val m = machine()
        m.hold("first", "t1", gemma)
        m.hold("second", "t1", gemma)
        val released = m.release("t1", gemma, installed = { true }, exists = { true })
        assertEquals("one turn answers both; the first is context", HeldSendMachine.Release("t1", "second", gemma, listOf("first", "second")), released)
        assertEquals("gemma is ready — sending", m.line("t1", null, gemma, short))
        assertNull(m.held("t1"))
        assertNull("once", m.release("t1", gemma, installed = { true }, exists = { true }))
        m.settled("t1")
        assertNull("the released turn ended: the line goes", m.line("t1", null, gemma, short))
    }

    @Test fun aReleaseIsForItsOwnChat() {
        val m = machine()
        m.hold("q1", "t1", gemma)
        assertNull(m.release("t2", gemma, installed = { true }, exists = { true }))
        assertNotNull(m.held("t1"))
    }

    // Relaunch

    /**
     * The file landed but the release had not gone (the chat not shown) when the process went: the question is in the
     * chat store and the hold in the settings key; a new process's machine finds no job but the file, keeps the hold and
     * releases it. RELEASING is not persisted.
     */
    @Test fun aHoldWhoseFileLandedSurvivesARelaunch() {
        val storage = MemoryStorage()
        machine(storage).hold("asked before the relaunch", "t1", gemma)
        val after = machine(storage)
        after.downloadsChanged(running = emptySet()) { it == gemma }
        assertEquals("sends when gemma is ready · 50%", after.line("t1", 0.5, gemma, short))
        assertEquals("asked before the relaunch", after.release("t1", gemma, installed = { true }, exists = { true })?.messageID)
        assertTrue("nothing is held", machine(storage).all.isEmpty())
        assertEquals("the question stays phone-only until a phone turn answers it (security review of the phone-only round, F2)",
            setOf("asked before the relaunch"), machine(storage).phoneOnly("t1"))
        after.phoneAnswered("t1", setOf("asked before the relaunch"))
        assertNull("the key is removed once nothing is held or phone-only", storage.value)
    }

    /**
     * The app is killed mid-download: nothing restarts the download (DownloadService is NOT_STICKY), so the new process's
     * first look at the downloads finds no job and no file, and the hold ENDS — shown as not sent, never released later.
     */
    @Test fun aRelaunchMidDownloadEndsTheHold() {
        val storage = MemoryStorage()
        machine(storage).hold("asked before the relaunch", "t1", gemma)
        val after = machine(storage)
        after.downloadsChanged(running = emptySet()) { false }
        assertNull(after.held("t1"))
        assertEquals(listOf("asked before the relaunch"), after.ended("t1")?.messageIDs)
        assertNull("no waiting line", after.line("t1", null, gemma, short))
        assertNull("a later download that lands never sends it", after.release("t1", gemma, installed = { true }, exists = { true }))
    }

    /** A held message whose chat was deleted is dropped, not sent into nowhere. */
    /**
     * A hold whose message is gone is never released — and is not dropped for that absence either (the maintainer's design
     * call, 2026-12-19): it goes when its row's delete is durable ([HeldSendMachine.forgetRows]), or at the launch sweep.
     */
    @Test fun aHoldWhoseMessageIsGoneIsNotReleasedAndGoesOnlyWithItsDelete() {
        val m = machine()
        m.hold("gone", "t1", gemma)
        assertNull(m.release("t1", gemma, installed = { true }, exists = { false }))
        assertNotNull("no prune by absence", m.held("t1", gemma))
        assertFalse("nothing is sending", m.isReleasing("t1"))
        assertTrue(m.forgetRows("t1", setOf("gone")))
        assertTrue(m.all.isEmpty())
        m.hold("orphan", "t2", gemma)
        val captured = m.markedRows()
        m.dropOrphans(captured, existing = mapOf("t2" to emptySet()))
        assertTrue("the launch sweep: gone from the store, so it goes", m.all.isEmpty())
        assertTrue(m.phoneOnly("t2").isEmpty())
    }

    /** The launch sweep never touches an id marked after its capture: absence proves nothing about a row still being written. */
    @Test fun theLaunchSweepLeavesWhatWasMarkedAfterItsCapture() {
        val m = machine()
        m.hold("old", "t", gemma)
        val captured = m.markedRows()
        m.hold("new", "t", gemma)   // its row's write may still be queued
        m.dropOrphans(captured, existing = mapOf("t" to emptySet()))
        assertEquals(setOf("new"), m.phoneOnly("t"))
    }

    /** One message of two was deleted: the newest one still there is asked. */
    @Test fun theNewestHeldMessageStillThereIsAsked() {
        val m = machine()
        m.hold("q1", "t1", gemma)
        m.hold("q2", "t1", gemma)
        assertEquals("q1", m.release("t1", gemma, installed = { true }, exists = { it == "q1" })?.messageID)
    }

    @Test fun holdingAgainAfterAReleaseIsHeldNotSending() {
        val m = machine()
        m.hold("q1", "t1", gemma)
        m.release("t1", gemma, installed = { true }, exists = { true })
        m.hold("q2", "t1", gemma)
        assertEquals("sends when gemma is ready", m.line("t1", null, gemma, short))
    }

    @Test fun everyTransitionBumpsTheRevision() {
        val m = machine()
        val r0 = m.revision
        m.hold("q1", "t1", gemma); val r1 = m.revision
        m.release("t1", gemma, installed = { true }, exists = { true }); val r2 = m.revision
        m.settled("t1"); val r3 = m.revision
        m.hold("q2", "t1", gemma); val r4 = m.revision
        assertTrue(listOf(r0, r1, r2, r3, r4).zipWithNext().all { (a, b) -> b > a })
    }

    /**
     * Send-path review of the not-sent round, item 5: an unreadable key read as empty and the next save overwrote it — every phone-only
     * mark gone (fail-open). It fails closed: nothing is held or released from it, the raw value is never overwritten, and
     * [HeldSendMachine.unreadable] tells the app to treat every unanswered question as phone-only. Only "delete all chats"
     * clears it.
     */
    @Test fun aCorruptKeyFailsClosed() {
        val storage = MemoryStorage().also { it.value = "{not json" }
        val m = machine(storage)
        assertTrue(m.all.isEmpty())
        assertTrue(m.unreadable)
        m.hold("q1", "t", gemma); m.markPhoneOnly("t", "q2", gemma); m.phoneAnswered("t", setOf("q1")); m.deleted("t") { false }
        m.downloadsChanged(emptySet()) { false }; m.forget(setOf("t"))
        assertEquals("never overwritten", "{not json", storage.value)
        assertTrue(m.unreadable)
        m.forgetAll()
        assertNull("every chat deleted: nothing is left to keep", storage.value)
        assertFalse(m.unreadable)
    }

    // The maintainer's formal check (2026-12-18): the rules on the machine. The view-model sequences are app HeldSendRulesTest.

    /** Rule 1: the turn found another place: the hold comes back, and goes when its model is active again. */
    @Test fun anUnreleaseKeepsTheHold() {
        val m = machine()
        m.hold("q1", "t1", gemma)
        m.release("t1", gemma, installed = { true }, exists = { true })
        m.unrelease("t1")
        assertFalse(m.isReleasing("t1"))
        assertEquals("sends when gemma is ready", m.line("t1", null, gemma, short))
        assertEquals("q1", m.release("t1", gemma, installed = { true }, exists = { true })?.messageID)
    }

    @Test fun anUnreleaseKeepsAHoldMadeSince() {
        val m = machine()
        m.hold("q1", "t1", gemma)
        m.release("t1", gemma, installed = { true }, exists = { true })
        m.hold("q2", "t1", gemma)
        m.unrelease("t1")   // a no-op: the new hold already ended the release
        assertEquals(listOf("q2"), m.held("t1")!!.messageIDs)
    }

    /** Rule 3: no running job and no file: ended, never released, even when a later download lands. */
    @Test fun aStoppedDownloadEndsItsModelsHolds() {
        val storage = MemoryStorage(); val m = machine(storage)
        m.hold("q1", "t1", gemma); m.hold("q2", "t2", "other")
        m.downloadsChanged(running = setOf(gemma, "other")) { false }
        assertNotNull("still running: kept", m.held("t1"))
        m.downloadsChanged(running = setOf("other")) { false }
        assertNull(m.held("t1")); assertEquals(listOf("q1"), m.ended("t1")!!.messageIDs)
        assertNull("the line goes", m.line("t1", 0.5, gemma, short))
        assertNotNull("another model's hold is its own", m.held("t2"))
        m.downloadsChanged(running = emptySet()) { it == gemma }   // restarted and landed
        assertNull("never released", m.release("t1", gemma, installed = { true }, exists = { true }))
        assertNotNull("ended survives a relaunch", machine(storage).ended("t1"))
        m.turnCompleted("t1", gemma)
        assertNull("a completed turn on the model clears it", m.ended("t1"))
    }

    @Test fun aLandedFileKeepsItsHold() {
        val m = machine()
        m.hold("q1", "t1", gemma)
        m.downloadsChanged(running = emptySet()) { it == gemma }
        assertNotNull(m.held("t1"))
    }

    @Test fun aNewHoldAfterAnEndedOneStartsAfresh() {
        val m = machine()
        m.hold("old", "t1", gemma)
        m.downloadsChanged(running = emptySet()) { false }
        m.hold("new", "t1", gemma)
        assertEquals("the old question is never asked by the release", "new", m.release("t1", gemma, installed = { true }, exists = { true })?.messageID)
    }

    /** Rule 4: one release at a time across chats, and never beside a live turn. */
    @Test fun oneReleaseAtATime() {
        val m = machine()
        m.hold("a1", "a", gemma); m.hold("b1", "b", gemma)
        assertNotNull(m.release("a", gemma, installed = { true }, exists = { true }))
        assertNull("b waits for a's turn", m.release("b", gemma, installed = { true }, exists = { true }))
        assertTrue("and does not take a's line", m.isReleasing("a"))
        assertNotNull(m.held("b"))
        m.turnEnded("a")
        assertFalse(m.isReleasing("a"))
        assertNotNull(m.release("b", gemma, installed = { true }, exists = { true }))
    }

    @Test fun noReleaseBesideALiveTurn() {
        val m = machine()
        m.hold("q1", "t1", gemma)
        assertNull(m.release("t1", gemma, installed = { true }, exists = { true }, anyTurnLive = true))
        assertNotNull(m.held("t1"))
    }

    @Test fun anyTurnEndingBumpsTheRevision() {
        val m = machine(); val r = m.revision
        m.turnEnded("elsewhere")
        assertTrue(m.revisions.value > r)
    }

    /** Rule 5: gone messages drop the hold at once; deleted chats drop theirs. */
    @Test fun goneMessagesDropTheHoldAtOnce() {
        val m = machine()
        m.hold("q1", "t1", gemma); m.hold("q2", "t2", gemma); m.hold("q3", "t3", gemma)
        m.deleted("t1") { it == "q1" }
        assertNotNull(m.held("t1"))
        m.deleted("t1") { false }
        assertNull(m.held("t1"))
        m.forget(setOf("t2"))
        assertNull(m.held("t2"))
        m.forgetAll()
        assertTrue(m.all.isEmpty())
    }

    @Test fun aGoneHoldIsNeverReleasedBesideALiveTurn() {
        val m = machine()
        m.hold("q1", "t1", gemma)
        assertNull(m.release("t1", gemma, installed = { true }, exists = { false }, anyTurnLive = true))
        assertNotNull("kept until its delete is durable", m.held("t1", gemma))
    }

    /** Rule 6: HELD keeps ids and a model, never what was asked. */
    @Test fun theHoldKeepsNoText() {
        val storage = MemoryStorage(); val m = machine(storage)
        m.hold("m-1", "t1", gemma)
        val stored = kotlinx.serialization.json.Json.parseToJsonElement(storage.value!!) as kotlinx.serialization.json.JsonObject
        assertEquals(listOf("threadID", "messageIDs", "modelID"),
            ((stored["held"] as kotlinx.serialization.json.JsonArray)[0] as kotlinx.serialization.json.JsonObject).keys.toList())
        assertEquals("the phone-only set is ids and their model, no text", """{"t1":{"m-1":"$gemma"}}""", stored["phoneOnly"].toString())
    }

    // The security review of the rules round (2026-12-18)

    /** One "installed": a model that already runs on the phone (an NPU bundle there, its image download running) never holds. */
    @Test fun aModelThatAlreadyRunsNeverHolds() {
        val downloading = Arrival("gemma 4 e2b", 0.37, Arrival.Kind.PHONE)
        assertTrue(HeldSendMachine.canHold(downloading, gemma) { false })
        assertFalse("runnable already: its release would meet the download gate", HeldSendMachine.canHold(downloading, gemma) { true })
        assertFalse(HeldSendMachine.canHold(downloading, null) { false })
    }

    /** No release is taken while its model is still arriving, even when the predicate says it runs. */
    @Test fun noReleaseWhileTheModelIsStillArriving() {
        val m = machine()
        m.hold("q1", "t1", gemma)
        assertNull(m.release("t1", gemma, installed = { true }, exists = { true }, downloading = true))
        assertNotNull("kept for when it lands", m.held("t1"))
        assertNotNull(m.release("t1", gemma, installed = { true }, exists = { true }))
    }

    /** Rule 1 strict: the waiting line shows only while the active place is the held model. */
    @Test fun theWaitingLineHidesOnAnotherPlace() {
        val m = machine()
        m.hold("q1", "t1", gemma)
        assertNull(m.line("t1", 0.4, "some-cloud-model", short))
        assertNull(m.line("t1", 0.4, null, short))
        assertEquals("sends when gemma is ready · 40%", m.line("t1", 0.4, gemma, short))
    }

    /** A trust gate between the release and its send ends the hold: never sent by itself, shown as not sent. */
    @Test fun aGatedReleaseEndsTheHold() {
        val m = machine()
        m.hold("q1", "t1", gemma)
        m.release("t1", gemma, installed = { true }, exists = { true })!!
        m.endRelease("t1")
        assertFalse(m.isReleasing("t1"))
        assertNull(m.held("t1"))
        assertEquals(true, m.ended("t1")?.gated)
        assertNull(m.release("t1", gemma, installed = { true }, exists = { true }))
        assertNull(m.line("t1", null, gemma, short))
    }

    @Test fun theCopy() {
        assertEquals("sends when gemma is ready · 37%", HeldSendMachine.Copy.waiting("gemma", 0.37))
        assertEquals("gemma is ready — sending", HeldSendMachine.Copy.sending("gemma"))
        assertEquals("gemma", HeldSendMachine.shortName("Gemma 4 E2B"))
        assertEquals("the model", HeldSendMachine.shortName(null))
    }

    // PHONE-ONLY (security review of the phone-only round, F2; the maintainer's call, 2026-12-18)

    /** The set outlives the hold: a turn ends the hold, a relaunch reads the key again, and the ids are still phone-only. */
    @Test fun aPhoneOnlyQuestionOutlivesItsHoldAndARelaunch() {
        val storage = MemoryStorage()
        val m = machine(storage)
        m.hold("q1", "t", gemma)
        m.turnCompleted("t", gemma)
        assertNull(m.held("t"))
        assertEquals(setOf("q1"), m.phoneOnly("t"))
        assertEquals(setOf("q1"), machine(storage).phoneOnly("t"))
        m.downloadsChanged(emptySet()) { false }
        assertEquals("a stopped hold keeps it too", setOf("q1"), m.phoneOnly("t"))
    }

    /** The key held a bare list of holds before the phone-only round's fix: it still reads (holds, no phone-only set yet). */
    @Test fun theOlderBareListStillReads() {
        val storage = MemoryStorage().apply { value = """[{"threadID":"t","messageIDs":["q1"],"modelID":"$gemma"}]""" }
        val m = machine(storage)
        assertEquals(listOf("q1"), m.held("t")?.messageIDs)
        assertTrue(m.phoneOnly("t").isEmpty())
        m.hold("q2", "t", gemma)
        assertEquals(listOf("q1", "q2"), machine(storage).held("t")?.messageIDs)
        assertEquals(setOf("q2"), machine(storage).phoneOnly("t"))
    }

    /** An id leaves the set when a completed phone turn answers it, or it is deleted; an uncommitted chat delete keeps it. */
    @Test fun thePhoneOnlyMarkEndsOnlyOnAnswerOrDelete() {
        val storage = MemoryStorage()
        val m = machine(storage)
        m.hold("q1", "t", gemma); m.hold("q2", "t", "other"); m.hold("q3", "t", gemma)
        assertEquals("each id keeps the model it was asked of", "other", m.phoneModel("t", "q2"))
        m.phoneAnswered("t", setOf("q1", "q2"))
        assertEquals(setOf("q3"), m.phoneOnly("t"))
        m.forget(setOf("t"), keepPhoneOnly = true)
        assertEquals("the delete is not committed yet", setOf("q3"), m.phoneOnly("t"))
        m.deleted("t") { it == "q3" }
        assertEquals(setOf("q3"), m.phoneOnly("t"))
        m.deleted("t") { false }
        assertTrue("the store no longer has it", m.phoneOnly("t").isEmpty())
        m.hold("q4", "t", gemma); m.forget(setOf("t"))
        assertTrue(m.phoneOnly("t").isEmpty())
        m.hold("q5", "u", gemma); m.forgetAll()
        assertNull("nothing left: the key goes", storage.value)
    }

    /** F5: one chat holds for two models; each model's release, unrelease and gate touch only its own hold. */
    @Test fun oneChatHoldsForTwoModelsEachToItsOwn() {
        val other = "other-model"
        val m = machine()
        m.hold("q1", "t", gemma); m.hold("q2", "t", other); m.hold("q3", "t", gemma)
        assertEquals(listOf("q1", "q3"), m.held("t", gemma)?.messageIDs)
        assertEquals(listOf("q2"), m.held("t", other)?.messageIDs)
        assertEquals("sends when gemma is ready", m.line("t", null, gemma, short))
        assertEquals("sends when the model is ready", m.line("t", null, other, short))
        assertEquals("q3", m.release("t", gemma, installed = { true }, exists = { true })?.messageID)
        assertEquals("the other model's hold stays", listOf("q2"), m.held("t", other)?.messageIDs)
        m.unrelease("t")
        assertEquals(listOf("q1", "q3"), m.held("t", gemma)?.messageIDs)
        m.release("t", gemma, installed = { true }, exists = { true }); m.endRelease("t")
        assertEquals(true, m.ended("t")?.gated)
        assertEquals("a gate on gemma's release leaves the other hold", listOf("q2"), m.held("t", other)?.messageIDs)
        assertNull(m.release("t", gemma, installed = { true }, exists = { true }))
        assertEquals("q2", m.release("t", other, installed = { true }, exists = { true })?.messageID)
    }

    // The send-path review of the not-sent round (2026-12-18)

    /** The maintainer's call: a release hands out its whole hold (the phone had them all as context), the asked one last. */
    /** Fable F3: an object of no shape the key ever held is unreadable, not an empty state (every mark gone, fail-open). */
    @Test fun anObjectOfNoKnownShapeIsUnreadable() {
        for (raw in listOf("""{"x":1}""", "{}", """{"held":"nope"}""", "42"))
            assertTrue(raw, machine(MemoryStorage().also { it.value = raw }).unreadable)
        assertFalse(machine(MemoryStorage().also { it.value = """{"phoneOnly":{"t":{"q1":"$gemma"}},"later":true}""" }).unreadable)
    }

    /** Review of the pin-refusal round, item 5: a re-saved question's new id sits beside the old one, so a kill before the new row lands leaks nothing. */
    @Test fun aReSavedQuestionKeepsItsOldIdUntilTheNewRowLands() {
        val m = machine()
        m.hold("q1", "t", gemma)
        m.markPhoneOnlyReply("t", "a2", setOf("q1"))
        m.markPhoneOnly("t", "q1b", gemma, from = "q1")
        m.deleted("t") { it != "q1b" }   // killed: the store still has q1 and a2, never q1b
        assertTrue("the reply stays phone-only: ${m.phoneOnly("t")}", "a2" in m.phoneOnly("t"))
        // the other timeline: q1b landed and q1 is gone — the reply follows the new id
        val n = machine()
        n.hold("q1", "t", gemma); n.markPhoneOnlyReply("t", "a2", setOf("q1")); n.markPhoneOnly("t", "q1b", gemma, from = "q1")
        n.deleted("t") { it != "q1" }
        assertTrue("${n.phoneOnly("t")}", "a2" in n.phoneOnly("t"))
    }

    /** Latch storage: the key and a durable write-failed latch, as AppState keeps them (a file beside the prefs key). */
    class LatchStorage : HeldSendMachine.Storage {
        var v: String? = null; var failing = false; var latch: String? = null
        val latched get() = latch != null
        override fun read() = v
        override fun write(json: String?): Boolean { if (failing) return false; v = json; return true }
        override fun readLatch() = latch
        override fun writeLatch(value: String?) { latch = value }
    }

    /**
     * A write that latches when it fails: a completed phone turn that carried [question] records it kept on the phone. (A
     * write that creates a phone-only mark is refused instead — markPhoneOnlyReply, hold — security check of the write-ahead round, F2.)
     */
    private fun HeldSendMachine.keep(threadID: String, question: String) = turnCompleted(threadID, gemma, carried = setOf(question))

    /**
     * "write-failed latches" (the maintainer's call, 2026-12-18, as iOS round 24): a failed write is latched durably — a
     * relaunch does not clear it — and cleared by delete-all, or in the same process by a later write of the whole state
     * (aLaterFullWriteInTheSameProcessClearsAReportedFailure).
     */
    @Test fun aFailedWriteLatchesUntilDeleteAllOrAFullWrite() {
        val storage = LatchStorage()
        val m = HeldSendMachine(storage)
        m.hold("q1", "t", gemma)
        storage.failing = true
        m.keep("t", "q1")
        assertTrue("fail closed", m.unreadable)
        assertTrue("latched durably", storage.latched)
        storage.failing = false
        assertTrue("every instance, every launch", HeldSendMachine(storage).unreadable)
        assertNull("no release", m.release("t", gemma, installed = { true }, exists = { true }))
        m.forgetAll()
        assertFalse("delete-all clears it", m.unreadable); assertFalse(storage.latched)
    }

    /** A disk that fills: once a key write fails, the latch file can't be written either (both fail). */
    class FillingStorage : HeldSendMachine.Storage {
        var v: String? = null; var full = false; var latch: String? = null; var crashOnWrite = false; var clearFails = false; var armFails = false
        /** The process is killed at its next key write: that write and everything after it never reach the disk. */
        var killOnWrite = false
        private var dead = false
        /** Recording a reported failure ([HeldSendMachine.LATCH_FAILED]) throws. */
        var failedFails = false
        /** A key write returns false (the latch file still writes). */
        var writeFails = false
        /** The process is killed at its next arm, before it is written. */
        var killBeforeArm = false
        /** The process is killed at its next take-down, before it is done. */
        var killBeforeClear = false
        /** The process is killed right after its next take-down. */
        var killAfterClear = false
        val latched get() = latch != null
        /** A new process on the same disk. */
        fun relaunch() { dead = false; killOnWrite = false; killBeforeArm = false; killBeforeClear = false; killAfterClear = false }
        override fun read() = v
        override fun write(json: String?): Boolean {
            if (dead) return false
            if (killOnWrite) { dead = true; throw IllegalStateException("killed") }
            if (crashOnWrite) throw IllegalStateException("killed mid-write"); if (full || writeFails) return false; v = json; return true
        }
        var latchReadFails = false
        /** The next latch read throws, once. */
        var latchReadFailsOnce = false
        override fun readLatch(): String? {
            if (latchReadFails) throw java.io.IOException("the latch can't be read")
            if (latchReadFailsOnce) { latchReadFailsOnce = false; throw java.io.IOException("the latch can't be read, once") }
            return latch
        }
        override fun writeLatch(value: String?) {
            if (dead) return
            if (killBeforeArm && value?.startsWith(HeldSendMachine.ARM) == true) { dead = true; throw IllegalStateException("killed") }
            if (killBeforeClear && value == null) { dead = true; throw IllegalStateException("killed") }
            if (killAfterClear && value == null) { latch = null; dead = true; throw IllegalStateException("killed") }
            if (value == HeldSendMachine.LATCH_FAILED && failedFails) throw java.io.IOException("the failure can't be recorded")
            if (full) throw java.io.IOException("no space left on device")
            if (value == null && clearFails) throw IllegalStateException("killed before the latch came down")
            if (value?.startsWith(HeldSendMachine.ARM) == true && armFails) throw java.io.IOException("the arm can't be written")
            latch = value
        }
    }

    /**
     * Security check of the write-failed-latch round, item 1: the latch is armed BEFORE the write. The disk fills during a mark's write — the key
     * write fails and no failure could be recorded after it — yet the arm, written while it still could be, holds the whole
     * state (write-ahead): a restart rolls it forward, and the mark is on disk.
     */
    @Test fun theArmIsWrittenBeforeTheWriteSoADoubleFailureRollsForward() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        m.hold("q1", "t", gemma)
        assertFalse("a write that succeeded takes the latch down", storage.latched)
        // the disk fills as the mark is written: arm the latch (it still fits), then the key write fails
        val armingThenFull = object : HeldSendMachine.Storage by storage {
            override fun writeLatch(value: String?) { storage.writeLatch(value); if (value != null) storage.full = true }
        }
        HeldSendMachine(armingThenFull).keep("t", "q1")
        assertTrue("left on by the failure", storage.latched)
        storage.full = false
        val relaunched = HeldSendMachine(storage)
        assertFalse("a restart rolls the arm forward", relaunched.unreadable)
        assertTrue("q1" in relaunched.keptOnPhone("t"))
        assertFalse(storage.latched)
    }

    /** Item 1: a crash mid-write (the process killed in the write) leaves the armed latch on. */
    @Test fun aCrashMidWriteLeavesTheLatchOn() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        m.hold("q1", "t", gemma)
        storage.crashOnWrite = true
        m.keep("t", "q1")
        storage.crashOnWrite = false
        assertTrue(storage.latched)
        assertTrue(HeldSendMachine(storage).unreadable)
    }

    /** Security check of the armed-latch round, L1/N2: a kill after a good write and before the latch came down reads clean after a restart. */
    @Test fun aKillAfterAGoodWriteReadsCleanAfterARestart() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        storage.clearFails = true   // the process dies between the write and the take-down
        assertTrue(m.hold("q1", "t", gemma))
        assertTrue("the arm is still there", storage.latched)
        storage.clearFails = false
        val relaunched = HeldSendMachine(storage)
        assertFalse("the key reached the arm's generation: that write landed", relaunched.unreadable)
        assertFalse("the safe exit took it down", storage.latched)
        assertEquals(setOf("q1"), relaunched.phoneOnly("t"))
    }

    /** Launch 1 holds q1, then is killed as it writes q1's keep — at [kill]. */
    private fun killedMarking(storage: FillingStorage, kill: FillingStorage.() -> Unit) {
        val launch1 = HeldSendMachine(storage)
        assertTrue(launch1.hold("q1", "t", gemma))
        assertTrue(launch1.hold("q9", "w", gemma))
        storage.kill()
        launch1.keep("t", "q1")
        storage.relaunch()
    }

    /**
     * Write-ahead (the maintainer's design call, 2026-12-18): a kill at any point of a write leaves the store readable, never
     * latched — before the arm the write never began; after it, the arm rolls forward; after the commit or the take-down
     * the write landed.
     */
    @Test fun aKillAtAnyPointOfAWriteLeavesTheStoreReadable() {
        for ((name, kill, landed) in listOf<Triple<String, FillingStorage.() -> Unit, Boolean>>(
            Triple("before the arm", { killBeforeArm = true }, false),
            Triple("after the arm", { killOnWrite = true }, true),
            Triple("after the commit", { killBeforeClear = true }, true),
            Triple("after the take-down", { killAfterClear = true }, true),
        )) {
            val storage = FillingStorage()
            killedMarking(storage, kill)
            val launch2 = HeldSendMachine(storage)
            assertFalse("$name: readable", launch2.unreadable)
            assertFalse("$name: no latch", storage.latched)
            assertEquals("$name: q1's keep", landed, "q1" in launch2.keptOnPhone("t"))
            assertTrue("$name: q1 kept", "q1" in launch2.phoneOnly("t"))
        }
    }

    /**
     * A kill before the write landed rolls it forward at the next look — and a later write of that launch keeps it (security
     * check of the latch-generation round, H1: launch 2's own write used to take the latch down at launch 3 with q1's keep never on disk).
     */
    @Test fun aKillBeforeTheWriteLandsRollsForward() {
        val storage = FillingStorage()
        killedMarking(storage) { killOnWrite = true }
        assertTrue("the arm survived the kill: ${storage.latch}", storage.latch!!.startsWith(HeldSendMachine.ARM))
        val launch2 = HeldSendMachine(storage)
        assertFalse(launch2.unreadable)
        assertFalse(storage.latched)
        launch2.downloadsChanged(running = emptySet(), installed = { false })   // launch 2 writes the key itself
        assertTrue("the control: launch 2 wrote", launch2.ended("w") != null)
        storage.relaunch()
        val launch3 = HeldSendMachine(storage)
        assertFalse(launch3.unreadable)
        assertTrue("q1's keep is on disk", "q1" in launch3.keptOnPhone("t"))
    }

    /** A roll-forward that fails is a reported failure: latched, its state in memory, healed by a later full save. */
    @Test fun aRollForwardThatFailsLatchesAndHealsByAFullWrite() {
        val storage = FillingStorage()
        killedMarking(storage) { killOnWrite = true }
        storage.writeFails = true
        val launch2 = HeldSendMachine(storage)
        assertTrue(launch2.unreadable)
        assertEquals(HeldSendMachine.LATCH_FAILED, storage.latch)
        storage.writeFails = false
        assertTrue(launch2.hold("q3", "u", gemma))
        assertFalse("healed", storage.latched)
        val launch3 = HeldSendMachine(storage)
        assertFalse(launch3.unreadable)
        assertTrue("the arm's state landed with the heal", "q1" in launch3.keptOnPhone("t"))
        assertTrue("q3" in launch3.phoneOnly("u"))
    }

    /** ...and when the failure can't be recorded either, the arm stays and the next launch rolls it forward. */
    @Test fun aRollForwardThatFailsAndCantBeRecordedKeepsTheArm() {
        val storage = FillingStorage()
        killedMarking(storage) { killOnWrite = true }
        storage.writeFails = true; storage.failedFails = true
        assertTrue(HeldSendMachine(storage).unreadable)
        assertTrue("the arm stays: ${storage.latch}", storage.latch!!.startsWith(HeldSendMachine.ARM))
        storage.writeFails = false; storage.failedFails = false
        val launch3 = HeldSendMachine(storage)
        assertFalse(launch3.unreadable)
        assertTrue("q1" in launch3.keptOnPhone("t"))
    }

    /** I3 (the write-id round): a look off Main never writes — the arm reads as on there, and rolls forward at a look on Main. */
    @Test fun anArmRollsForwardOnMainOnly() {
        val storage = FillingStorage()
        killedMarking(storage) { killOnWrite = true }
        val launch2 = HeldSendMachine(storage)
        launch2.onMain = { false }
        val before = storage.v
        assertTrue("off Main: on", launch2.unreadable)
        assertEquals("nothing written off Main", before, storage.v)
        assertTrue(storage.latch!!.startsWith(HeldSendMachine.ARM))
        launch2.onMain = { true }
        assertTrue("an off-Main look failed this process closed (L1)", launch2.unreadable)
        val launch3 = HeldSendMachine(storage)
        assertFalse("on Main, the next launch rolls it forward", launch3.unreadable)
        assertTrue("q1" in launch3.keptOnPhone("t"))
    }

    /** I1 (the write-id round): a refused first hold leaves no durable failure — nothing was lost. */
    @Test fun aRefusedFirstHoldLeavesNoLatch() {
        val storage = LatchStorage()
        val m = HeldSendMachine(storage)
        storage.failing = true
        assertFalse(m.hold("q1", "t", gemma))
        storage.failing = false
        assertFalse(storage.latched)
        assertFalse(m.unreadable)
        assertFalse(HeldSendMachine(storage).unreadable)
    }

    /** A storage that, like SharedPreferences, keeps a refused commit in its map. */
    class KeepingStorage : HeldSendMachine.Storage {
        var v: String? = null; var failing = false; var latch: String? = null
        override fun read() = v
        override fun write(json: String?): Boolean { v = json; return !failing }
        override fun readLatch() = latch
        override fun writeLatch(value: String?) { latch = value }
    }

    /** L3 (the write-id round): the real storage keeps a refused commit in memory — a refused hold still never comes back as a ghost. */
    @Test fun aRefusedHoldKeptInTheStoragesMapIsNotWrittenLater() {
        val storage = KeepingStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        storage.failing = true
        assertFalse(m.hold("q2", "u", gemma))
        storage.failing = false
        assertNull("not read back", m.held("u", gemma))
        assertTrue(m.hold("q3", "v", gemma))
        val relaunched = HeldSendMachine(storage)
        assertNull("no ghost hold", relaunched.held("u", gemma))
        assertFalse("q2" in relaunched.phoneOnly("u"))
        assertNotNull(relaunched.held("v", gemma))
        assertNotNull(relaunched.held("t", gemma))
    }

    /** L2/I2: an arm that can't be written refuses the write; a refused hold leaves no failure behind (nothing was lost). */
    @Test fun aFailedArmRefusesTheWrite() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        storage.armFails = true
        assertFalse(m.hold("q1", "t", gemma))
        assertNull("the key was not written", storage.v)
        assertFalse("a refused hold: nothing lost, nothing latched", m.unreadable)
    }

    /**
     * F2 (security check of the write-ahead round): when the arm can't be written, the write is refused and nothing of it
     * exists in memory only — a process exit would lose that. A mark is refused to its caller (which sends nothing) and
     * leaves nothing behind. A keep (a turn's end) refused the same way fails closed for this process (the Fable check of
     * the composer tip, F5): nothing of it is written, and the process reads unreadable — its hold is never released here.
     */
    @Test fun aWriteWhoseArmCantBeWrittenIsRefusedWithNothingInMemory() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        val before = storage.v
        storage.armFails = true
        assertFalse("the mark is refused to its caller", m.markPhoneOnlyReply("t", "a2", setOf("q1")))
        storage.armFails = false
        assertFalse("a refused mark leaves no failure behind", m.unreadable)
        storage.armFails = true
        m.keep("t", "q1")
        storage.armFails = false
        assertEquals("nothing written", before, storage.v)
        assertTrue("a refused keep fails closed for this process", m.unreadable)
        assertFalse("a2" in m.phoneOnly("t")); assertFalse("q1" in m.keptOnPhone("t"))
        val launch2 = HeldSendMachine(storage)
        assertFalse("...and the next launch applies the turn's end (aRefusedTurnEndIsAppliedAtTheNextLaunch)", launch2.unreadable)
        assertNull(launch2.held("t", gemma))
    }

    /** F2: a mark whose commit fails is refused too — whole: no part of it is on disk or in memory. */
    @Test fun aMarkWhoseCommitFailsIsRefusedWhole() {
        val storage = LatchStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        storage.failing = true
        assertFalse(m.markPhoneOnly("t", "q1b", gemma, from = "q1"))
        storage.failing = false
        assertFalse(storage.latched); assertFalse(m.unreadable)
        assertFalse("q1b" in m.phoneOnly("t"))
        assertTrue(m.markPhoneOnly("t", "q1b", gemma, from = "q1"))
        assertTrue("q1b" in HeldSendMachine(storage).phoneOnly("t"))
    }

    /**
     * F1 (security check of the write-ahead round): a launch whose FIRST call is a write (the downloads re-check) reads after the arm
     * rolled forward — its write keeps the rolled-forward state. It used to build from the state before, write over it and
     * take the arm down: q1's keep lost.
     */
    @Test fun aLaunchWhoseFirstCallIsAWriteKeepsTheRolledForwardState() {
        val storage = FillingStorage()
        killedMarking(storage) { killOnWrite = true }
        val launch2 = HeldSendMachine(storage)
        launch2.downloadsChanged(running = emptySet(), installed = { false })   // the first call
        assertFalse(storage.latched)
        val launch3 = HeldSendMachine(storage)
        assertTrue("the rolled-forward keep survived launch 2's write", "q1" in launch3.keptOnPhone("t"))
        assertNotNull("launch 2's own write landed", launch3.ended("w"))
    }

    /** F1: ...and after a failed commit whose failure couldn't be recorded (the arm stays), the same. */
    @Test fun aFailedCommitWhoseFailureCantBeRecordedSurvivesTheNextLaunchsFirstWrite() {
        val storage = FillingStorage()
        val launch1 = HeldSendMachine(storage)
        assertTrue(launch1.hold("q1", "t", gemma)); assertTrue(launch1.hold("q9", "w", gemma))
        storage.writeFails = true; storage.failedFails = true
        launch1.keep("t", "q1")
        storage.writeFails = false; storage.failedFails = false
        assertTrue("the arm stays: ${storage.latch}", storage.latch!!.startsWith(HeldSendMachine.ARM))
        val launch2 = HeldSendMachine(storage)
        launch2.downloadsChanged(running = emptySet(), installed = { false })
        val launch3 = HeldSendMachine(storage)
        assertFalse(launch3.unreadable)
        assertTrue("q1" in launch3.keptOnPhone("t"))
        assertNotNull(launch3.ended("w"))
    }

    /**
     * F3: a latch read that throws counts as latched — never as "no latch": no write goes ahead over or beside what may be
     * an arm waiting to roll forward, and once it reads again the arm rolls forward.
     */
    @Test fun aLatchReadThatThrowsRefusesEveryWrite() {
        val storage = FillingStorage()
        killedMarking(storage) { killOnWrite = true }
        storage.latchReadFails = true
        val launch2 = HeldSendMachine(storage)
        assertTrue(launch2.unreadable)
        assertFalse("refused: the caller keeps the draft", launch2.hold("q3", "u", gemma))
        launch2.downloadsChanged(running = emptySet(), installed = { false })
        assertTrue("the arm is untouched", storage.latch!!.startsWith(HeldSendMachine.ARM))
        storage.latchReadFails = false
        val launch3 = HeldSendMachine(storage)
        assertFalse(launch3.unreadable)
        assertTrue("q1" in launch3.keptOnPhone("t"))
        assertNull("the refused hold never landed", launch3.held("u", gemma))
    }

    /**
     * The formal model's counterexample F (machine alone, 2 faults, 1 kill): a stale ARM(null, {}) from a write killed
     * before its commit; the next launch's first call is markPhoneOnly(a), with no clean look before it; the latch read
     * throws once, and the take-down of the (landed-looking) arm throws. A latch read that throws used to set `inherited`,
     * so the write of {a} went UNARMED beside the stale arm — which the launch after rolled forward, removing the key: `a`
     * gone, the store clean. A read that throws now only stops the write (latchUnknown); the write that does go ahead is
     * armed, and its arm replaces the stale one.
     */
    @Test fun counterexampleF_aStaleArmNeverRollsForwardOverAnAcknowledgedMark() {
        val storage = FillingStorage().apply {
            latch = HeldSendMachine.ARM + """{"v":1,"wid":null,"raw":null}"""   // launch 1's write, killed before its commit
            latchReadFailsOnce = true
            clearFails = true
        }
        val launch2 = HeldSendMachine(storage)
        val acknowledged = launch2.markPhoneOnly("t", "a", gemma)
        storage.clearFails = false
        val launch3 = HeldSendMachine(storage)
        if (acknowledged) assertTrue("never clean without a: ${storage.v} / ${storage.latch}", launch3.unreadable || "a" in launch3.phoneOnly("t"))
        assertTrue("the control: the mark was acknowledged", acknowledged)
    }

    /**
     * L1 (the final check of the hardened-tip round): a latch that couldn't be read is read again at the next write, not only at a
     * restart. Here this process's own failure is in memory (the look returns early, reading nothing) when a latch read
     * throws: the write after it still goes ahead — and heals that failure.
     */
    @Test fun aLatchThatCouldntBeReadIsReadAgainAtTheNextWrite() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        storage.writeFails = true; m.keep("t", "q1"); storage.writeFails = false   // a reported failure, in memory
        storage.latchReadFailsOnce = true
        assertFalse("refused: the latch couldn't be read", m.hold("q3", "u", gemma))
        assertTrue("the next write reads it again, and goes ahead", m.hold("q4", "v", gemma))
        assertFalse("...and heals this process's failure", storage.latched)
        assertTrue("q1" in HeldSendMachine(storage).keptOnPhone("t"))
    }

    /** L2: a release whose hold can't be taken off the key is not released — it would be released again at the next launch. */
    @Test fun aReleaseWhoseHoldCantBeTakenDownIsNotReleased() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        storage.armFails = true
        assertNull(m.release("t", gemma, installed = { true }, exists = { true }))
        storage.armFails = false
        assertFalse(m.isReleasing("t"))
        assertNotNull("still held", HeldSendMachine(storage).held("t", gemma))
    }

    /** L2: a retry that can't take its waiting hold down says so (false) — it must not ask. */
    @Test fun askingThatCantTakeTheHoldDownIsFalse() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        storage.armFails = true
        assertFalse(m.asking("t", gemma))
        storage.armFails = false
        assertNotNull(m.held("t", gemma))
        assertTrue(m.asking("t", gemma))
        assertNull(m.held("t", gemma))
    }

    /**
     * L2: a stopped download's hold that can't be ended leaves the machine unreadable for this process — nothing is
     * released by a later download — and the next launch's re-check ends it.
     */
    @Test fun aStoppedHoldThatCantBeEndedFailsClosed() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        storage.armFails = true
        m.downloadsChanged(running = emptySet(), installed = { false })
        storage.armFails = false
        assertTrue("unreadable for this process", m.unreadable)
        assertNull("no release", m.release("t", gemma, installed = { true }, exists = { true }))
        val launch2 = HeldSendMachine(storage)
        launch2.downloadsChanged(running = emptySet(), installed = { false })
        assertNotNull(launch2.ended("t"))
    }

    /** L3: a reply mark on questions the machine doesn't hold phone-only writes nothing — and says so (false). */
    @Test fun aReplyMarkThatWritesNothingIsFalse() {
        val m = HeldSendMachine(FillingStorage())
        assertTrue(m.hold("q1", "t", gemma))
        assertFalse(m.markPhoneOnlyReply("t", "a2", setOf("not-phone-only")))
        assertTrue(m.markPhoneOnlyReply("t", "a2", setOf("q1", "not-phone-only")))
    }

    /** H1: a store fault (a row the transcript lost and the store kept) refuses every write — no prune drops that row's mark. */
    @Test fun aStoreFaultRefusesEveryWrite() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        val before = storage.v
        m.storeFault()
        assertTrue(m.unreadable)
        m.deleted("t") { false }
        assertFalse(m.hold("q2", "u", gemma))
        assertEquals("nothing changed", before, storage.v)
        assertFalse("memory only: the next launch reads the store", HeldSendMachine(storage).unreadable)
    }

    /**
     * protects: with holding off and nothing held or marked, a delete that fails or a read off the main thread takes nothing from the chats: it is logged once, and no request loses
     * its history or tools (2026-12-27). With a hold, a mark, a latch or a key that can't be read there, it closes as before.
     */
    @Test fun aFaultWithNothingHeldClosesNothing() {
        val faults = mapOf<String, (HeldSendMachine) -> Unit>("a delete that failed" to { it.storeFault() }, "a read off main" to { m -> m.onMain = { false }; m.phoneOnly("t"); m.unreadable; m.onMain = { true } })
        val held = FillingStorage().also { HeldSendMachine(it).hold("q1", "t", gemma) }.v!!
        for ((name, fault) in faults) {
            val said = ArrayList<String>(); val storage = FillingStorage(); val m = HeldSendMachine(storage, mayHold = false).also { it.log = said::add }
            fault(m); assertFalse(name, m.unreadable); assertEquals(name, 1, said.size); assertNull(storage.v); assertFalse(storage.latched)
            for ((what, set) in mapOf<String, FillingStorage.() -> Unit>("a hold" to { v = held }, "a key of no known shape" to { v = "{\"x\":1}" }, "no JSON" to { v = "?" }, "a latch" to { latch = HeldSendMachine.LATCH_FAILED }, "a latch that can't be read" to { latchReadFails = true })) {
                val there = FillingStorage().apply(set); val n = HeldSendMachine(there, mayHold = false); fault(n); there.latchReadFails = false; there.latch = null; there.v = null
                assertTrue("$name, $what", n.unreadable) }
            assertTrue("$name, holding on", HeldSendMachine(FillingStorage()).also(fault).unreadable)
        }
    }

    /** F4 (the Fable check of the composer tip): a delete-all that succeeds clears "unreadable for this process", and its save runs. */
    @Test fun aDeleteAllClearsAStoreFault() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        m.storeFault()
        assertTrue(m.unreadable)
        m.afterDeleteAll(wiping = setOf("t"), survivors = emptySet())
        assertFalse("cleared, as the line promises", m.unreadable)
        assertNull("its save ran", HeldSendMachine(storage).held("t", gemma))
        assertTrue(m.hold("q2", "u", gemma))
    }

    /** F4: a delete-all that leaves a chat keeps the fault (the row it guards may be in that chat). */
    @Test fun aDeleteAllThatLeavesAChatKeepsAStoreFault() {
        val m = HeldSendMachine(FillingStorage())
        assertTrue(m.hold("q1", "t", gemma))
        m.storeFault()
        m.afterDeleteAll(wiping = setOf("t"), survivors = setOf("u"))
        assertTrue(m.unreadable)
    }

    /** F5: a turn's end whose write is refused fails closed — the hold it couldn't end is never released again here. */
    @Test fun aRefusedTurnCompletedFailsClosed() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        storage.armFails = true
        m.turnCompleted("t", gemma, carried = setOf("q1"))
        storage.armFails = false
        assertTrue(m.unreadable)
        assertNull("no second release", m.release("t", gemma, installed = { true }, exists = { true }))
    }

    /**
     * M2 (the maintainer's call, 2026-12-19): a turn's end whose write is refused leaves the hold on disk. The end itself goes
     * in the latch file (END), and the next launch applies it — that hold ends, every mark untouched — and the latch comes
     * down: never released to the phone again, and nothing latched for good.
     */
    @Test fun aRefusedTurnEndIsAppliedAtTheNextLaunch() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma)); assertTrue(m.hold("q9", "w", gemma))
        storage.armFails = true
        m.turnCompleted("t", gemma, carried = emptySet(), answered = setOf("q1"))
        storage.armFails = false
        assertTrue("the end is recorded: ${storage.latch}", storage.latch!!.startsWith(HeldSendMachine.END))
        assertTrue("this process fails closed", m.unreadable)
        val launch2 = HeldSendMachine(storage)
        assertFalse("applied, and the latch is down", launch2.unreadable)
        assertFalse(storage.latched)
        assertNull("that hold ended", launch2.held("t", gemma))
        assertNull(launch2.release("t", gemma, installed = { true }, exists = { true }))
        assertTrue("marks untouched", "q1" in launch2.phoneOnly("t"))
        assertNotNull("another chat's hold untouched", launch2.held("w", gemma))
    }

    /**
     * M2, a full disk: every latch write throws, so nothing of the refused end is durable. The next launch still never
     * releases a question that already has a completed phone reply; and nothing in memory was written anywhere.
     */
    @Test fun aRefusedTurnEndOnAFullDiskIsStillNeverReleasedForAnAnsweredQuestion() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        val before = storage.v
        storage.full = true
        m.turnCompleted("t", gemma, carried = emptySet(), answered = setOf("q1"))
        storage.full = false
        assertEquals(before, storage.v); assertFalse("nothing durable could be written", storage.latched)
        assertTrue(m.unreadable)
        val launch2 = HeldSendMachine(storage)
        assertNotNull("the hold is still on disk", launch2.held("t", gemma))
        assertNull("answered on the phone: never released again", launch2.release("t", gemma, installed = { true }, exists = { true }, answered = { it == "q1" }))
    }

    /** M2: a memory-only fault (storeFault, an off-Main access) writes nothing durable. */
    @Test fun aMemoryOnlyFaultWritesNothing() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        val before = storage.v
        m.storeFault()
        m.onMain = { false }; m.phoneOnly("t"); m.unreadable
        assertEquals(before, storage.v); assertFalse(storage.latched)
    }

    /** L1: a read off Main fails closed too (unreadable), and writes no latch. */
    @Test fun aReadOffMainFailsClosed() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        m.onMain = { false }
        assertTrue(m.unreadable)
        assertFalse(storage.latched)
    }

    /** F5: a release put back (unrelease) whose write is refused fails closed: the hold is not lost silently. */
    @Test fun aRefusedUnreleaseFailsClosed() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        assertNotNull(m.release("t", gemma, installed = { true }, exists = { true }))
        storage.armFails = true
        m.unrelease("t")
        storage.armFails = false
        assertTrue("not silent: unreadable for this process", m.unreadable)
    }

    /** F5: a release ended by a gate (endRelease) whose write is refused fails closed. */
    @Test fun aRefusedEndReleaseFailsClosed() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        assertNotNull(m.release("t", gemma, installed = { true }, exists = { true }))
        storage.armFails = true
        m.endRelease("t")
        storage.armFails = false
        assertTrue(m.unreadable)
    }

    /** F6: an arm is rolled forward only when whole — version, id and a value carrying that id; anything else is latched. */
    @Test fun anArmThatIsNotWholeIsNeverRolledForward() {
        val good = FillingStorage().also { HeldSendMachine(it).hold("q1", "t", gemma) }.v!!
        val other = FillingStorage().also { HeldSendMachine(it).hold("q2", "u", gemma) }.v!!
        val wid = Regex("\"wid\":\"([^\"]+)\"").find(other)!!.groupValues[1]
        fun quoted(raw: String) = kotlinx.serialization.json.JsonPrimitive(raw).toString()
        for ((name, arm) in listOf(
            "another version" to """{"v":2,"wid":"$wid","raw":${quoted(other)}}""",
            "no version" to """{"wid":"$wid","raw":${quoted(other)}}""",
            "a value carrying another id" to """{"v":1,"wid":"not-$wid","raw":${quoted(other)}}""",
            "a value that doesn't decode" to """{"v":1,"wid":"$wid","raw":"{\"held\":"}""",
            "an id with no value" to """{"v":1,"wid":"$wid","raw":null}""",
            "a value with no id" to """{"v":1,"wid":null,"raw":${quoted(other)}}""",
            "torn" to """{"v":1,"wid":"$wid","ra""",
        )) {
            val storage = FillingStorage().apply { v = good; latch = HeldSendMachine.ARM + arm }
            val m = HeldSendMachine(storage)
            assertTrue("$name: latched", m.unreadable)
            assertEquals("$name: never rolled forward", good, storage.v)
        }
        // the control: the same arm, whole, rolls forward
        val storage = FillingStorage().apply { v = good; latch = HeldSendMachine.ARM + """{"v":1,"wid":"$wid","raw":${quoted(other)}}""" }
        assertFalse(HeldSendMachine(storage).unreadable)
        assertEquals(other, storage.v)
    }

    /** L1 (the latch-generation round): a refused hold is forgotten (iOS forgetRefusedHold) — never written later as a ghost hold. */
    @Test fun aRefusedHoldIsNotWrittenLater() {
        val storage = LatchStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        storage.failing = true
        assertFalse(m.hold("q2", "u", gemma))
        storage.failing = false
        assertTrue("a later write", m.hold("q3", "v", gemma))
        val relaunched = HeldSendMachine(storage)
        assertNull("no ghost hold", relaunched.held("u", gemma))
        assertFalse("q2" in relaunched.phoneOnly("u"))
        assertNotNull(relaunched.held("v", gemma))
    }

    /** L2 (the latch-generation round): delete-all clears an inherited latch, and this process's own later failure then heals by a full write. */
    @Test fun afterDeleteAllThisProcessesOwnFailureHealsByAFullWrite() {
        val storage = LatchStorage()
        storage.latch = HeldSendMachine.LATCH_FAILED   // an earlier process's failure
        val m = HeldSendMachine(storage)
        assertTrue(m.unreadable)
        m.forgetAll()
        assertFalse(storage.latched)
        assertTrue(m.hold("q1", "t", gemma))
        storage.failing = true; m.keep("t", "q1"); storage.failing = false
        assertTrue(m.unreadable)
        assertTrue(m.hold("q3", "v", gemma))
        assertFalse("this process's own failure, carried by the full write", storage.latched)
        assertTrue("q1" in HeldSendMachine(storage).keptOnPhone("t"))
    }

    /**
     * L3 (the latch-generation round): a latch that can't be read stops every write; once it reads, an earlier process's failure there is
     * inherited — this process's own full write never takes it down. (The read that threw is not itself inherited:
     * counterexample F.)
     */
    @Test fun aLatchThatCantBeReadStopsWritesAndAnEarlierFailureIsInherited() {
        var readFails = true
        val storage = object : HeldSendMachine.Storage {
            var v: String? = null; var failing = false; var latch: String? = HeldSendMachine.LATCH_FAILED   // an earlier process's
            override fun read() = v
            override fun write(json: String?): Boolean { if (failing) return false; v = json; return true }
            override fun readLatch(): String? { if (readFails) throw java.io.IOException("unreadable"); return latch }
            override fun writeLatch(value: String?) { latch = value }
        }
        val m = HeldSendMachine(storage)
        assertTrue(m.unreadable)
        storage.failing = true; m.hold("q1", "t", gemma); storage.failing = false
        readFails = false
        m.hold("q2", "u", gemma)
        assertEquals("the earlier process's failure stays", HeldSendMachine.LATCH_FAILED, storage.latch)
        assertTrue(HeldSendMachine(storage).unreadable)
    }

    /** L1: a reported failure carries no generation: it never clears by the safe exit, across restarts. */
    @Test fun aReportedFailureStaysLatchedAcrossRestarts() {
        val storage = LatchStorage()
        val m = HeldSendMachine(storage)
        m.hold("q1", "t", gemma)
        storage.failing = true; m.keep("t", "q1"); storage.failing = false
        assertEquals(HeldSendMachine.LATCH_FAILED, storage.latch)
        repeat(3) { assertTrue(HeldSendMachine(storage).unreadable) }
    }

    /**
     * Parity with iOS: a reported failure clears in the SAME process once a later write of the whole in-memory state
     * succeeds — that write carries every mark the failed one held, so they are on disk.
     */
    @Test fun aLaterFullWriteInTheSameProcessClearsAReportedFailure() {
        val storage = LatchStorage()
        val m = HeldSendMachine(storage)
        m.hold("q1", "t", gemma)
        storage.failing = true; m.keep("t", "q1"); storage.failing = false
        assertTrue(storage.latched); assertTrue(m.unreadable)
        assertTrue(m.hold("q3", "u", gemma))
        assertFalse("the full write landed: the latch came down", storage.latched)
        assertFalse(m.unreadable)
        val relaunched = HeldSendMachine(storage)
        assertFalse(relaunched.unreadable)
        assertTrue("the failed write's mark is on disk", "q1" in relaunched.keptOnPhone("t"))
        assertTrue("q3" in relaunched.phoneOnly("u"))
    }

    /** ...and a kill before that later write: the latch found at launch never clears by a write of the new process. */
    @Test fun aKillBeforeTheLaterFullWriteStaysLatchedAfterARestart() {
        val storage = LatchStorage()
        val m = HeldSendMachine(storage)
        m.hold("q1", "t", gemma)
        storage.failing = true; m.keep("t", "q1"); storage.failing = false
        val relaunched = HeldSendMachine(storage)   // killed before any later write
        assertTrue(relaunched.unreadable)
        relaunched.hold("q3", "u", gemma)
        assertTrue("what the failed write meant died with its process", storage.latched)
        assertTrue(relaunched.unreadable)
        assertTrue(HeldSendMachine(storage).unreadable)
    }

    /**
     * I2: delete-all clears the latch only after saving the WHOLE state the machine means to hold: the reply mark whose
     * write failed, in a chat made during the wipe, is on disk after delete-all and a restart.
     */
    @Test fun deleteAllSavesAMarkWhoseWriteFailed() {
        val storage = LatchStorage()
        val m = HeldSendMachine(storage)
        m.hold("q1", "a", gemma)
        m.hold("q2", "new", gemma)   // a chat made during the wipe
        storage.failing = true; m.keep("new", "q2"); storage.failing = false
        assertTrue(m.unreadable)
        m.afterDeleteAll(wiping = setOf("a"), survivors = emptySet())
        assertFalse("cleared after the save", storage.latched)
        val relaunched = HeldSendMachine(storage)
        assertTrue("the mark is on disk: ${relaunched.keptOnPhone("new")}", "q2" in relaunched.keptOnPhone("new"))
        assertNull(relaunched.held("a"))
    }

    /**
     * I3 (the maintainer's call, 2026-12-19): an access off the thread the machine is confined to is refused and fails closed —
     * unreadable for this process, logged once — in every build; it never crashes.
     */
    @Test fun anAccessOffTheConfinedThreadFailsClosed() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        assertTrue(m.hold("q1", "t", gemma))
        val logged = mutableListOf<String>()
        m.log = { logged += it }
        m.onMain = { false }
        val before = storage.v
        assertFalse("refused", m.hold("q2", "u", gemma))
        assertTrue(m.unreadable)
        m.phoneOnly("t"); m.markPhoneOnlyReply("t", "a2", setOf("q1"))
        assertEquals("nothing written", before, storage.v)
        assertEquals("logged once: $logged", 1, logged.size)
        m.onMain = { true }
        assertTrue("for this process", m.unreadable)
        assertNull("no release", m.release("t", gemma, installed = { true }, exists = { true }))
        assertFalse("memory only: the next launch reads the store", HeldSendMachine(storage).unreadable)
    }

    /** Item 3: delete-all clears the latch only after its write succeeded; a forget that failed leaves it on. */
    @Test fun deleteAllClearsTheLatchOnlyAfterAWriteThatSucceeded() {
        val storage = FillingStorage()
        val m = HeldSendMachine(storage)
        m.hold("q1", "a", gemma)
        storage.crashOnWrite = true; m.keep("a", "q1"); storage.crashOnWrite = false
        assertTrue(m.unreadable)
        val failing = object : HeldSendMachine.Storage by storage { override fun write(json: String?) = false }
        val f = HeldSendMachine(failing)
        f.afterDeleteAll(wiping = setOf("a"), survivors = emptySet())
        assertTrue("the forget failed: still latched", storage.latched)
        HeldSendMachine(storage).afterDeleteAll(wiping = setOf("a"), survivors = emptySet())
        assertFalse("it succeeded: cleared", storage.latched)
    }

    /** Fable info (b): delete-all with the latch on keeps a hold made in a new chat during the wipe, and clears the latch. */
    @Test fun deleteAllWithTheLatchKeepsANewChatsHold() {
        val storage = LatchStorage()
        val m = HeldSendMachine(storage)
        m.hold("q1", "a", gemma)
        storage.failing = true; m.keep("a", "q1"); storage.failing = false
        assertTrue(m.unreadable)
        m.hold("q2", "new", gemma)   // made while the wipe ran
        m.afterDeleteAll(wiping = setOf("a"), survivors = emptySet())
        assertEquals(listOf("q2"), m.held("new")?.messageIDs)
        assertNull(m.held("a"))
        assertFalse("every wiped chat gone: the latch clears", m.unreadable)
    }

    /** Final lows, 7: both branches of delete-all's after step (was MainActivity's lambda). */
    @Test fun afterDeleteAllBothBranches() {
        val m = machine()
        m.hold("q1", "a", gemma); m.hold("q3", "new", gemma)
        m.afterDeleteAll(wiping = setOf("a"), survivors = emptySet())
        assertNull("the wiped chat", m.held("a"))
        assertNotNull("readable: forget, never forgetAll — a hold made during the wipe survives", m.held("new"))
        val storage = MemoryStorage().also { it.value = "{not json" }
        val u = machine(storage)
        u.afterDeleteAll(wiping = setOf("a"), survivors = setOf("a"))
        assertEquals("a chat survived: the unreadable key stays", "{not json", storage.value)
        u.afterDeleteAll(wiping = setOf("a"), survivors = emptySet())
        assertNull("unreadable and every chat gone: the raw key goes", storage.value)
    }

    /** Review of the pin-refusal round, item 7: delete-all forgets the chats it wiped, never a hold made in a new chat while it ran. */
    @Test fun deleteAllForgetsOnlyTheWipedChats() {
        val m = machine()
        m.hold("q1", "a", gemma); m.hold("q2", "b", gemma)
        m.hold("q3", "new", gemma)   // made during the wipe
        m.forget(setOf("a", "b"))
        assertNull(m.held("a")); assertNull(m.held("b"))
        assertEquals(listOf("q3"), m.held("new")?.messageIDs)
    }

    /** the review's parity round, 5: on the in-memory stand-in (the store failed to open) no cleanup and no release runs. */
    @Test fun aStandInStoreRunsNoCleanupOrRelease() {
        val storage = MemoryStorage(); val m = machine(storage)
        m.hold("q1", "t", gemma)
        val before = storage.value
        m.standIn = true
        m.deleted("t") { false }; m.forget(setOf("t")); m.forgetAll()
        assertNull(m.release("t", gemma, installed = { true }, exists = { true }))
        assertEquals("the marks stay as the disk store last had them", before, storage.value)
        assertEquals(setOf("q1"), m.phoneOnly("t"))
    }

    /** review / iOS: nothing is released once the key has gone bad, even a hold written before. */
    @Test fun noReleaseFromAnUnreadableKey() {
        val storage = MemoryStorage(); val m = machine(storage)
        m.hold("q1", "t", gemma)
        storage.value = storage.value!!.dropLast(3)
        assertNull(m.release("t", gemma, installed = { true }, exists = { true }))
        assertTrue(m.unreadable)
    }

    @Test fun aReleaseCarriesItsWholeHold() {
        val m = machine()
        m.hold("q1", "t", gemma); m.hold("q2", "t", gemma); m.hold("q3", "t", gemma)
        val r = m.release("t", gemma, installed = { true }, exists = { it != "q2" })!!
        assertEquals("q3", r.messageID)
        assertEquals("only the ones still in the chat", listOf("q1", "q3"), r.messageIDs)
    }

    /**
     * Item 2: a reply written over an unanswered phone-only question is phone-only too, and clears with it — answered, or
     * deleted; a re-saved question carries its replies' links.
     */
    @Test fun aPhoneOnlyReplyClearsWithItsQuestion() {
        val storage = MemoryStorage()
        val m = machine(storage)
        m.hold("q1", "t", gemma)
        m.markPhoneOnlyReply("t", "a2", setOf("q1", "not-phone-only"))
        assertEquals(setOf("q1", "a2"), m.phoneOnly("t"))
        assertEquals("a relaunch keeps it", setOf("q1", "a2"), machine(storage).phoneOnly("t"))
        m.markPhoneOnly("t", "q1b", gemma, from = "q1")   // a retry re-saves q1 as q1b
        m.deleted("t") { it != "q1" }
        assertEquals(setOf("q1b", "a2"), m.phoneOnly("t"))
        m.phoneAnswered("t", setOf("q1b"))
        assertTrue("answered on the phone: the reply clears with it", m.phoneOnly("t").isEmpty())
        m.hold("q3", "t", gemma); m.markPhoneOnlyReply("t", "a4", setOf("q3"))
        m.deleted("t") { it != "q3" }
        assertTrue("its question deleted: the reply clears", m.phoneOnly("t").isEmpty())
        m.markPhoneOnlyReply("t", "a5", setOf("gone"))
        assertTrue("no phone-only question: no mark", m.phoneOnly("t").isEmpty())
    }
}
