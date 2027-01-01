// android leads (docs/SDK_ADOPTION.md, section 15.3, 2026-12-24); iOS port pending (1.2.2).
package ai.teemoon.confidential

import ai.near.inference.AttestationReport
import ai.near.inference.ClientBinding
import ai.near.inference.ErrorCode
import ai.near.inference.GpuEvidence
import ai.near.inference.NearAIException
import ai.near.inference.VerifiedAttestation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A listed report's GPU evidence, which NVIDIA is asked about beside the report's own checks (the record is
 * adopted before NVIDIA answers, so that "send anyway" can seal when NVIDIA is down). near.ai's SDK is handed the report without it. What the SDK
 * would have checked of it is teemoon's: that it is there at all is the app's own line, that it names this request's nonce is [requireThisRequests].
 *
 * Never a GPU verifier of teemoon's own handed to the SDK that returns before NVIDIA answered: the SDK would then say `verified` about a GPU nobody checked.
 */
internal object GpuBeside {
    /**
     * Evidence for another nonce is a replay: no report, no key. The nonce is read under every spelling of its name, since readers differ: near.ai's SDK, which
     * asks NVIDIA, takes the last one whatever its capitals. Named twice, in any case, it names none (the iPhone the same).
     */
    fun requireThisRequests(report: AttestationReport, binding: ClientBinding) {
        val payload = report.nvidiaPayload ?: return
        if (!sameHex(nonce(payload), binding.nonce)) throw teemoonsRule(ErrorCode.BINDING_NONCE_MISMATCH)
    }

    /**
     * The one nonce GPU evidence names, under whatever capitals; null when it names none, or two. For every payload that goes to NVIDIA: its answer is held to the
     * nonce the SDK reads, which must be the one the app has checked.
     */
    fun nonce(payload: String): String? {
        val evidence = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull() ?: return null
        val named = memberNames(payload).filter { it.equals("nonce", ignoreCase = true) }.singleOrNull() ?: return null
        return (evidence[named] as? JsonPrimitive)?.takeIf { it.isString }?.content
    }

    /** The names of a JSON object's own members, each time one is written: a reader of the object keeps only the last. [json] was read as an object. */
    private fun memberNames(json: String): List<String> {
        val names = ArrayList<String>()
        var depth = 0
        var i = 0
        while (i < json.length) {
            when (json[i]) {
                '{', '[' -> depth++
                '}', ']' -> depth--
                '"' -> {
                    val start = i++
                    while (i < json.length && json[i] != '"') i += if (json[i] == '\\') 2 else 1
                    val isName = depth == 1 && (i + 1 until json.length).firstOrNull { json[it] !in " \t\n\r" }?.let { json[it] } == ':'
                    if (isName) names += (Json.parseToJsonElement(json.substring(start, i + 1)) as JsonPrimitive).content
                }
            }
            i++
        }
        return names
    }

    /** near.ai's `sameHex` (go/verification.go): an optional 0x, then the same bytes. */
    fun sameHex(a: String?, b: String?): Boolean = hex(a) != null && hex(a) == hex(b)
    private fun hex(s: String?): String? = s?.let { if (it.startsWith("0x") || it.startsWith("0X")) it.substring(2) else it }?.lowercase()?.takeIf { HEX.matches(it) }
    private val HEX = Regex("(?:[0-9a-f]{2})+")

    fun without(report: AttestationReport) = AttestationReport(vmConfig = report.vmConfig, composeManagerAttestation = report.composeManagerAttestation, nonce = report.nonce, signer = report.signer,
        dstackAttestation = report.dstackAttestation, intelQuote = report.intelQuote, eventLog = report.eventLog, appCompose = report.appCompose, reportedQuoteData = report.reportedQuoteData,
        signingPublicKey = report.signingPublicKey, nvidiaPayload = null, spkiFingerprint = report.spkiFingerprint, modelName = report.modelName, keyMode = report.keyMode, instanceId = report.instanceId,
        encryptionPublicKey = report.encryptionPublicKey)

    /** Nothing the SDK returned may say anything of a GPU it was not shown: whatever else it says is a refusal. */
    fun requireNotVouchedFor(verified: VerifiedAttestation) {
        if (verified.gpuEvidence != GpuEvidence.NOT_PROVIDED) throw teemoonsRule(ErrorCode.GPU_ATTESTATION_REJECTED)
    }
}
