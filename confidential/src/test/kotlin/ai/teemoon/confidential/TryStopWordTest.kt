// protects: "a try after 'near.ai is busy' is held to all a first send is" at the two places a request's context is read off the main
// thread (docs/SDK_ADOPTION.md, section 14; TLA+ busy-retry): as it is sealed, and on its own connection before its first byte. The word
// the gate's watch leaves for a try stops it at both; the second read ignored it with every suite green (the security review of 2026-12-23).
package ai.teemoon.confidential

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TryStopWordTest {
    private fun context() = TeeContext("https://cloud-api.near.ai/v1", "m", "sk", AttestationRecord.preview, null, null)

    @Test fun aTrysStopWordIsReadAtTheSealAndBeforeTheFirstByte() {
        val c = context()
        c.noteRequestLeaves()   // the turn's first request left; what goes out now is a try
        assertNull(c.refusalAtSeal()); assertNull(c.refusalBeforeTheFirstByte(earlier = true))
        c.tryStoppedBecause = "its checks changed"
        for (read in listOf(c.refusalAtSeal(), c.refusalBeforeTheFirstByte(earlier = true))) {
            assertEquals("its checks changed", read?.reason)
            assertEquals("a request of the turn left: never 'nothing was sent'", true, read?.afterARequest)
        }
        // a hard failure's own line comes first
        c.stoppedBecause = "blocked"
        assertEquals("blocked", c.refusalAtSeal()?.reason); assertEquals("blocked", c.refusalBeforeTheFirstByte(earlier = true)?.reason)
    }

    /** Before any request of the turn has left, only the last gate's own word counts: a try's word is not a first send's. */
    @Test fun beforeTheFirstRequestOnlyTheLastGatesWordIsRead() {
        val c = context()
        c.tryStoppedBecause = "its checks changed"
        assertNull(c.refusalAtSeal())
        c.revokedBecause = "not sent"
        assertEquals(false, c.refusalAtSeal()?.afterARequest)
    }
}
