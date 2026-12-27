// Who a reply's signature may be from (docs/SDK_ADOPTION.md, step 9 and D19): the identities of the reports near.ai's shared SDK verified, and
// nobody else. iOS port pending (1.2.2).
package ai.teemoon.confidential

import ai.teemoon.nearai.AttestationClient
import ai.teemoon.nearai.AttestationReport
import ai.teemoon.nearai.ClientBinding
import ai.teemoon.nearai.ComposeManagerEvidence
import ai.teemoon.nearai.DeploymentProvenance
import ai.teemoon.nearai.GpuEvidence
import ai.teemoon.nearai.HttpHeaders
import ai.teemoon.nearai.MeasuredDeployment
import ai.teemoon.nearai.SdkEnvironment
import ai.teemoon.nearai.SigningAlgorithm
import ai.teemoon.nearai.SigningIdentity
import ai.teemoon.nearai.VerifiedAttestation
import ai.teemoon.nearai.crypto.Entropy
import ai.teemoon.nearai.verifier.RuntimeMeasurements
import ai.teemoon.nearai.verifier.TcbStatus
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A report the SDK "verified" for [signer], for tests: the app has no such call ([VerifiedAttestation] has no public constructor). */
internal fun verifiedReport(signer: SigningIdentity, report: AttestationReport = AttestationReport(), gateway: Boolean = false,
                            /** The report's own public key, as a listed model report carries it: what a request can be sealed to. */
                            signingPublicKey: String? = null,
                            /** What its boot log named. */
                            measured: RuntimeMeasurements = RuntimeMeasurements()): VerifiedAttestation =
    VerifiedAttestation.verified(null, report, signer, TcbStatus.UP_TO_DATE, emptyList(), MeasuredDeployment.of(null, ComposeManagerEvidence.NOT_PROVIDED, "", measured),
        DeploymentProvenance.NOT_CHECKED, if (gateway) null else GpuEvidence.NOT_PROVIDED, signingPublicKey, null, report.modelName, report.instanceId, gateway)

/**
 * The signers of a record built by hand, whose quotes carry the bindings as bytes ([SignatureVerdictTest.record]): an identity its quote binds is
 * one the SDK would have verified, and any other gives no verified report.
 */
internal fun signersOf(att: AttestationRecord): ReceiptSigners {
    fun ecdsa(address: String?) = address?.let { SigningIdentity(SigningAlgorithm.ECDSA, it) }
    val node = att.gpuSigningAddress?.takeIf { a -> att.gpuQuoteVerification!!.let { it.isVerified && it.measurements.reportData.copyOf(20).contentEquals(a.removePrefix("0x").hexToBytesOrNull()) } }
    return ReceiptSigners(
        att.modelEd25519PubKey?.takeIf { att.e2eeKeyBoundToModelTEE == true }?.let { verifiedReport(SigningIdentity(SigningAlgorithm.ED25519, it.toHex())) },
        ecdsa(att.signingAddress.takeIf { att.signingKeyBoundToHardware == true })?.let { verifiedReport(it, gateway = true) },
        EcdsaSigners(listOfNotNull(ecdsa(node)?.let { verifiedReport(it) }), emptyList()))
}

class ReceiptSignersTest {
    init { TestEngine.install() }

    /** The record of a real fetch gives the model's key and the gateway's address as signers; a report that was refused gives none. */
    @Test fun onlyAVerifiedReportIsASigner() = runBlocking {
        val r = NearKit.fetch(NearKit.Near()); val signers = ReceiptSigners.of(r)
        assertEquals(SigningAlgorithm.ED25519, signers.model!!.signer.signingAlgorithm)
        assertEquals(NearKit.list.key.toHex(), signers.model.signer.signingAddress.removePrefix("0x").lowercase())
        assertEquals(r.signingAddress!!.lowercase(), signers.gateway!!.signer.signingAddress.lowercase())
        val refused = NearKit.fetch(NearKit.Near(), NearKit.reports { throw NearKit.intelUnreachable() })
        assertNull(ReceiptSigners.of(refused).model); assertNull(ReceiptSigners.of(refused).gateway)
    }

    private val capture = SignatureVerdictTest.model()
    private val address = capture.sig.getValue("signing_address")

