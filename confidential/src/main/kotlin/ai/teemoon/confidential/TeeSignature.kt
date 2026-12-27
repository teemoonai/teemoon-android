// ports: teemoon/Confidential/TEESignatureVerifier.swift (iOS v1.3.0; SignedExchange, ContentBinding, TEEMessageSignature,
//        SignedText, Ed25519Signature, and the verifier's decision over an injected fetch seam — TEEContext is the
//        AttestationService row)
//        android leads (docs/SDK_ADOPTION.md step 9, 2026-12-22; iOS port pending (1.2.2)): the signature itself is checked by near.ai's shared
//        SDK, against the identity of a report it verified; teemoon keeps the kinds, the words and the timing.
package ai.teemoon.confidential

import ai.teemoon.nearai.CompletionSignature
import ai.teemoon.nearai.ErrorCode
import ai.teemoon.nearai.NearAIException
import ai.teemoon.nearai.SignatureKind
import ai.teemoon.nearai.SigningAlgorithm
import ai.teemoon.nearai.SigningIdentity
import ai.teemoon.nearai.VerifiedAttestation
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** The request/response content a signature is supposed to cover, captured by GenerationEngine as the bytes actually sent and received. */
data class SignedExchange(
    /** Candidate request bodies: the bytes put on the wire, plus (under E2EE) the plaintext body — the signer may hash either. */
    val requestBodyCandidates: List<ByteArray>,
    /** Raw response text: streaming = each received line re-joined with "\n" (including blank SSE separators); non-streaming = the whole raw body. */
    val responseText: String,
)

/** The outcome of comparing a signature's signed hashes against the exchange teemoon observed. */
data class ContentBinding(val requestHashMatches: Boolean, val responseHashMatches: Boolean) {
    val isBound: Boolean get() = requestHashMatches && responseHashMatches

    companion object {
        /** Parses `text` ("req_sha256:resp_sha256", optionally prefixed with the model name) and recomputes both hashes. null when the text does not have the expected shape. */
        fun check(text: String, exchange: SignedExchange): ContentBinding? {
            val parts = text.split(":")
            if (parts.size != 2 && parts.size != 3) return null
            val serverRequestHash = parts[parts.size - 2].lowercase(); val serverResponseHash = parts[parts.size - 1].lowercase()
            val requestHashes = exchange.requestBodyCandidates.map { sha256Hex(it) }
            val responseHash = sha256Hex(exchange.responseText.toByteArray(Charsets.UTF_8))
            return ContentBinding(serverRequestHash in requestHashes, responseHash == serverResponseHash)
        }
        internal fun sha256Hex(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).toHex()
    }
}

@Serializable
data class TEEMessageSignature(
    /** provider_tee: "<request model>:<req sha256>:<resp sha256>"; gateway: "<req sha256>:<resp sha256>" */
    val text: String,
    /** ECDSA (0x-prefixed) or Ed25519 signature hex */
    val signature: String,
    @SerialName("signing_address") val signingAddress: String,
    @SerialName("signing_algo") val signingAlgo: String,
    /** Absent on older servers; the SDK reads absent as `provider_tee`. */
    @SerialName("signature_kind") val signatureKind: String? = null,
) {
    enum class Kind(val raw: String) { PROVIDER_TEE("provider_tee"), GATEWAY("gateway"), UNKNOWN("unknown") }

    val kind: Kind get() = (signatureKind ?: "provider_tee").lowercase().let { k -> Kind.entries.firstOrNull { it != Kind.UNKNOWN && it.raw == k } ?: Kind.UNKNOWN }
}

/**
 * The exact text each signature kind must sign (near.ai inference-sdk `core/chat.py`): `provider_tee` =
 * "<request model>:<req sha256>:<resp sha256>", `gateway` = "<req sha256>:<resp sha256>". Compared whole, never split.
 */
object SignedText {
    private val json = Json { ignoreUnknownKeys = true }

