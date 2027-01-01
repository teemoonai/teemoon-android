package ai.teemoon.app

// protects: rule A's stated limit. An AMD SEV-SNP fleet that passes every check and whose
// signed launch names no key service reads verified, and the expert chain says, in the approved words and on its own row, that
// teemoon can't confirm which key service gave the enclave its key. The row never shows for a fleet that names its key service,
// for an Intel TDX model, or while the connection is degraded. iOS port pending (1.2.2).

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.NearSealedKey
import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.AttestationSummary
import ai.teemoon.confidential.SnpLaunch
import ai.teemoon.confidential.SnpLeg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrustChainKeyServiceLimitTest {
    private val key = ByteArray(32) { 7 }
    private fun leg(keyProviderId: String?) = SnpLeg(ai.teemoon.confidential.SnpProofStandIn.VERIFIED, null, key + ByteArray(32), SnpLaunch("c".repeat(64), null, "1".repeat(40), "0".repeat(64), keyProviderId))
    private fun record(keyProviderId: String?) = leg(keyProviderId).let { AttestationRecord.preview.copy(sealedKey = NearSealedKey.today(key), modelIntelQuote = "", modelSnp = it, modelQuoteVerification = it.verification) }
    private fun chain(record: AttestationRecord, state: AttestationState = AttestationState.OK) =
        TrustChain.expert(record, state, AttestationSummary(record, state, true, null, null, null, 0, 0, false), null, "m")

    @Test fun theExpertChainStatesTheLimitOnItsOwnRowInTheApprovedWords() {
        val nodes = chain(record(null))
        val row = nodes.single { it.id == "keyservice" }
        assertEquals("near.ai's AMD hardware report doesn't name the key service, so teemoon can't confirm which one gave this enclave its key.", row.detail)
        assertEquals("key service", row.title)
        // a stated limit, not a failure: nothing after it is greyed, and the key's own step is not failed by it
        assertEquals(ChainNode.Status.INFO, row.status)
        assertTrue(nodes.none { it.status == ChainNode.Status.FAIL })
        assertEquals("key in AMD's hardware report", nodes.first { it.id == "bound" }.title)
        assertEquals(nodes.indexOfFirst { it.id == "bound" } + 1, nodes.indexOf(row))
    }

    @Test fun noLimitRowForANamedKeyServiceAnIntelModelOrADegradedConnection() {
        assertNull(chain(record("04" + "5a".repeat(64))).firstOrNull { it.id == "keyservice" })
        assertNull(chain(AttestationRecord.preview).firstOrNull { it.id == "keyservice" })
        assertNull(chain(record(null), AttestationState.DEGRADED).firstOrNull { it.id == "keyservice" })
    }
}
