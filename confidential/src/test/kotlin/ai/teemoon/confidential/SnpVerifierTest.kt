// protects: an AMD SEV-SNP enclave is believed only when AMD's pinned root vouches for the chip that signed its report, the
// report binds the signing key and this session's nonce, and its launch recomputes to the OS image and compose it names
// (the maintainer's report 2026-12-17: DeepSeek-V4.1-Flash-1214 is served from SEV-SNP guests).
//
// Fixtures: the gateway's keyless answers of 2026-12-17 (QuotelessEnclaveTest's captures), AMD KDS's Turin chain, CRL and
// the four chips' VCEKs fetched the same day, and near.ai inference-sdk v0.5.0's own vector (rs/src/dstack/fixtures:
// turin.scale, turin-vcek.pem; its turin.crl is byte for byte the CRL fetched here). All public; no key, no account.
// iOS port pending (1.2.2).
package ai.teemoon.confidential

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest
import ai.teemoon.nearai.verifier.SnpCollateral as SdkSnpCollateral

internal object AmdFixtures {
    /** 2026-12-17T09:08:00Z, when the lists were captured: inside every certificate's and the CRL's validity. */
    const val CAPTURED_AT = 1_797_498_480L
    fun bytes(name: String): ByteArray = AmdFixtures::class.java.getResource("/fixtures/amd-snp/$name")!!.readBytes()
    val crl: ByteArray get() = bytes("kds_turin_crl_20261217.der")
    val chain: ByteArray get() = bytes("kds_turin_cert_chain_20261217.pem")
    fun vcek(chipHex: String): ByteArray = bytes("kds_turin_vcek_$chipHex.der")
    /** What AMD's key server gives for [evidence], as near.ai's verifier takes it: the CRL, that chip's VCEK and the chain. */
    fun collateral(evidence: SnpEvidence) = SdkSnpCollateral(crl, vcek(evidence.report.chipId.toHex()), chain)

    fun evidence(entry: JsonObject): SnpEvidence = SnpEvidence.decode(entry.getValue("dstack_attestation").jsonPrimitive.content)
    fun compose(entry: JsonObject): String = entry.getValue("info").jsonObject.getValue("tcb_info").jsonObject.getValue("app_compose").jsonPrimitive.content

    /** near.ai's verify_snp_report on [evidence] with the day's collateral, asked of the module itself: a proof, or the refusal's words. */
    fun verify(evidence: SnpEvidence, now: Long, collateral: SdkSnpCollateral? = null): SnpAuth = try {
        val claims = NearSdkVerifiers.snpTdx().verifySnpReport(NearSdkSnp.report(evidence), collateral ?: collateral(evidence), now, NearSdk.APP_TCB)
        SnpAuth.Verified(NearSdkSnp.proof(evidence, claims))
    } catch (e: Exception) { SnpAuth.Failed(e.message ?: "refused") }

    /** AMD's answer from the day's fixtures, through near.ai's verifier: the real chain, CRL and signature checks. */
    val check = SnpHardwareCheck { evidence, now -> verify(evidence, now) }

    /** The certificates of a PEM file, as DER, in order. */
    fun pemDer(pem: ByteArray): List<ByteArray> = String(pem).split("-----END CERTIFICATE-----").filter { it.contains("-----BEGIN CERTIFICATE-----") }
        .map { java.util.Base64.getMimeDecoder().decode(it.substringAfter("-----BEGIN CERTIFICATE-----")) }
}

/** sha256 of ARK-Turin's and SEV-Turin's DER, as AMD KDS serves them in `/vcek/v1/Turin/cert_chain` and near.ai's SDK pins them. */
private const val ARK_TURIN_SHA256 = "1f084161a44bb6d93778a904877d4819cafa5d05ef4193b2ded9dd9c73dd3f6a"
private const val ASK_TURIN_SHA256 = "5b77ef5fe7a7a004fd9032668fba9d0fda22f88c4442069a479636a6ae3b3185"

class SnpVerifierTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private val captures = listOf(LiveDsv41.snpAbliterated, LiveDsv41.snpBase)
    private fun refused(what: String, block: () -> Unit): String {
        try { block() } catch (e: SnpException) { return e.message!! }
        fail("accepted: $what"); return ""
    }
    /** near.ai's verifier's refusal of [evidence] (its own words, upstream's), or a failed test. */
    private fun sdkRefused(what: String, evidence: SnpEvidence, collateral: SdkSnpCollateral, now: Long): String =
        when (val a = AmdFixtures.verify(evidence, now, collateral)) { is SnpAuth.Failed -> a.reason; else -> { fail("accepted: $what"); "" } }
    private fun ByteArray.flip(at: Int, mask: Int = 1) = copyOf().also { it[at] = (it[at].toInt() xor mask).toByte() }
    private fun SnpEvidence.with(report: ByteArray = reportBytes, chain: List<ByteArray> = certChain, mrConfig: String = this.mrConfig, vmConfig: String = this.vmConfig) =
        SnpEvidence(report, chain, mrConfig, stackReportData, vmConfig)
    /** The same change, served: the envelope rebuilt around it, so near.ai's verifier is handed the changed bytes. */
    private fun SnpEvidence.served(report: ByteArray = reportBytes, chain: List<ByteArray> = certChain) = SnpEvidence.decode(SnpSynth.encode(with(report = report, chain = chain)))

    /**
     * ARK-Turin is AMD's root, and the trust anchor. Until the app pinned it by its bytes; it is now pinned inside near.ai's module,
     * whose own hash the loader pins: the module carries exactly the root (and the ASK) AMD serves.
     */
    @Test fun thePinnedRootAndAskAreTheOnesAmdServesAndNearAisModuleCarriesThem() {
        fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).toHex()
        val (ask, ark) = AmdFixtures.pemDer(AmdFixtures.chain)
        // near.ai inference-sdk v0.5.0 rs/src/snp/turin-ark.der and turin-ask.der
        assertEquals("KDS serves the ASK, then the ARK", listOf(ASK_TURIN_SHA256, ARK_TURIN_SHA256), listOf(sha(ask), sha(ark)))
        val module = ai.teemoon.nearai.verifier.VerifierModule.SNP_TDX_VERIFIER
        val shipped = NearSdkVerifiers::class.java.getResourceAsStream("/ai/teemoon/nearai/verifier/${module.fileName}")!!.readBytes()
        assertEquals("the module the app ships is the pinned one", module.pinnedSha256, sha(shipped))
        assertEquals("8530ddabda45fe16136783576d2510f93042fba938acda8abfbb640ad6842bc3", module.pinnedSha256)
        assertTrue("near.ai's module embeds ARK-Turin", indexOf(shipped, ark) >= 0)
        assertTrue("near.ai's module embeds SEV-Turin", indexOf(shipped, ask) >= 0)
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) { for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer; return i }
        return -1
    }

    /** Every captured 1214 enclave: AMD vouches for the report, the report binds key and nonce, and the launch is the one it names. */
    @Test fun everyCaptured1214EnclaveVerifiesEndToEnd() {
        for (c in captures) {
            val instances = HashSet<String>()
            for (entry in c.list) {
                val evidence = AmdFixtures.evidence(entry)
                val auth = AmdFixtures.verify(evidence, AmdFixtures.CAPTURED_AT)
                assertTrue("near.ai's verifier vouches for the report: $auth", auth is SnpAuth.Verified)
                assertEquals("report_data is the signing key, then the nonce", c.key.toHex() + c.nonce, evidence.report.reportData.toHex())
                val launch = SnpLaunch.verify(evidence, AmdFixtures.compose(entry))
                val info = entry.getValue("info").jsonObject
                assertEquals(info.getValue("compose_hash").jsonPrimitive.content, launch.composeHash)
                assertEquals(info.getValue("os_image_hash").jsonPrimitive.content, launch.osImageHash)
                // the OS image the launch recomputes to is a published dstack release (its digest.txt, matched 2026-12-17)
                assertEquals("os-v0.6.8", GuestOSProvenance.source(launch.osImageHash)?.tag)
                assertEquals(info.getValue("app_id").jsonPrimitive.content, launch.appId)
                assertEquals(info.getValue("instance_id").jsonPrimitive.content, launch.instanceId)
                instances += launch.instanceId!!
                assertEquals("88eb78db63abd0a11b69563da09dd4e9088a73a4c80a6661aae04061c9e7d57f88723640bc6246583c80859f1ff5778e", evidence.report.measurement.toHex())
                // near.ai's verify_deployment measures the same launch teemoon recomputes
                val deployed = (auth as SnpAuth.Verified).proof.deployment(evidence.attestationHex, AmdFixtures.compose(entry))
                assertEquals(launch.composeHash, deployed.composeHash)
                assertEquals(evidence.report.measurement.toHex(), deployed.launchMeasurement)
            }
            assertEquals("four guests, four instances", 4, instances.size)
        }
    }

    /** near.ai's SDK vector, as its own test runs it: verifies at its NOW, not after the CRL lapses, not with a changed CRL or signature. */
    @Test fun nearAisSdkVectorVerifiesAndItsNegativesFail() {
        val now = 1_797_292_800L   // 2026-12-15, the SDK test's NOW
        val evidence = SnpEvidence.decode(AmdFixtures.bytes("sdk_turin.scale").toHex())
        val vcek = AmdFixtures.bytes("sdk_turin_vcek.pem")
        val ask = AmdFixtures.pemDer(AmdFixtures.chain)[0]
        val detached = SdkSnpCollateral(AmdFixtures.crl, vcek, ask)
        assertTrue(AmdFixtures.verify(evidence, now, detached) is SnpAuth.Verified)
        assertEquals(evidence.stackReportData.toHex(), evidence.report.reportData.toHex())
        // the same with the certificates attached to the evidence (ASK, then VCEK)
        val vcekDer = AmdFixtures.pemDer(vcek)[0]
        assertTrue(AmdFixtures.verify(evidence.served(chain = listOf(ask, vcekDer)), now, SdkSnpCollateral(AmdFixtures.crl)) is SnpAuth.Verified)
        assertEquals("AMD CRL outside validity period", sdkRefused("an expired CRL", evidence, detached, now + 90 * 86_400))
        val badCrl = AmdFixtures.crl.let { it.flip(it.size - 1) }
        assertTrue(sdkRefused("a changed CRL", evidence, SdkSnpCollateral(badCrl, vcek, ask), now).startsWith("invalid AMD signature"))
        assertTrue(sdkRefused("a changed signature", evidence.served(report = evidence.reportBytes.flip(0x2a0)), detached, now).startsWith("invalid SNP report signature"))
        assertEquals("/vcek/v1/Turin/${evidence.report.chipId.toHex()}?fmcSPL=1&blSPL=3&teeSPL=3&snpSPL=8&ucodeSPL=118", evidence.report.vcekPath)
    }

    @Test fun aReportAmdDidNotSignIsRefused() {
        val entry = LiveDsv41.snpAbliterated.list[0]
        val evidence = AmdFixtures.evidence(entry)
        val good = AmdFixtures.collateral(evidence)
        val at = AmdFixtures.CAPTURED_AT
        // any signed byte: the key, the nonce, the measurement, HOST_DATA
        for (offset in listOf(0x50, 0x70, 0x90, 0xc0))
            assertTrue(sdkRefused("a changed byte at $offset", evidence.served(report = evidence.reportBytes.flip(offset)), good, at).startsWith("invalid SNP report signature"))
        // another chip's VCEK, however genuine
        assertEquals("VCEK chip ID mismatch", sdkRefused("another chip's VCEK", evidence, SdkSnpCollateral(AmdFixtures.crl, AmdFixtures.vcek("dd236ab4c0f4db4b"), AmdFixtures.chain), at))
        // a VCEK or an ASK the chain above it didn't sign
        val vcek = good.vcek!!
        assertTrue(sdkRefused("a changed VCEK", evidence, SdkSnpCollateral(AmdFixtures.crl, vcek.flip(vcek.size - 1), AmdFixtures.chain), at).startsWith("invalid AMD signature"))
        val ask = AmdFixtures.pemDer(AmdFixtures.chain)[0]
        assertTrue(sdkRefused("a changed ASK", evidence, SdkSnpCollateral(AmdFixtures.crl, vcek, ask.flip(ask.size - 1)), at).startsWith("invalid AMD signature"))
        // half a pair is refused (the module's words since 2026-12-21: the empty certificate does not parse), and so is none
        sdkRefused("no VCEK", evidence, SdkSnpCollateral(AmdFixtures.crl, null, AmdFixtures.chain), at)
        sdkRefused("no chain", evidence, SdkSnpCollateral(AmdFixtures.crl, vcek, null), at)
        assertEquals("missing AMD signing chain", sdkRefused("no certificates", evidence, SdkSnpCollateral(AmdFixtures.crl), at))
        // one attached certificate is a GHCB certificate table: not read
        sdkRefused("a certificate table", evidence.served(chain = listOf(vcek)), good, at)
        // certificates are checked at the time given: the VCEK was issued 2026-12-16
        assertEquals("SEV-VCEK outside validity period", sdkRefused("before the VCEK existed", evidence, good, 1_797_292_800L))
    }

    /**
     * Round 2 (L3), through near.ai's module itself, past teemoon's own report policy (which refuses a VLEK report first): a VCEK
     * certified for another TCB than the report states, and a report signed by a VLEK (a cloud provider's key), are refused.
     */
    @Test fun nearAisModuleRefusesAVcekForAnotherTcbAndAVlekReport() {
        val entry = LiveDsv41.snpAbliterated.list[0]
        val evidence = AmdFixtures.evidence(entry)
        val at = AmdFixtures.CAPTURED_AT
        // the report's REPORTED_TCB microcode level one above what the chip's VCEK certifies (still above teemoon's floor): the VCEK is genuine,
        // for this chip, at another TCB
        val otherTcb = evidence.served(report = evidence.reportBytes.copyOf().also { it[0x180 + 7] = (it[0x180 + 7] + 1).toByte() })
        SnpReport.parse(otherTcb.reportBytes)   // teemoon's own policy passes it: the module is what refuses it
        assertEquals("VCEK TCB mismatch", sdkRefused("a VCEK for another TCB", otherTcb, AmdFixtures.collateral(evidence), at))
        // SIGNING_KEY 1 (VLEK) in the key-info field: refused by the module (teemoon's own parse refuses it too, before; theReportsOwnPolicyIsEnforced)
        val vlek = evidence.served(report = evidence.reportBytes.copyOf().also { it[0x48] = (it[0x48].toInt() or 0x04).toByte() })
        val refused = runCatching { NearSdkVerifiers.snpTdx().verifySnpReport(NearSdkSnp.report(vlek), AmdFixtures.collateral(evidence), at, NearSdk.APP_TCB) }
        assertTrue("near.ai's module refuses a VLEK report: $refused", refused.exceptionOrNull() is ai.teemoon.nearai.verifier.VerifierException)
        assertTrue(AmdFixtures.verify(vlek, at, AmdFixtures.collateral(evidence)) is SnpAuth.Failed)
    }

    /**
     * Round 2 (L5): the bytes teemoon parsed must be the report inside the attestation the module read, by hash, not only the three fields
     * the claims carry. A report differing in a byte outside report_data, HOST_DATA and MEASUREMENT (here its signature) fails too.
     */
    @Test fun theParsedReportIsTheExactReportTheModuleRead() {
        val evidence = AmdFixtures.evidence(LiveDsv41.snpAbliterated.list[0])
        val otherBytes = SnpEvidence(evidence.reportBytes.flip(0x2a0), evidence.certChain, evidence.mrConfig, evidence.stackReportData, evidence.vmConfig, evidence.attestationHex)
        assertEquals(evidence.report.reportData.toHex(), otherBytes.report.reportData.toHex())
        assertEquals(NearSdkSnp.CLAIMS_DIFFER, sdkRefused("the same three fields, other report bytes", otherBytes, AmdFixtures.collateral(evidence), AmdFixtures.CAPTURED_AT))
    }

    /**
     * The hand-off from near.ai's verifier to teemoon's checks: its claims must be the fields teemoon parsed from the same
     * attestation. Evidence whose fields were read from one report but whose attestation is another's fails, whichever report is genuine.
     */
    @Test fun claimsForAnotherReportThanTheOneTeemoonReadFail() {
        val (a, b) = LiveDsv41.snpAbliterated.list.take(2).map(AmdFixtures::evidence)
        val crossed = SnpEvidence(a.reportBytes, a.certChain, a.mrConfig, a.stackReportData, a.vmConfig, b.attestationHex)
        assertEquals(NearSdkSnp.CLAIMS_DIFFER, sdkRefused("b's claims for a's fields", crossed, AmdFixtures.collateral(b), AmdFixtures.CAPTURED_AT))
        // and evidence built field by field, with no attestation, is never verified
        assertTrue(AmdFixtures.verify(a.with(), AmdFixtures.CAPTURED_AT, AmdFixtures.collateral(a)) is SnpAuth.Failed)
    }

    @Test fun theReportsOwnPolicyIsEnforced() {
        val r = AmdFixtures.evidence(LiveDsv41.snpAbliterated.list[0]).reportBytes
        fun parse(b: ByteArray) = SnpReport.parse(b)
        parse(r)
        assertEquals("invalid SNP guest policy", refused("a debuggable guest") { parse(r.flip(0x0a, 0x08)) })       // policy bit 19
        assertEquals("invalid SNP guest policy", refused("a migration agent") { parse(r.flip(0x0a, 0x04)) })        // policy bit 18
        assertEquals("invalid SNP guest policy", refused("the required bit clear") { parse(r.flip(0x0a, 0x02)) })   // policy bit 17
        assertEquals("expected VMPL 0", refused("a report from VMPL 1") { parse(r.flip(0x30)) })
        assertTrue(refused("v3 (Milan-era)") { parse(r.copyOf().also { it[0] = 3 }) }.startsWith("expected SNP report v5"))
        assertEquals("unsupported SNP CPU stepping", refused("another CPU") { parse(r.copyOf().also { it[0x18a] = 2 }) })
        assertEquals("expected an unmasked SNP VCEK report", refused("a VLEK-signed report") { parse(r.copyOf().also { it[0x48] = 4 }) })
        assertEquals("nonzero reserved SNP bytes", refused("a reserved byte set") { parse(r.flip(0x210)) })
        // each signed TCB meets every component's floor
        for (offset in listOf(0x38, 0x180, 0x1e0, 0x1f0)) for (component in listOf(0, 1, 2, 3, 7))
            assertEquals("SNP firmware below minimum TCB", refused("TCB at $offset component $component below the floor") { parse(r.copyOf().also { it[offset + component] = (it[offset + component] - 1).toByte() }) })
        assertTrue(refused("a short report") { parse(r.copyOf(1000)) }.startsWith("invalid SNP report length"))
    }

    @Test fun theLaunchMustBeTheOneTheReportCommitsTo() {
        val entry = LiveDsv41.snpAbliterated.list[0]
        val evidence = AmdFixtures.evidence(entry)
        val compose = AmdFixtures.compose(entry)
        SnpLaunch.verify(evidence, compose)
        assertEquals("compose does not match SNP HOST_DATA", refused("another compose") { SnpLaunch.verify(evidence, "$compose ") })
        assertEquals("SNP HOST_DATA mismatch", refused("another instance's document") { SnpLaunch.verify(evidence.with(mrConfig = evidence.mrConfig.replace("1ca6cfae", "1ca6cfaf")), compose) })
        assertEquals("dstack's report_data is not the SNP report's", refused("another report_data") { SnpLaunch.verify(evidence.with(report = evidence.reportBytes.flip(0x50)), compose) })
        // the launch inputs are the host's word until they recompute to the signed MEASUREMENT
        assertEquals("amd sev-snp measurement mismatch", refused("another vCPU count") { SnpLaunch.verify(evidence.with(vmConfig = evidence.vmConfig.replace("\\\"vcpus\\\":192", "\\\"vcpus\\\":191")), compose) })
        assertEquals("os_image_hash is not sha256(sha256sum.txt)", refused("another OS image hash") {
            SnpLaunch.verify(evidence.with(vmConfig = evidence.vmConfig.replace("\"os_image_hash\":\"c85866a6", "\"os_image_hash\":\"c85866a7")), compose) })
        assertTrue(refused("DebugSwap declared") { SnpLaunch.verify(evidence.with(vmConfig = evidence.vmConfig.replace("\\\"guest_features\\\":1", "\\\"guest_features\\\":33")), compose) }.startsWith("unsupported SEV_FEATURES"))
        assertEquals("amd sev-snp measurement mismatch", refused("another measured report") { SnpLaunch.verify(evidence.with(report = evidence.reportBytes.flip(0x90)).let { SnpEvidence(it.reportBytes, it.certChain, it.mrConfig, it.report.reportData, it.vmConfig) }, compose) })
    }

    @Test fun onlyTheSnpScaleEnvelopeIsRead() {
        val hex = LiveDsv41.snpAbliterated.list[0].getValue("dstack_attestation").jsonPrimitive.content
        SnpEvidence.decode(hex)
        assertEquals("trailing bytes after the dstack attestation", refused("trailing bytes") { SnpEvidence.decode(hex + "00") })
        assertTrue(refused("the TDX platform tag") { SnpEvidence.decode("0000" + hex.drop(4)) }.startsWith("dstack attestation is not sev-snp"))
        assertEquals("unsupported dstack attestation encoding", refused("a MessagePack envelope") { SnpEvidence.decode("83" + hex.drop(2)) })
        assertEquals("truncated dstack attestation", refused("a cut envelope") { SnpEvidence.decode(hex.dropLast(2)) })
    }
}
