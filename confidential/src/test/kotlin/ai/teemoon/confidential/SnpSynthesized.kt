// Test support for the SEV-SNP key-service rule (1.2.2). near.ai's 1214 guests name no key service today (which passes: rule A), so no
// capture can show a fleet that names one, or one that names it on some guests only. This rebuilds a captured entry as near.ai would serve it with `key_provider_id` set: the MrConfigV3 document gains
// the field, HOST_DATA is recomputed over it, and (for a leg a test server answers) report_data takes the request's nonce.
//
// Only AMD's chip can sign those bytes, so the stand-in for AMD's key server here does the one honest thing left: it puts the
// captured bytes back and runs the REAL check (near.ai's verify_snp_report: AMD's pinned root, the day's chain, CRL and chip
// certificate, the report's signature) on the attestation the altered one was made from. Every other check runs on the altered entry
// itself, unassisted, except near.ai's verify_deployment, which only claims the SDK made can be handed: an altered report's proof is
// SnpProofStandIn, bound to the altered attestation and measuring it with teemoon's own reading. A report this file did not
// make is checked as it is, with the real proof.
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

internal object SnpSynth {
    /** A key service's CA public key, as dstack writes it (hex). Any id: the rule is that every entry names the same one. */
    val KEY_SERVICE = "04" + "5a".repeat(64)
    val OTHER_KEY_SERVICE = "04" + "c3".repeat(64)

    private val originals = ConcurrentHashMap<String, String>()
    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    private fun compact(n: Int): ByteArray = when {
        n < 1 shl 6 -> byteArrayOf((n shl 2).toByte())
        n < 1 shl 14 -> ((n shl 2) or 1).let { byteArrayOf(it.toByte(), (it shr 8).toByte()) }
        else -> ((n.toLong() shl 2) or 2).let { v -> ByteArray(4) { (v shr (8 * it)).toByte() } }
    }
    private fun bytes(b: ByteArray) = compact(b.size) + b

    /** dstack's SCALE envelope for [e], with no runtime events (nothing on SNP reads them). */
    fun encode(e: SnpEvidence): String =
        (byteArrayOf(0, 3) + bytes(e.reportBytes) + compact(e.certChain.size) + e.certChain.fold(ByteArray(0)) { acc, c -> acc + bytes(c) } +
            bytes(e.mrConfig.toByteArray()) + compact(0) + e.stackReportData + bytes(e.vmConfig.toByteArray())).toHex()

    /**
     * [entry] as near.ai would serve it with [keyProviderId] in the signed launch document (null leaves the document as captured),
     * and, when given, report_data rebuilt as [bound] then [nonce].
     */
    fun alter(entry: JsonObject, keyProviderId: String?, bound: ByteArray? = null, nonce: ByteArray? = null): JsonObject {
        val e = SnpEvidence.decode(entry.getValue("dstack_attestation").jsonPrimitive.content)
        val mr = if (keyProviderId == null) e.mrConfig else e.mrConfig.replace("\"key_provider\":\"kms\",", "\"key_provider\":\"kms\",\"key_provider_id\":\"$keyProviderId\",")
            .also { check(it != e.mrConfig) { "the captured launch document changed shape" } }
        val report = e.reportBytes.copyOf()
        SnpLaunch.hostDataFor(mr).copyInto(report, 0xc0)
        bound?.also { check(it.size == 32) }?.copyInto(report, 0x50)
        nonce?.also { check(it.size == 32) }?.copyInto(report, 0x70)
        val vm = Json.parseToJsonElement(e.vmConfig).jsonObject
        val altered = SnpEvidence(report, e.certChain, mr, report.copyOfRange(0x50, 0x90), JsonObject(vm + ("mr_config" to JsonPrimitive(mr))).toString())
        if (!report.contentEquals(e.reportBytes)) originals[sha256(report).toHex()] = e.attestationHex
        return JsonObject(entry + ("dstack_attestation" to JsonPrimitive(encode(altered))))
    }

    /** How many reports the stand-in was asked about. */
    @Volatile var asked = 0

    /** AMD's answer: the real check, on the captured report an altered one was made from, else on the report as given. */
    val amd = SnpHardwareCheck { evidence, now ->
        asked++
        when (val original = originals[sha256(evidence.reportBytes).toHex()]) {
            null -> AmdFixtures.verify(evidence, now)
            else -> when (val real = AmdFixtures.verify(SnpEvidence.decode(original), now)) {
                is SnpAuth.Verified -> SnpAuth.Verified(SnpProofStandIn(evidence.attestationHex))
                else -> real
            }
        }
    }
}
