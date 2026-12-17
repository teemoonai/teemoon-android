// ports: teemoonTests/ChatTitleRequestTests.swift (iOS v1.2.1; the scenarios: one request after the first complete reply, its prompt, the stored
//        title and its source, everything that must not produce one, the rename race, the title's own card; first ported) and the
//        on-device chat that gets no title in 1.2.0 (the maintainer 2026-12-10, both apps; the (iOS v1.2.1) hold removed), + teemoonTests/TitleRequestRowTests.swift (iOS v1.2.1; the title row on the
//        card of the turn that fired it; ANDROID LEADS: 2efb0c86's three cases, iOS ported them).
//        Written red first: with ChatViewModel.requestTitleIfDue disabled every test below that expects a request fails.
//
// Generated chat titles through ChatViewModel (iOS design notes (not published), chat titles). The rules themselves are pinned by ChatTitleKitTest (:chat).
package ai.teemoon.app

import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.ChatTitlePrompt
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import ai.teemoon.confidential.TeeContext
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ChatTitleRequestTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun up() { kotlinx.coroutines.Dispatchers.setMain(dispatcher); ChatTitlesThisLaunch.reset() }
    @After fun down() { kotlinx.coroutines.Dispatchers.resetMain() }

    private class Sent(val messages: List<Map<String, Any>>, val includeTools: Boolean)

    /** The turn's transport: streams [answer] and finishes; [fail] throws; [hold] waits. */
    private class Turn(val answer: String = "The Louvre, then the Seine.", val fail: Throwable? = null, val hold: CompletableDeferred<Unit>? = null) : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            fail?.let { throw it }
            if (answer.isNotEmpty()) onPartial(answer)
            hold?.await()
            return TurnResult(content = answer, finishReason = "stop")
        }
    }

    /** The title's transport: what it was sent, and its scripted reply (or a failure, or a wait). */
    private class Title(val reply: String = "Title: \"Things To See In Paris!\"\nmore text", val fail: Throwable? = null, val hold: CompletableDeferred<Unit>? = null) : GenerationTransport {
        val sent = ArrayList<Sent>()
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            sent += Sent(messages, includeTools)
            hold?.await()
            fail?.let { throw it }
            return TurnResult(content = reply, finishReason = "stop")
        }
    }

    private class Rig(val dao: FakeChatDao, val vm: ChatViewModel, val title: Title, val made: ArrayList<Pair<Provider, TeeContext?>>)

    private fun rig(turn: GenerationTransport = Turn(), title: Title = Title(), on: Boolean = true, place: Provider = Provider.fireworks,
                    session: ai.teemoon.confidential.ConfidentialSession? = null): Rig {
        val dao = FakeChatDao(); dao.threads += ThreadEntity(id = "t", title = null, timestamp = 0)
        val made = ArrayList<Pair<Provider, TeeContext?>>()
        // A clock that ticks on every read. A reply's id is its turn's start time (MessageIds.reply: "a-<ms>"), and on the wall
        // clock two sends with only advanceUntilIdle between them landed in the SAME millisecond once the JVM was warm (the
        // full suite; never alone, cold): turn 2's reply took turn 1's id, so titleRequestFor(turn 2) found turn 1's row.
        val clock = java.util.concurrent.atomic.AtomicLong(1_756_900_000_000L)
        val vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { place }, session = session, now = { clock.addAndGet(1_000) }, makeTransport = { _, _, _, _, _, _, _ -> turn },
            generatedTitlesEnabled = { on }, makeTitleTransport = { p, c -> made += p to c; title })
        return Rig(dao, vm, title, made)
    }
    private fun FakeChatDao.thread() = threads.single()

    @Test fun theFirstCompleteReplyAsksOnceAndStoresTheSanitisedTitle() = runTest(dispatcher) {
        val r = rig()
        r.vm.send("what should i see in paris?"); advanceUntilIdle()
        assertEquals("exactly one title request", 1, r.title.sent.size)
        val sent = r.title.sent.single()
        assertFalse("no tools", sent.includeTools)
        val expected = ChatTitleRequest.messages("what should i see in paris?", "The Louvre, then the Seine.")
        assertEquals(listOf("system", "user"), sent.messages.map { it["role"] })
        assertEquals(expected.map { it["content"] }, sent.messages.map { it["content"] })
        assertEquals("no system prompt from the user's settings", ChatTitlePrompt.system, sent.messages.first()["content"])
        assertTrue("no images", sent.messages.all { it["content"] is String })
        assertEquals("things to see in paris", r.dao.thread().title); assertEquals("generated", r.dao.thread().titleSource)
    }

    /** The request is the chat's own: the place that took the turn (never another), with the context the session derived for it. */
    @Test fun theRequestGoesToTheChatsOwnPlace() = runTest(dispatcher) {
        val r = rig(place = Provider.fireworks)
        r.vm.send("hi"); advanceUntilIdle()
        assertEquals(listOf<Pair<Provider, TeeContext?>>(Provider.fireworks to null), r.made)
    }

    /** The title's card is its own, and the turn's card and error are left alone (CHAT_TITLES.md "Honesty"). */
    @Test fun theTitleRequestHasItsOwnCardAndLeavesTheTurnsAlone() = runTest(dispatcher) {
        val r = rig()
        r.vm.send("hi"); advanceUntilIdle()
        val s = r.vm.state.value
        assertEquals("Title: \"Things To See In Paris!\"\nmore text", s.titleRequestDebugInfo!!.responseBody)
        assertEquals("t", s.titleRequestDebugInfo.threadID)
        assertEquals(Provider.fireworks.name, s.titleRequestDebugInfo.providerName)
        assertNull("a title never sets the chat's error", s.lastError)
        assertTrue("the turn's own card is still the turn's", s.lastRequestDebugInfo?.responseBody != s.titleRequestDebugInfo.responseBody)
    }

    @Test fun aSecondReplyAsksNothingAndAFailedTitleIsNotRetriedAndIsSilent() = runTest(dispatcher) {
        val title = Title(fail = IOException("offline"))
        val r = rig(title = title)
        r.vm.send("first"); advanceUntilIdle()
        assertEquals(1, title.sent.size)
        assertNull("a failed title stores nothing", r.dao.thread().title)
        assertNull("a failed title is silent", r.vm.state.value.lastError); assertNull(r.vm.state.value.error)
        r.vm.send("and then?"); advanceUntilIdle()
        assertEquals("the second reply asked for a title", 1, title.sent.size)
        assertNull(r.dao.thread().title); assertNull(r.dao.thread().titleSource)
    }

    @Test fun aFailedTurnAsksNothing() = runTest(dispatcher) {
        val r = rig(turn = Turn(fail = IOException("timed out")))
        r.vm.send("hi"); advanceUntilIdle()
        assertTrue(r.title.sent.isEmpty()); assertNull(r.dao.thread().title)
    }

    @Test fun aStoppedTurnAsksNothing() = runTest(dispatcher) {
        val r = rig(turn = Turn(hold = CompletableDeferred()))
        r.vm.send("hi"); advanceUntilIdle()
        r.vm.stop(); advanceUntilIdle()
        assertTrue(r.title.sent.isEmpty()); assertNull(r.dao.thread().title)
    }

    @Test fun theSettingOffAsksNothing() = runTest(dispatcher) {
        val r = rig(on = false)
        r.vm.send("hi"); advanceUntilIdle()
        assertTrue("nothing sent with the setting off", r.title.sent.isEmpty()); assertTrue(r.made.isEmpty())
        assertNull(r.dao.thread().title)
    }

    /** A chat that already has a title (a rename, an import, or one from before 1.2.0) is never asked about. */
    @Test fun aTitledChatAsksNothing() = runTest(dispatcher) {
        for ((title, source) in listOf("mine" to "manual", "theirs" to "imported", "first words" to null)) {
            ChatTitlesThisLaunch.reset()
            val r = rig(); r.dao.threads[0] = r.dao.threads[0].copy(title = title, titleSource = source)
            r.vm.send("hi"); advanceUntilIdle()
            assertTrue("$source", r.title.sent.isEmpty()); assertEquals(title, r.dao.thread().title)
        }
    }

    /** A new chat's send stores no title: the list derives it at display, and the generated one is the first to be stored. */
    @Test fun aFirstSendWritesNoTitle() = runTest(dispatcher) {
        val r = rig(on = false)
        r.vm.send("Why is the sky blue?\nOne sentence."); advanceUntilIdle()
        assertNull(r.dao.thread().title); assertNull(r.dao.thread().titleSource)
    }

    /** A rename that lands while the request is in flight wins (write-time check). */
    @Test fun aRenameWhileTheRequestRunsWins() = runTest(dispatcher) {
        val release = CompletableDeferred<Unit>()
        val r = rig(title = Title(reply = "trip to paris", hold = release))
        r.vm.send("hi"); advanceUntilIdle()
        assertEquals("the request is in flight", 1, r.title.sent.size)
        ChatRepository(r.dao).rename("t", "my paris notes")
        release.complete(Unit); advanceUntilIdle()
        assertEquals("my paris notes", r.dao.thread().title); assertEquals("manual", r.dao.thread().titleSource)
    }

    /** An attested place that cannot seal is never titled unsealed (here: no session, so no context to seal with): nothing is built, nothing sent. */
    @Test fun anAttestedPlaceWithNoSealedContextSendsNothing() = runTest(dispatcher) {
        val r = rig(place = Provider.nearAI)
        r.vm.send("hi"); advanceUntilIdle()
        assertTrue(r.made.isEmpty()); assertTrue(r.title.sent.isEmpty()); assertNull(r.dao.thread().title)
    }

    // ── on-device: no title in 1.2.0 (the maintainer 2026-12-10, both apps) ─────────────────────────────────────────────────

    private val onDevice = Provider.fireworks.copy(localModelID = "gemma-4-e2b")

    /**
     * 1.2.0 generates no title for an on-device chat; it keeps its first-words title (the maintainer, in pm and ios, 2026-12-10: "No
     * on-device titles in 1.2.0 … Both apps, for parity"). On the shared engine a title run cost the chat's next turn (+26% turn
     * end on a return, Pixel 10 Pro), and the aside conversation that avoided it leaked on the iPhone (+~90 MB a title).
     * Nothing is asked of the model, not even held for later; cloud titles are unchanged.
     */
    @Test fun anOnDeviceChatRequestsNoTitle() = runTest(dispatcher) {
        val r = rig(place = onDevice)
        r.vm.send("what should i see in paris?"); advanceUntilIdle()
        r.vm.send("and then?"); advanceUntilIdle()
        assertTrue("no title transport is even made for an on-device chat", r.made.isEmpty())
        assertTrue("nothing sent", r.title.sent.isEmpty())
        assertNull("the chat keeps its first-words title", r.dao.thread().title); assertNull(r.dao.thread().titleSource)
    }

    /** A cloud title goes right after the reply. */
    @Test fun aCloudTitleGoesRightAfterTheReply() = runTest(dispatcher) {
        val r = rig()
        r.vm.send("hi"); advanceUntilIdle()
        assertEquals(1, r.title.sent.size)
    }

    // ── the title row belongs to the card of the turn that fired it (fix/120-title-row-turn) ──────────────────────
    // The developer card is drawn under the LAST reply only (ChatScreen: LastReplyDebugCards(…, state.titleRequestFor(m.id))).
    // The title request is the chat's, kept for the whole thread: drawn unconditionally it rode every later turn's card.

    private fun ChatUiState.lastReplyId() = messages.last { it.role == "assistant" }.id

    @Test fun theTitleRowIsOnTurnOnesCardOnlyNotTurnTwoOrThree() = runTest(dispatcher) {
        val r = rig()
        r.vm.send("what should i see in paris?"); advanceUntilIdle()
        val first = r.vm.state.value.lastReplyId()
        assertTrue("turn 1's card carries the title row", r.vm.state.value.titleRequestFor(first) != null)
        r.vm.send("and then?"); advanceUntilIdle()
        val second = r.vm.state.value.lastReplyId()
        assertNull("turn 2's card has no title row", r.vm.state.value.titleRequestFor(second))
        r.vm.send("and after that?"); advanceUntilIdle()
        val third = r.vm.state.value.lastReplyId()
        assertNull("turn 3's card has no title row", r.vm.state.value.titleRequestFor(third))
        assertTrue("still turn 1's", r.vm.state.value.titleRequestFor(first) != null)
        assertEquals("one request, from the first reply", 1, r.title.sent.size)
    }
}