    /** near.ai's list by the enclaves' ECDSA keys: the recorded one, each entry naming [address]; the hardware's verdict stands in. */
    private class EcdsaFleet(address: String, listed: (Int) -> Pair<Int, ByteArray>?) {
        var asked = 0
        val near = NearKit.Near { ask, _ -> if ("signing_algo=ecdsa" in ask.url && "model=" in ask.url) listed(asked++) ?: (200 to NearKit.listBody { l -> l.replaceAll { e ->
            JsonObject(e + ("signing_address" to JsonPrimitive(address)) + ("signing_algo" to JsonPrimitive("ecdsa"))) } }) else NearKit.answers(ask) }
        val env = { SdkEnvironment(near.transport(VerifyLeg.EnclaveList, null)) }
        val reports = NearReports(env, client = { leg, key, base, e -> AttestationClient.withEntropy(key, base, HttpHeaders(), e,
            Entropy { (if (leg == NearSdk.Leg.GATEWAY) NearKit.gateway.nonce else NearKit.list.nonce).hexToBytes() }) }, verifier = { e ->
            val real = NearKit.Verifier(e, NearKit::intel)
            object : ReportVerifier by real {
                override suspend fun model(report: AttestationReport, binding: ClientBinding): VerifiedReport {
                    if (report.signer!!.signingAlgorithm == SigningAlgorithm.ED25519) return real.model(report, binding)
                    return VerifiedReport(verifiedReport(report.signer, report), NearKit.signed(report))
                }
            } })
    }
    private fun context(fleet: EcdsaFleet) = runBlocking { TeeContext(NearKit.GATEWAY, NearKit.MODEL, "sk", NearKit.fetch(fleet.near, fleet.reports), null, null) }

    private suspend fun signedBy(fleet: EcdsaFleet, context: TeeContext): ResponseVerification {
        val known = ReceiptSigners.of(context.attestation)
        return SignatureVerdictTest.evaluated(capture.sig, context.attestation, capture.exchange, ReceiptSigners(known.model, known.gateway, fleet.reports.ecdsaSigners(context)))
    }

    // protects: a reply signed with an enclave's ECDSA key is verified against that enclave's own report, asked for once a record (D19)
    @Test fun theEnclavesEcdsaKeysAreAskedForOnceAndOnlyFromTheVerifiedGateway() = runBlocking {
        val fleet = EcdsaFleet(address) { null }; val context = context(fleet); fleet.near.asks.clear()
        repeat(2) {
            assertEquals(ResponseVerification.Verified(address.lowercase()), signedBy(fleet, context))
        }
        assertEquals("one list for the record", 1, fleet.near.asks.size); assertTrue(fleet.near.asks.single().keyed)
        // another certificate than the record's gateway attested: no byte, and so no key
        val other = EcdsaFleet(address) { null }; val moved = context(other); other.near.asks.clear(); other.near.peer = { "ab".repeat(32) }
        assertTrue(other.reports.ecdsaSigners(moved).checked.isEmpty()); assertEquals(0, other.near.asks.size); assertTrue(other.near.refused.isNotEmpty())
    }

    // protects: "GpuCheck.CALLER: nothing in the SDK waits for NVIDIA" (its security review, 2026-12-23). The ECDSA list is a new one, and its GPU
    // evidence is never sent to NVIDIA: an enclave counts as a signer only when the record's own list named it, whose evidence NVIDIA is asked about.
    @Test fun anEnclaveWhoseGpuNobodyAskedAboutIsNoVerifiedSigner() = runBlocking {
        val fleet = EcdsaFleet(address) { null }; val whole = context(fleet)
        val listed = whole.attestation.modelCandidates!!
        assertTrue("precondition: the record's own list names its machines", listed.enclaves.isNotEmpty() && listed.enclaves.all { it.instanceID.isNotEmpty() })
        // a machine near.ai lists by now and did not when the record was made
        val record = whole.attestation.copy(modelCandidates = listed.copy(enclaves = listed.enclaves.map { it.copy(instanceID = "00".repeat(20)) }))
        val context = TeeContext(NearKit.GATEWAY, NearKit.MODEL, "sk", record, null, null)
        val v = signedBy(fleet, context)
        assertEquals("neither verified nor a mismatch", ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.SignerUnattested(address.lowercase())), v)
    }

    /** Without that list the signature is unverified, "signer unattested", and never a mismatch: near.ai being out is no evidence against a reply. */
    @Test fun withoutThatListTheSignerIsUnattested() = runBlocking {
        val fleet = EcdsaFleet(address) { 404 to ByteArray(0) }; val context = context(fleet)
        assertTrue(fleet.reports.ecdsaSigners(context).checked.isEmpty())
        val v = SignatureVerdictTest.evaluated(capture.sig, context.attestation, capture.exchange, ReceiptSigners.of(context.attestation))
        assertEquals(ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.SignerUnattested(address.lowercase())), v)
        fleet.reports.ecdsaSigners(context); assertEquals("asked again for the next such reply", 2, fleet.asked)
    }
}
