// android-only: the send glide (2026-12-07). The read enclave's instance id is a replay of its report's RTMR3 boot log against its
// node quote (Rtmr3Replay.instanceID: the quote's hex parse, the log's entries, a SHA-384 per event). It was a computed property of
// the record, so every read replayed it — and the session's verdict, its reason and the trust snapshot read it on the main thread
// after every change of the session, during a near.ai send's glide (SendGlideJankTest, active arm). The record is immutable: the
// replay runs once per record.
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class ReadInstanceOnceTest {
    private fun res(n: String) = Json.parseToJsonElement(javaClass.getResource("/fixtures/nearai-trust/$n")!!.readText()).jsonObject

    private fun record(): AttestationRecord {
        val report = res("glm-5-3-flash-gpu04-5f7ebd85-2026-10-30T2241Z.json")
        val nonce = res("expected.json").getValue("request_nonce_sent").jsonPrimitive.content
        return AttestationRecord.preview.copy(gpuNodeReport = report, gpuNonce = nonce, gpuIntelQuote = report.getValue("intel_quote").jsonPrimitive.content)
    }

    @Test fun aRecordReplaysItsBootLogOnceHoweverOftenItIsRead() {
        val r = record()
        val before = Rtmr3Replay.reportReplays
        val id = r.readInstanceID
        assertNotNull("the gpu04 report names its instance", id)
        repeat(50) { r.readInstanceID; r.readInstanceBroken; r.readInstanceIDContradicted; r.readInstanceUnlisted; r.isReadInstance(id!!) }
        assertEquals("one replay per record, not one per read", 1, Rtmr3Replay.reportReplays - before)
        // the same answer as the replay itself: caching changes nothing it says
        val report = r.gpuNodeReport!!
        assertEquals(Rtmr3Replay.instanceID(report["info"]?.jsonObject, report.getValue("intel_quote").jsonPrimitive.content), id)
    }

    @Test fun aCopyIsANewRecordAndReplaysForItself() {
        val r = record(); r.readInstanceID
        val before = Rtmr3Replay.reportReplays
        val other = r.copy(gpuNodeReport = null)
        assertEquals(null, other.readInstanceID)
        assertEquals(0, Rtmr3Replay.reportReplays - before)
        val same = r.copy(fetchedAt = r.fetchedAt.plusSeconds(1))
        assertEquals(r.readInstanceID, same.readInstanceID)
        assertEquals(1, Rtmr3Replay.reportReplays - before)
    }
}
