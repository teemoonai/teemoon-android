// Android-only for now (1.2.2; iOS port pending (1.2.2)): the paused trust header's last sentence follows the question the send gate draws.
//
// protects: "nothing is sent without your confirmation" is said only where the question offers a send. The 1.2.2 device run
// showed it over a sheet whose only rows were "retry check" and "don't send", while a check couldn't finish.
package ai.teemoon.app

import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.NearSealedKey
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.GpuLegFailure
import ai.teemoon.confidential.ModelCandidates
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.FailedCheck
import ai.teemoon.confidential.TrustVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PausedHeaderFollowsTheAskTest {
    private val sends = setOf<E2EESendChoice>(E2EESendChoice.SendAnyway(stillEncrypted = false), E2EESendChoice.SendAnyway(stillEncrypted = true), E2EESendChoice.SendSealedUnconfirmed)

    /** Which questions offer a send: every row of every question the gate can build, by what the row does. */
    @Test fun aQuestionOffersASendOnlyThroughASendRow() {
        fun ask(hard: Boolean = false, sealed: Boolean = false, tier: Boolean = false, list: Boolean = false, key: Boolean = false, node: Boolean = false) =
            E2EEAsk.make(hardFailure = hard, pendingAsk = null, softButSealed = sealed, cause = null, tierGaveUp = tier, enclaveListFailed = list, keyRejected = key, readNodeUnreached = node)
        assertTrue("still checking: send anyway", ask(sealed = true).offersSend)
        assertTrue("the tier never came: send anyway", ask(sealed = true, tier = true).offersSend)
        assertTrue("pending", E2EEAsk.make(false, ConfidentialSession.PendingKind.entries.first(), softButSealed = false, cause = null).offersSend)
        for ((name, q) in listOf("unavailable" to ask(), "a hard block" to ask(hard = true), "the list failed" to ask(list = true), "the key was rejected" to ask(key = true),
            "the read node never answered" to ask(node = true), "a block that can't be checked again" to E2EEAsk.make(hardFailure = true, pendingAsk = null, softButSealed = true, cause = null, framing = ai.teemoon.confidential.BlockFraming.CANNOT_RECHECK))) {
            assertFalse("$name offers a send: ${q.choices}", q.offersSend)
            assertTrue("$name: ${q.choices}", q.choices.none { it in sends })
        }
    }

    /**
     * Through the snapshot the trust screen draws. An Intel outage with the seal holding (a check that couldn't finish): the
     * question offers "send anyway", and the header keeps its confirmation line. The read node that never answered, in each of
     * the kinds the kit's read-node rows carry: the gate blocks, the question is retry check or don't send, and the
     * header says the send waits for the check.
     */
    @Test fun theSnapshotsHeaderMatchesItsQuestion() {
        val sealed = SendGateFixtures.snapshot(SendGateFixtures.intelOutage)
        assertEquals(FailedCheck.CHECK_UNFINISHED, sealed.failure?.check)
        assertTrue(sealed.sendChoices.toString(), sealed.sendChoices.any { it in sends })
        assertTrue(sealed.verdict.heroSubtitle, sealed.verdict.heroSubtitle.startsWith(TrustVerdict.PAUSED_LEAD))

        val kinds = listOf(GpuLegFailure.Unreachable to FailedCheck.NEAR_UNREACHABLE, GpuLegFailure.Rejected(403) to FailedCheck.NODE_REFUSED, GpuLegFailure.Misrouted to FailedCheck.NODE_MISROUTED)
        for ((failure, check) in kinds) {
            val t = SendGateFixtures.snapshot { s ->
                s.attestation = s.attestation!!.copy(modelCandidates = ModelCandidates.Listed(List(3) { i ->
                    ModelCandidates.Enclave("i$i".toByteArray().joinToString("") { "%02x".format(it) }, "c$i", "a", null, null, ModelCandidates.Result.Clean) }),
                    modelCandidatesListFailed = false, gpuNodeReport = null, gpuIntelQuote = null, gpuNodeFailure = failure)
                val ok = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", "")
                s.dcapVerification = RecordDcapVerification(gateway = ok, model = ok, listed = List(3) { ok })
            }
            assertTrue("$check: paused", t.isPaused)
            assertEquals("$check", "sending blocked", t.verdict.heroTitle)
            assertEquals(check, t.failure?.check)
            assertEquals("$check: the question", listOf<E2EESendChoice>(E2EESendChoice.RetryVerification, E2EESendChoice.DontSend), t.sendChoices)
            assertEquals("$check", "${TrustVerdict.UNFINISHED_LEAD} ${check.sentence}", t.verdict.heroSubtitle)
        }
    }

    // ---- every paused state whose question offers no send (the wording is a DRAFT pending) --------
    // One test per state, through the snapshot the trust screen draws. Each asserts the state is the paused one (not a block), which
    // check the header names, that no row of its question sends, and the header's last sentence.

    private fun waits(name: String, check: FailedCheck, choices: List<E2EESendChoice>, change: (ConfidentialSession) -> Unit) {
        val t = SendGateFixtures.snapshot(change)
        assertTrue("$name: paused", t.isPaused)
        assertEquals(name, "sending blocked", t.verdict.heroTitle)
        assertEquals("$name: the check the header names", check, t.failure?.check)
        assertEquals("$name: the question", choices, t.sendChoices)
        assertTrue("$name: no row sends", t.sendChoices.none { it in sends })
        assertEquals(name, "nothing is sent yet. ${t.failure!!.plain}", t.verdict.heroSubtitle)
    }
    private val retryOrDont = listOf<E2EESendChoice>(E2EESendChoice.RetryVerification, E2EESendChoice.DontSend)
    private val fixKeyOrDont = listOf(E2EESendChoice.FixKey, E2EESendChoice.DontSend)

    /** near.ai rejected the key on a leg and a record is held: fix key or don't send. */
    @Test fun keyRejectedWithARecordWaitsForTheCheck() =
        waits("key rejected, record held", FailedCheck.KEY_REJECTED, fixKeyOrDont) { s -> s.attestation = s.attestation!!.copy(keyRejected = true) }

    /** near.ai rejected the key on every leg, so there is no record: fix key or don't send. */
    @Test fun keyRejectedWithNoRecordWaitsForTheCheck() =
        waits("key rejected, no record", FailedCheck.KEY_REJECTED, fixKeyOrDont) { s -> s.attestation = null; s.attestationFetchFailed = true; s.attestationKeyRejected = true }

    /** near.ai's list of enclaves didn't load: retry check or don't send. */
    @Test fun theListThatDidNotLoadWaitsForTheCheck() =
        waits("list failed", FailedCheck.LIST_NOT_LOADED, retryOrDont) { s -> s.attestation = s.attestation!!.copy(modelCandidates = null, modelCandidatesListFailed = true) }

    /** No record at all, the fetch failed: the plain unavailable question. */
    @Test fun nearUnreachableWithNoRecordWaitsForTheCheck() =
        waits("near.ai unreachable", FailedCheck.NEAR_UNREACHABLE, retryOrDont) { s -> s.attestation = null; s.attestationFetchFailed = true }

    /** near.ai lists no confidential host for the model: the plain unavailable question. */
    @Test fun noConfidentialHostWaitsForTheCheck() =
        waits("no confidential host", FailedCheck.NO_HOST, retryOrDont) { s -> s.attestation = null; s.attestationFetchFailed = true; s.directHostMissing = true }

    /** The record carries no model key: nothing can be sealed, the plain unavailable question. */
    @Test fun noModelKeyWaitsForTheCheck() =
        waits("no model key", FailedCheck.KEY_UNAVAILABLE, retryOrDont) { s -> s.attestation = s.attestation!!.copy(sealedKey = null) }

    /** The states whose question does offer a send keep the confirmation line: an NVIDIA outage, an Intel outage, no gateway evidence. */
    @Test fun theStatesThatOfferASendKeepTheConfirmationLine() {
        for ((name, change) in listOf("nvidia outage" to SendGateFixtures.nvidiaOutage, "intel outage" to SendGateFixtures.intelOutage, "no gateway evidence" to SendGateFixtures.gatewayNone)) {
            val t = SendGateFixtures.snapshot(change)
            assertTrue("$name: paused", t.isPaused)
            assertTrue("$name offers a send: ${t.sendChoices}", t.sendChoices.any { it in sends })
            assertTrue("$name: ${t.verdict.heroSubtitle}", t.verdict.heroSubtitle.startsWith("nothing is sent without your confirmation. "))
        }
    }
}
