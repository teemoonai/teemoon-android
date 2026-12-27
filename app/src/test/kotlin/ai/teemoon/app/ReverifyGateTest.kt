// android-only: ReverifyGate, ChatScreen's half of the re-verify flow (iOS's 1.0.6 finding, 2026-11-07).
package ai.teemoon.app

import ai.teemoon.app.ChatViewModel.AfterReverify
import ai.teemoon.app.ReverifyGate.Then
import org.junit.Assert.assertEquals
import org.junit.Test

class ReverifyGateTest {
    private val tap = SendTap(TapPlace("near", "glm", "https://near.example/v1", key = 1), GatedSend("hello", emptyList<Unit>()))

    /**
     * Re-verify on a gated retry, then — inside its wait — a new message the gate stops, then a clean result: the new
     * message goes out exactly once, by its own alert's "send anyway". The re-verify sent the composer too: twice.
     */
    @Test fun aNewGateDuringTheWaitSendsItsMessageOnce() {
        val g = ReverifyGate()
        g.raised()                         // the retry the gate stopped
        val ticket = g.tapped(tap)            // Re-verify
        g.raised()                         // a new message, stopped by the gate: its own alert is up
        var sends = 0
        if (g.then(AfterReverify.GO, ticket, tap, gatedRetry = false) == Then.SEND_COMPOSER) sends++
        sends++                            // the newer alert's "send anyway"
        assertEquals("the new message went out more than once", 1, sends)
        assertEquals(Then.NOTHING, g.then(AfterReverify.ASK, ticket, tap, gatedRetry = true))
    }

    /** With no newer gate, the wait decides as iOS's retryE2EEAndGenerate does. */
    @Test fun theGateItWasTappedOnDecides() {
        val g = ReverifyGate(); g.raised(); val t = g.tapped(tap)
        assertEquals(Then.SHOW_BLOCKED, g.then(AfterReverify.BLOCKED, t, tap, gatedRetry = false))
        assertEquals(Then.SHOW_ASK, g.then(AfterReverify.ASK, t, tap, gatedRetry = true))
        assertEquals(Then.RESEND_RETRY, g.then(AfterReverify.GO, t, tap, gatedRetry = true))
        assertEquals(Then.SEND_COMPOSER, g.then(AfterReverify.GO, t, tap, gatedRetry = false))
        assertEquals("a newer turn started (G6)", Then.NOTHING, g.then(null, t, tap, gatedRetry = true))
    }

    /**
     * protects: nothing is sent that the user no longer sees (the review of 2026-12-22). A re-verify can take a minute and a clean one
     * sends; with the app in the background the draft and the kept retry stay where they are. The alerts still come back.
     */
    @Test fun aCleanResultWithTheAppInTheBackgroundSendsNothing() {
        val g = ReverifyGate(); g.raised(); val t = g.tapped(tap)
        for (retry in listOf(false, true)) assertEquals(Then.NOTHING, g.then(AfterReverify.GO, t, tap, gatedRetry = retry, onScreen = false))
        assertEquals(Then.SHOW_BLOCKED, g.then(AfterReverify.BLOCKED, t, tap, gatedRetry = false, onScreen = false))
        assertEquals(Then.SHOW_ASK, g.then(AfterReverify.ASK, t, tap, gatedRetry = false, onScreen = false))
    }

    /**
     * protects: a tap goes only to the place it chose (2026-12-22). "retry check" ends as another place is picked (the
     * switch cancels the fetch it waits for), and the draft was sent to that place with no tap on it. Another model, address or key is
     * another place; the kept retry is held to the same rule.
     */
    @Test fun aSwitchDuringTheWaitDoesNothing() {
        val g = ReverifyGate(); g.raised(); val t = g.tapped(tap); val place = tap.place!!
        for (now in listOf(place.copy(id = "fireworks"), place.copy(model = "kimi"), place.copy(endpoint = "https://other.example/v1"), place.copy(key = 2), null))
            for (after in AfterReverify.entries) for (retry in listOf(true, false))
                assertEquals("$after at $now", Then.NOTHING, g.then(after, t, tap.copy(place = now), gatedRetry = retry))
    }

    /** protects: the message is the tap's. A draft edited during the wait (or another last question) is not sent; a gate that still asks says so. */
    @Test fun anEditedDraftIsNotSent() {
        val g = ReverifyGate(); g.raised(); val t = g.tapped(tap); val edited = tap.copy(message = GatedSend("hello, and", emptyList<Unit>()))
        assertEquals(Then.NOTHING, g.then(AfterReverify.GO, t, edited, gatedRetry = false))
        assertEquals(Then.SHOW_ASK, g.then(AfterReverify.ASK, t, edited, gatedRetry = false))
        val retry = g.tapped(SendTap(tap.place, TapQuestion("m-1")))
        assertEquals(Then.NOTHING, g.then(AfterReverify.GO, retry, SendTap(tap.place, TapQuestion("m-2")), gatedRetry = true))
    }
}