    fun expected(kind: TEEMessageSignature.Kind, exchange: SignedExchange): List<String> {
        val resp = ContentBinding.sha256Hex(exchange.responseText.toByteArray(Charsets.UTF_8))
        return exchange.requestBodyCandidates.mapNotNull { body ->
            val req = ContentBinding.sha256Hex(body)
            when (kind) {
                TEEMessageSignature.Kind.GATEWAY -> "$req:$resp"
                TEEMessageSignature.Kind.PROVIDER_TEE -> {
                    val model = runCatching { (json.parseToJsonElement(String(body, Charsets.UTF_8)) as? JsonObject)?.get("model")?.jsonPrimitive?.content }.getOrNull()
                    model?.takeIf { it.isNotEmpty() }?.let { "$it:$req:$resp" }
                }
                TEEMessageSignature.Kind.UNKNOWN -> null
            }
        }
    }

    /** [text] fits this exchange but for the reply's hash at its end: the model's name, when it carries one, and the request's hash are this request's. */
    fun onlyResponseDiffers(text: String, kind: TEEMessageSignature.Kind, exchange: SignedExchange): Boolean =
        expected(kind, exchange).let { fits -> text !in fits && HASH.matches(text.substringAfterLast(':')) && fits.any { it.substringBeforeLast(':') == text.substringBeforeLast(':') } }
    private val HASH = Regex("[0-9a-fA-F]{64}")

    /** null when [text] is exactly what [kind] must sign for this exchange. */
    fun mismatch(text: String, kind: TEEMessageSignature.Kind, exchange: SignedExchange): String? {
        if (text in expected(kind, exchange)) return null
        val binding = ContentBinding.check(text, exchange) ?: return "unrecognized signed-text format"
        if (binding.isBound) return "signed text has the wrong prefix for a ${kind.raw} signature"
        val what = if (binding.requestHashMatches) "response" else if (binding.responseHashMatches) "request" else "request and response"
        return "signed $what hash does not match observed content"
    }
}

/**
 * The reports a signature may be held to, each verified: the model's ([AttestationRecord.modelCheck], whose Ed25519 key every listed enclave
 * holds), the gateway's, and for an ECDSA signature by a model node the same enclaves' ECDSA identities ([NearReports.ecdsaSigners]). A
 * report that did not verify is no signer.
 */
internal class ReceiptSigners(val model: VerifiedAttestation?, val gateway: VerifiedAttestation?, val ecdsa: EcdsaSigners = EcdsaSigners.NONE) {
    companion object { fun of(att: AttestationRecord) = ReceiptSigners(att.modelCheck?.verified, att.gatewayCheck?.verified) }
}

/**
 * Verifies per-response signatures from near.ai (inference-sdk `core/chat.py`):
 * `GET /v1/signature/{id}?model={model}&signing_algo=ed25519|ecdsa` →
 * `{ text, signature, signing_address, signing_algo, signature_kind: "provider_tee" | "gateway" }`.
 *
 * [ResponseVerification.Verified] needs all of: the exact text for the kind (provider_tee carries the request's model
 * prefix, gateway does not); a signature that checks; and its signer being the identity of a verified model report. The SDK's
 * `verifyModelResponse` holds all three to the bytes that went out and came back. A gateway signature is at most
 * [ResponseVerification.UnverifiedReason.GatewayTrustOnly].
 *
 * Before 1.0.6 this returned Verified for any non-ecdsa signature on the server-asserted address, counted the gateway's
 * key as a model signer, and accepted a "key rotation" address read from an unverified report — all three removed.
 *
 * The network is injected: [verify]'s fetchSignature answers the signature GET for one `signing_algo` with (status, body).
 * ed25519 is asked FIRST when the model key is attested: a model-node signature then checks against the key the model
 * report binds, the same key E2EE seals to, with no extra leg. Live 2026-10-19 (iOS, glm-5.3-flash, E2EE): a sealed
 * reply comes back signature_kind=provider_tee; its ecdsa signer is the model node's address, which the enclaves' ECDSA
 * reports name: they are asked for once, for a record's first such signature (D19). A gateway-kind answer is refetched as ecdsa: the
 * gateway's ed25519 key is not attested. Plaintext requests come back kind=gateway.
 */
