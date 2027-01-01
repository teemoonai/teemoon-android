// protects: SEV-SNP checking ships switched ON (s): the app asks AMD's key server
// (NearSdkAmdTest), and reads the read enclave's own legs when an SEV-SNP guest answers them. A captured leg replayed to
// a fresh fetch is read and still fails: it echoes another request's nonce. iOS port pending (1.2.2).
package ai.teemoon.confidential

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class SnpSwitchedOnTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private val model = "deepseek-ai/DeepSeek-V4.1-Flash-1214-abliterated"
    private fun leg(name: String) = javaClass.getResource("/fixtures/nearai-trust/nearai_live_dsv41_1214_abliterated_direct_${name}_20261217.json")!!.readBytes()
    /** AMD's answer from the day's fixtures: the real chain, CRL and signature checks. */
    private val amd = AmdFixtures.check

    /** Switched on, and near.ai's SDK's check: a report over the size of one is refused by teemoon's parse before any request, and an unread engine is a fault. */
    @Test fun theAppChecksSevSnpWithAmdsKeyServer() = runTest {
        val wired = AttestationService.snpHardware
        assertNotNull("SEV-SNP checking is switched on", wired)
        val evidence = AmdFixtures.evidence(LiveDsv41.snpAbliterated.list[0])
        val previous = NearSdkVerifiers.replaceEngineForTest(null)
        try { assertTrue("no engine, no request, no pass", wired!!.check(evidence, 0) is SnpAuth.Fault) } finally { NearSdkVerifiers.replaceEngineForTest(previous) }
    }

    @Test fun theReadLegsAreReadFromAnSevSnpGuestAndAReplayedLegStillFails() = runTest {
        val c = LiveDsv41.snpAbliterated
        val http: AttestationHttp = { url, _ ->
            when {
                url.startsWith("https://direct.invalid/") && url.contains("signing_algo=ed25519") -> 200 to leg("model")
                url.startsWith("https://direct.invalid/") -> 200 to leg("gpu")
                url.contains("signing_algo=ml-dsa-65") -> NearKit.NOT_OFFERED
                url.contains("model=") -> 200 to c.body
                else -> 404 to ByteArray(0)
            }
        }
        val record = AttestationService.fetch("https://gw.invalid/v1", "", model, "p", gpuNodeUrl = "https://direct.invalid/v1", http = http, gatewayHttp = NearKit.behindTheGateway("https://gw.invalid/v1", http),
            directBase = { "https://direct.invalid/v1" }, now = { Instant.ofEpochSecond(1_797_502_080L) }, snp = amd, reports = NearKit.reports(listNonce = c.nonce, amd = amd))
        // read: each has a verdict, where a TDX-only read had none. The list is asked at the nonce it was recorded with, and is clean
        assertTrue("${record.modelCandidates!!.enclaves.map { it.result }}", record.modelCandidates.enclaves.all { it.result == ModelCandidates.Result.Clean })
        val nodeLeg = assertNotNull("the node leg's SEV-SNP report is read", record.gpuQuoteVerification).let { record.gpuQuoteVerification!! }
        // and a capture replayed to this fetch's fresh nonce is not verified, and blocks
        assertTrue(record.modelQuoteVerification!!.isVerified && !nodeLeg.isVerified)
        assertEquals(false, record.nonceEchoed)
        val s = SendGateRuleTest().also { it.offline() }.baselineSession(record)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertTrue(s.degradeIsHardFailure)
    }
}
