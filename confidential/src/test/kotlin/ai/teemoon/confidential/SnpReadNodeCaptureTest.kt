// protects: the read enclave of an SEV-SNP deployment never passes on evidence teemoon has not checked. The direct host's
// three legs for DeepSeek-V4.1-Flash-1214-abliterated, captured keyless 2026-12-17T10:08Z with one nonce, byte for byte
// (public attestation data). They pin (1) what AMD's report binds on each leg, (2) that as served each leg is genuine and
// clean though its signed launch names no key service (rule A, the maintainer's decision 2026-12-17), and (3) that with no AMD
// check wired the legs are not read and block. SnpReadLegTest runs the whole fleet, with and without a key service named.
// iOS port pending (1.2.2).
package ai.teemoon.confidential

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class SnpReadNodeCaptureTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private val model = "deepseek-ai/DeepSeek-V4.1-Flash-1214-abliterated"
    private val nonce = "167a8b9dbacf3d5e8d3a0f04fbe5efcd88e97f760fea66545731013784a3943e"
    private val capturedAt = 1_797_502_080L   // 2026-12-17T10:08:00Z
    private fun bytes(leg: String) = javaClass.getResource("/fixtures/nearai-trust/nearai_live_dsv41_1214_abliterated_direct_${leg}_20261217.json")!!.readBytes()
    private fun leg(name: String): JsonObject = Json.parseToJsonElement(String(bytes(name))).jsonObject
    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content

    @Test fun theFixturesAreTheCapturedBytes() {
        assertEquals("ad719ba34fe3b1ff586e94d368c66ae81f5698b1b180a2539536adda8839f5da", sha256(bytes("model")).toHex())
        assertEquals("a70ff21c72a7098b48dbbc12b2da37e6d00aad01553f7cb90913ffcd8255adf2", sha256(bytes("gpu")).toHex())
        assertEquals("cb1072af4c3ba60138e567582c5e180a69d3df6966cd434b075c67d8f87ef424", sha256(bytes("tls")).toHex())
    }

    /**
     * Each leg's report is AMD's, launched as it says, and binds what the same leg's TDX quote binds:
     * the model leg the Ed25519 key then the nonce; the node leg the ECDSA address, twelve zero bytes, the nonce; the TLS leg
     * sha256(address ‖ the certificate's key fingerprint) then the nonce. The host answers from more than one guest: the legs name two.
     */
    @Test fun eachDirectLegsReportIsGenuineAndBindsWhatItsTdxTwinBinds() {
        val instances = HashSet<String>()
        for (name in listOf("model", "gpu", "tls")) {
            val l = leg(name)
            assertEquals(model, l.s("model_name")); assertEquals("", l.s("intel_quote")); assertEquals(nonce, l.s("request_nonce"))
            val evidence = AmdFixtures.evidence(l)
            assertTrue(name, AmdFixtures.verify(evidence, capturedAt) is SnpAuth.Verified)
            val launch = SnpLaunch.verify(evidence, AmdFixtures.compose(l))
            assertEquals(l.getValue("info").jsonObject.s("instance_id"), launch.instanceId)
            assertNull("the direct host's guests name no key service either", launch.keyProviderId)
            instances += launch.instanceId!!
            val rd = evidence.report.reportData.toHex()
            assertEquals(name, nonce, rd.substring(64))
            val address = l.s("signing_address").removePrefix("0x")
            when (name) {
                "model" -> assertEquals(l.s("signing_public_key"), rd.substring(0, 64))
                "gpu" -> assertEquals(address.lowercase() + "00".repeat(12), rd.substring(0, 64))
                else -> assertEquals(sha256(address.hexToBytes() + l.s("tls_cert_fingerprint").hexToBytes()).toHex(), rd.substring(0, 64))
            }
        }
        assertEquals(setOf("1ca6cfaea46cc0f621f76fb00fa6f0aefe9a84fb", "de7ffef4ca1de93708b4009d2e0ec417896d49c2"), instances)
    }

    /** As served, checked as the fetch checks a leg: AMD vouches for each, every binding holds, and each is clean (rule A, the maintainer's decision 2026-12-17). */
    @Test fun asServedEachReadLegIsGenuineAndClean() = runTest {
        val amd = AmdFixtures.check
        val bound = mapOf(
            "model" to leg("model").s("signing_public_key").hexToBytes(),
            "gpu" to AttestationService.nodeBinding(leg("gpu").s("signing_address"))!!,
            "tls" to AttestationService.tlsBinding(leg("tls").s("signing_address"), leg("tls").s("tls_cert_fingerprint"))!!)
        for ((name, first32) in bound) {
            val checked = AttestationService.snpLeg(leg(name), first32, nonce, amd, capturedAt)!!
            assertTrue(name, checked.auth is SnpAuth.Verified)
            assertNull(name, checked.why)
            assertTrue(name, checked.clean && checked.verification.isVerified && checked.dcap is DcapOutcome.SnpVerified)
            assertEquals(name, leg(name).getValue("info").jsonObject.s("instance_id"), checked.instanceId)
            // the same leg held to another leg's binding, or another request's nonce, fails there
            assertEquals(name, ModelCandidates.Why.KEY_NOT_IN_QUOTE, AttestationService.snpLeg(leg(name), ByteArray(32) { 7 }, nonce, amd, capturedAt)!!.why)
            assertEquals(name, ModelCandidates.Why.KEY_NOT_IN_QUOTE, AttestationService.snpLeg(leg(name), null, nonce, amd, capturedAt)!!.why)
            assertEquals(name, ModelCandidates.Why.NONCE, AttestationService.snpLeg(leg(name), first32, "00".repeat(32), amd, capturedAt)!!.why)
        }
        // a record built from the legs as served, beside the list as served: both name no key service, and nothing of the legs' blocks
        val model = AttestationService.snpLeg(leg("model"), bound.getValue("model"), nonce, amd, capturedAt)!!
        val node = AttestationService.snpLeg(leg("gpu"), bound.getValue("gpu"), nonce, amd, capturedAt)!!
        val c = LiveDsv41.snpAbliterated
        val record = AttestationRecord.preview.copy(model = this@SnpReadNodeCaptureTest.model, modelEd25519PubKey = bound.getValue("model"), modelIntelQuote = "", gpuIntelQuote = "",
            modelQuoteVerification = model.verification, gpuQuoteVerification = node.verification, modelSnp = model, gpuSnp = node, gpuNodeReport = leg("gpu"),
            modelNonce = nonce, gpuNonce = nonce, modelCandidates = ModelCandidates.enclaves(c.body, c.nonce, c.key, AttestationService.snpAnswers(c.body, amd, AmdFixtures.CAPTURED_AT)))
        assertNull(record.snpLegFinding)
        assertTrue(!record.snpLegBroken && !record.candidatesBroken && record.e2eeKeyBoundToModelTEE == true)
        assertEquals("de7ffef4ca1de93708b4009d2e0ec417896d49c2", record.readInstanceID)
        assertFalse(record.readInstanceBroken)
    }

    /** With no AMD check wired the legs are not read: the key arrives unbound, the node's report names no instance, and the record blocks. */
    @Test fun withNoCheckWiredTheReadLegsAreNotReadAndBlock() = runTest {
        assertNull(AttestationService.snpLeg(leg("model"), ByteArray(32), nonce, null, capturedAt))
        val modelLeg = AttestationService.fetchModelAttestation("https://direct.invalid/v1", false, model, "", 1, "direct", { _, _ -> 200 to bytes("model") })!!
        val node = AttestationService.fetchGpuData("https://direct.invalid/v1", model, { _, _ -> 200 to bytes("gpu") }, { null })!!
        assertNull(node.quoteVerification)
        val c = LiveDsv41.snpAbliterated
        val record = AttestationRecord.preview.copy(model = model, modelEd25519PubKey = modelLeg.ed25519PubKey, modelQuoteVerification = null,
            modelIntelQuote = "", gpuNodeReport = node.report, gpuQuoteVerification = node.quoteVerification, gpuIntelQuote = node.intelQuote,
            modelCandidates = ModelCandidates.enclaves(c.body, c.nonce, c.key))
        assertNull(record.readInstanceID)
        assertTrue(record.readInstanceUnlisted && record.modelQuoteAbsent)
        assertNull(record.e2eeKeyBoundToModelTEE)
        val s = SendGateRuleTest().also { it.offline() }.baselineSession(record)
        assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertTrue(s.degradeIsHardFailure)
    }
}
