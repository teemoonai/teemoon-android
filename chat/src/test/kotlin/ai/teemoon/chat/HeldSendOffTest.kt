// android-first: iOS port pending (1.2.2)
//
// The first-run redesign is off since 1.2.2 (the maintainer's call, 2026-12-22): no message can become held, and one an
// earlier beta held never goes by itself, never crashes and never hides — it is ENDED, "not sent" with retry and remove.
// The phone-only marks are another matter (they keep a question off the wire) and work as before.
package ai.teemoon.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeldSendOffTest {
    private val gemma = "gemma-4-e2b"
    private fun off(storage: HeldSendTest.MemoryStorage) = HeldSendMachine(storage, mayHold = false)
    /** What a beta with holding on left on the device. */
    private fun fromABeta() = HeldSendTest.MemoryStorage().also { HeldSendMachine(it).hold("q1", "t", gemma) }

    @Test fun nothingNewIsHeld() {
        val storage = HeldSendTest.MemoryStorage(); val m = off(storage)
        assertFalse(m.hold("q1", "t", gemma))
        assertNull(m.held("t")); assertNull(storage.value)
        assertTrue(m.phoneOnly("t").isEmpty())
    }

    @Test fun aBetasHoldIsNeverReleasedAndReadsAsNotSent() {
        val m = off(fromABeta())
        assertNull("its file is here and nothing is live: still nothing goes", m.release("t", gemma, installed = { true }, exists = { true }))
        assertNull(m.held("t")); assertTrue(m.holds("t").isEmpty())
        assertNull("no waiting line", m.line("t", 0.4, gemma) { "gemma" })
        assertEquals(listOf("q1"), m.ended("t")!!.messageIDs)
        assertTrue("not \"the download stopped\"", m.ended("t")!!.gated)
        assertEquals("still kept on the phone", setOf("q1"), m.phoneOnly("t"))
        assertEquals(gemma, m.phoneModel("t", "q1"))
    }

    /** The end is written, so a later version with holding on never sends it either. */
    @Test fun theEndIsKept() {
        val storage = fromABeta()
        off(storage).downloadsChanged(running = setOf(gemma)) { true }
        val later = HeldSendMachine(storage)
        assertNull(later.release("t", gemma, installed = { true }, exists = { true }))
        assertNotNull(later.ended("t"))
        assertEquals(setOf("q1"), later.phoneOnly("t"))
    }

    @Test fun answeringOrRemovingItClearsIt() {
        val a = off(fromABeta())
        assertTrue("the user's retry may ask it", a.asking("t", gemma))
        a.turnCompleted("t", gemma, carried = emptySet(), answered = setOf("q1")); a.phoneAnswered("t", setOf("q1"))
        assertNull(a.ended("t")); assertTrue(a.phoneOnly("t").isEmpty())
        val b = off(fromABeta())
        assertTrue(b.forgetRows("t", setOf("q1")))
        assertNull(b.ended("t")); assertTrue(b.phoneOnly("t").isEmpty())
    }
}
