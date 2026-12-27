// protects: the glue between near.ai's verifier calls. verify_deployment trusts the claims it is handed, so a genuine report's
// claims paired with another attestation is the failure to rule out: every hand-off (prepare → fetch → verify_snp_report → teemoon's
// reading → verify_deployment) is bound to the attestation it started from, and a mispairing fails closed.
//
// Fixtures: the four 1214 guests of 2026-12-17 (LiveDsv41.snpAbliterated) and AMD KDS's answers of the same day (AmdFixtures).
package ai.teemoon.confidential

import ai.teemoon.nearai.verifier.VerifierException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SnpGluePairingTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private val capture = LiveDsv41.snpAbliterated
    private val entries = capture.list
    private val a = AmdFixtures.evidence(entries[0])
    private val b = AmdFixtures.evidence(entries[1])
    private fun proof(e: SnpEvidence) = (AmdFixtures.verify(e, AmdFixtures.CAPTURED_AT) as SnpAuth.Verified).proof
    private fun checked(entry: JsonObject, auth: SnpAuth) = ModelCandidates.checkSnp(entry, capture.key, capture.nonce, auth).first

    @Test fun theTwoGuestsAreDifferentReports() {
        assertNotEquals(a.attestationHex, b.attestationHex)
        assertNotEquals(a.report.hostData.toHex(), b.report.hostData.toHex())
        assertEquals("each entry, with its own answer, is clean", ModelCandidates.Result.Clean, checked(entries[0], SnpAuth.Verified(proof(a))))
        assertEquals(ModelCandidates.Result.Clean, checked(entries[1], SnpAuth.Verified(proof(b))))
    }

    /** verify_snp_report → verify_deployment: a proof answers for its own attestation only. */
    @Test fun aProofAskedAboutAnotherAttestationRefuses() {
        val pa = proof(a)
        try { pa.deployment(b.attestationHex, AmdFixtures.compose(entries[1])); fail("a's claims were handed to b's deployment") } catch (e: SnpException) {
            assertEquals(NearSdkSnp.MISPAIRED, e.message)
        }
        // and its own attestation measures its own launch
        assertEquals(SnpLaunch.verify(a, AmdFixtures.compose(entries[0])).composeHash, pa.deployment(a.attestationHex, AmdFixtures.compose(entries[0])).composeHash)
    }

    /** Beneath the app's guard, near.ai's module refuses the pairing too: the claims' HOST_DATA and report_data are a's, not b's. */
    @Test fun nearAisModuleRefusesAMispairedDeploymentItself() {
        val sdk = NearSdkVerifiers.snpTdx()
        val claimsA = sdk.verifySnpReport(NearSdkSnp.report(a), AmdFixtures.collateral(a), AmdFixtures.CAPTURED_AT, NearSdk.APP_TCB)
        try { sdk.verifyDeployment(b.attestationHex, AmdFixtures.compose(entries[1]), claimsA); fail("the module accepted a's claims for b") } catch (e: VerifierException) {
            assertTrue(e.message, e.message!!.contains("mismatch"))
        }
    }

    /** checkSnp: an entry handed another entry's verified answer is not clean, whatever that answer says (QUOTE_INVALID, before any binding is read). */
    @Test fun anEntryWithAnotherEntrysAnswerFails() {
        assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.QUOTE_INVALID), checked(entries[1], SnpAuth.Verified(proof(a))))
        // a stand-in bound to the right attestation is accepted, one bound to the wrong one is not: the rule is the attestation, not the proof's kind
        assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.QUOTE_INVALID), checked(entries[1], SnpAuth.Verified(SnpProofStandIn(a.attestationHex))))
    }

    /** The list, as the fetch assembles it: answers keyed to the wrong entries leave no entry clean. */
    @Test fun aListWithSwappedAnswersHasNoCleanEntry() {
        val honest = entries.associate { e -> AmdFixtures.evidence(e).attestationHex to AmdFixtures.verify(AmdFixtures.evidence(e), AmdFixtures.CAPTURED_AT) }
        val keys = honest.keys.toList()
        val swapped = keys.mapIndexed { i, k -> k to honest.getValue(keys[(i + 1) % keys.size]) }.toMap()
        fun hexOf(e: JsonObject) = e.getValue("dstack_attestation").jsonPrimitive.content
        // the map is keyed by the attestation as served: the lowercase form SnpEvidence keeps is what the entries serve
        assertTrue(entries.all { hexOf(it) == hexOf(it).lowercase() })
        val clean = ModelCandidates.enclaves(capture.body, capture.nonce, capture.key, honest)!!.enclaves
        assertTrue(clean.all { it.result == ModelCandidates.Result.Clean })
        val crossed = ModelCandidates.enclaves(capture.body, capture.nonce, capture.key, swapped)!!.enclaves
        assertTrue("${crossed.map { it.result }}", crossed.all { it.result == ModelCandidates.Result.Mismatch(ModelCandidates.Why.QUOTE_INVALID) })
    }

    /** verify_deployment's answer must measure the launch teemoon recomputed: a refusal, or another compose or launch digest, fails the launch. */
    @Test fun aDeploymentThatRefusesOrDisagreesFailsTheLaunch() {
        val hex = a.attestationHex
        val launch = SnpLaunch.verify(a, AmdFixtures.compose(entries[0]))
        fun with(d: (String, String) -> SnpDeployment) = SnpAuth.Verified(object : SnpProof {
            override val attestationHex = hex
            override fun deployment(attestationHex: String, appCompose: String) = d(attestationHex, appCompose)
        })
        val boot = ModelCandidates.Result.Mismatch(ModelCandidates.Why.BOOT_LOG)
        assertEquals(boot, checked(entries[0], with { _, _ -> throw SnpException("refused") }))
        assertEquals(boot, checked(entries[0], with { _, _ -> SnpDeployment("00".repeat(32), a.report.measurement.toHex(), null) }))
        assertEquals(boot, checked(entries[0], with { _, _ -> SnpDeployment(launch.composeHash, "00".repeat(48), null) }))
        assertEquals(boot, checked(entries[0], with { _, _ -> SnpDeployment(launch.composeHash, a.report.measurement.toHex(), "00".repeat(32)) }))
        assertEquals(ModelCandidates.Result.Clean, checked(entries[0], with { _, _ -> SnpDeployment(launch.composeHash, a.report.measurement.toHex(), launch.osImageHash) }))
    }

    /** prepare → fetch: evidence read from one report but carrying another's attestation is refused before AMD is asked. */
    @Test fun collateralForAnotherReportIsNeverFetched() = runTest {
        val sdk = TestSdk(KdsFixtures(), AmdFixtures.CAPTURED_AT)
        assertTrue(sdk.amd.check(a, AmdFixtures.CAPTURED_AT) is SnpAuth.Verified)
        sdk.answers.asked.clear()
        val crossed = SnpEvidence(a.reportBytes, a.certChain, a.mrConfig, a.stackReportData, a.vmConfig, b.attestationHex)
        val outcome = sdk.amd.check(crossed, AmdFixtures.CAPTURED_AT)
        assertTrue("$outcome", outcome is SnpAuth.Failed)
        assertEquals(NearSdkSnp.CLAIMS_DIFFER, (outcome as SnpAuth.Failed).reason)
        assertEquals("nothing is fetched", emptyList<String>(), sdk.answers.asked)
        // evidence with no attestation (built field by field) is refused by near.ai's prepare, before any request
        assertTrue(sdk.amd.check(SnpEvidence(a.reportBytes, a.certChain, a.mrConfig, a.stackReportData, a.vmConfig), AmdFixtures.CAPTURED_AT) is SnpAuth.Failed)
        assertEquals(emptyList<String>(), sdk.answers.asked)
    }

    /** prepare → fetch, certificates attached (ASK then VCEK, near.ai's SDK vector): prepare names no VCEK or chain, and only the CRL is asked for. */
    @Test fun anAttachedChainAsksOnlyForTheCrl() = runTest {
        val sdk = SnpEvidence.decode(AmdFixtures.bytes("sdk_turin.scale").toHex())
        val attached = SnpEvidence.decode(SnpSynth.encode(SnpEvidence(sdk.reportBytes, listOf(AmdFixtures.pemDer(AmdFixtures.chain)[0],
            AmdFixtures.pemDer(AmdFixtures.bytes("sdk_turin_vcek.pem"))[0]), sdk.mrConfig, sdk.stackReportData, sdk.vmConfig)))
        val prepared = NearSdkVerifiers.snpTdx().snpCollateralPaths(NearSdkSnp.report(attached))
        assertEquals(listOf(NearSdkAmd.CRL_PATH, null, null), listOf(prepared.crlPath, prepared.vcekPath, prepared.chainPath))
        val asks = TestSdk({ AmdFixtures.crl to emptyMap() }, 1_797_292_800L)
        assertTrue(asks.amd.check(attached, 1_797_292_800L) is SnpAuth.Verified)
        assertEquals(listOf(NearSdkAmd.CRL_PATH), asks.answers.paths)
    }

    /** Round 2 (L4): attached certificates are read only as ASK then VCEK. One entry, or three, is evidence, refused before any request. */
    @Test fun aCertificateTableThatIsNotAPairIsEvidence() = runTest {
        val none = TestSdk({ url -> throw AssertionError("nothing is fetched for $url") }, AmdFixtures.CAPTURED_AT)
        val amd = none.amd
        val vcek = AmdFixtures.vcek(a.report.chipId.toHex())
        val ask = AmdFixtures.pemDer(AmdFixtures.chain)[0]
        for (table in listOf(listOf(vcek), listOf(ask, vcek, vcek))) {
            val served = SnpEvidence.decode(SnpSynth.encode(SnpEvidence(a.reportBytes, table, a.mrConfig, a.stackReportData, a.vmConfig)))
            assertEquals(SnpAuth.Failed(NearSdkAmd.UNSUPPORTED_CHAIN), amd.check(served, AmdFixtures.CAPTURED_AT))
        }
        assertEquals(emptyList<String>(), none.answers.asked)
        val oneEntry = SnpEvidence.decode(SnpSynth.encode(SnpEvidence(a.reportBytes, listOf(vcek), a.mrConfig, a.stackReportData, a.vmConfig)))
        assertEquals(ModelCandidates.Why.QUOTE_INVALID, ModelCandidates.snpLeg(kotlinx.serialization.json.JsonObject(entries[0] + ("dstack_attestation" to
            kotlinx.serialization.json.JsonPrimitive(oneEntry.attestationHex))), capture.key, capture.nonce, amd.check(oneEntry, AmdFixtures.CAPTURED_AT))!!.why)
    }

    /** The list's answer for an entry the fetch never asked about is never clean (unchanged: the map is the binding). */
    @Test fun anEntryWithNoAnswerIsNotClean() {
        val body = JsonObject(mapOf("model_attestations" to kotlinx.serialization.json.JsonArray(entries.take(1)))).toString().toByteArray()
        val listed = ModelCandidates.enclaves(body, capture.nonce, capture.key, emptyMap())!!.enclaves
        assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.HARDWARE_UNREACHABLE), listed.single().result)
    }
}
