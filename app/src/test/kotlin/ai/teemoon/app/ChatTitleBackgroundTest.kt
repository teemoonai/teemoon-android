// ports: teemoonTests/ChatTitleRequestTests.swift (iOS v1.2.0; theTitleHoldsBackgroundTimeWhileItRuns,
//        aTitleLostToTheNetworkIsAskedOnceMoreWhenTheAppIsActiveAgain, aTitleThatFailedForAnotherReasonIsNotAskedAgainOnActivate)
//
// fix/120-bg-title: iOS found the near.ai chats with no title (2026-12-08) — the reply finished in the background,
// the title request after it ran outside the background work, the socket dropped (-1005 after 284 s) and the title was never
// retried. Android had both halves: TurnService stopped at the turn's end while the title ran in viewModelScope, and
// ChatTitlesThisLaunch made a dropped title final. Written red first.
package ai.teemoon.app

import ai.teemoon.chat.ChatRepository
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.LlmError
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.Provider
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ChatTitleBackgroundTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun up() { kotlinx.coroutines.Dispatchers.setMain(dispatcher); ChatTitlesThisLaunch.reset() }
    @After fun down() { kotlinx.coroutines.Dispatchers.resetMain() }

    private class Turn : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            onPartial("The Louvre, then the Seine."); return TurnResult(content = "The Louvre, then the Seine.", finishReason = "stop")
        }
    }

    /** The title's transport: each request takes the next scripted answer (a Throwable is thrown); [hold] waits first. */
    private class Title(vararg answers: Any, val hold: CompletableDeferred<Unit>? = null) : GenerationTransport {
        private val script = ArrayDeque(answers.toList())
        var sent = 0
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            sent += 1
            hold?.await()
            return when (val a = script.removeFirstOrNull() ?: "paris sights") {
                is Throwable -> throw a
                is TurnResult -> a
                else -> TurnResult(content = a as String, finishReason = "stop")
            }
        }
    }

    private class Rig(val dao: FakeChatDao, val vm: ChatViewModel, val events: MutableList<String>)

    private fun rig(title: Title): Rig {
        val dao = FakeChatDao(); dao.threads += ThreadEntity(id = "t", title = null, timestamp = 0)
        val clock = java.util.concurrent.atomic.AtomicLong(1_756_900_000_000L)
        val vm = ChatViewModel(repo = ChatRepository(dao), threadId = "t", provider = { Provider.fireworks }, now = { clock.addAndGet(1_000) },
            makeTransport = { _, _, _, _, _, _, _ -> Turn() }, generatedTitlesEnabled = { true }, makeTitleTransport = { _, _ -> title })
        val events = ArrayList<String>()
        vm.onTurn = { inFlight, _, _ -> events += if (inFlight) "turn-start" else "turn-end" }
        vm.onTitleWork = { holding -> events += if (holding) "title-hold" else "title-release" }
        return Rig(dao, vm, events)
    }
    private fun FakeChatDao.thread() = threads.single()

    // ── (a) the background service outlives the turn until the title ends ────────────────────────────────────────

    /** The hold is taken before the turn's end lets the service go, and released only when the title request ends. */
    @Test fun theTitleHoldsBackgroundTimeWhileItRuns() = runTest(dispatcher) {
        val release = CompletableDeferred<Unit>()
        val r = rig(Title("paris sights", hold = release))
        r.vm.send("what should i see in paris?"); advanceUntilIdle()
        assertEquals("held before the turn's end, still held while the title runs", listOf("turn-start", "title-hold", "turn-end"), r.events)
        release.complete(Unit); advanceUntilIdle()
        assertEquals(listOf("turn-start", "title-hold", "turn-end", "title-release"), r.events)
        assertEquals("paris sights", r.dao.thread().title)
    }

    @Test fun aFailedTitleReleasesItsHoldToo() = runTest(dispatcher) {
        val r = rig(Title(IOException("Software caused connection abort")))
        r.vm.send("hi"); advanceUntilIdle()
        assertEquals(listOf("turn-start", "title-hold", "turn-end", "title-release"), r.events)
    }

    /** The service side: a title extends the turn in flight, so the turn's end is not the last one; with nothing in flight it holds nothing. */
    @Test fun aTitleExtendsTheTurnInFlightAndNeverStartsTheService() {
        val turns = TurnsInFlight()
        assertFalse("no turn in flight: no service to keep, and none is started from the background", turns.extend())
        turns.began()
        assertTrue(turns.extend())
        assertFalse("the turn ended but the title still runs: the service stays", turns.ended())
        assertTrue("the title ended: now the service stops", turns.ended())
    }

    // ── (b) a title that dropped on the wire is retried once, on the next foreground or chat open ─────────────────

    @Test fun aTitleLostToTheNetworkIsAskedOnceMoreWhenTheAppIsActiveAgain() = runTest(dispatcher) {
        val title = Title(java.net.SocketException("Software caused connection abort"), "paris sights")
        val r = rig(title)
        r.vm.send("what should i see in paris?"); advanceUntilIdle()
        assertEquals(1, title.sent); assertNull(r.dao.thread().title)
        r.vm.retryDroppedTitle(); advanceUntilIdle()
        assertEquals("retried", 2, title.sent)
        assertEquals("paris sights", r.dao.thread().title); assertEquals("generated", r.dao.thread().titleSource)
        r.vm.retryDroppedTitle(); advanceUntilIdle()
        assertEquals("once", 2, title.sent)
    }

    @Test fun aTimeoutWrappedInLlmErrorCountsAsDropped() = runTest(dispatcher) {
        val title = Title(LlmError(LlmError.Source.Provider("fireworks"), "timed out", underlyingError = SocketTimeoutException("timeout")), "paris sights")
        val r = rig(title)
        r.vm.send("hi"); advanceUntilIdle()
        r.vm.retryDroppedTitle(); advanceUntilIdle()
        assertEquals(2, title.sent); assertEquals("paris sights", r.dao.thread().title)
    }

    @Test fun aRetryThatDropsAgainIsNotRetriedAgain() = runTest(dispatcher) {
        val title = Title(java.net.SocketException("drop 1"), java.net.SocketException("drop 2"), "paris sights")
        val r = rig(title)
        r.vm.send("hi"); advanceUntilIdle()
        r.vm.retryDroppedTitle(); advanceUntilIdle()
        r.vm.retryDroppedTitle(); advanceUntilIdle()
        assertEquals("one retry, not a loop", 2, title.sent); assertNull(r.dao.thread().title)
    }

    /** The model answered: an empty answer, a refusal (content filter) or an HTTP error from the provider is final. */
    @Test fun aTitleThatFailedForAnotherReasonIsNotAskedAgainOnActivate() = runTest(dispatcher) {
        val finals = listOf<Any>("", TurnResult(content = "", finishReason = "content_filter"),
            LlmError(LlmError.Source.Provider("fireworks"), "bad request", httpStatus = 400),
            // a TLS or pin failure is not lost on the way: iOS's classes are connection lost, timed out, offline, cancelled
            javax.net.ssl.SSLHandshakeException("pin refused"))
        for (answer in finals) {
            ChatTitlesThisLaunch.reset()
            val title = Title(answer, "paris sights")
            val r = rig(title)
            r.vm.send("hi"); advanceUntilIdle()
            r.vm.retryDroppedTitle(); advanceUntilIdle()
            assertEquals("$answer", 1, title.sent); assertNull(r.dao.thread().title)
        }
    }

    /** A rename while the retry waited wins: nothing is asked. */
    @Test fun aChatRenamedBeforeTheRetryIsNotAsked() = runTest(dispatcher) {
        val title = Title(java.net.SocketException("drop"), "paris sights")
        val r = rig(title)
        r.vm.send("hi"); advanceUntilIdle()
        ChatRepository(r.dao).rename("t", "my notes")
        r.vm.retryDroppedTitle(); advanceUntilIdle()
        assertEquals(1, title.sent); assertEquals("my notes", r.dao.thread().title)
    }

    /** The iOS classes (dfd6814a ChatTitleRequest.lostOnTheWay): connection lost, timed out, offline, cancelled; each is asked once more. */
    @Test fun eachLostOnTheWayClassIsAskedOnceMore() = runTest(dispatcher) {
        val lost = listOf<Throwable>(java.net.SocketException("Connection reset"), SocketTimeoutException("timeout"),
            java.net.UnknownHostException("cloud-api.near.ai"), java.net.ConnectException("failed to connect"),
            IOException("Canceled"), java.io.EOFException("\\n not found: limit=0"),
            // cancelled mid-request (iOS: a CancellationError when the app was suspended)
            kotlinx.coroutines.CancellationException("suspended"))
        for (e in lost) {
            ChatTitlesThisLaunch.reset()
            val title = Title(e, "paris sights")
            val r = rig(title)
            r.vm.send("hi"); advanceUntilIdle()
            r.vm.retryDroppedTitle(); advanceUntilIdle()
            assertEquals("$e", 2, title.sent); assertEquals("$e", "paris sights", r.dao.thread().title)
        }
    }

    /** Through every guard again (iOS reruns requestTitleIfDue): a second reply since the drop means the trigger no longer fires. */
    @Test fun aLostTitleIsNotAskedAgainAfterASecondReply() = runTest(dispatcher) {
        val title = Title(java.net.SocketException("Software caused connection abort"), "paris sights")
        val r = rig(title)
        r.vm.send("hi"); advanceUntilIdle()
        r.vm.send("and then?"); advanceUntilIdle()
        r.vm.retryDroppedTitle(); advanceUntilIdle()
        assertEquals(1, title.sent); assertNull(r.dao.thread().title)
    }
}
