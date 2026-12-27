package ai.teemoon.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// protects: MessageIds.stamp never hands out a stamp twice in a process, and keeps the start time when it is later (1.2.2)
class MessageIdsStampTest {
    @Test fun oneMillisecondTwiceGivesTwoStampsAndALaterTimeIsKept() {
        val t = 4_000_000_000_000L
        val a = MessageIds.stamp(t); val b = MessageIds.stamp(t)
        assertNotEquals(MessageIds.question(a), MessageIds.question(b))
        assertTrue(b > a)
        assertEquals(t + 1_000, MessageIds.stamp(t + 1_000))
        assertTrue("a clock set back still gets a new stamp", MessageIds.stamp(t) > t + 1_000)
    }
}
