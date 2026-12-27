// ports: teemoonTests/HeldSendTests.swift @ iOS port pending (1.2.2) (the formal check's rules, on the view model)
//
// The maintainer's formal check of the iOS held send (2026-12-18) found sequences the round-3 port let through. Each test here replays
// one on the view model and the app's one machine, red on the round-3 code:
//   1. never off the phone: a release goes to the held phone model only, re-checked where the turn reads its provider;
//   2. released at most once, and any turn that asks the held question — the user's own retry of it too — ends the hold;
//   3. a cancelled, deleted or failed download ends that model's holds: never sent later, shown as not sent with a retry;
//   4. one release at a time, never while a turn is live in any chat; two chats shown in turn don't pre-empt each other;
//   5. a hold whose messages are gone is dropped at once, and "is ready — sending" clears when the send doesn't go;
//   6. nothing about a held message leaves the phone before its release.
package ai.teemoon.app

import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.HeldSendMachine
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.LocalModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HeldSendRulesTest {
    private val dispatcher = StandardTestDispatcher()
    // the near.ai asks here read the preview model's tier: a tier another class recorded in the process-wide catalog cache
    // (ExpertPresentationTest's TEE_OWN) made it confidential and raised no ask — 13 cases failed run after it (lows4)
    @Before fun up() { Dispatchers.setMain(dispatcher); ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = false; ai.teemoon.providers.NearAIModelCatalog.resetTierCache() }
    @After fun down() { Dispatchers.resetMain(); ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = null }

    private val gemmaModel = LocalModelCatalog.all[0]
    private val gemma = gemmaModel.id
    private val phone = Provider.local(gemmaModel)

    class Storage : HeldSendMachine.Storage { var v: String? = null; override fun read() = v; override fun write(json: String?): Boolean { v = json; return true } }

    /** Every request that reaches a transport, with the place it was built for: the wire, as far as a test can see it. */
    private class Wire {
        val sent = mutableListOf<Pair<String, String?>>()   // place id, the asked question
        /** Every user turn's text on each request, in order: the history a place was sent. */
        val histories = mutableListOf<List<String>>()
        /** The tools each request carried. */
        val tools = mutableListOf<List<Tool>>()
        /** Every request's whole transcript, assistant turns too (role to text), system prompt left out. */
        val transcripts = mutableListOf<List<Pair<String, String>>>()
        /** Places whose requests go out sealed (the transport's report says so), as near.ai's do. */
        val sealedPlaces = mutableSetOf<String>()
        /** The next requests' replies, in order; "an answer" when empty. */
        val replies = ArrayDeque<String>()
        val gates = ArrayDeque<CompletableDeferred<Unit>>()
        fun transport(place: Provider) = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                sent += place.id to (messages.lastOrNull { it["role"] == "user" }?.get("content") as? String)
                histories += messages.filter { it["role"] == "user" }.map { it["content"].toString() }
                transcripts += messages.filter { it["role"] != "system" }.map { it["role"].toString() to it["content"].toString() }
                this@Wire.tools += tools
                gates.removeFirstOrNull()?.await()
                scripted.removeFirstOrNull()?.let { return it(onPartial) }
                failWith?.let { failWith = null; throw it }
                if (failNext > 0) { failNext--; throw java.io.IOException("the cloud dropped the turn") }
                if (cutNext > 0) { cutNext--; onPartial("an ans"); return TurnResult(content = "an ans", finishReason = "length", wasTruncated = true) }
                val reply = replies.removeFirstOrNull() ?: "an answer"
                onPartial(reply)
                return TurnResult(content = reply, report = ai.teemoon.inference.TurnReport(isE2eeActive = place.id in sealedPlaces))
            }
        }
        /** The next requests' scripted outcomes, in order, before anything else (a tool round, then a refusal). */
        val scripted = ArrayDeque<suspend ((String) -> Unit) -> TurnResult>()
        /** The next request throws this (a refused gateway pin, say). */
        var failWith: Throwable? = null
        /** The next n requests fail after they reached the wire (a failed cloud turn: the error card and its retry). */
        var failNext = 0
        /** The next n requests are cut off (finish_reason length): the reply did not complete. */
        var cutNext = 0
        /** Every title request's text, as it reached the title transport. */
        val titleTexts = mutableListOf<String>()
        fun titleTransport() = object : GenerationTransport {
            override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                titleTexts += messages.joinToString("\n") { it["content"].toString() }
                return TurnResult(content = "a title")
            }
        }
        val texts get() = sent.map { it.second }
        /** Title requests asked for, by place: a title carries the first question. */
        val titles = mutableListOf<String>()
    }

    private class Place(var current: Provider?)

    /**
     * The wall clock, never the same millisecond twice: a reply's id is its turn's millisecond (MessageIds.reply), and under
     * load two turns of one test started in one millisecond and the second reply took the first's row (flaky m1, sp6, review9).
     */
    private fun ticking(): () -> Long { var last = 0L; return { maxOf(System.currentTimeMillis(), last + 1).also { last = it } } }

    private fun vm(dao: FakeChatDao, machine: HeldSendMachine, wire: Wire, place: Place, thread: String = "t", now: (() -> Long)? = null, anyTurnLive: () -> Boolean = { false },
                   images: Boolean = false, groundingKey: () -> String? = { null }, titles: Boolean = false,
                   phonePlace: (String) -> Provider? = { id -> if (id == gemma) phone else null }, phoneCanRun: ((String) -> Boolean)? = null,
                   session: ai.teemoon.confidential.ConfidentialSession? = null, isDeleted: () -> Boolean = { false }) =
        ChatViewModel(repo = ChatRepository(dao), threadId = thread, provider = { place.current },
            makeTransport = { p, _, _, _, _, _, _ -> wire.transport(p) }, heldSends = machine, anyTurnLive = anyTurnLive, phonePlace = phonePlace,
            phoneCanRun = phoneCanRun ?: { true }, session = session, isDeleted = isDeleted,
            makeTitleTransport = { p, _ -> wire.titles += p.id; if (titles) wire.titleTransport() else null },
            now = now ?: ticking(), groundingKey = groundingKey,
            imageBytes = if (images) ({ ByteArray(4) }) else ({ null }))

    private fun dao(vararg threads: String = arrayOf("t")) = FakeChatDao().also { d -> threads.forEach { d.threads += ThreadEntity(id = it, title = null, timestamp = 0) } }
    private fun FakeChatDao.roles(t: String = "t") = messages.filter { it.threadId == t }.sortedBy { it.timestamp }.map { it.role }

    // 1. Never off the phone

    /** The screen's release check runs on a stale composition: it says gemma while the active place is already a cloud one. */
    @Test fun rule1_aReleaseIsNotTakenWhenTheActivePlaceIsNotTheHeldPhoneModel() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        place.current = Provider.fireworks
        assertNull("the active place is the cloud: nothing is released", vm.takeHeldRelease(gemma) { true })
        assertNull("nothing waits to send on the cloud: no line (security review 2026-12-18, item 4)", vm.heldLine(null))
        place.current = phone
        assertEquals("back on gemma, it waits again", "sends when gemma is ready", vm.heldLine(null))
        assertTrue(wire.sent.isEmpty())
    }

    /** The place changes between the release and the turn: the turn reads its provider, finds the cloud, and sends nothing. */
    @Test fun rule1_aSwitchBetweenReleaseAndSendSendsNothingAndKeepsTheHold() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        val release = vm.takeHeldRelease(gemma) { true }
        assertNotNull(release)
        place.current = Provider.fireworks   // the user picked a cloud model as the file landed
        vm.retryHeld(release!!.messageID); advanceUntilIdle()
        assertTrue("never off the phone: ${wire.sent}", wire.sent.isEmpty())
        assertEquals("the question stays, with no reply row", listOf("user"), vm.state.value.messages.map { it.role })
        assertEquals(listOf("user"), dao.roles())
        assertNotNull("the hold is kept for gemma", machine.held("t"))
        assertNull("no waiting line while the cloud is active", vm.heldLine(null))
        assertFalse(vm.state.value.needsPlace)
        // back on gemma, it goes — on gemma
        place.current = phone
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        assertEquals(listOf(phone.id to "held question"), wire.sent)
    }

    // 2. Released at most once; any turn that asks the held question ends the hold

    @Test fun rule2_theErrorCardRetryOfTheHeldQuestionEndsTheHold() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        vm.retryLastTurn(); advanceUntilIdle()
        assertEquals(1, wire.sent.size)
        assertNull("the retry asked it: it must not go again when the file lands", vm.takeHeldRelease(gemma) { true })
        assertNull(machine.held("t"))
        assertEquals(1, wire.sent.size)
    }

    @Test fun rule2_theSearchOffRetryOfTheHeldQuestionEndsTheHold() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        vm.disableWebSearchAndRetry(); advanceUntilIdle()
        assertEquals(1, wire.sent.size)
        assertNull(vm.takeHeldRelease(gemma) { true })
    }

    @Test fun rule2_aReleaseIsTakenOnce() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        val release = vm.takeHeldRelease(gemma) { true }!!
        assertNull(vm.takeHeldRelease(gemma) { true })
        vm.retryHeld(release.messageID); advanceUntilIdle()
        vm.retryHeld(release.messageID); advanceUntilIdle()   // a second call for the same release: the user's own retry would be gated, this is not one
        assertNull(vm.takeHeldRelease(gemma) { true })
        assertEquals(listOf<String?>("held question"), wire.texts.take(1))
    }

    // 3. A stopped download ends its holds

    @Test fun rule3_aStoppedDownloadEndsTheHoldAndALaterDownloadNeverSendsIt() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        // cancelled, failed, or its file deleted: the job is gone and the file is not on the phone
        machine.downloadsChanged(running = emptySet()) { false }
        vm.showEndedHold()
        assertNull("the line goes", vm.heldLine(0.5))
        assertEquals("shown as not sent, with the ordinary retry", FirstRunCopy.STOPPED, vm.state.value.error)
        // a later download lands: the old question is never sent by itself
        machine.downloadsChanged(running = setOf(gemma)) { false }
        machine.downloadsChanged(running = emptySet()) { true }
        assertNull(vm.takeHeldRelease(gemma) { true })
        advanceUntilIdle()
        assertTrue(wire.sent.isEmpty())
        // the user's own retry asks it, and the not-sent state goes
        vm.retryLastTurn(); advanceUntilIdle()
        assertEquals(listOf<String?>("held question"), wire.texts)
        assertNull(machine.ended("t"))
    }

    // 4. One release at a time, never while a turn is live

    @Test fun rule4_twoChatsShownInTurnDoNotPreemptEachOther() = runTest(dispatcher) {
        val dao = dao("a", "b"); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vms = mutableMapOf<String, ChatViewModel>()
        val live = { vms.values.any { it.state.value.isStreaming } }
        val a = vm(dao, machine, wire, place, thread = "a", anyTurnLive = live).also { vms["a"] = it }
        val b = vm(dao, machine, wire, place, thread = "b", anyTurnLive = live).also { vms["b"] = it }
        a.hold("asked in a", gemma); b.hold("asked in b", gemma); advanceUntilIdle()
        val gate = CompletableDeferred<Unit>().also { wire.gates += it }
        a.retryHeld(a.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        assertTrue(a.state.value.isStreaming)
        assertNull("b is shown while a's release is live: it waits", b.takeHeldRelease(gemma) { true })
        assertEquals("gemma is ready — sending", a.heldLine(null))
        assertEquals("b still waits", "sends when gemma is ready", b.heldLine(null))
        val before = b.heldRevision.value
        gate.complete(Unit); advanceUntilIdle()
        assertFalse(a.state.value.isStreaming)
        assertNull("a's turn ended: its line goes without its screen", a.heldLine(null))
        assertNotEquals("a's turn ending re-keys b's release check", before, b.heldRevision.value)
        assertNotNull("now b goes", b.takeHeldRelease(gemma) { true })
    }

    @Test fun rule4_noReleaseWhileATurnIsLiveInAnotherChat() = runTest(dispatcher) {
        val dao = dao("a", "b"); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vms = mutableMapOf<String, ChatViewModel>()
        val live = { vms.values.any { it.state.value.isStreaming } }
        val a = vm(dao, machine, wire, place, thread = "a", anyTurnLive = live).also { vms["a"] = it }
        val b = vm(dao, machine, wire, place, thread = "b", anyTurnLive = live).also { vms["b"] = it }
        b.hold("asked in b", gemma); advanceUntilIdle()
        val gate = CompletableDeferred<Unit>().also { wire.gates += it }
        a.send("an ordinary turn in a"); advanceUntilIdle()
        assertTrue(a.state.value.isStreaming)
        assertNull("never while a turn is live in any chat", b.takeHeldRelease(gemma) { true })
        gate.complete(Unit); advanceUntilIdle()
        assertNotNull(b.takeHeldRelease(gemma) { true })
    }

    // 5. Gone messages, and a send that doesn't go

    @Test fun rule5_aHoldWhoseMessagesAreGoneIsDroppedAtOnce() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        vm.threadDeleted(); advanceUntilIdle()
        // L-4 (the Fable check of the durable-delete tip): the tap drops nothing — the hold goes when the chat's delete has
        // succeeded (MainActivity's `after`: forget); meanwhile nothing is released from a chat whose delete was tapped
        assertNotNull("kept until the delete succeeds", machine.held("t"))
        assertNull("but never released", vm.takeHeldRelease(gemma) { true })
        machine.forget(setOf("t"))
        assertTrue("dropped once the delete succeeded", machine.all.isEmpty())
        val other = HeldSendMachine(Storage())
        other.hold("q", "elsewhere", gemma)
        other.forget(setOf("elsewhere"))
        assertTrue("a chat deleted from the list drops its hold", other.all.isEmpty())
        // a read prunes nothing (the maintainer's design call, 2026-12-19): the store no longer having the held message drops
        // its hold at the launch sweep (or when its delete is durable), never at a chat's read
        val restored = HeldSendMachine(Storage()).apply { hold("q-gone", "t2", gemma) }
        val vm2 = vm(dao("t2"), restored, wire, place, thread = "t2")
        vm2.restore(listOf(ai.teemoon.chat.MessageEntity(id = "other", threadId = "t2", role = "user", content = "x", timestamp = 1)))
        assertNotNull("a read drops nothing", restored.held("t2"))
        restored.dropOrphans(restored.markedRows(), mapOf("t2" to setOf("other")))
        assertNull("the launch sweep does", restored.held("t2"))
    }

    /** The released turn refuses before it starts (photos to a place that can't see them): "is ready — sending" goes. */
    @Test fun rule5_theSendingLineClearsWhenTheSendDoesNotGo() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place, images = true)
        val photo = ai.teemoon.app.imaging.ImageDecodeFrame.Decoded("image/jpeg", 2, 2, ByteArray(4), ByteArray(2))
        vm.hold("what is this", gemma, listOf(photo)); advanceUntilIdle()
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        assertTrue(wire.sent.isEmpty())
        assertFalse(vm.state.value.isStreaming)
        assertNull("nothing is sending", vm.heldLine(null))
    }

    // 6. Nothing leaves the phone before release

    @Test fun rule6_aHeldMessageReachesNoTransportBeforeItsRelease() = runTest(dispatcher) {
        val dao = dao(); val storage = Storage(); val machine = HeldSendMachine(storage); val wire = Wire(); val place = Place(phone)
        var titles = 0
        val vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { place.current },
            makeTransport = { p, _, _, _, _, _, _ -> wire.transport(p) }, heldSends = machine,
            makeTitleTransport = { _, _ -> titles += 1; null })
        vm.hold("private question", gemma); advanceUntilIdle()
        place.current = Provider.fireworks
        vm.retryDroppedTitle(); advanceUntilIdle()
        assertNull(vm.takeHeldRelease(gemma) { true })
        place.current = phone
        assertNull("not installed yet", vm.takeHeldRelease(gemma) { false })
        advanceUntilIdle()
        assertTrue(wire.sent.isEmpty())
        assertEquals(0, titles)
        assertFalse("the persisted hold holds ids, never the text", storage.v?.contains("private") ?: false)
    }

    // The id fix

    /** Two holds in one millisecond: each question its own id and row (MessageIds.question is the millisecond). */
    @Test fun twoHoldsInOneMillisecondGetTwoMessages() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, machine, wire, place, now = { 1_000L })
        vm.hold("first", gemma); vm.hold("second", gemma); advanceUntilIdle()
        val ids = vm.state.value.messages.map { it.id }
        assertEquals(2, ids.toSet().size)
        assertEquals(listOf("first", "second"), dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp }.map { it.content })
        assertEquals(ids, machine.held("t")!!.messageIDs)
    }

    /**
     * The release asked in the same millisecond as the holds: the re-asked question's id (MessageIds.question(start)) was
     * the first held question's, and its write replaced that row — the first question was gone from the store.
     */
    @Test fun aReleaseInTheHoldsMillisecondKeepsEveryQuestion() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, machine, wire, place, now = { 1_000L })
        vm.hold("first", gemma); vm.hold("second", gemma); advanceUntilIdle()
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        assertEquals(listOf<String?>("second"), wire.texts)
        assertEquals(setOf("first", "second", "an answer"), dao.messages.filter { it.threadId == "t" }.map { it.content }.toSet())
        assertEquals(3, dao.messages.count { it.threadId == "t" })
        assertEquals(3, vm.state.value.messages.map { it.id }.toSet().size)
    }

    // The security review of the six-rules round (2026-12-18). Each red on the six-rules round.

    /**
     * Item 2: the image model's second download (same id, its NPU bundle already runs). The composer asked "running phone
     * download?" to hold, the release "is the device catalog's file there?" (the NPU file: yes), so the question was held
     * and released at once into the download gate, which ate it. One predicate: a runnable model never holds, and no
     * release is taken while its model is still arriving.
     */
    @Test fun review2_aModelThatAlreadyRunsNeverHoldsAndNothingIsReleasedWhileItArrives() = runTest(dispatcher) {
        val runs = { id: String -> id == gemma }   // AppState.heldModelRunnable: the NPU bundle is there
        val secondDownload = ai.teemoon.chat.Arrival("gemma 4 e2b", 0.2, ai.teemoon.chat.Arrival.Kind.PHONE)
        assertFalse("runnable: the composer does not hold", HeldSendMachine.canHold(secondDownload, gemma, runs))
        // a hold made while the model did not run yet (the first download), its release asked while a download of it runs
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        assertNull("still arriving: not taken", vm.takeHeldRelease(gemma, downloading = true, installed = runs))
        assertEquals("the question still waits", "sends when gemma is ready", vm.heldLine(null))
        vm.retryHeld(vm.takeHeldRelease(gemma, downloading = false, installed = runs)!!.messageID); advanceUntilIdle()
        assertEquals(listOf(phone.id to "held question"), wire.sent)
    }

    /** Item 3, rule 1 strict (the maintainer's call, 2026-12-18): a released turn runs with no tools — no web search, no Brave. */
    @Test fun review3_aReleasedTurnCarriesNoTools() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place, groundingKey = { "a-brave-key" })
        vm.send("an ordinary question"); advanceUntilIdle()
        assertTrue("the ordinary turn has its search tool (the control)", wire.tools.single().isNotEmpty())
        vm.hold("held question", gemma); advanceUntilIdle()
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        assertEquals("held question", wire.sent.last().second)
        assertTrue("the release carries no tools: ${wire.tools.last()}", wire.tools.last().isEmpty())
    }

    /**
     * Item 4, rule 1 strict (the maintainer's call, 2026-12-18): an ordinary send to another place while a question is held for the phone leaves
     * the held question out of the wire history, and the waiting line hides while that place is active.
     */
    @Test fun review4_aSendToAnotherPlaceCarriesNoHeldQuestion() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.send("asked before"); advanceUntilIdle()
        vm.hold("held private question", gemma); advanceUntilIdle()
        place.current = Provider.fireworks
        assertNull("the line hides on the cloud", vm.heldLine(0.4))
        vm.send("a question for the cloud"); advanceUntilIdle()
        assertEquals(Provider.fireworks.id, wire.sent.last().first)
        val history = wire.histories.last()
        assertTrue("the earlier turn is context as ever: $history", history.any { it.startsWith("asked before") })
        assertFalse("the held question never reaches the cloud: $history", history.any { it.contains("held private question") })
    }

    /** Item 4's other half: a send on the held phone model itself keeps the held question as context, as before. */
    @Test fun review4_aSendOnTheHeldModelKeepsItsContext() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        vm.send("and another"); advanceUntilIdle()
        assertTrue(wire.histories.last().any { it.contains("held question") })
    }

    /** Item 5: the release met the download gate or found no place — the hold waits again; nothing was asked. */
    @Test fun review5_aDownloadGateOnTheReleaseKeepsTheHold() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        vm.takeHeldRelease(gemma) { true }!!
        vm.heldUnrelease()
        assertEquals("sends when gemma is ready", vm.heldLine(null))
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        assertEquals(listOf<String?>("held question"), wire.texts)
    }

    /** Item 5: a trust gate on the release ENDS the hold — never sent by itself, not the download's copy. */
    @Test fun review5_aTrustGateOnTheReleaseEndsTheHold() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        vm.takeHeldRelease(gemma) { true }!!
        vm.heldGated()
        assertNull(machine.held("t"))
        assertEquals(true, machine.ended("t")?.gated)
        assertNull(vm.heldLine(null))
        vm.showEndedHold()
        assertEquals("not the download's \"the download stopped.\": the neutral not-sent line (security review of the phone-only round, item c)",
            HeldSendMachine.Copy.NOT_SENT, vm.state.value.error)
        assertNull("never released by itself", vm.takeHeldRelease(gemma) { true })
        advanceUntilIdle()
        assertTrue(wire.sent.isEmpty())
        vm.retryLastTurn(); advanceUntilIdle()   // the user's own retry (or the gate's "send anyway") asks it
        assertEquals(listOf<String?>("held question"), wire.texts)
        assertNull(machine.ended("t"))
    }

    // The security review of the phone-only round (2026-12-18). Rule (the maintainer's call, 2026-12-18): a question held for the phone
    // stays on the phone until a phone turn answers it — never on a cloud or home-server wire, by any path. Each red on the phone-only round.

    /** F1: in a new chat, the title request took the chat's first user message — the held one — to the cloud. */
    @Test fun review6_aTitleRequestNeverCarriesAPhoneOnlyQuestion() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val t = "title-" + System.nanoTime()   // a title is asked once per chat per launch (ChatTitlesThisLaunch): a chat of its own
        val vm = vm(dao(t), machine, wire, place, thread = t, titles = true)
        vm.hold("held private question", gemma); advanceUntilIdle()
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        vm.titleJob?.join(); advanceUntilIdle()
        assertEquals("the control: the cloud turn asked for a title", listOf(Provider.fireworks.id), wire.titles)
        assertTrue("the title was asked of \"hi\": ${wire.titleTexts}", wire.titleTexts.single().lines().contains("hi"))
        assertFalse("the held question never reaches the cloud's title: ${wire.titleTexts}", wire.titleTexts.single().contains("held private question"))
    }

    /** F2: the cloud turn's start dropped the hold before its request left, so the error card's retry sent the question as history. */
    @Test fun review6_aRetryAfterAFailedCloudTurnCarriesNoPhoneOnlyQuestion() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        place.current = Provider.fireworks
        wire.failNext = 1
        vm.send("hi"); advanceUntilIdle()
        assertNotNull("the cloud turn failed: the error card", vm.state.value.lastError)
        vm.retryLastTurn(); advanceUntilIdle()
        assertEquals(listOf(Provider.fireworks.id to "hi", Provider.fireworks.id to "hi"), wire.sent.map { it.first to it.second?.substringBefore('\n') })
        wire.histories.forEach { h -> assertFalse("never on the cloud's wire: $h", h.any { it.contains("held private question") }) }
    }

    /** F2 (b): a hold its download stopped (ENDED) was never filtered: the next cloud turn carried the question. */
    @Test fun review6_aStoppedHoldThenACloudSendCarriesNoHeldQuestion() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        machine.downloadsChanged(running = emptySet()) { false }
        assertNotNull(machine.ended("t"))
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        assertEquals(Provider.fireworks.id, wire.sent.single().first)
        assertFalse("${wire.histories}", wire.histories.single().any { it.contains("held private question") })
    }

    /** F2 (b): a hold a trust gate ended (gated) was never filtered either. */
    @Test fun review6_aGatedHoldThenACloudSendCarriesNoHeldQuestion() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        vm.takeHeldRelease(gemma) { true }!!
        vm.heldGated()
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        assertEquals(Provider.fireworks.id, wire.sent.single().first)
        assertFalse("${wire.histories}", wire.histories.single().any { it.contains("held private question") })
    }

    /** F2: the phone-only mark is in the hold's settings key: a relaunch keeps it, after the hold itself is gone. */
    @Test fun review6_aRelaunchKeepsThePhoneOnlyMark() = runTest(dispatcher) {
        val dao = dao(); val storage = Storage(); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, HeldSendMachine(storage), wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()   // the turn ends the hold; the mark stays
        // relaunch: a new machine on the same key, a new view model reading the store
        val relaunched = vm(dao, HeldSendMachine(storage), wire, place)
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        relaunched.send("again"); advanceUntilIdle()
        assertEquals(2, wire.histories.size)
        wire.histories.forEach { h -> assertFalse("never on the cloud's wire: $h", h.any { it.contains("held private question") }) }
        assertFalse("ids, never the text", storage.v?.contains("private") ?: false)
    }

    /** The mark's end: a phone turn answers the question (the release), and from then on it is the chat's like any other. */
    @Test fun review6_aPhoneAnswerEndsThePhoneOnlyMark() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        assertEquals(listOf(phone.id to "held question"), wire.sent)
        assertTrue(machine.phoneOnly("t").isEmpty())
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        assertTrue("answered on the phone: context as ever", wire.histories.last().any { it.contains("held question") })
    }

    /** A release whose phone turn fails leaves the question phone-only (the release re-saves it under a new id). */
    @Test fun review6_aFailedReleaseKeepsThePhoneOnlyMark() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        wire.failNext = 1
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        assertEquals(phone.id, wire.sent.single().first)
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        assertFalse("${wire.histories}", wire.histories.last().any { it.contains("held private question") })
    }

    /** A phone turn with a phone-only question in its history carries no tools: no Brave query made from it (rule 1 strict). */
    @Test fun review6_aPhoneTurnWithAPhoneOnlyQuestionCarriesNoTools() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place, groundingKey = { "a-brave-key" })
        vm.hold("held question", gemma); advanceUntilIdle()
        vm.send("and another"); advanceUntilIdle()
        assertTrue(wire.histories.last().any { it.contains("held question") })
        assertTrue("no tools while the history holds a phone-only question: ${wire.tools.last()}", wire.tools.last().isEmpty())
        vm.send("and a third"); advanceUntilIdle()
        assertTrue("a follow-up did not answer it (only the turn that asks it does): still no tools", wire.tools.last().isEmpty())
    }

    /** F3: the release's gate routing (was ChatScreen's when): which gate keeps the hold, which ends it and raises the alert. */
    @Test fun review7_theReleaseGateRouting() = runTest(dispatcher) {
        for (prep in ai.teemoon.chat.SendPrep.entries) {
            val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
            val vm = vm(dao(), machine, wire, place)
            vm.hold("held question", gemma); advanceUntilIdle()
            vm.routeHeldRelease(vm.takeHeldRelease(gemma) { true }!!, prep); advanceUntilIdle()
            when (prep) {
                ai.teemoon.chat.SendPrep.READY -> {
                    assertEquals(listOf(phone.id to "held question"), wire.sent); assertNull(machine.held("t")); assertNull(machine.ended("t"))
                }
                ai.teemoon.chat.SendPrep.BLOCKED_DOWNLOADING, ai.teemoon.chat.SendPrep.HOLD_UNTIL_DOWNLOADED, ai.teemoon.chat.SendPrep.BLOCKED_NO_PROVIDER -> {
                    assertNotNull("$prep keeps the hold", machine.held("t")); assertTrue(wire.sent.isEmpty())
                }
                else -> {
                    // no alert (2026-12-18, as iOS): its "send anyway" would be the ordinary retry of the newest question
                    assertEquals("$prep ends the hold (gated)", true, machine.ended("t")?.gated); assertNull(machine.held("t")); assertTrue(wire.sent.isEmpty())
                }
            }
        }
    }

    /** F4: a release refused before its turn (photos the phone model can't see) settled silently: the question vanished from the hold. */
    @Test fun review7_aReleaseRefusedBeforeItsTurnEndsAsNotSent() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place, images = true)
        val photo = ai.teemoon.app.imaging.ImageDecodeFrame.Decoded("image/jpeg", 2, 2, ByteArray(4), ByteArray(2))
        vm.hold("held question", gemma, images = listOf(photo)); advanceUntilIdle()
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        assertTrue(wire.sent.isEmpty())
        assertEquals("ENDED, not dropped", true, machine.ended("t")?.gated)
        vm.showEndedHold()
        assertEquals("the not-sent line, with the ordinary retry", HeldSendMachine.Copy.NOT_SENT, vm.state.value.error)
    }

    /** Item c: a trust gate that ends a hold shows the neutral not-sent line (not "the download stopped."). */
    @Test fun review7_aTrustGateEndedHoldShowsNotSent() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        vm.routeHeldRelease(vm.takeHeldRelease(gemma) { true }!!, ai.teemoon.chat.SendPrep.CONFIRM_E2EE)
        vm.showEndedHold()
        assertEquals(HeldSendMachine.Copy.NOT_SENT, vm.state.value.error)
    }

    /**
     * F5 (security review of the phone-only round, reopened: the maintainer's call, 2026-12-18): Q1 held for phone model A, then Q2
     * for phone model B, made Q1 wait for B (a joined hold takes the newer model). Each held question waits for, and is
     * released to, the model it was asked of; one chat may hold for two models.
     */
    @Test fun review8_eachHeldQuestionGoesToTheModelItWasAskedOf() = runTest(dispatcher) {
        val modelA = LocalModelCatalog.all[0]; val modelB = LocalModelCatalog.all.first { it.id != modelA.id }
        val phoneA = Provider.local(modelA); val phoneB = Provider.local(modelB)
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phoneA)
        val vm = vm(dao, machine, wire, place)
        vm.hold("Q1 for A", modelA.id); advanceUntilIdle()
        place.current = phoneB
        vm.hold("Q2 for B", modelB.id); advanceUntilIdle()
        assertEquals("on B, the line names B", "sends when ${HeldSendMachine.shortName(modelB.displayName)} is ready", vm.heldLine(null))
        // A lands, A active: only Q1 goes, to A
        place.current = phoneA
        assertEquals("on A, the line names A", "sends when ${HeldSendMachine.shortName(modelA.displayName)} is ready", vm.heldLine(null))
        vm.retryHeld(vm.takeHeldRelease(modelA.id) { it == modelA.id }!!.messageID); advanceUntilIdle()
        assertEquals(listOf(phoneA.id to "Q1 for A"), wire.sent)
        assertFalse("B's question is not A's context: ${wire.histories}", wire.histories.single().any { it.contains("Q2 for B") })
        assertTrue("Q2 still in the chat", vm.state.value.messages.any { it.text == "Q2 for B" })
        assertTrue("and in the store", dao.messages.any { it.content == "Q2 for B" })
        // B lands, B active: Q2 goes, to B
        place.current = phoneB
        vm.retryHeld(vm.takeHeldRelease(modelB.id) { true }!!.messageID); advanceUntilIdle()
        assertEquals(listOf(phoneA.id to "Q1 for A", phoneB.id to "Q2 for B"), wire.sent)
        assertEquals(setOf("Q1 for A", "Q2 for B", "an answer"), dao.messages.filter { it.threadId == "t" }.map { it.content }.toSet())
        assertEquals(4, dao.messages.count { it.threadId == "t" })
        assertNull(machine.held("t"))
    }

    // The maintainer's calls of 2026-12-18 for both apps (the iOS review found them). Each red on the phone-model round.

    /** (1) The user's own retry of a phone-only question goes only to the phone model it was asked of, with no tools. */
    @Test fun review9_aUsersRetryOfAPhoneOnlyQuestionGoesOnlyToItsPhoneModel() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place, groundingKey = { "a-brave-key" })
        vm.hold("held private question", gemma); advanceUntilIdle()
        machine.downloadsChanged(running = emptySet()) { false }   // stopped: not sent, with the retry
        place.current = Provider.fireworks
        val q = vm.retryTarget()!!
        assertEquals("the control says where it goes", "retry on gemma", vm.retryLabel(q.id))
        vm.retryLastTurn(); advanceUntilIdle()
        assertEquals("to the phone model, not the active cloud place", listOf(phone.id to "held private question"), wire.sent)
        assertTrue("no tools: ${wire.tools.single()}", wire.tools.single().isEmpty())
        assertTrue("answered on the phone: no longer phone-only", machine.phoneOnly("t").isEmpty())
        assertNull("the not-sent state is gone", machine.ended("t"))
    }

    /** (1) That model missing or still downloading: the retry holds the question for it again; nothing is sent anywhere. */
    @Test fun review9_aUsersRetryHoldsAgainWhenItsModelIsNotReady() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place, phonePlace = { null })
        vm.hold("held private question", gemma); advanceUntilIdle()
        machine.downloadsChanged(running = emptySet()) { false }
        place.current = Provider.fireworks
        vm.retryLastTurn(); advanceUntilIdle()
        assertTrue("${wire.sent}", wire.sent.isEmpty())
        assertEquals(1, machine.held("t", gemma)?.messageIDs?.size)
        assertEquals(listOf("user"), vm.state.value.messages.map { it.role })
        assertNull(vm.state.value.error)
    }

    /** (2) A phone turn cut off (finish_reason length) does not complete: the question stays phone-only. */
    @Test fun review9_aCutOffPhoneTurnLeavesTheQuestionPhoneOnly() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        wire.cutNext = 1
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        assertEquals(phone.id, wire.sent.single().first)
        assertFalse("cut off is not answered", machine.phoneOnly("t").isEmpty())
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        assertFalse("${wire.histories}", wire.histories.last().any { it.contains("held private question") })
    }

    /**
     * (2) A completed release answers every question of its released hold (the maintainer's call, 2026-12-18: the phone had
     * them all as its context), and nothing else: a phone-only question from outside the hold stays phone-only.
     */
    @Test fun review9_onlyTheAnsweredQuestionLeavesThePhoneOnlySet() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("an earlier stopped question", gemma); advanceUntilIdle()
        machine.downloadsChanged(running = emptySet()) { false }   // ended: not in the next hold
        vm.hold("first private question", gemma); vm.hold("second question", gemma); advanceUntilIdle()
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        assertEquals("second question", wire.sent.single().second)
        val outside = vm.state.value.messages.first { it.text == "an earlier stopped question" }.id
        val reply = vm.state.value.messages.last { it.role == "assistant" }.id
        assertEquals("the released hold is answered, all of it; the question outside it is not — and the reply over it is phone-only too (item 2)",
            setOf(outside, reply), machine.phoneOnly("t"))
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        val h = wire.histories.last()
        assertFalse("$h", h.any { it.contains("an earlier stopped question") })
        assertTrue("the released hold is the chat's: $h", h.any { it.contains("first private question") } && h.any { it.contains("second question") })
    }

    /**
     * A retry of a not-sent question that is not the chat's last moves it to the end, restamped, and replaces nothing after
     * it (iOS lost a later exchange this way): Q1 for model A stopped, Q2 still held for B after it.
     */
    @Test fun review9_aRetryOfANotSentQuestionThatIsNotLastKeepsTheLaterMessages() = runTest(dispatcher) {
        val modelA = LocalModelCatalog.all[0]; val modelB = LocalModelCatalog.all.first { it.id != modelA.id }
        val phoneA = Provider.local(modelA); val phoneB = Provider.local(modelB)
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phoneA)
        // a clock that moves: on the wall clock the retry could land in the millisecond Q2's hold was pushed to (flaky)
        var clock = 1_000_000L
        val vm = vm(dao, machine, wire, place, now = { clock += 7; clock }, phonePlace = { id -> if (id == modelA.id) phoneA else null })
        vm.hold("Q1 for A", modelA.id); advanceUntilIdle()
        place.current = phoneB
        vm.hold("Q2 for B", modelB.id); advanceUntilIdle()
        machine.downloadsChanged(running = setOf(modelB.id)) { false }   // A's download stopped; B's runs
        val q1 = vm.state.value.messages.first { it.text == "Q1 for A" }.id
        assertEquals("the not-sent row's own retry", setOf(q1), vm.notSent())
        vm.retryQuestion(q1); advanceUntilIdle()
        assertEquals(listOf(phoneA.id to "Q1 for A"), wire.sent)
        assertEquals("Q2 kept, Q1 restamped to the end", listOf("Q2 for B", "Q1 for A", "an answer"), vm.state.value.messages.map { it.text })
        assertEquals(listOf("Q2 for B", "Q1 for A", "an answer"), dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp }.map { it.content })
        assertEquals("B still waits", 1, machine.held("t", modelB.id)?.messageIDs?.size)
    }

    // The maintainer's calls on the round's open points (2026-12-18). (c) and (d) red on the own-retry round.

    /** (d) A cloud turn leaves the phone hold waiting (it was: any turn ended every hold); the model lands, it goes there. */
    @Test fun review10_aCloudTurnLeavesThePhoneHoldWaiting() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        assertNotNull("still waiting for gemma", machine.held("t", gemma))
        place.current = phone
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        assertEquals(listOf(Provider.fireworks.id to "hi", phone.id to "held private question"), wire.sent.map { it.first to it.second?.substringBefore('\n') })
    }

    /** (d) A turn on another phone model leaves this model's hold waiting. */
    @Test fun review10_aTurnOnAnotherPhoneModelLeavesTheHoldWaiting() = runTest(dispatcher) {
        val modelB = LocalModelCatalog.all.first { it.id != gemma }
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(Provider.local(modelB))
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held for B", modelB.id); advanceUntilIdle()
        place.current = phone
        vm.send("on gemma"); advanceUntilIdle()
        assertEquals(1, wire.sent.size)
        assertNotNull("B's hold waits", machine.held("t", modelB.id))
    }

    /** (d) Only a COMPLETED turn on the model ends its holds: a failed one leaves them; a completed one ends them. */
    @Test fun review10_onlyACompletedTurnOnTheModelEndsItsHolds() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        wire.failNext = 1
        vm.send("and another"); advanceUntilIdle()
        assertNotNull(vm.state.value.lastError)
        assertNotNull("a failed turn ends nothing", machine.held("t", gemma))
        vm.send("and a third"); advanceUntilIdle()
        assertNull("a completed turn on gemma ends gemma's hold", machine.held("t", gemma))
    }

    /** (c) A phone-only question's retry takes the phone model's checks, not the active place's gate. */
    @Test fun review10_aPhoneOnlyRetryTakesThePhoneModelsChecks() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(Provider.fireworks)
        val vm = vm(dao(), machine, wire, place, phonePlace = { null })
        vm.send("ordinary"); advanceUntilIdle()
        assertEquals("an ordinary retry: the active place's gate", ai.teemoon.chat.SendPrep.BLOCKED_E2EE, vm.retryPrep { ai.teemoon.chat.SendPrep.BLOCKED_E2EE })
        place.current = phone
        vm.hold("held private question", gemma); advanceUntilIdle()
        machine.downloadsChanged(running = emptySet()) { false }
        place.current = Provider.fireworks
        for (gate in listOf(ai.teemoon.chat.SendPrep.BLOCKED_DOWNLOADING, ai.teemoon.chat.SendPrep.BLOCKED_E2EE, ai.teemoon.chat.SendPrep.CONFIRM_E2EE, ai.teemoon.chat.SendPrep.BLOCKED_NO_KEY))
            assertEquals("not blocked by the active place's $gate", ai.teemoon.chat.SendPrep.READY, vm.retryPrep { gate })
        // READY, and the model is not ready: the retry holds it again, nothing is sent
        vm.retryLastTurn(); advanceUntilIdle()
        assertEquals(1, wire.sent.size)
        assertNotNull(machine.held("t", gemma))
    }

    /** (d) The user's routed retry that fails leaves the not-sent hold; one that completes ends it. */
    @Test fun review10_aFailedRoutedRetryKeepsTheNotSentHold() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        machine.downloadsChanged(running = emptySet()) { false }
        wire.failNext = 1
        vm.retryLastTurn(); advanceUntilIdle()
        assertEquals(phone.id, wire.sent.single().first)
        assertNotNull("not sent still", machine.ended("t"))
        vm.retryLastTurn(); advanceUntilIdle()
        assertNull(machine.ended("t"))
        assertTrue(machine.phoneOnly("t").isEmpty())
    }

    // The iOS review's parity checks (the maintainer, 2026-12-18).

    /**
     * M1: a phone turn that went out and was cut off, then a cloud send after it: the phone-only question is not held and
     * not running — it shows "not sent" with "retry on gemma", and that retry goes to gemma, keeps the cloud exchange, and
     * moves the question (with its cut-off reply) to the end.
     */
    @Test fun m1_aCutOffPhoneTurnThenACloudSendShowsNotSentWithRetryOnTheModel() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        // a clock that moves: on the wall clock two turns could start in one millisecond and share a reply id (flaky)
        var clock = 1_000_000L
        val vm = vm(dao, machine, wire, place, now = { clock += 7; clock })
        vm.hold("held private question", gemma); advanceUntilIdle()
        wire.cutNext = 1
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        val q = vm.state.value.messages.first { it.text == "held private question" }
        assertEquals("not held, not running: not sent", setOf(q.id), vm.notSent())
        assertEquals("retry on gemma", vm.retryLabel(q.id))
        vm.retryQuestion(q.id); advanceUntilIdle()
        assertEquals(phone.id to "held private question", wire.sent.last().first to wire.sent.last().second)
        assertEquals("the cloud exchange stays; the question and its new reply at the end",
            listOf("hi", "an answer", "held private question", "an answer"), vm.state.value.messages.map { it.text })
        assertEquals(4, dao.messages.count { it.threadId == "t" })
        assertTrue(vm.notSent().isEmpty())
        assertTrue(machine.phoneOnly("t").isEmpty())
    }

    /** M1: a release taken and the process killed before its request: at the next launch the question shows not sent. */
    @Test fun m1_aReleaseKilledBeforeItsRequestShowsNotSentAtLaunch() = runTest(dispatcher) {
        val dao = dao(); val storage = Storage(); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, HeldSendMachine(storage), wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        assertTrue("held: waiting, not \"not sent\"", vm.notSent().isEmpty())
        assertNotNull(vm.takeHeldRelease(gemma) { true })   // RELEASING (memory only); the process goes here
        val relaunched = vm(dao, HeldSendMachine(storage), wire, place)
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        val q = relaunched.state.value.messages.single()
        assertEquals(setOf(q.id), relaunched.notSent())
        assertEquals("retry on gemma", relaunched.retryLabel(q.id))
        assertTrue(wire.sent.isEmpty())
    }

    /** M1: a held question (waiting) and the live turn's question are not "not sent". */
    @Test fun m1_waitingAndRunningQuestionsAreNotNotSent() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        assertTrue(vm.notSent().isEmpty())
        wire.gates += kotlinx.coroutines.CompletableDeferred()
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); dispatcher.scheduler.runCurrent()
        assertTrue("running", vm.state.value.isStreaming)
        assertTrue(vm.notSent().isEmpty())
        wire.gates.clear()
    }

    /**
     * M2: two adjacent ended questions for two models; the user retries one — only the asked one clears; the other stays
     * phone-only, not sent, with its own ended hold.
     */
    @Test fun m2_aRetryClearsOnlyTheAskedQuestionNeverTheAdjacentEndedOne() = runTest(dispatcher) {
        val modelA = LocalModelCatalog.all[0]; val modelB = LocalModelCatalog.all.first { it.id != modelA.id }
        val phoneA = Provider.local(modelA); val phoneB = Provider.local(modelB)
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phoneA)
        val vm = vm(dao(), machine, wire, place, phonePlace = { id -> if (id == modelA.id) phoneA else null })
        vm.hold("Q1 for A", modelA.id); advanceUntilIdle()
        place.current = phoneB
        vm.hold("Q2 for B", modelB.id); advanceUntilIdle()
        machine.downloadsChanged(running = emptySet()) { false }   // both stopped: two adjacent not-sent questions
        val q1 = vm.state.value.messages.first { it.text == "Q1 for A" }.id
        val q2 = vm.state.value.messages.first { it.text == "Q2 for B" }.id
        assertEquals(setOf(q1, q2), vm.notSent())
        vm.retryQuestion(q1); advanceUntilIdle()
        assertEquals(listOf(phoneA.id to "Q1 for A"), wire.sent)
        val reply = vm.state.value.messages.last { it.role == "assistant" }.id
        assertEquals("only the asked one cleared; the reply over Q2 is phone-only with it (item 2)", setOf(q2, reply), machine.phoneOnly("t"))
        assertEquals(setOf(q2), vm.notSent())
        assertEquals("B's ended hold stays", listOf(q2), machine.all.single { it.modelID == modelB.id }.messageIDs)
        assertEquals("retry on ${HeldSendMachine.shortName(modelB.displayName)}", vm.retryLabel(q2))
    }

    // The send-path review of the not-sent round (2026-12-18). Rule (the maintainer's call, 2026-12-18): a question held for the phone
    // stays on the phone until a phone turn completes an answer to it; never in any non-phone request; no tools on its turns
    // or on a phone turn while one is unanswered in its history. Each red on the not-sent round.

    private fun stopWindow(place: Place, held: String = "held private question"): Triple<HeldSendMachine, Wire, ChatViewModel> {
        val machine = HeldSendMachine(Storage()); val wire = Wire()
        val vm = vm(dao(), machine, wire, place, groundingKey = { "a-brave-key" })
        return Triple(machine, wire, vm)
    }

    /** Item 1, cloud active: "retry on gemma" in the stop window went to the cloud, the held question on its wire. */
    @Test fun sp1_aRetryOnTheModelInTheStopWindowStaysOnThePhone_cloudActive() = runTest(dispatcher) {
        val place = Place(phone); val (machine, wire, vm) = stopWindow(place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        machine.downloadsChanged(running = emptySet()) { false }   // not sent, with "retry on gemma"
        place.current = Provider.fireworks
        wire.gates += CompletableDeferred()
        vm.send("hi"); dispatcher.scheduler.runCurrent()
        assertTrue(vm.state.value.isStreaming)
        vm.stop()   // the stop window: the turn's job is cancelled, not finished
        val q = vm.state.value.messages.first { it.text == "held private question" }
        vm.retryQuestion(q.id); advanceUntilIdle()
        assertEquals(listOf(Provider.fireworks.id to "hi", phone.id to "held private question"), wire.sent.map { it.first to it.second?.substringBefore('\n') })
        wire.transcripts.filterIndexed { i, _ -> wire.sent[i].first != phone.id }.forEach { t ->
            assertFalse("never in a non-phone request: $t", t.any { it.second.contains("held private question") }) }
        assertTrue("no tools on its turn: ${wire.tools.last()}", wire.tools.last().isEmpty())
        assertTrue(machine.phoneOnly("t").isEmpty())
    }

    /** Item 1, phone active: the deferred retry lost its route — tools on its turn, and the question lost its phone-only mark. */
    @Test fun sp1_aRetryOnTheModelInTheStopWindowStaysOnThePhone_phoneActive() = runTest(dispatcher) {
        val place = Place(phone); val (machine, wire, vm) = stopWindow(place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        machine.downloadsChanged(running = emptySet()) { false }
        wire.gates += CompletableDeferred()
        vm.send("hi"); dispatcher.scheduler.runCurrent()
        vm.stop()
        val q = vm.state.value.messages.first { it.text == "held private question" }
        wire.cutNext = 1   // the retry is cut off: the question must stay phone-only
        vm.retryQuestion(q.id); advanceUntilIdle()
        assertEquals(phone.id to "held private question", wire.sent.last().first to wire.sent.last().second)
        assertTrue("no tools on its turn: ${wire.tools.last()}", wire.tools.last().isEmpty())
        val again = vm.state.value.messages.last { it.text == "held private question" }
        assertTrue("still phone-only: ${machine.phoneOnly("t")}", again.id in machine.phoneOnly("t"))
        place.current = Provider.fireworks
        vm.send("next"); advanceUntilIdle()
        assertFalse("${wire.transcripts.last()}", wire.transcripts.last().any { it.second.contains("held private question") })
    }

    /** Item 2: a cut-off phone reply to a phone-only question rode the cloud's history (the filter dropped only question ids). */
    @Test fun sp2_aCutOffPhoneReplyToAPhoneOnlyQuestionStaysOffTheCloud() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        wire.cutNext = 1
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        val t = wire.transcripts.last()
        assertFalse("no reply of the left-out question: $t", t.any { it.first == "assistant" })
        assertEquals("hi", t.single().second.substringBefore('\n'))
    }

    /**
     * Item 2 (the maintainer's call, 2026-12-18, as iOS has it): a phone turn whose history carried an unanswered phone-only
     * question writes a phone-only reply, which clears with that question.
     */
    @Test fun sp2_aPhoneReplyOverAnUnansweredPhoneOnlyQuestionIsPhoneOnlyUntilItIsAnswered() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        wire.replies += "a reply that read the held question"
        vm.send("and another"); advanceUntilIdle()
        assertTrue("the phone had it as context", wire.transcripts.last().any { it.second.contains("held private question") })
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        val t = wire.transcripts.last()
        assertFalse("the phone-only reply stays off the cloud: $t", t.any { it.second.contains("a reply that read the held question") })
        assertFalse(t.any { it.second.contains("held private question") })
        assertTrue("its own question is the chat's: $t", t.any { it.second.startsWith("and another") })
        // the question is answered on the phone: the reply clears with it
        place.current = phone
        vm.retryQuestion(vm.state.value.messages.first { it.text == "held private question" }.id); advanceUntilIdle()
        assertTrue(machine.phoneOnly("t").isEmpty())
        place.current = Provider.fireworks
        vm.send("again"); advanceUntilIdle()
        assertTrue("${wire.transcripts.last()}", wire.transcripts.last().any { it.second.contains("a reply that read the held question") })
    }

    /** Item 3: restore pruned the phone-only set against a store snapshot that lagged the transcript. */
    @Test fun sp3_aLaggingStoreSnapshotNeverPrunesAPhoneOnlyQuestion() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, machine, wire, place)
        vm.hold("Q1 private", gemma); advanceUntilIdle()
        val snapshot = dao.messages.filter { it.threadId == "t" }.toList()   // Q1 only
        vm.hold("Q2 private", gemma); advanceUntilIdle()
        vm.restore(snapshot)   // the store's flow re-emits a snapshot from before Q2 landed
        machine.downloadsChanged(running = emptySet()) { false }
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        val t = wire.transcripts.last()
        assertFalse("$t", t.any { it.second.contains("Q2 private") || it.second.contains("Q1 private") })
    }

    /** Item 4: the error card's retry re-asked an ended hold's question instead of the failed one. */
    @Test fun sp4_theErrorCardRetryAsksTheFailedQuestion() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        machine.downloadsChanged(running = emptySet()) { false }
        place.current = Provider.fireworks
        wire.failNext = 1
        vm.send("hi"); advanceUntilIdle()
        assertNotNull(vm.state.value.lastError)
        assertEquals("hi", vm.retryTarget()?.text)
        vm.retryLastTurn(); advanceUntilIdle()
        assertEquals(listOf(Provider.fireworks.id to "hi", Provider.fireworks.id to "hi"), wire.sent.map { it.first to it.second?.substringBefore('\n') })
        val q = vm.state.value.messages.first { it.text == "held private question" }
        assertEquals("the not-sent row keeps its own retry", setOf(q.id), vm.notSent())
    }

    /** Item 5: an unreadable key read as empty — every phone-only mark gone, fail-open. While unreadable, unanswered questions stay home. */
    @Test fun sp5_anUnreadableKeyKeepsEveryUnansweredQuestionOffTheCloud() = runTest(dispatcher) {
        val dao = dao(); val storage = Storage().also { it.v = "{not json" }; val wire = Wire(); val place = Place(Provider.fireworks)
        dao.messages += ai.teemoon.chat.MessageEntity(id = "m-1", threadId = "t", role = "user", content = "an answered question", timestamp = 1)
        dao.messages += ai.teemoon.chat.MessageEntity(id = "a-1", threadId = "t", role = "assistant", content = "its answer", timestamp = 2, status = "complete")
        dao.messages += ai.teemoon.chat.MessageEntity(id = "m-3", threadId = "t", role = "user", content = "an unanswered private question", timestamp = 3)
        val vm = vm(dao, HeldSendMachine(storage), wire, place)
        vm.restore(dao.messages.sortedBy { it.timestamp })
        vm.send("hi"); advanceUntilIdle()
        val t = wire.transcripts.single()
        assertEquals("only the question asked now (pm, matching iOS round 10): $t", listOf("user"), t.map { it.first })
        assertEquals("hi", t.single().second.substringBefore('\n'))
        assertEquals("never overwritten", "{not json", storage.v)
    }

    /** Item 6: a model that can never run on this phone: the neutral line, no retry, and "remove" takes the question and its replies. */
    @Test fun sp6_aModelThatCanNeverRunHereOffersRemove() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, machine, wire, place, phoneCanRun = { false })
        vm.hold("held private question", gemma); advanceUntilIdle()
        machine.downloadsChanged(running = emptySet()) { false }
        vm.showEndedHold()
        assertEquals("not \"the download stopped.\"", HeldSendMachine.Copy.CANNOT_RUN, vm.state.value.error)
        val q = vm.state.value.messages.single()
        assertEquals(HeldSendMachine.Copy.CANNOT_RUN, vm.notSentLine(q.id))
        assertFalse("no retry: it would only hold again", vm.canRetryOnPhone(q.id))
        vm.removeQuestion(q.id); advanceUntilIdle()
        assertTrue(vm.state.value.messages.isEmpty())
        assertTrue(dao.messages.none { it.threadId == "t" })
        assertTrue(machine.phoneOnly("t").isEmpty())
        assertNull(machine.ended("t"))
        assertNull(vm.state.value.error)
        assertTrue(wire.sent.isEmpty())
    }

    /** Item 6: any not-sent row's "remove" takes that question and its own replies only; a later exchange stays. */
    @Test fun sp6_removeTakesTheQuestionAndItsOwnRepliesOnly() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        wire.cutNext = 1
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        val q = vm.state.value.messages.first { it.text == "held private question" }
        assertEquals(setOf(q.id), vm.notSent())
        assertEquals(HeldSendMachine.Copy.NOT_SENT, vm.notSentLine(q.id))
        assertTrue(vm.canRetryOnPhone(q.id))
        vm.removeQuestion(q.id); advanceUntilIdle()
        assertEquals(listOf("hi", "an answer"), vm.state.value.messages.map { it.text })
        assertEquals(listOf("hi", "an answer"), dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp }.map { it.content })
        assertTrue(machine.phoneOnly("t").isEmpty())
        assertTrue(vm.notSent().isEmpty())
    }

    // the review's parity round (iOS has these), 2026-12-18

    /** (1) A phone reply withheld from cloud requests is marked on its row: "kept on this phone" (the row model, keptOnPhone). */
    @Test fun parity1_aWithheldPhoneReplyIsMarkedKeptOnThisPhone() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        wire.replies += "a reply that read the held question"
        vm.send("and another"); advanceUntilIdle()
        val reply = vm.state.value.messages.last { it.role == "assistant" }.id
        // the replies kept on the phone (the carried question itself reads "kept on this phone" too: own-turn keeps the mark)
        fun keptReplies() = vm.keptOnPhone().filterTo(HashSet()) { id -> vm.state.value.messages.any { it.id == id && it.role == "assistant" } }
        assertEquals(setOf(reply), keptReplies())
        // a cut-off reply to the phone-only question itself is withheld too (it goes with its question)
        machine.downloadsChanged(running = emptySet()) { false }
        wire.cutNext = 1
        vm.retryQuestion(vm.state.value.messages.first { it.text == "held private question" }.id); advanceUntilIdle()
        val cut = vm.state.value.messages.last { it.role == "assistant" }.id
        assertEquals(setOf(reply, cut), keptReplies())
        // answered on the phone: nothing is withheld any more
        vm.retryQuestion(vm.state.value.messages.last { it.text == "held private question" }.id); advanceUntilIdle()
        assertTrue(vm.keptOnPhone().isEmpty())
        assertEquals("the copy, lowercase (PENDING the maintainer's wording)", "kept on this phone", HeldSendMachine.Copy.KEPT_ON_PHONE)
    }

    /** (2) A phone Think Harder reply — its row written only when it lands — still gets its phone-only mark. */
    @Test fun parity2_aPhoneThinkHarderReplyIsPhoneOnly() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        vm.send("and another"); advanceUntilIdle()
        val first = vm.state.value.messages.last { it.role == "assistant" }.id
        assertTrue("the control: the phone can think harder here", vm.canThinkHarder(first))
        wire.replies += "a harder reply that read the held question"
        vm.thinkHarder(first); advanceUntilIdle()
        val harder = vm.state.value.messages.last { it.role == "assistant" }
        assertEquals("a harder reply that read the held question", harder.text)
        assertNotEquals(first, harder.id)
        assertTrue("${machine.phoneOnly("t")}", harder.id in machine.phoneOnly("t"))
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        assertFalse("${wire.transcripts.last()}", wire.transcripts.last().any { it.second.contains("a harder reply") })
    }

    /** (3) Re-holding a question (its retry while the model is not ready) keeps the phone-only replies that read it. */
    @Test fun parity3_reHoldingAQuestionKeepsItsPhoneOnlyReplies() = runTest(dispatcher) {
        val storage = Storage(); val machine = HeldSendMachine(storage); val wire = Wire(); val place = Place(phone)
        var ready = true
        val vm = vm(dao(), machine, wire, place, phonePlace = { id -> if (id == gemma && ready) phone else null })
        vm.hold("held private question", gemma); advanceUntilIdle()
        vm.send("and another"); advanceUntilIdle()
        val reply = vm.state.value.messages.last { it.role == "assistant" }.id
        machine.downloadsChanged(running = emptySet()) { false }
        ready = false
        vm.retryQuestion(vm.state.value.messages.first { it.text == "held private question" }.id); advanceUntilIdle()
        assertNotNull("held again", machine.held("t", gemma))
        assertTrue("the reply stays phone-only: ${machine.phoneOnly("t")}", reply in machine.phoneOnly("t"))
        assertTrue("and across a relaunch", reply in HeldSendMachine(storage).phoneOnly("t"))
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        assertFalse("the cloud gets neither the question nor the reply that read it: ${wire.transcripts.last()}",
            wire.transcripts.last().any { it.first == "assistant" || it.second.contains("held private question") })
    }

    // the review's simplifications to match iOS (the maintainer's calls, 2026-12-18)

    /**
     * A: a release a trust gate ends raises no alert — its "send anyway" was the ordinary retry, which asks the newest question
     * (here Q2, held for another model), not the released one. The not-sent row keeps its own retry, to its model.
     */
    @Test fun pmA_aGatedReleaseRaisesNoAlertAndTheRowKeepsItsOwnRetry() = runTest(dispatcher) {
        val modelA = LocalModelCatalog.all[0]; val modelB = LocalModelCatalog.all.first { it.id != modelA.id }
        val phoneA = Provider.local(modelA); val phoneB = Provider.local(modelB)
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phoneA)
        val vm = vm(dao(), machine, wire, place, phonePlace = { id -> if (id == modelA.id) phoneA else null })
        vm.hold("Q1 for A", modelA.id); advanceUntilIdle()
        place.current = phoneB
        vm.hold("Q2 for B", modelB.id); advanceUntilIdle()
        place.current = phoneA
        vm.routeHeldRelease(vm.takeHeldRelease(modelA.id) { it == modelA.id }!!, ai.teemoon.chat.SendPrep.CONFIRM_E2EE); advanceUntilIdle()
        assertTrue(wire.sent.isEmpty())
        val q1 = vm.state.value.messages.first { it.text == "Q1 for A" }.id
        assertEquals("Q2 for B", vm.retryTarget()?.text)
        assertTrue("Q1's row keeps its own retry", q1 in vm.notSent())
        vm.retryQuestion(q1); advanceUntilIdle()
        assertEquals(listOf(phoneA.id to "Q1 for A"), wire.sent)
    }

    /** A: the ordinary retry asks the newest question and replaces only its own replies; an earlier not-sent row never moves. */
    @Test fun pmA_theOrdinaryRetryReplacesOnlyItsOwnReplies() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        machine.downloadsChanged(running = emptySet()) { false }
        place.current = Provider.fireworks
        wire.failNext = 1
        vm.send("hi"); advanceUntilIdle()
        vm.retryLastTurn(); advanceUntilIdle()
        assertEquals(listOf("held private question", "hi", "an answer"), vm.state.value.messages.map { it.text })
        assertEquals(listOf("held private question", "hi", "an answer"), dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp }.map { it.content })
        assertEquals("the reply's flags land on its own row", true, vm.state.value.messages.last().role == "assistant")
    }

    private fun unreadableChat(place: Place, titles: Boolean = false, groundingKey: () -> String? = { null }): Triple<Storage, Wire, ChatViewModel> {
        val dao = dao(); val storage = Storage().also { it.v = "{not json" }; val wire = Wire()
        dao.messages += ai.teemoon.chat.MessageEntity(id = "m-1", threadId = "t", role = "user", content = "an answered question", timestamp = 1)
        dao.messages += ai.teemoon.chat.MessageEntity(id = "a-1", threadId = "t", role = "assistant", content = "its answer", timestamp = 2, status = "complete")
        dao.messages += ai.teemoon.chat.MessageEntity(id = "m-3", threadId = "t", role = "user", content = "an unanswered private question", timestamp = 3)
        dao.messages += ai.teemoon.chat.MessageEntity(id = "a-3", threadId = "t", role = "assistant", content = "a cut-off rep", timestamp = 4, status = "cutOff")
        val vm = vm(dao, HeldSendMachine(storage), wire, place, titles = titles, groundingKey = groundingKey)
        vm.restore(dao.messages.sortedBy { it.timestamp })
        return Triple(storage, wire, vm)
    }

    /** B: unreadable, a non-phone request carries only the question asked now — no history, no assistant row — and no title is asked. */
    @Test fun pmB_unreadable_aCloudRequestCarriesOnlyTheCurrentQuestionAndNoTitle() = runTest(dispatcher) {
        val (_, wire, vm) = unreadableChat(Place(Provider.fireworks), titles = true)
        vm.send("hi"); advanceUntilIdle()
        vm.titleJob?.join(); advanceUntilIdle()
        assertEquals(listOf("user" to "hi"), wire.transcripts.single().map { it.first to it.second.substringBefore('\n') })
        assertTrue("no title request: ${wire.titles}", wire.titles.isEmpty())
    }

    // protects: no title carries a question that may not leave the phone (the send-path security review, 2026-12-23): the key went bad, or the
    // question was held for the phone, after the title's guards were read and before its coroutine ran
    @Test fun aTitleWhoseQuestionMayNoLongerLeaveIsNotSent() = runTest(dispatcher) {
        for (what in listOf("nothing changed", "unreadable", "held for the phone")) {
            ChatTitlesThisLaunch.reset(); ChatTitlesOwed.reset()
            val dao = dao(); val storage = Storage(); val machine = HeldSendMachine(storage); val wire = Wire()
            val vm = vm(dao, machine, wire, Place(Provider.fireworks), titles = true)
            vm.onTitleWork = { starts -> if (starts) when (what) { "unreadable" -> storage.v = "{not json"; "held for the phone" -> assertTrue(machine.markPhoneOnly("t", vm.state.value.messages.first().id, gemma)) } }
            vm.send("a private question"); advanceUntilIdle()
            assertEquals("$what: ${wire.titleTexts}", if (what == "nothing changed") 1 else 0, wire.titleTexts.size)
        }
    }

    /** B / iOS (1): unreadable, a phone turn carries only its own question too, and no tools. */
    @Test fun pmB_unreadable_aPhoneTurnCarriesOnlyItsQuestionAndNoTools() = runTest(dispatcher) {
        val (_, wire, vm) = unreadableChat(Place(phone), groundingKey = { "a-brave-key" })
        vm.send("on the phone"); advanceUntilIdle()
        assertEquals(listOf("user"), wire.transcripts.single().map { it.first })
        assertTrue("${wire.tools.single()}", wire.tools.single().isEmpty())
    }

    /** B: unreadable, holding is refused (the draft stays) and the composer shows the neutral line; the raw value is kept. */
    @Test fun pmB_unreadable_holdingIsRefusedWithTheNeutralLine() = runTest(dispatcher) {
        val storage = Storage().also { it.v = "{not json" }; val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), HeldSendMachine(storage), wire, place)
        assertFalse(vm.hold("a question", gemma)); advanceUntilIdle()
        assertTrue(vm.state.value.messages.isEmpty())
        assertEquals(HeldSendMachine.Copy.UNREADABLE, vm.heldLine(0.5))
        assertEquals("{not json", storage.v)
    }

    /** iOS (2): no release while the key is unreadable, even of a hold written before it went bad. */
    @Test fun pmB_unreadable_noRelease() = runTest(dispatcher) {
        val storage = Storage(); val machine = HeldSendMachine(storage); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        storage.v = storage.v!!.dropLast(3)   // the key goes bad
        assertNull(vm.takeHeldRelease(gemma) { true })
        assertNull(machine.release("t", gemma, installed = { true }, exists = { true }))
        advanceUntilIdle()
        assertTrue(wire.sent.isEmpty())
    }

    /**
     * Round 10 / iOS (3): unreadable, no control is drawn that would act on a question that may not leave — the row retry, a
     * cut-off reply's retry, the error card's, Think Harder, remove — and none acts if called; each held row shows the line.
     */
    @Test fun pmB_unreadable_noControlActsOnAHeldQuestion() = runTest(dispatcher) {
        val (_, wire, vm) = unreadableChat(Place(phone))
        val q = "m-3"
        assertNull("no ordinary retry (the error card, send anyway, re-verify resend, a cut-off reply's)", vm.retryTarget())
        assertFalse("no Think Harder", vm.canThinkHarder("a-3"))
        assertTrue("no row note (F4: one line, under the composer)", vm.notSent().isEmpty())
        assertFalse("no row retry", vm.canRetryOnPhone(q))
        assertFalse("no remove", vm.canRemove())
        val before = vm.state.value.messages
        vm.retryLastTurn(); vm.retryQuestion(q); vm.thinkHarder("a-3"); vm.removeQuestion(q); advanceUntilIdle()
        assertTrue(wire.sent.isEmpty())
        assertEquals(before, vm.state.value.messages)
    }

    // the review's per-chat audit (iOS found per-turn values shared across chats), 2026-12-18

    /** A release never starts while another chat's stopped turn is still finishing (isStreaming alone missed it). */
    @Test fun perChat_noReleaseBesideAnotherChatsStoppingTurn() = runTest(dispatcher) {
        val dao = dao("a", "b"); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vms = mutableMapOf<String, ChatViewModel>()
        val live = { vms.values.any { it.turnLive() } }   // MainActivity's wiring
        val a = vm(dao, machine, wire, place, thread = "a", anyTurnLive = live).also { vms["a"] = it }
        val b = vm(dao, machine, wire, place, thread = "b", anyTurnLive = live).also { vms["b"] = it }
        b.hold("held in b", gemma); advanceUntilIdle()
        wire.gates += CompletableDeferred()
        a.send("in a"); dispatcher.scheduler.runCurrent()
        a.stop()   // a's job is cancelled, not finished: the engine still has a's turn
        assertFalse(a.state.value.isStreaming)
        assertTrue("a's turn is still live", a.turnLive())
        assertNull("no release beside it", b.takeHeldRelease(gemma) { true })
        advanceUntilIdle()
        assertFalse(a.turnLive())
        assertNotNull("once it has finished, b's release goes", b.takeHeldRelease(gemma) { true })
    }

    /** One chat's failed turn is that chat's: its error card retries its own question; the other chat is untouched. */
    @Test fun perChat_aFailureInOneChatIsNotAnotherChatsRetry() = runTest(dispatcher) {
        val dao = dao("a", "b"); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(Provider.fireworks)
        val a = vm(dao, machine, wire, place, thread = "a"); val b = vm(dao, machine, wire, place, thread = "b")
        b.send("b's question"); advanceUntilIdle()
        wire.failNext = 1
        a.send("a's question"); advanceUntilIdle()
        assertNotNull(a.state.value.lastError); assertNull(b.state.value.lastError)
        assertEquals("b's question", b.retryTarget()?.text)
        a.retryLastTurn(); advanceUntilIdle()
        assertEquals(listOf("b's question", "a's question", "a's question"), wire.sent.map { it.second?.substringBefore('\n') })
        assertEquals(listOf("b's question", "an answer"), b.state.value.messages.map { it.text })
    }

    // Fable review of the stopping-turn round (2026-12-18)

    /** near.ai, attested, as the app's session sees it: the preview record, its checks still running (pending) unless [block]. */
    private fun near() = Provider.nearAI.copy(id = ai.teemoon.confidential.AttestationRecord.preview.providerID,
        model = ai.teemoon.confidential.AttestationRecord.preview.model ?: Provider.nearAI.model)
    private fun nearSession(scope: kotlinx.coroutines.CoroutineScope, place: Place, block: Boolean = false) =
        ai.teemoon.confidential.ConfidentialSession(scope, { place.current }, credentialFor = { "" },
            services = ai.teemoon.confidential.ConfidentialSession.Services(skipLiveAttestation = true, directBase = { "https://model.example" },
                tierDeadlineMs = null, verifyTls = { ai.teemoon.confidential.TlsAttestation.Verified }),
            sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore())).also {
            it.attestation = ai.teemoon.confidential.AttestationRecord.preview
            it.lastRequestUsedE2EE = !block   // false: plaintext went out on an attested place — BLOCK
            it.lastSealedE2EEVersion = if (block) null else "3"
        }
    private fun ai.teemoon.confidential.ConfidentialSession.bookkeeping() = Triple(lastRequestUsedE2EE, lastSealedE2EEVersion, lastE2EEFailReason)

    /**
     * F1 + the review's refinement (as iOS, 2026-12-18): leaving the chat declines its ask, and a decline nobody tapped moves nothing
     * into the composer — the question stays in its chat, unsent, with the ordinary "not sent · retry", never shown sealed.
     * Its retry, confirmed and sent sealed, is sealed.
     */
    @Test fun f1_leavingTheChatDeclinesItsAskAndTheQuestionStaysNotSent() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val place = Place(near())
        wire.sealedPlaces += place.current!!.id
        val vm = vm(dao, HeldSendMachine(Storage()), wire, place, session = nearSession(backgroundScope, place))
        vm.send("hi"); advanceUntilIdle()
        assertTrue("the control: the ask is up", vm.state.value.hardwareConfirmRequested)
        vm.chatClosed(); advanceUntilIdle()
        assertFalse(vm.state.value.hardwareConfirmRequested)
        assertFalse("no turn parked", vm.turnLive())
        assertTrue(wire.sent.isEmpty())
        assertNull("nothing into the composer", vm.state.value.returnedQuestion)
        assertEquals("the question stays in its chat, with no reply", listOf("user" to "hi"), vm.state.value.messages.map { it.role to it.text })
        assertEquals(HeldSendMachine.Copy.NOT_SENT, vm.state.value.error)
        assertEquals("the ordinary retry sits on it", "hi", vm.retryTarget()?.text)
        assertFalse("never shown sealed", vm.state.value.messages.single().isE2EE)
        assertFalse(dao.messages.single { it.threadId == "t" && it.role == "user" }.isE2EE)
        // back in the chat: its retry, confirmed, goes — and is sealed only by the turn that sent it
        vm.chatOpened()
        vm.retryLastTurn(); advanceUntilIdle()
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        assertEquals(listOf("hi"), wire.sent.map { it.second?.substringBefore('\n') })
        assertTrue("sent sealed: sealed", vm.state.value.messages.first { it.role == "user" }.isE2EE)
    }

    /** the review's refinement: an ask that comes up after the chat was left is declined untapped too: the question stays, with retry. */
    @Test fun f1_aLateAskInALeftChatKeepsTheQuestionThere() = runTest(dispatcher) {
        val wire = Wire(); val place = Place(near())
        val vm = vm(dao(), HeldSendMachine(Storage()), wire, place, session = nearSession(backgroundScope, place))
        vm.send("asked as I left"); vm.chatClosed(); advanceUntilIdle()   // the ask arrives with the chat already left
        assertFalse(vm.state.value.hardwareConfirmRequested); assertFalse(vm.turnLive()); assertTrue(wire.sent.isEmpty())
        assertNull("nothing into A's composer", vm.state.value.returnedQuestion)
        // then a share arrives: it opens a new chat B with the shared draft (ShareIn); A is not touched
        val b = vm(dao("t", "b"), HeldSendMachine(Storage()), wire, place, thread = "b")
        b.chatOpened()
        assertNull("B's composer holds only the share", b.state.value.returnedQuestion)
        assertTrue(b.state.value.messages.isEmpty())
        assertEquals("the question still exists in A", listOf("user" to "asked as I left"), vm.state.value.messages.map { it.role to it.text })
        assertEquals("with retry", "asked as I left", vm.retryTarget()?.text)
        assertEquals(HeldSendMachine.Copy.NOT_SENT, vm.state.value.error)
        assertTrue(wire.sent.isEmpty())
    }

    /** the review's refinement: deleting a chat with an open ask drops it — nothing to the composer, nothing sent; nor after a confirm. */
    @Test fun f1_deletingAChatWithAnOpenAskSendsAndReturnsNothing() = runTest(dispatcher) {
        val wire = Wire(); val place = Place(near())
        val vm = vm(dao(), HeldSendMachine(Storage()), wire, place, session = nearSession(backgroundScope, place))
        vm.send("hi"); advanceUntilIdle()
        assertTrue(vm.state.value.hardwareConfirmRequested)
        vm.threadDeleted(); advanceUntilIdle()
        assertNull(vm.state.value.returnedQuestion); assertTrue(wire.sent.isEmpty())
        // a confirm that lands just before the delete: the send re-checks the chat and sends nothing
        val wire2 = Wire()
        val vm2 = vm(dao(), HeldSendMachine(Storage()), wire2, place, session = nearSession(backgroundScope, place))
        vm2.send("hi"); advanceUntilIdle()
        vm2.answerStillChecking(sendIt = true); vm2.threadDeleted(); advanceUntilIdle()
        assertNull(vm2.state.value.returnedQuestion); assertTrue(wire2.sent.isEmpty())
    }

    /** F1: an ask in chat A (A left) never blocks chat B's release; the ask is declined as A closes, and B's release runs. */
    @Test fun f1_anAskInAChatThatIsNotOpenNeverBlocksAnotherChatsRelease() = runTest(dispatcher) {
        val dao = dao("a", "b"); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val session = nearSession(backgroundScope, place)
        val vms = mutableMapOf<String, ChatViewModel>()
        fun others(me: String) = { vms.filterKeys { it != me }.values.any { it.turnLive() } }
        val a = vm(dao, machine, wire, place, thread = "a", anyTurnLive = others("a"), session = session).also { vms["a"] = it }
        val b = vm(dao, machine, wire, place, thread = "b", anyTurnLive = others("b"), session = session).also { vms["b"] = it }
        b.hold("held in b", gemma); advanceUntilIdle()
        place.current = near()
        a.send("a on near"); advanceUntilIdle()
        assertTrue(a.state.value.hardwareConfirmRequested)
        a.chatClosed(); b.chatOpened(); advanceUntilIdle()   // the user opens chat b
        place.current = phone
        val release = b.takeHeldRelease(gemma) { true }
        assertNotNull("a's ask was declined as a closed: b's release runs", release)
        b.retryHeld(release!!.messageID); advanceUntilIdle()
        assertEquals(listOf(phone.id to "held in b"), wire.sent)
    }

    /** F1: the open chat's own ask still counts: a hold and an ask in the same chat — the release waits for the answer. */
    @Test fun f1_aHoldAndAnAskInTheSameChatWait() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place, session = nearSession(backgroundScope, place))
        vm.hold("held question", gemma); advanceUntilIdle()
        place.current = near()
        vm.send("hi"); advanceUntilIdle()
        assertTrue(vm.state.value.hardwareConfirmRequested)
        place.current = phone
        assertNull("the ask is this chat's live turn", vm.takeHeldRelease(gemma) { true })
        vm.answerStillChecking(sendIt = false); advanceUntilIdle()
        assertNotNull("answered: the release goes", vm.takeHeldRelease(gemma) { true })
    }

    /**
     * F1: a confirmed "send anyway" never waits: another chat's turn running, it fails closed with the busy card, nothing is
     * sent, and the session — the other turn's bookkeeping, its sealed flag — is untouched.
     */
    @Test fun f1_aConfirmedSendWhileAnotherChatStreamsGetsTheBusyCard() = runTest(dispatcher) {
        val dao = dao("a", "b"); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(near())
        val session = nearSession(backgroundScope, place)
        wire.sealedPlaces += place.current!!.id   // it answers sealed, as near.ai does
        val vms = mutableMapOf<String, ChatViewModel>()
        fun others(me: String) = { vms.filterKeys { it != me }.values.any { it.turnLive() } }
        val a = vm(dao, machine, wire, place, thread = "a", anyTurnLive = others("a"), session = session).also { vms["a"] = it }
        val b = vm(dao, machine, wire, place, thread = "b", anyTurnLive = others("b"), session = session).also { vms["b"] = it }
        // a prior exchange in A (review of the pin-refusal round, item 1: the retry used to land on it)
        a.send("a's earlier question"); advanceUntilIdle()
        if (a.state.value.hardwareConfirmRequested) { a.answerStillChecking(sendIt = true); advanceUntilIdle() }
        assertEquals(1, wire.sent.size); wire.sent.clear()
        session.attestation = ai.teemoon.confidential.AttestationRecord.preview.copy(fetchedAt = ai.teemoon.confidential.AttestationRecord.preview.fetchedAt.plusSeconds(30))
        wire.gates += CompletableDeferred()
        b.send("b's question"); advanceUntilIdle()
        b.answerStillChecking(sendIt = true); dispatcher.scheduler.runCurrent(); advanceUntilIdle()
        assertTrue("b streams", b.state.value.isStreaming)
        assertEquals(1, wire.sent.size)
        val booked = session.bookkeeping()
        val bSealed = b.state.value.messages.first { it.role == "user" }.isE2EE
        // a new record lands while b streams: b's "send anyway" was for the old one, so a's send asks again (in the app only
        // the open chat can have an ask up; b's was answered before a was opened)
        val record = ai.teemoon.confidential.AttestationRecord.preview
        session.attestation = record.copy(fetchedAt = record.fetchedAt.plusSeconds(60))
        a.send("a's question"); advanceUntilIdle()
        assertTrue("the control: a asks", a.state.value.hardwareConfirmRequested)
        a.answerStillChecking(sendIt = true); advanceUntilIdle()
        assertEquals("the busy card", BUSY_NOTHING_SENT, a.state.value.lastError?.userMessage)
        assertNull("a refusal keeps the question in its chat: nothing to the composer", a.state.value.returnedQuestion)
        assertEquals("the unsent row stays", "a's question", a.state.value.messages.last { it.role == "user" }.text)
        assertEquals("the retry is the new question, not the older one", "a's question", a.retryTarget()?.text)
        assertEquals("nothing sent from a", 1, wire.sent.size)
        assertEquals("the session is b's as it was", booked, session.bookkeeping())
        assertEquals("b's sealed flag untouched", bSealed, b.state.value.messages.first { it.role == "user" }.isE2EE)
        assertTrue(b.state.value.isStreaming)
        wire.gates.clear()
    }

    private suspend fun kotlinx.coroutines.test.TestScope.retryOnGemmaWithNearActive(block: Boolean) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val session = nearSession(backgroundScope, place, block)
        val vm = vm(dao, machine, wire, place, session = session)
        vm.hold("held private question", gemma); advanceUntilIdle()
        machine.downloadsChanged(running = emptySet()) { false }
        place.current = near()
        val booked = session.bookkeeping()
        assertEquals("the control: near.ai's gate", if (block) ai.teemoon.confidential.TrustSendPolicy.BLOCK else ai.teemoon.confidential.TrustSendPolicy.ALLOW, session.sendPolicy)
        if (!block) assertTrue("the control: pending", session.sendPending)
        vm.retryQuestion(vm.state.value.messages.single().id); advanceUntilIdle()
        assertFalse("no ask from near.ai's gate", vm.state.value.hardwareConfirmRequested)
        assertEquals("reaches the phone wire", listOf(phone.id to "held private question"), wire.sent)
        assertEquals("near.ai's session unchanged", booked, session.bookkeeping())
        val q = vm.state.value.messages.first { it.role == "user" }
        assertFalse("never sealed", q.isE2EE)
        assertFalse("never sealed in the store", dao.messages.first { it.id == q.id }.isE2EE)
    }

    /** F2: "retry on gemma" while near.ai (BLOCK) is active never runs through near.ai's gate or session. */
    @Test fun f2_aPhoneRetryWithNearActiveInBlock() = runTest(dispatcher) { retryOnGemmaWithNearActive(block = true) }

    /** F2: and with near.ai's checks still running (pending): no ask, no canSeal on the phone question. */
    @Test fun f2_aPhoneRetryWithNearActivePending() = runTest(dispatcher) { retryOnGemmaWithNearActive(block = false) }

    /** F3: the phone-only mark is written before the question's Room row (a kill between leaves no unmarked question). */
    @Test fun f3_theMarkIsWrittenBeforeTheRow() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val place = Place(phone)
        val rowsAtWrite = mutableListOf<Int>()
        val storage = object : HeldSendMachine.Storage {
            var v: String? = null
            override fun read() = v
            override fun write(json: String?): Boolean { rowsAtWrite += dao.messages.count { it.threadId == "t" }; v = json; return true }
        }
        val vm = vm(dao, HeldSendMachine(storage), wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        assertEquals("the mark landed with no row yet", 0, rowsAtWrite.first())
        assertEquals(1, dao.messages.count { it.threadId == "t" })
    }

    /** F4: unreadable, ONE neutral line, under the composer only: no held row shows it. */
    @Test fun f4_unreadableShowsOneLineUnderTheComposerOnly() = runTest(dispatcher) {
        val (_, _, vm) = unreadableChat(Place(phone))
        assertEquals(HeldSendMachine.Copy.UNREADABLE, vm.heldLine(null))
        assertTrue("no row line", vm.notSent().isEmpty())
    }

    // the review's parity round (iOS rounds 14–16), 2026-12-18

    /** 1: an ask that can't be seen — a sheet, dialog or menu over the chat, the app in the background — is declined untapped. */
    @Test fun p1_aCoveredChatDeclinesItsAskToTheUnsentRow() = runTest(dispatcher) {
        val wire = Wire(); val place = Place(near())
        val vm = vm(dao(), HeldSendMachine(Storage()), wire, place, session = nearSession(backgroundScope, place))
        vm.send("hi"); advanceUntilIdle()
        assertTrue(vm.state.value.hardwareConfirmRequested)
        vm.chatCovered(true); advanceUntilIdle()
        assertFalse(vm.state.value.hardwareConfirmRequested); assertFalse(vm.turnLive()); assertTrue(wire.sent.isEmpty())
        assertNull(vm.state.value.returnedQuestion)
        assertEquals("hi", vm.retryTarget()?.text); assertEquals(HeldSendMachine.Copy.NOT_SENT, vm.state.value.error)
        // still covered when the next ask would come up: declined at once
        vm.send("again"); advanceUntilIdle()
        assertFalse(vm.state.value.hardwareConfirmRequested); assertFalse(vm.turnLive()); assertTrue(wire.sent.isEmpty())
        assertEquals(listOf("hi", "again"), vm.state.value.messages.map { it.text })
    }

    /**
     * The store wiped under an open chat whose ask is still up (1.2.2: a seeded launch in a shared test process; a chat whose
     * row was never written is the same): the ask is declined as the chat is covered, and the unsent row's write fails on the
     * foreign key. Nothing of the chat is left to protect, so the held-send state stays readable. It read "held questions can't
     * be read on this phone", web search off, for every chat until the app was restarted, with no held-send file on disk.
     */
    @Test fun p1_aChatWipedUnderItsAskIsNoStoreFault() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val place = Place(near())
        val vm = vm(dao, machine, Wire(), place, session = nearSession(backgroundScope, place))
        vm.send("hi"); advanceUntilIdle()
        assertTrue(vm.state.value.hardwareConfirmRequested)
        dao.deleteAllThreads(); dao.deleteAllMessages()
        vm.chatCovered(true); advanceUntilIdle()
        assertTrue("nothing was written to a chat that is gone", dao.messages.isEmpty())
        assertFalse("readable", machine.unreadable)
    }

    /**
     * 3: a refusal that returns a fresh send's question (would-go-plain, here; busy and a re-read gate after an ask take the
     * same path) landing while ANOTHER chat is open keeps A's row unsent with retry: nothing goes to a composer over B.
     * Send in A on near.ai, open B and pick another place there; A's turn finds near.ai no longer its place.
     */
    @Test fun p3_aRefusalWhileAnotherChatIsOpenKeepsTheRow() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val place = Place(near())
        val vm = vm(dao, HeldSendMachine(Storage()), wire, place, session = nearSession(backgroundScope, place))
        vm.send("hi"); vm.chatClosed(); place.current = Provider.fireworks
        advanceUntilIdle()
        assertFalse(vm.state.value.hardwareConfirmRequested)
        assertTrue(wire.sent.isEmpty())
        assertNull("the composer is unchanged", vm.state.value.returnedQuestion)
        assertEquals("A keeps its unsent row", listOf("user" to "hi"), vm.state.value.messages.map { it.role to it.text })
        assertEquals("with retry", "hi", vm.retryTarget()?.text)
        assertFalse(dao.messages.single { it.threadId == "t" && it.role == "user" }.isE2EE)
    }

    /** 4: a refused gateway pin after the gate does not end marked sealed — a fresh read of the store says unsealed. */
    @Test fun p4_aRefusedPinIsUnsealedInAFreshRead() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val place = Place(near())
        wire.sealedPlaces += place.current!!.id
        wire.failWith = ai.teemoon.inference.LlmError(ai.teemoon.inference.LlmError.Source.Provider("near.ai"), "refused", underlyingError = ai.teemoon.confidential.GatewayPinRefused())
        val vm = vm(dao, HeldSendMachine(Storage()), wire, place, session = nearSession(backgroundScope, place))
        vm.send("hi"); advanceUntilIdle()
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        assertEquals(1, wire.sent.size)
        assertFalse("fresh read", dao.messages.single { it.threadId == "t" && it.role == "user" }.isE2EE)
    }

    /**
     * 4 (the sealed-mark rule, corrected 2026-12-18): a question sealed at T1 and retried now keeps T1 — still found for a
     * window around T1 — and the retry, killed mid-stream, is found through its own reply row: created at the gate, sealed,
     * timed then (a window around now).
     */
    @Test fun p4_aSealedQuestionKeepsItsTimeAndARetryLeavesItsOwnSealedRow() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val place = Place(near())
        wire.sealedPlaces += place.current!!.id
        var clock = 1_000_000L
        val vm = vm(dao, HeldSendMachine(Storage()), wire, place, session = nearSession(backgroundScope, place), now = { clock += 7; clock })
        wire.failNext = 1   // sent sealed, then the stream failed: bytes may have left, so the mark stays
        vm.send("hi"); advanceUntilIdle()
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        val first = dao.messages.single { it.threadId == "t" && it.role == "user" }
        assertTrue("sealed at T1", first.isE2EE)
        clock += 100_000   // later
        val latch = CompletableDeferred<Unit>(); wire.gates += latch
        vm.retryLastTurn(); advanceUntilIdle()
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        assertTrue("mid-stream", vm.state.value.isStreaming)
        val q = dao.messages.single { it.threadId == "t" && it.role == "user" }
        assertTrue("never unmarked", q.isE2EE)
        assertEquals("its time never moves: found for a window around T1", first.timestamp, q.timestamp)
        val reply = dao.messages.single { it.threadId == "t" && it.role == "assistant" }
        assertTrue("the retry's own row, sealed", reply.isE2EE)
        assertTrue("timed at the retry's gate (a window around now)", reply.timestamp > first.timestamp + 100_000)
        // review of the pin-refusal round, item 3: through to completion, the reply keeps its gate time
        clock += 50_000
        latch.complete(Unit); advanceUntilIdle()
        val done = dao.messages.single { it.threadId == "t" && it.role == "assistant" }
        assertEquals("complete", done.status)
        assertEquals("the reply time unchanged by the turn's end", reply.timestamp, done.timestamp)
    }

    /** 4: a fresh send times its question and its reply at the gate; a kill mid-stream reads both sealed. */
    @Test fun p4_aFreshSendIsTimedAtTheGate() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val place = Place(near())
        wire.sealedPlaces += place.current!!.id
        var clock = 1_000_000L
        val vm = vm(dao, HeldSendMachine(Storage()), wire, place, session = nearSession(backgroundScope, place), now = { clock += 7; clock })
        wire.gates += CompletableDeferred()
        vm.send("hi"); advanceUntilIdle()
        val tapped = dao.messages.single { it.threadId == "t" && it.role == "user" }.timestamp
        clock += 50_000   // the ask is up a while
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        val q = dao.messages.single { it.threadId == "t" && it.role == "user" }
        val reply = dao.messages.single { it.threadId == "t" && it.role == "assistant" }
        assertTrue(q.isE2EE); assertTrue(reply.isE2EE)
        assertTrue("timed at the gate, not the tap", q.timestamp >= tapped + 50_000)
        assertEquals(q.timestamp + 1, reply.timestamp)
        wire.gates.clear()
    }

    /** 4: a pin refusal on the turn's SECOND request (after a tool round) stays sealed: the first request may have left. */
    @Test fun p4_aPinRefusalOnRequestTwoStaysSealed() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val place = Place(near())
        wire.sealedPlaces += place.current!!.id
        wire.scripted += { _ -> TurnResult(content = "", finishReason = "tool_calls", toolCalls = mapOf(0 to ai.teemoon.inference.ToolCallState("c1", "no_such_tool", "{}"))) }
        wire.scripted += { _ -> throw ai.teemoon.inference.LlmError(ai.teemoon.inference.LlmError.Source.Provider("near.ai"), "refused", underlyingError = ai.teemoon.confidential.GatewayPinRefused()) }
        val session = nearSession(backgroundScope, place)
        val vm = vm(dao, HeldSendMachine(Storage()), wire, place, session = session)
        vm.send("hi"); advanceUntilIdle()
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        assertEquals("the control: two requests", 2, wire.sent.size)
        assertTrue("stays sealed", dao.messages.single { it.threadId == "t" && it.role == "user" }.isE2EE)
        // review of the pin-refusal round, item 2: a refusal on a later request is a refusal after bytes — the card and the session say so
        assertFalse("${vm.state.value.lastError?.userMessage}", vm.state.value.lastError?.userMessage.orEmpty().contains("nothing was sent"))
        assertEquals("consistent with the sealed rows", true, session.lastRequestUsedE2EE)
    }

    /** 4: a kill while the ask is up reads unsealed (the question is created unmarked). */
    @Test fun p4_aKillWhileAskedReadsUnsealed() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val place = Place(near())
        val vm = vm(dao, HeldSendMachine(Storage()), wire, place, session = nearSession(backgroundScope, place))
        vm.send("hi"); advanceUntilIdle()
        assertTrue(vm.state.value.hardwareConfirmRequested)
        assertFalse("the store, as a kill now would leave it", dao.messages.single { it.threadId == "t" && it.role == "user" }.isE2EE)
    }

    /** 7: a delete tapped and not landed yet: every send guard reads it — no send, hold, release or retry. */
    @Test fun p7_aTappedDeleteThatHasNotLandedSendsNothing() = runTest(dispatcher) {
        var deleting = false
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place, isDeleted = { deleting })
        vm.hold("held question", gemma); advanceUntilIdle()
        wire.failNext = 1
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        deleting = true   // the delete is tapped; the store has not deleted the chat yet
        vm.send("after the tap"); advanceUntilIdle()
        vm.retryLastTurn(); advanceUntilIdle()
        assertFalse(vm.hold("another", gemma))
        place.current = phone
        assertNull(vm.takeHeldRelease(gemma) { true })
        vm.retryQuestion(vm.state.value.messages.first { it.text == "held question" }.id); advanceUntilIdle()
        assertEquals("only the send before the tap", listOf("hi"), wire.sent.map { it.second?.substringBefore('\n') })
    }

    // iOS round-18 parity (2026-12-18)

    private fun pinRefusal(bytesWritten: Boolean = false) = ai.teemoon.inference.LlmError(ai.teemoon.inference.LlmError.Source.Provider("near.ai"),
        ai.teemoon.confidential.GatewayPinRefused.USER_MESSAGE, underlyingError = ai.teemoon.confidential.GatewayPinRefused(requestBytesWritten = bytesWritten))

    /** A sealed chat with one completed sealed exchange, the clock ticking. */
    private suspend fun kotlinx.coroutines.test.TestScope.sealedChat(dao: FakeChatDao, wire: Wire, clock: LongArray): ChatViewModel {
        val place = Place(near()); wire.sealedPlaces += place.current!!.id
        val vm = vm(dao, HeldSendMachine(Storage()), wire, place, session = nearSession(backgroundScope, place), now = { clock[0] += 7; clock[0] })
        vm.send("hi"); advanceUntilIdle()
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        return vm
    }

    /** (a) A sealed Think Harder that completes keeps its gate time: the reply is dated before the latch opened, not at the end. */
    @Test fun r18a_aCompletedSealedThinkHarderKeepsItsGateTime() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val clock = longArrayOf(1_000_000L)
        val vm = sealedChat(dao, wire, clock)
        val latch = CompletableDeferred<Unit>(); wire.gates += latch
        wire.replies += "a harder answer"
        vm.retryLastTurn(effort = ai.teemoon.inference.ReasoningEffort.THINK_HARDER); advanceUntilIdle()
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        assertTrue(vm.state.value.isStreaming)
        clock[0] += 60_000; val latchOpenedAt = clock[0]
        latch.complete(Unit); advanceUntilIdle()
        val reply = dao.messages.single { it.threadId == "t" && it.role == "assistant" }
        assertEquals("a harder answer", reply.content)
        assertTrue("sealed", reply.isE2EE)
        assertTrue("dated at its gate, before the latch opened: ${reply.timestamp} < $latchOpenedAt", reply.timestamp < latchOpenedAt)
    }

    /** (a) A killed sealed Think Harder: its own gate row reads sealed, timed at its gate, in a fresh read of the store. */
    @Test fun r18a_aKilledSealedThinkHarderReadsSealedAtItsGate() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val clock = longArrayOf(1_000_000L)
        val vm = sealedChat(dao, wire, clock)
        val oldReply = dao.messages.single { it.threadId == "t" && it.role == "assistant" }.id
        wire.gates += CompletableDeferred()
        val before = clock[0]
        vm.retryLastTurn(effort = ai.teemoon.inference.ReasoningEffort.THINK_HARDER); advanceUntilIdle()
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        // the process dies here: a fresh read
        val gateRow = dao.messages.single { it.threadId == "t" && it.role == "assistant" && it.id != oldReply }
        assertTrue(gateRow.isE2EE)
        assertTrue("timed at its gate", gateRow.timestamp > before && gateRow.timestamp <= clock[0] + 1)
        wire.gates.clear()
    }

    /** the review's decision: a sealed Think Harder stopped after text keeps its gate row, visible, reading "stopped". */
    @Test fun r18_aStoppedSealedThinkHarderKeepsItsRowVisible() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val clock = longArrayOf(1_000_000L)
        val vm = sealedChat(dao, wire, clock)
        val latch = CompletableDeferred<Unit>()
        wire.scripted += { onPartial -> onPartial("some harder text"); latch.await(); TurnResult(content = "some harder text") }
        vm.retryLastTurn(effort = ai.teemoon.inference.ReasoningEffort.THINK_HARDER); advanceUntilIdle()
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        vm.stop(); advanceUntilIdle()
        val rows = dao.messages.filter { it.threadId == "t" && it.role == "assistant" }.sortedBy { it.timestamp }
        assertEquals("the old answer and the stopped one", 2, rows.size)
        assertEquals("stopped", rows.last().status); assertTrue(rows.last().isE2EE)
        val shown = vm.state.value.messages.last()
        assertEquals(rows.last().id, shown.id); assertNotNull("its marker shows", shown.marker)
    }

    /** (b) A fresh send pin-refused, then its retry pin-refused again: no crash, the question unmarked. */
    @Test fun r18b_twoPinRefusalsLeaveTheQuestionUnmarked() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val place = Place(near()); wire.sealedPlaces += place.current!!.id
        val vm = vm(dao, HeldSendMachine(Storage()), wire, place, session = nearSession(backgroundScope, place))
        wire.failWith = pinRefusal()
        vm.send("hi"); advanceUntilIdle()
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        wire.failWith = pinRefusal()
        vm.retryLastTurn(); advanceUntilIdle()
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        assertEquals(2, wire.sent.size)
        val rows = dao.messages.filter { it.threadId == "t" }
        assertFalse("${rows.map { it.role to it.isE2EE }}", rows.any { it.isE2EE })
        assertFalse(vm.state.value.messages.any { it.isE2EE })
    }

    /** (c) A pin refusal after request bytes were written (OkHttp's transparent retry on a reused connection) stays sealed. */
    @Test fun r18c_aPinRefusalAfterBytesWereWrittenStaysSealed() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val place = Place(near()); wire.sealedPlaces += place.current!!.id
        val session = nearSession(backgroundScope, place)
        val vm = vm(dao, HeldSendMachine(Storage()), wire, place, session = session)
        wire.failWith = pinRefusal(bytesWritten = true)   // the seam: GatewayPinRefused.requestBytesWritten, set by the transport's EventListener
        vm.send("hi"); advanceUntilIdle()
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        assertTrue(dao.messages.single { it.threadId == "t" && it.role == "user" }.isE2EE)
        // iOS round 20c: the card makes no claim about what left — the generic failed-send card, not "nothing was sent"
        val card = vm.state.value.lastError?.userMessage
        assertNotEquals(ai.teemoon.confidential.GatewayPinRefused.USER_MESSAGE, card)
        assertFalse("$card", card.orEmpty().contains("nothing was sent"))
        assertEquals(ai.teemoon.inference.NetworkFailure.cardMessage(vm.state.value.lastError!!.underlyingError!!, place.current!!.name, answerStarted = false, selfHosted = false), card)
        // the session's "last request used E2EE" agrees with the sealed rows, and the record is still refetched
        assertEquals(true, session.lastRequestUsedE2EE)
        val record = ai.teemoon.confidential.AttestationRecord.preview
        assertTrue("the record is refetched (already, here) or marked to be", session.attestation != record || session.recordNeedsRefetch(record))
    }

    /** (d) The gate save fails closed: it can't be written, so the send doesn't go; the question stays, unmarked, with retry. */
    @Test fun r18d_aGateSaveThatFailsSendsNothing() = runTest(dispatcher) {
        val inner = dao()
        val failing = object : ai.teemoon.chat.ChatDao by inner {
            override suspend fun gateSave(questionId: String, at: Long?, reply: ai.teemoon.chat.MessageEntity) { throw java.io.IOException("disk full") }
        }
        val wire = Wire(); val place = Place(near()); wire.sealedPlaces += place.current!!.id
        val vm = ChatViewModel(repo = ChatRepository(failing), threadId = "t", provider = { place.current },
            makeTransport = { p, _, _, _, _, _, _ -> wire.transport(p) }, heldSends = HeldSendMachine(Storage()), session = nearSession(backgroundScope, place))
        vm.send("hi"); advanceUntilIdle()
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        assertTrue("nothing sent: ${wire.sent}", wire.sent.isEmpty())
        assertEquals("one string, final (the maintainer's call, 2026-12-18)", "not sent · couldn't save chat · retry", GATE_SAVE_FAILED)
        assertEquals("${vm.state.value.lastError?.underlyingError}", GATE_SAVE_FAILED, vm.state.value.lastError?.userMessage)
        // a held-back fresh send, confirmed, whose save then failed: a failed row with retry, never the question in limbo
        assertTrue("it was held back and confirmed", wire.sent.isEmpty())
        assertEquals("the question stays in the chat", "hi", vm.state.value.messages.first { it.role == "user" }.text)
        assertEquals("failed", inner.messages.single { it.threadId == "t" && it.role == "assistant" }.status)
        assertFalse(vm.turnLive())
        assertEquals("hi", vm.retryTarget()?.text)
        assertFalse(inner.messages.single { it.threadId == "t" && it.role == "user" }.isE2EE)
        assertFalse(vm.state.value.messages.any { it.isE2EE })
    }

    /** (e) A take-back on a turn that is no longer live (stopped as the refusal came back) still reaches the store. */
    @Test fun r18e_aTakeBackOnATurnNoLongerLiveIsSaved() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val place = Place(near()); wire.sealedPlaces += place.current!!.id
        lateinit var vm: ChatViewModel
        wire.scripted += { _ -> vm.stop(); throw pinRefusal() }
        vm = vm(dao, HeldSendMachine(Storage()), wire, place, session = nearSession(backgroundScope, place))
        vm.send("hi"); advanceUntilIdle()
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        val rows = dao.messages.filter { it.threadId == "t" }
        assertFalse("${rows.map { it.role to it.isE2EE }}", rows.any { it.isE2EE })
    }

    // review of the pin-refusal round fixes (2026-12-18)

    /** 4: while unreadable, a cloud turn carries no tools either (the cloud twin of the phone test). */
    @Test fun rv4_unreadable_aCloudTurnCarriesNoTools() = runTest(dispatcher) {
        val (_, wire, vm) = unreadableChat(Place(Provider.fireworks), groundingKey = { "a-brave-key" })
        vm.send("on the cloud"); advanceUntilIdle()
        assertEquals(listOf("user"), wire.transcripts.single().map { it.first })
        assertTrue("${wire.tools.single()}", wire.tools.single().isEmpty())
    }

    /** 6: a phone-only mark that can't be written holds nothing: no row, the draft kept (hold says false). */
    @Test fun rv6_aMarkThatCannotBeWrittenHoldsNothing() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val place = Place(phone)
        val failing = object : HeldSendMachine.Storage { override fun read(): String? = null; override fun write(json: String?) = false }
        val vm = vm(dao, HeldSendMachine(failing), wire, place)
        assertFalse("the composer keeps its draft", vm.hold("held question", gemma)); advanceUntilIdle()
        assertTrue(vm.state.value.messages.isEmpty())
        assertTrue(dao.messages.none { it.threadId == "t" })
    }

    /** 8: an untapped decline's unsent row survives process death: its reply row is FAILED, read back as "didn't finish" with retry. */
    @Test fun rv8_anUntappedDeclineSurvivesARelaunch() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val place = Place(near())
        val vm = vm(dao, HeldSendMachine(Storage()), wire, place, session = nearSession(backgroundScope, place))
        vm.send("hi"); advanceUntilIdle()
        vm.chatClosed(); advanceUntilIdle()
        val row = dao.messages.single { it.threadId == "t" && it.role == "assistant" }
        assertEquals("failed", row.status); assertFalse(row.isE2EE)
        val relaunched = vm(dao, HeldSendMachine(Storage()), wire, place)
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        assertEquals(ai.teemoon.chat.ReplyMarker.DIDNT_FINISH.rawValue, relaunched.state.value.messages.last().marker)
        assertEquals("hi", relaunched.retryTarget()?.text)
    }

    // final lows (2026-12-18)

    /**
     * L3, and F2 of the security check of the write-ahead round: a phone-only mark that can't be written sends nothing — the turn is
     * refused before the wire with the "couldn't save chat" card, and no failure is kept in memory only. The
     * next request, to the cloud, still leaves the held question out.
     */
    @Test fun fl3_aMarkThatCantBeWrittenSendsNothing() = runTest(dispatcher) {
        var failing = false
        val storage = object : HeldSendMachine.Storage { var v: String? = null; override fun read() = v
            override fun write(json: String?): Boolean { if (failing) return false; v = json; return true } }
        val machine = HeldSendMachine(storage); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        val sent = wire.transcripts.size
        failing = true
        vm.send("and another on the phone"); advanceUntilIdle()   // its reply's mark (markPhoneOnlyReply) can't be written
        assertEquals("the turn sent nothing", sent, wire.transcripts.size)
        assertEquals(GATE_SAVE_FAILED, vm.state.value.notice)
        assertEquals("back in the composer", "and another on the phone", vm.state.value.returnedQuestion?.text)
        assertFalse("nothing held in memory only", machine.unreadable)
        failing = false
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        assertFalse("${wire.transcripts.last()}", wire.transcripts.last().any { it.second.contains("held private question") })
    }

    /**
     * A storage that refuses every write adding a phone-only mark it did not hold (a new question id), and only those: the
     * mark a release or a retry re-saves its question under. Every other write lands.
     */
    private class MarkRefusingStorage : HeldSendMachine.Storage {
        var v: String? = null; var refusing = false
        private fun marks(json: String?): Set<String> = json?.let { raw ->
            (kotlinx.serialization.json.Json.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonObject)?.get("phoneOnly")
                ?.let { it as? kotlinx.serialization.json.JsonObject }?.values?.flatMap { (it as kotlinx.serialization.json.JsonObject).keys }?.toSet()
        }.orEmpty()
        override fun read() = v
        override fun write(json: String?): Boolean { if (refusing && !marks(v).containsAll(marks(json))) return false; v = json; return true }
    }

    /** What a cloud request after the refusal must never carry. */
    private fun Wire.carriedAfter(n: Int, text: String) = transcripts.drop(n).any { t -> t.any { it.second.contains(text) } }

    /**
     * H1 (the final check of the hardened-tip round), the release: the re-saved question's mark can't be written. Nothing is sent, and the
     * question doesn't stay in the transcript as sendable history: it goes back to the composer, the "couldn't save" notice
     * shows, and the next cloud send — and one after a relaunch — never carries it. M1: the next send's reply is shown
     * and saved (the reply machine never entered the refused turn).
     */
    @Test fun h1_aReleaseWhoseMarkCantBeSavedGoesBackToTheComposer() = runTest(dispatcher) {
        val dao = dao(); val storage = MarkRefusingStorage(); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, HeldSendMachine(storage), wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        val release = vm.takeHeldRelease(gemma) { true }!!
        storage.refusing = true
        vm.retryHeld(release.messageID); advanceUntilIdle()
        storage.refusing = false
        assertTrue("nothing sent: ${wire.sent}", wire.sent.isEmpty())
        assertFalse("out of the transcript", vm.state.value.messages.any { it.text == "held private question" })
        assertFalse("out of the store", dao.messages.any { it.content == "held private question" })
        assertEquals("back in the composer", "held private question", vm.state.value.returnedQuestion?.text)
        assertEquals(GATE_SAVE_FAILED, vm.state.value.notice)
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        assertFalse("${wire.transcripts}", wire.carriedAfter(0, "held private question"))
        assertEquals("M1: the next send's reply is shown", listOf("hi", "an answer"), vm.state.value.messages.map { it.text })
        assertTrue("...and saved", dao.messages.any { it.role == "assistant" && it.content == "an answer" })
        val relaunched = vm(dao, HeldSendMachine(storage), wire, place)
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        val n = wire.transcripts.size
        relaunched.send("after the relaunch"); advanceUntilIdle()
        assertFalse(wire.carriedAfter(n, "held private question"))
    }

    /**
     * M1 (the final check of the hardened-tip round): after a turn refused for a mark that couldn't be saved, the next send works — its
     * reply is shown and saved. The refusal used to fire an Error the reply machine ignores in GATING: the machine stayed
     * there, and the next send's reply was neither shown nor saved.
     */
    @Test fun m1_theSendAfterARefusedMarkIsShownAndSaved() = runTest(dispatcher) {
        val dao = dao(); val storage = MarkRefusingStorage(); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, HeldSendMachine(storage), wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        val release = vm.takeHeldRelease(gemma) { true }!!
        storage.refusing = true
        vm.retryHeld(release.messageID); advanceUntilIdle()
        storage.refusing = false
        place.current = Provider.fireworks
        wire.replies += "the next answer"
        vm.send("next"); advanceUntilIdle()
        assertEquals("shown", "the next answer", vm.state.value.messages.last().text)
        assertTrue("saved", dao.messages.any { it.role == "assistant" && it.content == "the next answer" })
    }

    /**
     * H2 (the wire model, "Up to the wire"; no fault, 1 kill): the user removes a held question. Its row delete is queued;
     * the mark used to be dropped at once. Killed before the delete lands: the next launch has the row and no mark, and the
     * next cloud request carried it. The mark now stays until the delete has landed.
     */
    @Test fun h2_aKillBeforeARemovedQuestionsDeleteLandsKeepsItsMark() = runTest(dispatcher) {
        val dao = dao(); val storage = Storage(); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, HeldSendMachine(storage), wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        val q = vm.state.value.messages.first { it.text == "held private question" }
        dao.deletesNeverLand = CompletableDeferred()   // the process is killed before the queued delete lands
        vm.removeQuestion(q.id); advanceUntilIdle()
        assertTrue("the row is still in the store", dao.messages.any { it.id == q.id })
        val relaunched = vm(dao, HeldSendMachine(storage), wire, Place(Provider.fireworks))
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        assertTrue("its mark survived the kill", q.id in relaunched.phoneOnlyIds())
        relaunched.send("hi"); advanceUntilIdle()
        assertFalse("${wire.transcripts}", wire.carriedAfter(0, "held private question"))
    }

    /** H2: with no kill, the removed question's mark goes once its delete has landed. */
    @Test fun h2_aRemovedQuestionsMarkGoesOnceItsDeleteHasLanded() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        val q = vm.state.value.messages.first { it.text == "held private question" }
        vm.removeQuestion(q.id); advanceUntilIdle()
        assertFalse(dao.messages.any { it.id == q.id })
        assertTrue("pruned after the delete", machine.phoneOnly("t").isEmpty())
        assertNull(machine.held("t"))
    }

    /**
     * H3 (the wire model; no fault, 1 kill): the chat is read (restore, a store snapshot that lags) while its writes are
     * still queued — the held row's add, then the release's replace of it by the re-saved id. The prune dropped the held
     * row's mark (neither the snapshot nor the transcript had it); the add landed, the process was killed before the
     * replace: the next launch had the row and no mark. Marks are now pruned only when none of the chat's writes is queued.
     */
    @Test fun h3_aReadWhileWritesAreQueuedPrunesNothing() = runTest(dispatcher) {
        val dao = dao(); val storage = Storage(); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, HeldSendMachine(storage), wire, place)
        dao.deletesNeverLand = CompletableDeferred()   // the replace's delete: killed before it lands
        wire.gates += CompletableDeferred()             // the phone turn never completes
        vm.hold("held private question", gemma)        // mark a; the row's add is queued
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID)   // marks {a, b}; the replace is queued once the turn commits
        dispatcher.scheduler.runCurrent()
        vm.restore(emptyList())                          // a snapshot from before any of it landed
        advanceUntilIdle()
        val a = dao.messages.first { it.content == "held private question" }
        val relaunched = vm(dao, HeldSendMachine(storage), wire, Place(Provider.fireworks))
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        assertTrue("the held row's mark survived: ${a.id} ${storage.v}", a.id in relaunched.phoneOnlyIds())
        val n = wire.transcripts.size
        relaunched.send("hi"); advanceUntilIdle()
        assertFalse("${wire.transcripts.drop(n)}", wire.carriedAfter(n, "held private question"))
    }

    /**
     * F1 (the Fable check of the composer tip), as reproduced: a refused row's store delete waits; a cloud send meanwhile —
     * its turn-end prune dropped the row's mark (the transcript no longer had it); the delete then failed. At the next
     * launch the row was there, unmarked, and the next cloud request carried it.
     */
    @Test fun f1_aCloudTurnWhileARefusedRowsDeleteWaitsKeepsItsMark() = runTest(dispatcher) {
        val dao = dao(); val storage = MarkRefusingStorage(); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, HeldSendMachine(storage), wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        val release = vm.takeHeldRelease(gemma) { true }!!
        val gate = CompletableDeferred<Unit>(); dao.deletesNeverLand = gate
        storage.refusing = true; vm.retryHeld(release.messageID); storage.refusing = false
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()               // its turn ends while the delete waits
        dao.failDeletes = true; gate.complete(Unit); advanceUntilIdle()
        dao.failDeletes = false; dao.deletesNeverLand = null
        assertTrue("the delete failed: the row is still in the store", dao.messages.any { it.content == "held private question" })
        val relaunched = vm(dao, HeldSendMachine(storage), wire, Place(Provider.fireworks))
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        val n = wire.transcripts.size
        relaunched.send("after the relaunch"); advanceUntilIdle()
        assertFalse("${wire.transcripts.drop(n)}", wire.carriedAfter(n, "held private question"))
    }

    /**
     * A GUARD, not red-first: it passes on every earlier round it can be built against (a write queued behind the delete
     * kept the deferred prune from running before the store fault was set).
     * F1: the chat read while that delete waits (restore) asks for a prune, which used to run as the delete failed —
     * before the store fault was set — against a transcript that no longer had the row. The row's id now still exists
     * for every prune until its delete has landed.
     */
    @Test fun f1_aReadWhileARefusedRowsDeleteWaitsKeepsItsMark() = runTest(dispatcher) {
        val dao = dao(); val storage = MarkRefusingStorage(); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, HeldSendMachine(storage), wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        val release = vm.takeHeldRelease(gemma) { true }!!
        val gate = CompletableDeferred<Unit>(); dao.deletesNeverLand = gate
        storage.refusing = true; vm.retryHeld(release.messageID); storage.refusing = false
        dispatcher.scheduler.runCurrent()
        vm.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        dao.failDeletes = true; gate.complete(Unit); advanceUntilIdle()
        dao.failDeletes = false; dao.deletesNeverLand = null
        val q = dao.messages.first { it.content == "held private question" }
        val relaunched = vm(dao, HeldSendMachine(storage), wire, Place(Provider.fireworks))
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        assertTrue("its mark is on disk: ${storage.v}", q.id in relaunched.phoneOnlyIds())
        relaunched.send("after the relaunch"); advanceUntilIdle()
        assertFalse(wire.carriedAfter(0, "held private question"))
    }

    /** Info: the chat deleted while a refused row's delete waits is not a store fault — the app does not go unreadable. */
    @Test fun info_aChatDeletedWhileARefusedRowsDeleteWaitsLeavesTheAppReadable() = runTest(dispatcher) {
        val dao = dao(); val storage = MarkRefusingStorage(); val machine = HeldSendMachine(storage); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        val release = vm.takeHeldRelease(gemma) { true }!!
        val gate = CompletableDeferred<Unit>(); dao.deletesNeverLand = gate
        storage.refusing = true; vm.retryHeld(release.messageID); storage.refusing = false
        dispatcher.scheduler.runCurrent()
        vm.threadDeleted()
        gate.complete(Unit); advanceUntilIdle()
        assertFalse("readable", machine.unreadable)
    }

    /** Info: a hold clears the "couldn't save" line (it is about a question that is now held). */
    @Test fun info_aHoldClearsTheNotice() = runTest(dispatcher) {
        val dao = dao(); val storage = MarkRefusingStorage(); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, HeldSendMachine(storage), wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        storage.refusing = true; vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); storage.refusing = false
        advanceUntilIdle()
        assertEquals(GATE_SAVE_FAILED, vm.state.value.notice)
        assertTrue(vm.hold("held private question", gemma)); advanceUntilIdle()
        assertNull(vm.state.value.notice)
    }

    /**
     * F3 (the Fable check of the composer tip): Think Harder on a phone-only question whose mark can't be saved goes like
     * the other refusals — the question and the reply it would supersede leave the transcript and the store, the text
     * goes back to the composer, the superseding state clears — and nothing of it rides a later cloud request.
     */
    @Test fun f3_aRefusedThinkHarderOnAPhoneOnlyQuestionGoesBackToTheComposer() = runTest(dispatcher) {
        val dao = dao(); val storage = LatchStorage(); val machine = HeldSendMachine(storage); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        wire.cutNext = 1
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()   // cut off: still phone-only
        val cut = vm.state.value.messages.last { it.role == "assistant" }.id
        assertTrue("the control: the phone can think harder here", vm.canThinkHarder(cut))
        val n = wire.transcripts.size
        storage.failing = true
        vm.thinkHarder(cut); advanceUntilIdle()
        storage.failing = false
        assertEquals("nothing sent", n, wire.transcripts.size)
        assertFalse("out of the transcript", vm.state.value.messages.any { it.text == "held private question" || it.id == cut })
        assertFalse("out of the store", dao.messages.any { it.content == "held private question" || it.id == cut })
        assertEquals("held private question", vm.state.value.returnedQuestion?.text)
        assertFalse("superseding cleared", vm.state.value.superseding.isActive)
        assertEquals(GATE_SAVE_FAILED, vm.state.value.notice)
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        assertFalse(wire.carriedAfter(n, "held private question"))
    }

    /** F3: Think Harder on another question, refused for a reply mark it needed: the exchange stands, nothing is sent. */
    @Test fun f3_aRefusedThinkHarderOnAnotherQuestionKeepsTheExchange() = runTest(dispatcher) {
        val dao = dao(); val storage = LatchStorage(); val machine = HeldSendMachine(storage); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        vm.send("and another"); advanceUntilIdle()
        val first = vm.state.value.messages.last { it.role == "assistant" }
        val n = wire.transcripts.size
        storage.failing = true
        vm.thinkHarder(first.id); advanceUntilIdle()
        storage.failing = false
        assertEquals("nothing sent", n, wire.transcripts.size)
        assertEquals("the exchange stands", first.text, vm.state.value.messages.last().text)
        assertTrue(vm.state.value.messages.any { it.text == "and another" })
        assertNull("nothing to give back", vm.state.value.returnedQuestion)
        assertFalse(vm.state.value.superseding.isActive)
        assertEquals(GATE_SAVE_FAILED, vm.state.value.notice)
    }

    /**
     * Only a chat the store says is gone excuses a failed delete (1.2.2). A store that can't say whether the chat is there has
     * not said it is gone: the row may be in it, so its mark is kept and the store reads unreadable for this process.
     */
    @Test fun aStoreThatCantSayWhetherTheChatIsThereIsStillAFault() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val place = Place(phone)
        val vm = vm(dao, machine, Wire(), place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        val q = vm.state.value.messages.first { it.text == "held private question" }
        dao.failDeletes = true; dao.failThreadLookups = true
        vm.removeQuestion(q.id); advanceUntilIdle()
        assertTrue("its mark is kept", q.id in machine.phoneOnly("t"))
        assertTrue("a store that did not answer read as a chat that is gone", machine.unreadable)
    }

    /**
     * The Fable check of the look-first round, H1: a remove whose store delete throws used to run the deferred prune in its
     * finally — the mark went, the row stayed, and after a relaunch the next cloud request carried it. A mark now goes only
     * after its row's delete is durable; a delete that fails keeps it (and the store reads unreadable for this process).
     */
    @Test fun fc_h1_aRemoveWhoseDeleteThrowsKeepsTheMark() = runTest(dispatcher) {
        val dao = dao(); val storage = Storage(); val machine = HeldSendMachine(storage); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        val q = vm.state.value.messages.first { it.text == "held private question" }
        dao.failDeletes = true
        vm.removeQuestion(q.id); advanceUntilIdle()
        dao.failDeletes = false
        assertTrue("the delete failed: the row is still in the store", dao.messages.any { it.id == q.id })
        assertTrue("its mark is kept", q.id in machine.phoneOnly("t"))
        assertTrue("unreadable for this process", machine.unreadable)
        val relaunched = vm(dao, HeldSendMachine(storage), wire, Place(Provider.fireworks))
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        relaunched.send("hi"); advanceUntilIdle()
        assertFalse("${wire.transcripts}", wire.carriedAfter(0, "held private question"))
    }

    /**
     * The Fable check of the look-first round, H2 (the retry window): a held Q1, a phone reply R2 that read it, another held
     * row removed while its delete is queued, and a retry of the last question on an attesting place that waits (the
     * still-checking ask). The delete landed inside the uncommitted retry: the deferred prune ran against a transcript
     * without R2 and dropped its mark; the retry ended unsent, R2 came back unmarked, and a cloud send carried it.
     */
    @Test fun fc_h2_aDeleteLandingInsideAnUncommittedRetryKeepsTheReplysMark() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val session = nearSession(backgroundScope, place)
        val vm = vm(dao, machine, wire, place, session = session)
        vm.hold("held private question", gemma); advanceUntilIdle()
        wire.replies += "a reply that read the held question"
        vm.send("and another"); advanceUntilIdle()   // the phone turn carried Q1: its reply R2 is phone-only
        val r2 = vm.state.value.messages.last { it.role == "assistant" }.id
        assertTrue("the control: R2 is phone-only", r2 in machine.phoneOnly("t"))
        vm.hold("another held question", gemma); advanceUntilIdle()
        val q3 = vm.state.value.messages.first { it.text == "another held question" }
        val gate = CompletableDeferred<Unit>(); dao.deletesNeverLand = gate
        vm.removeQuestion(q3.id); dispatcher.scheduler.runCurrent()   // its delete is queued
        place.current = near(); session.lastRequestUsedE2EE = null   // the phone turn's, gone with the switch (refreshAttestation)
        vm.retryLastTurn(); advanceUntilIdle()   // takes "and another" and R2 out of the transcript, and waits on the ask
        assertTrue("the control: the retry waits", vm.state.value.hardwareConfirmRequested)
        gate.complete(Unit); advanceUntilIdle()   // the delete lands inside the uncommitted retry
        dao.deletesNeverLand = null
        vm.answerStillChecking(sendIt = false); advanceUntilIdle()   // the retry ends unsent: the turn it took comes back
        assertTrue("the control: R2 is back", vm.state.value.messages.any { it.id == r2 })
        assertTrue("R2's mark survived", r2 in machine.phoneOnly("t"))
        place.current = Provider.fireworks
        val n = wire.transcripts.size
        vm.send("hi"); advanceUntilIdle()
        assertFalse("${wire.transcripts.drop(n)}", wire.carriedAfter(n, "a reply that read the held question"))
    }

    /**
     * The Fable check of the durable-delete tip, M-A: the wall clock steps back. A cloud message sent after it was stamped
     * before the held question; retrying it deleted the store's rows by time (from that message on) — the held question's
     * row with them, and its mark — while the transcript still showed it, and the next cloud send carried it. A retry now
     * deletes and forgets exactly the rows it took out of the transcript, and a send's time never goes back.
     */
    @Test fun ma_aClockStepBackNeverLetsARetryTakeAHeldQuestion() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        var clock = 2_000_000L
        val vm = vm(dao, machine, wire, place, now = { clock += 7; clock })
        vm.hold("held private question", gemma); advanceUntilIdle()
        val q = vm.state.value.messages.first { it.text == "held private question" }
        clock = 1_000_000L   // the wall clock steps back
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        vm.retryLastTurn(); advanceUntilIdle()   // retry the cloud message
        assertTrue("the held row is still in the store", dao.messages.any { it.id == q.id })
        assertTrue("its mark is kept", q.id in machine.phoneOnly("t"))
        val n = wire.transcripts.size
        vm.send("and now"); advanceUntilIdle()
        assertFalse("${wire.transcripts.drop(n)}", wire.carriedAfter(n, "held private question"))
        assertTrue("a send's time never goes back", vm.state.value.messages.filter { it.role == "user" }.zipWithNext().all { (a, b) -> b.createdAtMs > a.createdAtMs })
    }

    /**
     * lows: a message stamped far ahead of the wall clock (a clock set a day forward, then fixed) no longer drags every
     * later stamp ahead of real time — the next send is stamped now — and a send's time still never goes back relative
     * to the previous send, and no two share a millisecond (a question's id is its millisecond).
     */
    @Test fun aFarFutureStampDoesNotDragLaterSendsAhead() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val place = Place(Provider.fireworks)
        var clock = 1_000_000_000L
        val ahead = clock + 24 * 60 * 60 * 1000L
        dao.messages += ai.teemoon.chat.MessageEntity("q-ahead", "t", "user", "from a wrong clock", ahead)
        dao.messages += ai.teemoon.chat.MessageEntity("r-ahead", "t", "assistant", "its answer", ahead + 1)
        val vm = vm(dao, HeldSendMachine(Storage()), wire, place, now = { clock += 7; clock })
        vm.restore(dao.messages.sortedBy { it.timestamp }); advanceUntilIdle()
        assertTrue("the stored turn loaded", vm.state.value.messages.any { it.id == "q-ahead" })
        vm.send("hi"); advanceUntilIdle()
        val first = vm.state.value.messages.last { it.role == "user" }
        assertTrue("stamped at the wall clock, not after the far-future row: ${first.createdAtMs}", first.createdAtMs in 1_000_000_000L..clock)
        vm.send("and again"); advanceUntilIdle()
        val second = vm.state.value.messages.last { it.role == "user" }
        assertTrue("the next send follows the previous one", second.createdAtMs > first.createdAtMs)
        assertTrue("and stays near real time", second.createdAtMs <= clock + STAMP_AHEAD_CAP_MS)
        clock -= 60_000   // a small step back (under the cap): a send's time still never goes back
        vm.send("third"); advanceUntilIdle()
        val third = vm.state.value.messages.last { it.role == "user" }
        assertTrue("${third.createdAtMs} > ${second.createdAtMs}", third.createdAtMs > second.createdAtMs)
    }

    /** Within the cap the old rule holds: a stamp up to an hour ahead is followed, so the next send comes after it. */
    @Test fun aStampWithinTheCapIsStillFollowed() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val place = Place(Provider.fireworks)
        var clock = 1_000_000_000L
        val ahead = clock + 30 * 60 * 1000L
        dao.messages += ai.teemoon.chat.MessageEntity("q-ahead", "t", "user", "half an hour ahead", ahead)
        val vm = vm(dao, HeldSendMachine(Storage()), wire, place, now = { clock += 7; clock })
        vm.restore(dao.messages.sortedBy { it.timestamp }); advanceUntilIdle()
        vm.send("hi"); advanceUntilIdle()
        assertEquals(ahead + 1, vm.state.value.messages.last { it.role == "user" }.createdAtMs)
    }

    /**
     * lows2, LOW-1: the clock steps back, then a release is stopped mid-answer on the phone. Its reply was stamped with the
     * raw (stepped-back) clock while its question kept its time: after a relaunch it sorted BEFORE its own question, outside
     * leaveOut's window, and the next cloud send carried the partial phone reply. The reply is stamped after its question,
     * and a held question's replies leave the cloud history by id.
     */
    @Test fun lows2_aStoppedPhoneReplyAfterAClockStepBackNeverRidesTheCloud() = runTest(dispatcher) {
        val dao = dao(); val storage = Storage(); val wire = Wire(); val place = Place(phone)
        var clock = 2_000_000L
        val vm = vm(dao, HeldSendMachine(storage), wire, place, now = { clock += 7; clock })
        vm.hold("held private question", gemma); advanceUntilIdle()
        val latch = CompletableDeferred<Unit>()
        wire.scripted += { onPartial -> onPartial("partial phone text"); latch.await(); TurnResult(content = "partial phone text") }
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        clock = 1_000_000L   // the wall clock steps back while the phone answers
        vm.stop(); advanceUntilIdle()
        val q = dao.messages.single { it.threadId == "t" && it.role == "user" }
        val r = dao.messages.single { it.threadId == "t" && it.role == "assistant" }
        assertTrue("the stopped reply is stamped after its question: ${r.timestamp} > ${q.timestamp}", r.timestamp > q.timestamp)
        // relaunch, then a cloud send
        val relaunched = vm(dao, HeldSendMachine(storage), wire, place, now = { clock += 7; clock })
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        place.current = Provider.fireworks
        val n = wire.transcripts.size
        relaunched.send("a cloud question"); advanceUntilIdle()
        assertTrue(wire.transcripts.size > n)
        assertFalse("${wire.transcripts.drop(n)}", wire.carriedAfter(n, "partial phone text"))
        assertFalse("${wire.transcripts.drop(n)}", wire.carriedAfter(n, "held private question"))
    }

    /** LOW-1's second half alone: a held question's reply sorted before it (by its stored time) still leaves the cloud history, by id. */
    @Test fun lows2_aHeldQuestionsReplyLeavesTheCloudHistoryByIdWhereverItSorts() = runTest(dispatcher) {
        val dao = dao(); val storage = Storage(); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, HeldSendMachine(storage), wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        wire.cutNext = 1
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()   // cut off: not answered, still phone-only
        val q = dao.messages.single { it.threadId == "t" && it.role == "user" }
        // the reply row as an older build stamped it: before its own question
        val i = dao.messages.indexOfFirst { it.threadId == "t" && it.role == "assistant" }
        dao.messages[i] = dao.messages[i].copy(timestamp = q.timestamp - 60_000)
        val relaunched = vm(dao, HeldSendMachine(storage), wire, place)
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        assertEquals("assistant", relaunched.state.value.messages.first().role)
        place.current = Provider.fireworks
        val n = wire.transcripts.size
        relaunched.send("a cloud question"); advanceUntilIdle()
        assertTrue(wire.transcripts.size > n)
        assertFalse("${wire.transcripts.drop(n)}", wire.carriedAfter(n, "an ans"))
    }

    /**
     * lows2, LOW-2: a cloud reply that lands after a held question (the clock corrected mid-turn) sorts between the held
     * question and nothing — by position it read as the held question's answer. Replies pair with their questions by id: the
     * held question is still unanswered (released again), and removing or retrying it never takes the cloud's reply.
     */
    private fun TestScopeChat.cloudReplyAfterAHeldQuestion(): Pair<ChatViewModel, String> {
        val first = vm(dao, HeldSendMachine(storage), wire, place)
        first.hold("held private question", gemma)
        dispatcher.scheduler.advanceUntilIdle()
        val held = dao.messages.single { it.threadId == "t" && it.role == "user" }
        val asked = held.timestamp - 60_000
        dao.messages += ai.teemoon.chat.MessageEntity(ai.teemoon.chat.MessageIds.question(asked), "t", "user", "a cloud question", asked)
        dao.messages += ai.teemoon.chat.MessageEntity(ai.teemoon.chat.MessageIds.reply(asked), "t", "assistant", "the cloud's answer", held.timestamp + 60_000,
            status = ai.teemoon.chat.ReplyStatus.COMPLETE.rawValue)
        val relaunched = vm(dao, HeldSendMachine(storage), wire, place)
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        assertEquals(listOf("user", "user", "assistant"), relaunched.state.value.messages.map { it.role })
        return relaunched to held.id
    }
    private class TestScopeChat(val dao: FakeChatDao, val storage: Storage, val wire: Wire, val place: Place)
    private fun lows2Chat() = TestScopeChat(dao(), Storage(), Wire(), Place(phone))

    @Test fun lows2_aCloudReplyAfterAHeldQuestionDoesNotAnswerIt() = runTest(dispatcher) {
        val c = lows2Chat(); val (vm, held) = c.cloudReplyAfterAHeldQuestion()
        assertEquals("still unanswered: released again", held, vm.takeHeldRelease(gemma) { true }?.messageID)
    }

    @Test fun lows2_removingAHeldQuestionKeepsTheCloudReplyAfterIt() = runTest(dispatcher) {
        val c = lows2Chat(); val (vm, held) = c.cloudReplyAfterAHeldQuestion()
        vm.removeQuestion(held); advanceUntilIdle()
        assertTrue("the transcript keeps it", vm.state.value.messages.any { it.text == "the cloud's answer" })
        assertTrue("the store keeps it", c.dao.messages.any { it.content == "the cloud's answer" })
        assertFalse(c.dao.messages.any { it.id == held })
    }

    @Test fun lows2_retryingAHeldQuestionKeepsTheCloudReplyAfterIt() = runTest(dispatcher) {
        val c = lows2Chat(); val (vm, held) = c.cloudReplyAfterAHeldQuestion()
        vm.retryQuestion(held); advanceUntilIdle()
        assertTrue("the transcript keeps it", vm.state.value.messages.any { it.text == "the cloud's answer" })
        assertTrue("the store keeps it", c.dao.messages.any { it.content == "the cloud's answer" })
        assertTrue("the held question was asked on the phone", c.wire.sent.any { it.first == phone.id && it.second?.contains("held private question") == true })
    }

    /** lows2, NIT: a hold whose millisecond is already a row's id (a send's stamp ran ahead of its time) takes the next free one. */
    @Test fun lows2_aHoldNeverOverwritesARowThatHasItsId() = runTest(dispatcher) {
        val dao = dao(); val wire = Wire(); val place = Place(phone)
        var clock = 2_000_000L
        dao.messages += ai.teemoon.chat.MessageEntity(ai.teemoon.chat.MessageIds.question(2_000_007L), "t", "user", "an older question", 1_000_000L)
        val vm = vm(dao, HeldSendMachine(Storage()), wire, place, now = { clock += 7; clock })
        vm.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp }); advanceUntilIdle()
        assertTrue(vm.hold("held private question", gemma)); advanceUntilIdle()
        assertTrue("the older row is untouched", dao.messages.any { it.content == "an older question" })
        assertEquals(2, dao.messages.count { it.threadId == "t" && it.role == "user" })
        assertEquals(2, vm.state.value.messages.map { it.id }.distinct().size)
    }

    /**
     * lows3, item 1: a Think Harder reply's id is its turn's stamp, and a stamp can run ahead of the wall clock (another
     * chat's send took the stamps before the clock stepped back). A hold landing on that millisecond took m-<N> beside the
     * Think Harder reply a-<N>, and the pair by id read the cloud reply as the held question's answer: it was never released.
     */
    @Test fun lows3_aHoldNeverPairsWithAThinkHarderReplyOnItsMillisecond() = runTest(dispatcher) {
        val dao = dao(); val storage = Storage(); val wire = Wire(); val place = Place(Provider.fireworks)
        var clock = ai.teemoon.chat.MessageIds.stamp(0) + 10_000_000L   // past every stamp this process handed out
        val vm = vm(dao, HeldSendMachine(storage), wire, place, now = { clock += 7; clock })
        vm.send("a cloud question"); advanceUntilIdle()
        val first = vm.state.value.messages.last { it.role == "assistant" }.id
        assertTrue("the control: the cloud can think harder here", vm.canThinkHarder(first))
        ai.teemoon.chat.MessageIds.stamp(clock + 5_000_000L)   // another chat's send, then the clock steps back: stamps run ahead
        wire.replies += "a harder cloud answer"
        vm.thinkHarder(first); advanceUntilIdle()
        val harder = vm.state.value.messages.last { it.role == "assistant" }
        assertEquals("a harder cloud answer", harder.text)
        val n = ai.teemoon.chat.MessageIds.stampOfReply(harder.id)!!
        assertTrue("the control: the stamp ran ahead of the clock", n > clock + 1_000_000L)
        clock = n - 7   // the wall clock reaches the Think Harder reply's millisecond
        assertTrue(vm.hold("held private question", gemma)); advanceUntilIdle()
        val held = vm.state.value.messages.last { it.role == "user" }.id
        assertNotEquals("the hold skips the reply's millisecond", ai.teemoon.chat.MessageIds.question(n), held)
        val relaunched = vm(dao, HeldSendMachine(storage), wire, place, now = { clock += 7; clock })
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        place.current = phone
        assertEquals("the cloud's reply does not answer the held question: released", held, relaunched.takeHeldRelease(gemma) { true }?.messageID)
    }

    /**
     * lows3, item 1, the re-ask half: a Think Harder's stamp landing on a held question's millisecond (stamps ran ahead to
     * just below it) wrote a-<N> beside the held m-<N>: the free-id loop, skipped for a re-ask, now runs against both ids.
     */
    @Test fun lows3_aThinkHarderReplyNeverTakesAHeldQuestionsMillisecond() = runTest(dispatcher) {
        val dao = dao(); val storage = Storage(); val machine = HeldSendMachine(storage); val wire = Wire(); val place = Place(Provider.fireworks)
        val base = ai.teemoon.chat.MessageIds.stamp(0) + 10_000_000L
        val h = base + 5_000_000L
        // a held question from a clock that ran ahead (sorted first by its stored time), then a cloud exchange
        dao.messages += ai.teemoon.chat.MessageEntity(ai.teemoon.chat.MessageIds.question(h), "t", "user", "held private question", base - 1_000)
        assertTrue(machine.hold(ai.teemoon.chat.MessageIds.question(h), "t", gemma))
        dao.messages += ai.teemoon.chat.MessageEntity(ai.teemoon.chat.MessageIds.question(base), "t", "user", "a cloud question", base)
        dao.messages += ai.teemoon.chat.MessageEntity(ai.teemoon.chat.MessageIds.reply(base), "t", "assistant", "the cloud's answer", base + 1,
            status = ai.teemoon.chat.ReplyStatus.COMPLETE.rawValue)
        var clock = base + 100
        val vm = vm(dao, machine, wire, place, now = { clock += 7; clock })
        vm.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        ai.teemoon.chat.MessageIds.stamp(h - 1)   // the next stamp is the held question's millisecond
        assertTrue("the control", vm.canThinkHarder(ai.teemoon.chat.MessageIds.reply(base)))
        wire.replies += "a harder cloud answer"
        vm.thinkHarder(ai.teemoon.chat.MessageIds.reply(base)); advanceUntilIdle()
        val harder = vm.state.value.messages.last { it.role == "assistant" }
        assertEquals("a harder cloud answer", harder.text)
        assertNotEquals("not the held question's millisecond", ai.teemoon.chat.MessageIds.reply(h), harder.id)
        val relaunched = vm(dao, HeldSendMachine(storage), wire, place, now = { clock += 7; clock })
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        place.current = phone
        assertEquals("still unanswered: released", ai.teemoon.chat.MessageIds.question(h), relaunched.takeHeldRelease(gemma) { true }?.messageID)
    }

    /** lows3, item 2: Think Harder asks the question its reply is paired with by id, not the question just before it. */
    @Test fun lows3_thinkHarderAsksTheRepliesOwnQuestionNotTheOneBeforeIt() = runTest(dispatcher) {
        val c = lows2Chat(); val (vm, held) = c.cloudReplyAfterAHeldQuestion()
        val reply = vm.state.value.messages.last()
        assertEquals("a cloud question", vm.question(answeredBy = reply.id)?.text)
        c.place.current = Provider.fireworks
        val n = c.wire.sent.size
        vm.thinkHarder(reply.id); advanceUntilIdle()
        assertEquals("asked the cloud question again", listOf(Provider.fireworks.id to "a cloud question"), c.wire.sent.drop(n).map { it.first to it.second?.substringBefore("\n")?.trim() })
        assertTrue(vm.state.value.messages.any { it.id == held })
    }

    /**
     * lows3, item 3: a live Think Harder reply has a turn record (the question it re-asked), so the pairing never falls back
     * to position: in memory the re-asked question keeps its place (only its time moves), and by position the new reply read
     * as the held question's answer — the held question was never released.
     */
    @Test fun lows3_aLiveThinkHarderReplyPairsWithTheQuestionItReasked() = runTest(dispatcher) {
        val c = lows2Chat(); val (vm, held) = c.cloudReplyAfterAHeldQuestion()
        c.place.current = Provider.fireworks
        c.wire.replies += "a harder cloud answer"
        vm.thinkHarder(vm.state.value.messages.last().id); advanceUntilIdle()
        val harder = vm.state.value.messages.last()
        assertEquals("a harder cloud answer", harder.text)
        assertEquals("a cloud question", vm.question(answeredBy = harder.id)?.text)
        c.place.current = phone
        assertEquals("the held question is still unanswered: released", held, vm.takeHeldRelease(gemma) { true }?.messageID)
    }

    /**
     * lows4, item 1: a STORED Think Harder reply pairs by id after a relaunch. The live turn record covers only the live reply;
     * a relaunch read the stored row by position. A reply stamped over an hour ahead (the clock ran ahead, then was corrected),
     * a hold after the correction sorting before it: by position the reply read as the held question's answer.
     */
    @Test fun lows4_aStoredThinkHarderReplyPairsWithItsOwnQuestionAfterARelaunch() = runTest(dispatcher) {
        val dao = dao(); val storage = Storage(); val wire = Wire(); val place = Place(Provider.fireworks)
        val base = ai.teemoon.chat.MessageIds.stamp(0) + 10_000_000L   // past every stamp this process handed out
        // a sealed question keeps its time when re-asked (restampIfReasked): only its reply moves
        dao.messages += ai.teemoon.chat.MessageEntity(ai.teemoon.chat.MessageIds.question(base), "t", "user", "a cloud question", base, isE2EE = true)
        dao.messages += ai.teemoon.chat.MessageEntity(ai.teemoon.chat.MessageIds.reply(base), "t", "assistant", "the cloud's answer", base + 1,
            status = ai.teemoon.chat.ReplyStatus.COMPLETE.rawValue)
        var clock = base + 100
        val vm = vm(dao, HeldSendMachine(storage), wire, place, now = { clock += 7; clock })
        vm.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        val first = ai.teemoon.chat.MessageIds.reply(base)
        assertTrue("the control: the cloud can think harder here", vm.canThinkHarder(first))
        clock += 2 * 3_600_000L   // the clock runs over an hour ahead
        wire.replies += "a harder cloud answer"
        vm.thinkHarder(first); advanceUntilIdle()
        val harder = vm.state.value.messages.last { it.role == "assistant" }
        assertEquals("a harder cloud answer", harder.text)
        clock = base + 1_000   // corrected: the hold is stamped before the Think Harder reply
        assertTrue(vm.hold("held private question", gemma)); advanceUntilIdle()
        val held = vm.state.value.messages.last { it.text == "held private question" }.id
        val relaunched = vm(dao, HeldSendMachine(storage), wire, place, now = { clock += 7; clock })
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        val order = relaunched.state.value.messages.map { it.text }
        assertTrue("the control: the hold sorts between the question and its Think Harder reply: $order",
            order.indexOf("held private question") in (order.indexOf("a cloud question") + 1) until order.indexOf("a harder cloud answer"))
        assertEquals("a cloud question", relaunched.question(answeredBy = harder.id)?.text)
        place.current = phone
        assertEquals("the held question is still unanswered: released", held, relaunched.takeHeldRelease(gemma) { true }?.messageID)
    }

    /** H1, the user's own retry of a phone-only question ("retry on gemma"): the same, including after a relaunch. */
    @Test fun h1_aRetryWhoseMarkCantBeSavedGoesBackToTheComposer() = runTest(dispatcher) {
        val dao = dao(); val storage = MarkRefusingStorage(); val wire = Wire(); val place = Place(phone)
        var clock = 1_000_000L
        val vm = vm(dao, HeldSendMachine(storage), wire, place, now = { clock += 7; clock })
        vm.hold("held private question", gemma); advanceUntilIdle()
        wire.cutNext = 1
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()   // cut off: not answered
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        val q = vm.state.value.messages.first { it.text == "held private question" }
        assertEquals("retry on gemma", vm.retryLabel(q.id))
        val n = wire.transcripts.size
        storage.refusing = true
        vm.retryQuestion(q.id); advanceUntilIdle()
        storage.refusing = false
        assertEquals("nothing sent", n, wire.transcripts.size)
        assertFalse(vm.state.value.messages.any { it.text == "held private question" })
        assertFalse(vm.state.value.messages.any { it.text == "an ans" })
        assertEquals("held private question", vm.state.value.returnedQuestion?.text)
        assertEquals(GATE_SAVE_FAILED, vm.state.value.notice)
        vm.send("and now"); advanceUntilIdle()
        assertFalse("${wire.transcripts.drop(n)}", wire.carriedAfter(n, "held private question"))
        assertEquals("M1: shown", "an answer", vm.state.value.messages.last().text)
        val relaunched = vm(dao, HeldSendMachine(storage), wire, place)
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        val m = wire.transcripts.size
        relaunched.send("after the relaunch"); advanceUntilIdle()
        assertFalse(wire.carriedAfter(m, "held private question"))
    }

    /**
     * H1: when the row can't be taken out of the store either, the store is unreadable for this process — every request is
     * history-free with no tools — and at the next launch the row, its mark untouched by the refused write, is phone-only.
     */
    @Test fun h1_aRowThatCantBeTakenOutMakesTheStoreUnreadableForThisProcess() = runTest(dispatcher) {
        val dao = dao(); val storage = MarkRefusingStorage(); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, HeldSendMachine(storage), wire, place, groundingKey = { "a-brave-key" })
        vm.hold("held private question", gemma); advanceUntilIdle()
        val release = vm.takeHeldRelease(gemma) { true }!!
        storage.refusing = true; dao.failDeletes = true
        vm.retryHeld(release.messageID); advanceUntilIdle()
        storage.refusing = false; dao.failDeletes = false
        assertTrue(wire.sent.isEmpty())
        assertTrue("still in the store", dao.messages.any { it.content == "held private question" })
        assertTrue("unreadable for this process", vm.heldUnreadable)
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        assertEquals("history-free", listOf("user"), wire.transcripts.last().map { it.first })
        assertTrue("no tools", wire.tools.last().isEmpty())
        val relaunched = vm(dao, HeldSendMachine(storage), wire, place, groundingKey = { "a-brave-key" })
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        val q = relaunched.state.value.messages.first { it.text == "held private question" }
        assertTrue("phone-only at the next launch: ${q.id} ${relaunched.phoneOnlyIds()} ${storage.v}", q.id in relaunched.phoneOnlyIds())
        val n = wire.transcripts.size
        relaunched.send("after the relaunch"); advanceUntilIdle()
        assertFalse(wire.carriedAfter(n, "held private question"))
    }

    /** L4: "send anyway" on the composer's ask clears covered at once: an ask raised in that frame is not declined as unseen. */
    @Test fun fl4_sendAnywayClearsCovered() = runTest(dispatcher) {
        val wire = Wire(); val place = Place(near())
        val vm = vm(dao(), HeldSendMachine(Storage()), wire, place, session = nearSession(backgroundScope, place))
        vm.chatCovered(true)   // the composer's own alert was up a frame ago
        vm.send("hi", acceptedDegrade = true); advanceUntilIdle()
        assertTrue("the ask stays up, not declined", vm.state.value.hardwareConfirmRequested)
        assertTrue(wire.sent.isEmpty())
    }

    // The formal model's rule (the maintainer's call, 2026-12-18): "a turn on the hold's own phone model, in its chat, that
    // completes an answer ends that hold". Android has it since rule 2 as iOS has it (HeldSendMachine.turnCompleted).

    /** A completed ordinary turn on gemma in the chat, its context carrying the held question, ends the hold: no release asks it again. */
    @Test fun ownTurn_aCompletedTurnOnTheHoldsModelEndsItAndNothingIsAskedTwice() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        vm.send("and another"); advanceUntilIdle()
        assertTrue("its context carried the held question", wire.histories.single().any { it.contains("held question") })
        assertNull("the hold ended", machine.held("t", gemma))
        assertNull("no release", vm.takeHeldRelease(gemma) { true }); advanceUntilIdle()
        assertEquals("one request, no duplicate answer", 1, wire.sent.size)
    }

    /** A failed or a stopped turn on the hold's model ends nothing: the hold waits, and its release still goes. */
    @Test fun ownTurn_aFailedOrStoppedTurnEndsNothing() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        wire.failNext = 1
        vm.send("fails"); advanceUntilIdle()
        assertNotNull("failed: the hold waits", machine.held("t", gemma))
        wire.gates += CompletableDeferred()
        vm.send("stopped"); dispatcher.scheduler.runCurrent(); vm.stop(); advanceUntilIdle()
        assertNotNull("stopped: the hold waits", machine.held("t", gemma))
        wire.gates.clear()
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        assertEquals("held question", wire.sent.last().second)
    }

    /** A completed turn on the same model in ANOTHER chat ends nothing in this one. */
    @Test fun ownTurn_aTurnInAnotherChatEndsNothingHere() = runTest(dispatcher) {
        val dao = dao("c", "d"); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val c = vm(dao, machine, wire, place, thread = "c"); val d = vm(dao, machine, wire, place, thread = "d")
        c.hold("held in c", gemma); advanceUntilIdle()
        d.send("in d"); advanceUntilIdle()
        assertNotNull("c's hold waits", machine.held("c", gemma))
        c.retryHeld(c.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        assertEquals(listOf("in d", "held in c"), wire.sent.map { it.second?.substringBefore('\n') })
    }

    // Own-turn keeps the mark (the maintainer's call, 2026-12-18, the formal model's HsEnd; as iOS)

    /**
     * A completed ordinary turn on the hold's own model, its sent history carrying the held question, ends the hold — and the
     * mark STAYS: the question is kept on the phone (no "not sent", no retry), and a following cloud turn carries neither it
     * nor the reply that saw it. After a relaunch: still no retry.
     */
    @Test fun keep_aCompletedOwnTurnEndsTheHoldAndTheMarkStays() = runTest(dispatcher) {
        val dao = dao(); val storage = Storage(); val machine = HeldSendMachine(storage); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, machine, wire, place)
        vm.hold("held private question", gemma); advanceUntilIdle()
        wire.replies += "a reply that saw the held question"
        vm.send("and another"); advanceUntilIdle()
        val q = vm.state.value.messages.first { it.text == "held private question" }.id
        assertNull("the hold ended", machine.held("t", gemma))
        assertTrue("the mark stays", q in machine.phoneOnly("t"))
        assertTrue("no not-sent row, no retry", vm.notSent().isEmpty())
        assertTrue("kept on this phone", q in vm.keptOnPhone())
        assertNull("no release asks it again", vm.takeHeldRelease(gemma) { true })
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        val t = wire.transcripts.last()
        assertFalse("$t", t.any { it.second.contains("held private question") || it.second.contains("a reply that saw the held question") })
        // a relaunch: still kept, still no retry
        val relaunched = vm(dao, HeldSendMachine(storage), wire, place)
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        assertTrue(relaunched.notSent().isEmpty())
        assertTrue(q in relaunched.keptOnPhone())
    }

    /** A long chat: the held question trimmed out of the turn's sent history keeps its hold (it was not carried). */
    @Test fun keep_aHeldQuestionTrimmedOutKeepsItsHold() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        place.current = Provider.fireworks
        vm.send("a cloud exchange after it"); advanceUntilIdle()
        place.current = phone.copy(maxMessages = 2)   // the request keeps only the newest message of its history
        vm.send("on gemma, capped"); advanceUntilIdle()
        assertFalse("the control: trimmed out", wire.transcripts.last().any { it.second.contains("held question") })
        assertNotNull("not carried: the hold waits", machine.held("t", gemma))
        assertTrue(vm.keptOnPhone().none { id -> vm.state.value.messages.any { it.id == id && it.role == "user" } })
        place.current = phone
        vm.retryHeld(vm.takeHeldRelease(gemma) { true }!!.messageID); advanceUntilIdle()
        assertEquals("held question", wire.sent.last().second)
    }

    /** A release already taken never asks again a question a completed turn has just carried. */
    @Test fun keep_aTakenReleaseDoesNotAskACarriedQuestion() = runTest(dispatcher) {
        val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao(), machine, wire, place)
        vm.hold("held question", gemma); advanceUntilIdle()
        val release = vm.takeHeldRelease(gemma) { true }!!
        vm.send("and another"); advanceUntilIdle()   // completes, carrying the held question
        val before = wire.sent.size
        vm.retryHeld(release.messageID); advanceUntilIdle()
        assertEquals("not asked again", before, wire.sent.size)
        assertFalse(vm.heldReleasing())
    }

    // write-failed latches (the maintainer's call, 2026-12-18, as iOS round 24)

    private class LatchStorage : HeldSendMachine.Storage {
        var v: String? = null; var failing = false; var latch: String? = null
        override fun read() = v
        override fun write(json: String?): Boolean { if (failing) return false; v = json; return true }
        override fun readLatch() = latch
        override fun writeLatch(value: String?) { latch = value }
    }

    /**
     * Fable's reproduction: a phone-only mark write fails (the reply that would read the held question), then an unrelated
     * write succeeds; the next cloud send carries neither the question nor that turn — and the same after a restart. Since
     * the final check of the hardened-tip round (H1) the failed mark refuses its turn before it starts: nothing was sent, the question
     * went back to the composer, and nothing of it is in the chat to carry.
     */
    @Test fun latch_aFailedMarkThenAnUnrelatedSuccessStillKeepsBothOffTheCloud() = runTest(dispatcher) {
        val dao = dao("t", "u"); val storage = LatchStorage(); val machine = HeldSendMachine(storage); val wire = Wire(); val place = Place(phone)
        val vm = vm(dao, machine, wire, place, groundingKey = { "a-brave-key" })
        vm.hold("held private question", gemma); advanceUntilIdle()
        storage.failing = true
        vm.send("and another"); advanceUntilIdle()   // its reply's mark is not written: refused, nothing sent
        storage.failing = false
        assertTrue("nothing sent: ${wire.sent}", wire.sent.isEmpty())
        assertEquals("and another", vm.state.value.returnedQuestion?.text)
        assertTrue("an unrelated write succeeds", machine.hold("m-other", "u", gemma))
        place.current = Provider.fireworks
        vm.send("hi"); advanceUntilIdle()
        assertFalse("nothing latched", storage.latch != null)
        fun check(t: List<Pair<String, String>>) {
            assertFalse("$t", t.any { it.second.contains("held private question") || it.second.contains("and another") })
        }
        check(wire.transcripts.last())
        // a restart: a new machine on the same storage, a new view model reading the store
        val relaunched = vm(dao, HeldSendMachine(storage), wire, place, groundingKey = { "a-brave-key" })
        relaunched.restore(dao.messages.filter { it.threadId == "t" }.sortedBy { it.timestamp })
        relaunched.send("after the restart"); advanceUntilIdle()
        check(wire.transcripts.last())
    }

    /** Fable info (a): a deferred re-entry (the stop window) while the chat is covered — backgrounded — declines its ask to the unsent row. */
    @Test fun latch_aDeferredReEntryWhileCoveredDeclinesItsAsk() = runTest(dispatcher) {
        val wire = Wire(); val place = Place(Provider.fireworks)
        val vm = vm(dao(), HeldSendMachine(Storage()), wire, place, session = nearSession(backgroundScope, place))
        wire.gates += CompletableDeferred()
        vm.send("one"); dispatcher.scheduler.runCurrent()
        vm.stop()                         // the stop window: the turn's job still finishing
        place.current = near()
        vm.send("two")                    // deferred until the stopped turn ends
        vm.chatCovered(true)              // the app went to the background meanwhile
        advanceUntilIdle()
        assertFalse("never left pending unseen", vm.state.value.hardwareConfirmRequested)
        assertNull(vm.state.value.returnedQuestion)
        assertEquals("the unsent row, with retry", "two", vm.retryTarget()?.text)
        wire.gates.clear()
    }

    /**
     * Security check of the write-failed-latch round, item 2: system rows are dropped before the cap, so a held question with a system row after it
     * IS sent by a capped request — it is carried: its hold ends and it is kept on the phone (no release asks it again).
     */
    @Test fun latch_aSystemRowAfterAHeldQuestionDoesNotHideThatItWasCarried() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        dao.messages += ai.teemoon.chat.MessageEntity(id = "m-1", threadId = "t", role = "user", content = "held question", timestamp = 1)
        dao.messages += ai.teemoon.chat.MessageEntity(id = "s-2", threadId = "t", role = "system", content = "a system note", timestamp = 2)
        val vm = vm(dao, machine, wire, place)
        vm.restore(dao.messages.sortedBy { it.timestamp })
        machine.hold("m-1", "t", gemma)
        place.current = phone.copy(maxMessages = 2)   // the newest message of the history goes; system rows don't count
        vm.send("and another"); advanceUntilIdle()
        assertTrue("the control: it was sent", wire.transcripts.last().any { it.second.contains("held question") })
        assertNull("carried: the hold ended", machine.held("t", gemma))
        assertTrue("kept on the phone", "m-1" in vm.keptOnPhone())
        place.current = phone
        assertNull("no release asks it again", vm.takeHeldRelease(gemma) { true })
    }

    /** I4: a row of a role the wire drops (here an unknown one) after a held question is left out of the count too: carried. */
    @Test fun latch_anUnknownRoleAfterAHeldQuestionDoesNotHideThatItWasCarried() = runTest(dispatcher) {
        val dao = dao(); val machine = HeldSendMachine(Storage()); val wire = Wire(); val place = Place(phone)
        dao.messages += ai.teemoon.chat.MessageEntity(id = "m-1", threadId = "t", role = "user", content = "held question", timestamp = 1)
        dao.messages += ai.teemoon.chat.MessageEntity(id = "x-2", threadId = "t", role = "developer", content = "a row of another kind", timestamp = 2)
        val vm = vm(dao, machine, wire, place)
        vm.restore(dao.messages.sortedBy { it.timestamp })
        machine.hold("m-1", "t", gemma)
        place.current = phone.copy(maxMessages = 2)
        vm.send("and another"); advanceUntilIdle()
        assertTrue("the control: it was sent", wire.transcripts.last().any { it.second.contains("held question") })
        assertFalse("the other role never goes", wire.transcripts.last().any { it.second.contains("a row of another kind") })
        assertNull("carried: the hold ended", machine.held("t", gemma))
        assertTrue("m-1" in vm.keptOnPhone())
    }
}
