// ports: teemoonTests/KeyRejectedTests.swift (iOS v1.3.0; ComposerRefetchBeforeAskTests: aHeldRetryIsRetiredOnTheReRead, aSwitchDuringTheWaitDropsTheTap,
//        stillOfflineAsksOnItsOwnAnswerOnce's running-flag reset)
//
// The composer's refetch before it asks (SendRefetchGate; after-112 B_nearai). Audit of c172a4bd, 2026-11-27: a refetch that throws
// must not leave the gate busy (every later ask silently dropped), and a place switched during the wait must not receive the draft
// with no new tap. iOS: a held retry is retired on the re-read, and held again only if the re-read still asks.
package ai.teemoon.app

import ai.teemoon.chat.SendPrep
import ai.teemoon.confidential.TrustSendPolicy
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendRefetchGateTest {
    private class FakePort : SendRefetchGate.Port {
        var due = true
        var place = TapPlace("near", "glm", "https://near.example/v1")
        var policy = TrustSendPolicy.BLOCK
        var fetches = 0
        var answer: CompletableDeferred<Unit>? = null
        var throwNext = false
        override fun due() = due
        override suspend fun refetch() {
            fetches += 1
            if (throwNext) { throwNext = false; throw IOException("refetch broke") }
            answer?.await()
        }
        override fun policy() = policy
    }

    /** The screen's scope: rememberCoroutineScope's job is not the test's; the handler stands in for the app's. */
    private fun TestScope.screenScope() = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler) + CoroutineExceptionHandler { _, _ -> })

    /**
     * ChatScreen.attemptSend / attemptRetry over the gate, reduced to what the gate touches: the draft, the asks drawn, what was sent,
     * and the held retry (gatedRetry), which a retry that asks holds and a send that asks clears.
     */
    private class Composer(val gate: SendRefetchGate, val port: FakePort) {
        var draft = "hello"
        var heldRetry = false
        val asks = ArrayList<TrustSendPolicy>()
        val sent = ArrayList<String>()
        private fun prep(policy: TrustSendPolicy) = when (policy) {
            TrustSendPolicy.ALLOW -> SendPrep.READY; TrustSendPolicy.BLOCK -> SendPrep.BLOCKED_E2EE; TrustSendPolicy.CONFIRM -> SendPrep.CONFIRM_E2EE
        }
        fun tap(policy: TrustSendPolicy = TrustSendPolicy.CONFIRM, refetched: Boolean = false) {
            val prep = prep(policy)
            if (gate.first(prep, refetched, { SendTap(port.place, GatedSend(draft, emptyList<Unit>())) }, retireHeldRetry = { heldRetry = false }) { tap(it, refetched = true) }) return
            if (prep == SendPrep.READY) { sent += draft; draft = "" } else { heldRetry = false; asks += policy }
        }
        fun retry(policy: TrustSendPolicy = TrustSendPolicy.CONFIRM, refetched: Boolean = false) {
            val prep = prep(policy)
            if (gate.first(prep, refetched, { SendTap(port.place, TapQuestion("m-1")) }, retireHeldRetry = { heldRetry = false }) { retry(it, refetched = true) }) return
            if (prep == SendPrep.READY) sent += "the retry" else { heldRetry = true; asks += policy }
        }
    }

    @Test fun theRefetchRunsOnceAndTheTapReadsTheFreshGate() = runTest {
        val port = FakePort()
        val c = Composer(SendRefetchGate(screenScope(), port), port)
        c.tap(); advanceUntilIdle()
        assertEquals(1, port.fetches)
        assertEquals("the fix-key gate, read after the refetch", listOf(TrustSendPolicy.BLOCK), c.asks)
        assertFalse(c.gate.running)
    }

    @Test fun aSecondTapDuringTheWaitIsDropped() = runTest {
        val port = FakePort().apply { answer = CompletableDeferred() }
        val c = Composer(SendRefetchGate(screenScope(), port), port)
        c.tap(); advanceUntilIdle()
        c.tap(); advanceUntilIdle()
        assertEquals(1, port.fetches)
        assertTrue(c.asks.isEmpty())
        port.answer!!.complete(Unit); advanceUntilIdle()
        assertEquals(listOf(TrustSendPolicy.BLOCK), c.asks)
    }

    /** Fix 1 (iOS's defer): a refetch that throws clears the busy flag, so the next tap still reaches its ask. */
    @Test fun aRefetchThatThrowsLeavesTheGateFree() = runTest {
        val port = FakePort().apply { throwNext = true }
        val c = Composer(SendRefetchGate(screenScope(), port), port)
        c.tap(); advanceUntilIdle()
        assertFalse("the gate is still busy after the refetch threw", c.gate.running)
        port.due = false   // the next tap's gate asks at once
        c.tap(); advanceUntilIdle()
        // the throwing tap falls through to the gate's ask (BLOCK), as iOS's can't-throw refetch does; the next tap asks its own
        assertEquals("the second tap reached its ask", listOf(TrustSendPolicy.BLOCK, TrustSendPolicy.CONFIRM), c.asks)
    }

    /**
     * Audit of c184dcf6: rememberCoroutineScope has no exception handler, so a refetch that throws must not escape the launch (a
     * crash); like iOS, whose refetch can't throw, the tap falls through to the ask the gate reads then. Nothing is sent.
     */
    @Test fun aRefetchThatThrowsStillAsksAndDoesNotEscape() = runTest {
        val port = FakePort().apply { throwNext = true }
        val bare = CoroutineScope(Job() + StandardTestDispatcher(testScheduler))   // as rememberCoroutineScope: no handler
        val c = Composer(SendRefetchGate(bare, port), port)
        c.tap(); advanceUntilIdle()
        assertFalse(c.gate.running)
        assertEquals("the tap reached the gate's ask after the throw", listOf(TrustSendPolicy.BLOCK), c.asks)
        assertEquals("nothing was sent", emptyList<String>(), c.sent)
    }

    /** Fix 2 (iOS: attestedContext changed → drop): a place switched during the wait gets nothing; the draft stays in the field. */
    @Test fun aPlaceSwitchedDuringTheRefetchGetsNothing() = runTest {
        val port = FakePort().apply { answer = CompletableDeferred() }
        val c = Composer(SendRefetchGate(screenScope(), port), port)
        c.tap(); advanceUntilIdle()
        assertTrue(c.gate.running)
        port.place = TapPlace("fireworks", "kimi", "https://fireworks.example/v1"); port.policy = TrustSendPolicy.ALLOW   // the new place sends at once
        port.answer!!.complete(Unit); advanceUntilIdle()
        assertEquals("nothing went to the place switched to", emptyList<String>(), c.sent)
        assertEquals("no ask for a tap on another place", emptyList<TrustSendPolicy>(), c.asks)
        assertEquals("the draft is kept", "hello", c.draft)
        assertFalse(c.gate.running)
    }

    /** iOS aHeldRetryIsRetiredOnTheReRead: a retry held by an earlier ask is retired when the tap re-reads the gate. */
    @Test fun aHeldRetryIsRetiredOnTheReRead() = runTest {
        val port = FakePort().apply { policy = TrustSendPolicy.ALLOW }
        val c = Composer(SendRefetchGate(screenScope(), port), port)
        c.heldRetry = true   // an earlier retry's ask, never answered
        c.retry(); advanceUntilIdle()
        assertEquals("the re-read let it go", listOf("the retry"), c.sent)
        assertFalse("a later \"send anyway\" could resend the held retry", c.heldRetry)
    }

    /** ... and held again when the re-read still asks. */
    @Test fun aReReadThatStillAsksHoldsTheRetryAgain() = runTest {
        val port = FakePort().apply { policy = TrustSendPolicy.CONFIRM }
        val c = Composer(SendRefetchGate(screenScope(), port), port)
        c.retry(); advanceUntilIdle()
        assertTrue(c.heldRetry)
        assertEquals(listOf(TrustSendPolicy.CONFIRM), c.asks)
    }

    /** A switch retires the held retry too (iOS: pendingRetry = nil on the drop). */
    @Test fun aSwitchRetiresTheHeldRetry() = runTest {
        val port = FakePort().apply { answer = CompletableDeferred() }
        val c = Composer(SendRefetchGate(screenScope(), port), port)
        c.heldRetry = true
        c.retry(); advanceUntilIdle()
        port.place = TapPlace("fireworks", "kimi", "https://fireworks.example/v1")
        port.answer!!.complete(Unit); advanceUntilIdle()
        assertFalse(c.heldRetry)
        assertTrue(c.sent.isEmpty())
    }

    /**
     * A tap sends the message as it was at the tap (the maintainer's call, 2026-12-22): a draft edited during the refetch went out as it
     * stood when near.ai answered, mid-sentence. protects: nothing typed after the tap is sent by it, and it stays in the field.
     */
    @Test fun aDraftEditedDuringTheRefetchIsNotSent() = runTest {
        val port = FakePort().apply { answer = CompletableDeferred(); policy = TrustSendPolicy.ALLOW }
        val c = Composer(SendRefetchGate(screenScope(), port), port)
        c.tap(); advanceUntilIdle()
        c.draft = "hello, and by the w"
        port.answer!!.complete(Unit); advanceUntilIdle()
        assertEquals(emptyList<String>(), c.sent)
        assertEquals("hello, and by the w", c.draft)
    }

    /** ...and a second tap, on the edited draft, is that draft's own: it takes the wait over rather than being dropped with the first. */
    @Test fun aTapOnTheEditedDraftTakesTheWaitOver() = runTest {
        val port = FakePort().apply { answer = CompletableDeferred(); policy = TrustSendPolicy.ALLOW }
        val c = Composer(SendRefetchGate(screenScope(), port), port)
        c.tap(); advanceUntilIdle()
        c.draft = "hello again"; c.tap(); advanceUntilIdle()
        port.answer!!.complete(Unit); advanceUntilIdle()
        assertEquals(listOf("hello again"), c.sent)
        assertEquals("near.ai was asked once", 1, port.fetches)
    }
}