object TEESignatureVerifier {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun verify(
        chatID: String,
        attestation: AttestationRecord,
        exchange: SignedExchange?,
        fetchSignature: suspend (chatID: String, algo: String) -> Pair<Int, ByteArray>,
        sleepMs: suspend (Long) -> Unit = { delay(it) },
        /** The turn's own context: where an ECDSA signature's reports are asked for. Null asks for none. */
        context: TeeContext? = null,
        /** The setup has the turn's model, address and key: read right before each request that carries that key. Once not, nothing more is asked. */
        setupStands: () -> Boolean = { true },
    ): ResponseVerification {
        fun mustStand() { if (!setupStands()) throw CancellationException("the setup changed") }
        @Suppress("NAME_SHADOWING") val fetchSignature: suspend (String, String) -> Pair<Int, ByteArray> = { id, algo -> mustStand(); fetchSignature(id, algo) }
        val attestedSigners = listOfNotNull(attestation.signingAddress, attestation.gpuSigningAddress).filter { it.isNotEmpty() }
        if (attestedSigners.isEmpty() && attestation.modelEd25519PubKey == null) return ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.SignatureUnavailable)
        exchange ?: return ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.ContentMismatch("no captured exchange to bind"))

        // Wait 2s — the TEE stores signatures asynchronously after stream completion.
        sleepMs(2_000)
        val first = if (attestation.modelEd25519PubKey != null) "ed25519" else "ecdsa"
        var fetched = fetch(chatID, first, fetchSignature, sleepMs)
        if (fetched is Fetched.Success && fetched.sig.kind == TEEMessageSignature.Kind.GATEWAY && fetched.sig.signingAlgo.lowercase() != "ecdsa") {
            fetched = fetch(chatID, "ecdsa", fetchSignature, sleepMs)
        }
        return when (fetched) {
            is Fetched.Success -> {
                val byAModelNode = fetched.sig.kind == TEEMessageSignature.Kind.PROVIDER_TEE && fetched.sig.signingAlgo.lowercase() == "ecdsa"
                val known = ReceiptSigners.of(attestation)
                val signers = if (!byAModelNode || context == null) known else { mustStand(); ReceiptSigners(known.model, known.gateway, AttestationService.reports.ecdsaSigners(context)) }
                evaluate(fetched.sig, attestation, exchange, signers)
            }
            is Fetched.Failure -> fetched.verdict
        }
    }

    private sealed interface Fetched {
        data class Success(val sig: TEEMessageSignature) : Fetched
        data class Failure(val verdict: ResponseVerification) : Fetched
    }

    /** One `signing_algo`. Two attempts: immediately, then after 4s. */
    private suspend fun fetch(chatID: String, algo: String, fetchSignature: suspend (String, String) -> Pair<Int, ByteArray>, sleepMs: suspend (Long) -> Unit): Fetched {
        fun failure(reason: ResponseVerification.UnverifiedReason) = Fetched.Failure(ResponseVerification.Unverified(reason))
        for (attempt in 1..2) {
            try {
                val (status, data) = fetchSignature(chatID, algo)
                if (status == 404) { if (attempt == 1) sleepMs(4_000); continue }
                val text = String(data, Charsets.UTF_8)
                // A 2xx `{error_code, message}` envelope is "not available", not a parse failure.
                val sig = runCatching { json.decodeFromString(TEEMessageSignature.serializer(), text) }.getOrElse { e ->
                    val envelope = runCatching { json.parseToJsonElement(text).jsonObject.containsKey("error_code") }.getOrDefault(false)
                    return if (envelope) failure(ResponseVerification.UnverifiedReason.SignatureUnavailable) else failure(ResponseVerification.UnverifiedReason.FetchFailed(e))
                }
                return Fetched.Success(sig)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return failure(ResponseVerification.UnverifiedReason.FetchFailed(e))
            }
        }
        return failure(ResponseVerification.UnverifiedReason.SignatureUnavailable)
    }

    /**
     * Pure verdict for one signature. Verified only for a model node's (`provider_tee`) signature by the identity of a verified report; a
     * gateway's is never more than GatewayTrustOnly, whatever checks. `signing_address` is only ever a claim: the SDK recovers or checks the
     * signer from the signature, and holds it to the report's.
     */
    internal fun evaluate(sig: TEEMessageSignature, att: AttestationRecord, exchange: SignedExchange, signers: ReceiptSigners = ReceiptSigners.of(att)): ResponseVerification {
        fun unverified(reason: ResponseVerification.UnverifiedReason) = ResponseVerification.Unverified(reason)
        fun mismatch(expected: String, got: String) = unverified(ResponseVerification.UnverifiedReason.SignatureMismatch(expected, got))
        val kind = sig.kind
        if (kind == TEEMessageSignature.Kind.UNKNOWN) return mismatch("a provider_tee or gateway signature", "signature_kind ${sig.signatureKind.orEmpty()}")
        // which half differs, in words; the SDK compares the whole text again
        SignedText.mismatch(sig.text, kind, exchange)?.let { return unverified(ResponseVerification.UnverifiedReason.ContentMismatch(it, SignedText.onlyResponseDiffers(sig.text, kind, exchange))) }
        val algorithm = when (sig.signingAlgo.lowercase()) {
            "ecdsa" -> SigningAlgorithm.ECDSA
            "ed25519" -> SigningAlgorithm.ED25519
            else -> return mismatch("ecdsa or ed25519", "unsupported signing_algo ${sig.signingAlgo}")
        }
        val claimed = sig.signingAddress.lowercase()
        val receipt = CompletionSignature(SignatureKind(kind.raw), sig.text, sig.signature, SigningIdentity(algorithm, sig.signingAddress))
        val answer = exchange.responseText.toByteArray(Charsets.UTF_8)

        if (kind == TEEMessageSignature.Kind.GATEWAY) {
            val gateway = signers.gateway?.takeIf { algorithm == SigningAlgorithm.ECDSA }   // the gateway's ed25519 key is in no report
            return if (gateway != null && checks(exchange) { gateway.verifyGatewayResponse(it, answer, receipt) } == null)
                unverified(ResponseVerification.UnverifiedReason.GatewayTrustOnly(claimed))
            else mismatch(att.signingAddress?.lowercase() ?: "an attested gateway key", claimed)
        }
        if (algorithm == SigningAlgorithm.ED25519) {
            return if (signers.model != null && checks(exchange) { signers.model.verifyModelResponse(it, answer, receipt) } == null) ResponseVerification.Verified(claimed)
            else mismatch("a valid ed25519 signature by the attested model key", claimed)
        }
        val refusals = signers.ecdsa.checked.map { report -> checks(exchange) { report.verifyModelResponse(it, answer, receipt) } ?: return ResponseVerification.Verified(claimed) }
        val node = att.gpuSigningAddress?.lowercase()
        return when {
            refusals.any { it == ErrorCode.SIGNATURE_INVALID || it == ErrorCode.SIGNATURE_FORMAT_INVALID } -> mismatch("a valid ecdsa signature", "unrecoverable signature")
            // no verified report says which enclaves sign so, or none names the address the model's own host gives as its own; or the signer is
            // a machine NVIDIA was never asked about ([EcdsaSigners])
            signers.ecdsa.checked.isEmpty() || node == claimed || signers.ecdsa.gpuUnasked.any { report -> checks(exchange) { report.verifyModelResponse(it, answer, receipt) } == null } -> unverified(ResponseVerification.UnverifiedReason.SignerUnattested(claimed))
            else -> mismatch(node ?: "an attested model key", claimed)
        }
    }

    /** null when [check] passes for one of the bodies the signer may have hashed; else why the last one didn't. An unknown code is no pass. */
    private fun checks(exchange: SignedExchange, check: (ByteArray) -> Unit): ErrorCode? {
        var why: ErrorCode? = ErrorCode.SIGNATURE_PAYLOAD_MISMATCH
        for (body in exchange.requestBodyCandidates) try { check(body); return null } catch (e: NearAIException) { if (e.code != ErrorCode.SIGNATURE_PAYLOAD_MISMATCH) why = e.code }
        return why
    }
}
