// protects: an enclave that gives no hardware evidence teemoon reads never gets a sealed send, and the reason says so (the
// maintainer's report 2026-12-17: DeepSeek-V4.1-Flash-1214 blocked on the phone under "an enclave near.ai lists for this
// model failed verification", its expert step stuck on "checking the model quote…").
//
// The captures are the gateway's keyless `?model=` answers of 2026-12-17, byte for byte (public attestation data: no key,
// no account). near.ai serves 1214 from AMD SEV-SNP guests: every listed entry's `intel_quote` is "" and its evidence is
// an SNP report in `dstack_attestation` (SnpListedEnclaveTest runs those). Here the same entries with that report taken
// away: nothing left to verify. 1017 (Intel TDX) is the control.
// iOS port pending (1.2.2).
package ai.teemoon.confidential

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

internal object LiveDsv41 {
    class Capture(val file: String, val sha256: String, val nonce: String, val model: String) {
        val body: ByteArray get() = LiveDsv41::class.java.getResource("/fixtures/nearai-trust/$file")!!.readBytes()
        val list: List<JsonObject> get() = Json.parseToJsonElement(String(body)).jsonObject.getValue("model_attestations").jsonArray.map { it.jsonObject }
        val key: ByteArray get() = list[0].getValue("signing_public_key").jsonPrimitive.content.hexToBytes()
    }

    val snpAbliterated = Capture("nearai_live_dsv41_1214_abliterated_20261217.json", "21523e0251de88831a337b6f2e4003209a5fc71d778f60e12f6a823b7d3165e2",
        "1875d954dcbf751e1a10d6a10308aec5547659d876dbdcd7c3a4324e88047aa2", "deepseek-ai/DeepSeek-V4.1-Flash-1214-abliterated")
    val snpBase = Capture("nearai_live_dsv41_1214_20261217.json", "f2f5589cf9dfb2aa93ad3745de843ee675714954981c8bf86097b0babd94f962",
        "8947e5180a5d46a6a002537ec272e2d3df98543d4e33645d140890da9c61ea6a", "deepseek-ai/DeepSeek-V4.1-Flash-1214")
    val tdxControl = Capture("nearai_live_dsv41_1017_abliterated_20261217.json", "1d1e18ef834962aa0a776ea509587a45a1d46e8455b793332039d271e1b8d023",
        "d950f119bafcb8c1e0696a06ef10cc5e854b5fa3221d25e33529b503dfb3f360", "deepseek-ai/DeepSeek-V4.1-Flash-1017-abliterated")
}

class QuotelessEnclaveTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private val noQuoteLine = "an enclave near.ai lists for this model gave no Intel TDX quote, so teemoon can't verify it."
    /** A capture's list with every entry's SNP report removed: a key, and nothing that binds it. */
    private fun stripped(c: LiveDsv41.Capture): ByteArray =
        JsonObject(mapOf("model_attestations" to kotlinx.serialization.json.JsonArray(c.list.map { JsonObject(it - "dstack_attestation") }))).toString().toByteArray()

    @Test fun theFixturesAreTheCapturedBytes() {
        for (c in listOf(LiveDsv41.snpAbliterated, LiveDsv41.snpBase, LiveDsv41.tdxControl))
            assertEquals(c.file, c.sha256, MessageDigest.getInstance("SHA-256").digest(c.body).joinToString("") { "%02x".format(it) })
    }

    /** The control: the TDX deployment's three enclaves pass every offline check against the nonce the list was asked with, and AMD is never asked. */
    @Test fun theTdxDeploymentStillPassesEveryOfflineCheck() = runTest {
        val c = LiveDsv41.tdxControl
        val answers = AttestationService.snpAnswers(c.body, { _, _ -> throw AssertionError("a TDX list asked AMD") }, 0)
        assertTrue(answers!!.isEmpty())
        val listed = ModelCandidates.enclaves(c.body, c.nonce, c.key, answers)!!
        assertEquals(3, listed.enclaves.size)
        assertTrue("${listed.enclaves.map { it.result }}", listed.enclaves.all { it.result == ModelCandidates.Result.Clean && it.snp == null })
    }

    /** No TDX quote and no SNP report: each entry is a mismatch named for what is missing, never clean, never skipped. */
    @Test fun anEntryWithNoHardwareEvidenceIsAMismatchNamedForIt() {
        for (c in listOf(LiveDsv41.snpAbliterated, LiveDsv41.snpBase)) {
            assertEquals(4, c.list.size)
            assertTrue(c.list.all { it.getValue("intel_quote").jsonPrimitive.content.isEmpty() })
            val listed = ModelCandidates.enclaves(stripped(c), c.nonce, c.key)!!
            assertEquals(c.model, List(4) { "NO_QUOTE" }, listed.enclaves.map { (it.result as ModelCandidates.Result.Mismatch).why.name })
            assertTrue(AttestationRecord.preview.copy(modelCandidates = listed).candidatesBroken)
        }
    }

    /** The whole gate on it: DCAP types each entry "no quote" (a hard failure), the send is blocked, and the line names the cause. */
    @Test fun theSendStaysBlockedAndTheReasonNamesTheMissingQuote() = runTest {
        val c = LiveDsv41.snpAbliterated
        val listed = ModelCandidates.enclaves(stripped(c), c.nonce, c.key)!!
        val record = AttestationRecord.preview.copy(modelCandidates = listed, model = c.model)
        // Intel unreachable: the preview record's own legs read "couldn't check"; a listed entry with no quote never asks
        val dcap = DcapService(intelDown()).check(record)
        assertEquals(List(4) { DcapOutcome.ListedNoQuote }, dcap.listed)
        val s = SendGateRuleTest().also { it.offline() }.baselineSession(record)
        s.dcapVerification = s.dcapVerification!!.copy(listed = dcap.verification.listed)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertEquals(AttestationState.DEGRADED, s.attestationState)
        assertTrue(s.degradeIsHardFailure)
        assertEquals(noQuoteLine, s.e2eeDegradedReason)
        // before DCAP answers, the list's own line is the same one
        assertEquals(noQuoteLine, record.candidatesReason)
    }

    /** A quote that is there and fails keeps the line it had: only an absent quote reads "gave no intel tdx quote". */
    @Test fun aQuoteThatFailsKeepsItsOwnLine() {
        val f = ForgedSibling.load()
        assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.QUOTE_INVALID), ModelCandidates.check(f.entry, f.sealedKey, f.nonce))
        // one quoteless entry beside one whose quote DCAP rejected: the list's worse news is the failed quote
        val c = LiveDsv41.snpAbliterated
        val quoteless = ModelCandidates.enclaves(stripped(c), c.nonce, c.key)!!.enclaves.first()
        val withQuote = ModelCandidatesTest.listedFor(listOf(ModelCandidates.Result.Clean)).enclaves.first()
        val s = SendGateRuleTest().also { it.offline() }.baselineSession(AttestationRecord.preview.copy(modelCandidates = ModelCandidates.Listed(listOf(quoteless, withQuote))))
        s.dcapVerification = s.dcapVerification!!.copy(listed = listOf(DcapOutcome.ListedNoQuote.verification, DcapVerification.Failed("signature invalid")))
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertEquals("a listed quote that failed DCAP is not a missing one", ListedEnclaveReason.ENCLAVE_FAILED, s.e2eeDegradedReason)
    }

}
