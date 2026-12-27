package ai.teemoon.app

// protects: the expert chain never shows "checking the model quote…" for a key that came with no quote to check (the maintainer's
// report 2026-12-17: DeepSeek-V4.1-Flash-1214, an AMD SEV-SNP deployment, sat on that spinner while sending was blocked).

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.AttestationSummary
import org.junit.Assert.assertEquals
import org.junit.Test

class TrustChainNoQuoteTest {
    private fun bound(record: AttestationRecord) =
        TrustChain.expert(record, AttestationState.DEGRADED, AttestationSummary(record, AttestationState.DEGRADED, false, null, null, null, 0, 0, false), null, "m").first { it.id == "bound" }

    @Test fun aKeyWithNoQuoteFailsItsStepInsteadOfSpinning() {
        val node = bound(AttestationRecord.preview.copy(modelEd25519PubKey = ByteArray(32) { 7 }, modelQuoteVerification = null, modelIntelQuote = ""))
        assertEquals(ChainNode.Status.FAIL, node.status)
        assertEquals("key not confirmed", node.title)
    }
}
