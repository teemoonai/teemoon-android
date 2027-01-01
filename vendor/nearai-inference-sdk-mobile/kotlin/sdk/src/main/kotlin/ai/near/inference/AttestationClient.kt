// Ported from nearai/inference-sdk go/api.go (MIT, Copyright (c) 2026 NEAR AI).
package ai.near.inference

import ai.near.inference.crypto.Entropy
import ai.near.inference.crypto.Hex
import ai.near.inference.json.GoJson
import ai.near.inference.json.GoStruct
import ai.near.inference.json.RawJson
import ai.near.inference.json.Utf8
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Fetches attestation evidence and receipts. It verifies nothing. */
public class AttestationClient private constructor(
    apiKey: String?,
    baseUrl: String,
    headers: HttpHeaders,
    private val environment: SdkEnvironment,
    private val entropy: Entropy,
) {
    @JvmOverloads
    public constructor(
        apiKey: String? = null,
        baseUrl: String = DEFAULT_BASE_URL,
        headers: HttpHeaders = HttpHeaders(),
        environment: SdkEnvironment = SdkEnvironment.default,
    ) : this(apiKey, baseUrl, headers, environment, Entropy.system)

    @get:JvmSynthetic
    internal val base: String

    @get:JvmSynthetic
    internal val headers: HttpHeaders

    init {
        val url = UrlOrigin.parse(baseUrl)
        if (url == null || url.hasUserInfo || baseUrl.contains('?') || baseUrl.contains('#')) throw NearAIException(ErrorCode.API_INVALID_INPUT)
        base = baseUrl.trimEnd('/') + "/"
        var all = HttpHeaders(headers.map { (name, value) -> canonicalName(name) to value })
        if (!apiKey.isNullOrEmpty()) all = all.with("Authorization", "Bearer $apiKey").without("Api-Key")
        this.headers = all
    }

    @JvmSynthetic
    internal fun endpoint(path: String, query: Map<String, String>): String {
        if (query.isEmpty()) return base + path
        val names = query.keys.sortedWith(Utf8.byteOrder)
        return base + path + "?" + names.joinToString("&") { queryEscape(it) + "=" + queryEscape(query.getValue(it)) }
    }

    private fun nonce(): String = Hex.encode(entropy.bytes(32))

    private class Reply(val json: RawJson, val fingerprint: String)

    private suspend fun get(path: String, query: Map<String, String>): Reply {
        val response = answer(path, query)
        return Reply(read(response), response.peerSpkiSha256?.let(Hex::encode) ?: "")
    }

    @JvmSynthetic
    internal suspend fun answer(path: String, query: Map<String, String>): TransportResponse {
        var headers = this.headers
        if (path == "attestation/report" && "model" !in query) {
            for (name in listOf("Authorization", "Api-Key", "X-Api-Key")) headers = headers.without(name)
        }
        headers = headers.with("X-No-Aliasing", "true")
        val request = TransportRequest(
            "GET", endpoint(path, query), headers, timeout = environment.timeouts.attestation, maxResponseBytes = MAX_BODY_BYTES,
        )
        return try {
            environment.transport.send(request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: NearAIException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw NearAIException(ErrorCode.API_TRANSPORT_FAILED, isRetryable = true, cause = e)
        }
    }

    @JvmSynthetic
    internal fun read(response: TransportResponse): RawJson {
        val status = response.status
        if (status < 200 || status >= 300) {
            val details = LinkedHashMap<String, Any?>()
            details["status"] = status
            val decision = responseRetryDelay(status, response.headers, environment.clock.now())
            if (decision is RetryDecision.After) details["retryAfterMs"] = decision.delay.inWholeMilliseconds.toInt()
            throw NearAIException(ErrorCode.API_HTTP_STATUS, details, isRetryable = status == 408 || status == 425 || status == 429 || status >= 500)
        }
        val body = decoded(response.body, response.headers["Content-Encoding"])
        if (body.size > MAX_BODY_BYTES) throw NearAIException(ErrorCode.API_BODY_TOO_LARGE)
        return GoJson.read(body) ?: throw NearAIException(ErrorCode.API_INVALID_JSON)
    }

    @JvmSynthetic
    internal fun decoded(body: ByteArray, encoding: String?): ByteArray {
        if (encoding == null || Hex.foldAscii(Utf8.trimGoSpace(encoding)) != "gzip") return body
        // The platform may have decoded the body and left the header in place.
        if (!Gzip.looksLikeGzip(body)) return body
        return try {
            Gzip.decode(body, MAX_BODY_BYTES)
        } catch (e: Gzip.TooLarge) {
            throw NearAIException(ErrorCode.API_BODY_TOO_LARGE, cause = e)
        } catch (e: Gzip.Invalid) {
            throw NearAIException(ErrorCode.API_INVALID_RESPONSE, cause = e)
        }
    }

    private fun signerQuery(algorithm: SigningAlgorithm?, address: String?): MutableMap<String, String> {
        val query = LinkedHashMap<String, String>()
        if (algorithm != null) query["signing_algo"] = algorithm.wireName
        if (!address.isNullOrEmpty()) {
            if (algorithm != null) {
                if (AttestationDecoding.signingBytes(algorithm.wireName, address) == null) throw NearAIException(ErrorCode.INPUT_INVALID)
            } else {
                val size = Hex.decode(address)?.size
                if (size != 20 && size != 32) throw NearAIException(ErrorCode.API_INVALID_INPUT)
            }
            query["signing_address"] = address
        }
        return query
    }

    /** Fetches a model's catalog entry. */
    public suspend fun fetchModelMetadata(model: String): ModelMetadata {
        if (model.isEmpty() || model == "." || model == "..") throw NearAIException(ErrorCode.API_INVALID_INPUT)
        val json = get("model/" + pathEscape(model), emptyMap()).json
        var provider: String? = null
        var supported: Boolean? = null
        val read = GoStruct.decode(json, METADATA_FIELDS) { _, value ->
            GoStruct.decode(value, CATALOG_FIELDS) { field, inner ->
                if (field == "providerType") GoStruct.optionalString(inner) { provider = it } else GoStruct.optionalBool(inner) { supported = it }
            }
        }
        if (!read) throw AttestationDecoding.mismatch()
        return ModelMetadata.of(model, provider ?: throw AttestationDecoding.invalid(), supported ?: throw AttestationDecoding.invalid())
    }

    /** Fetches the gateway's report for a fresh nonce and records the TLS peer it came from. */
    @JvmOverloads
    public suspend fun fetchGatewayAttestation(
        signingAlgorithm: SigningAlgorithm? = null,
        signingAddress: String? = null,
        tlsBinding: Boolean = true,
    ): FetchedGatewayAttestation {
        val query = signerQuery(signingAlgorithm, signingAddress)
        val nonce = nonce()
        query["nonce"] = nonce
        query["include_tls_fingerprint"] = if (tlsBinding) "true" else "false"
        val reply = get("attestation/report", query)
        var gateway: RawJson? = null
        var ohttp: AttestationDecoding.OhttpFields? = null
        val read = GoStruct.decode(reply.json, GATEWAY_FIELDS) { field, value ->
            if (field == "gateway_attestation") gateway = value else ohttp = AttestationDecoding.ohttp(value, ohttp)
            true
        }
        if (!read) throw AttestationDecoding.mismatch()
        val attestation = AttestationDecoding.decode(gateway, model = false)
        if (attestation.reportedQuoteData.isEmpty() || !Hex.same(attestation.nonce, nonce) || attestation.spkiFingerprint.isEmpty() == tlsBinding) {
            throw AttestationDecoding.invalid()
        }
        if (tlsBinding && reply.fingerprint.isEmpty()) throw NearAIException(ErrorCode.BINDING_SPKI_FINGERPRINT_REQUIRED)
        // An ML-DSA request is answered with that algorithm or not at all.
        if (signingAlgorithm?.isPostQuantum == true && attestation.signer?.signingAlgorithm != signingAlgorithm) {
            throw NearAIException(ErrorCode.SIGNATURE_SIGNER_MISMATCH)
        }
        val fingerprint = if (tlsBinding) reply.fingerprint.ifEmpty { null } else null
        return FetchedGatewayAttestation.of(attestation, ClientBinding(nonce, fingerprint), ohttp?.attestation)
    }

    /** Fetches the reports of every deployment of a model for a fresh nonce. */
    @JvmOverloads
    public suspend fun fetchModelAttestations(
        model: String,
        keyMode: E2eeKeyMode? = null,
        signingAlgorithm: SigningAlgorithm? = null,
        signingAddress: String? = null,
    ): FetchedModelAttestations {
        val mode = if (signingAlgorithm?.isPostQuantum == true) E2eeKeyMode.EPHEMERAL else keyMode
        val ephemeral = mode == E2eeKeyMode.EPHEMERAL
        val algorithm = if (ephemeral) signingAlgorithm ?: SigningAlgorithm.ED25519 else signingAlgorithm
        val query = signerQuery(algorithm, signingAddress)
        val nonce = nonce()
        query["nonce"] = nonce
        query["include_tls_fingerprint"] = "false"
        if (model.isEmpty()) throw NearAIException(ErrorCode.API_INVALID_INPUT)
        query["model"] = model
        query["provider"] = "near"
        if (mode != null) query["key_mode"] = mode.wireName
        val json = get("attestation/report", query).json
        val members = json.members() ?: throw AttestationDecoding.invalid()
        val entries = members.lastOrNull { it.first == "model_attestations" }?.second?.let { it.elements() ?: throw AttestationDecoding.invalid() } ?: emptyList()
        val attestations = ArrayList<AttestationReport>()
        var firstError: NearAIException? = null
        for (entry in entries) {
            try {
                val attestation = AttestationDecoding.decode(entry, model = true)
                if ((!ephemeral && !Hex.same(attestation.nonce, nonce)) || attestation.spkiFingerprint.isNotEmpty()) {
                    throw AttestationDecoding.invalid()
                }
                attestations.add(attestation)
            } catch (e: NearAIException) {
                if (!ephemeral) throw e
                if (firstError == null) firstError = e
            }
        }
        if (attestations.isEmpty()) firstError?.let { throw it }
        val binding = if (ephemeral) ClientBinding(nonce, modelName = model, keyMode = mode, signingAlgorithm = algorithm) else ClientBinding(nonce)
        return FetchedModelAttestations.of(attestations, binding)
    }

    /** Fetches a completion's receipt, unverified. */
    public suspend fun fetchCompletionSignature(id: String, signingAlgorithm: SigningAlgorithm): CompletionSignature {
        if (id.isEmpty() || id == "." || id == "..") throw NearAIException(ErrorCode.API_INVALID_INPUT)
        val query = signerQuery(signingAlgorithm, null)
        val json = try {
            get("signature/" + pathEscape(id), query).json
        } catch (e: NearAIException) {
            if (e.code == ErrorCode.API_HTTP_STATUS && e.details["status"] == 404) throw NearAIException(e.code, e.details, isRetryable = true, cause = e.cause)
            throw e
        }
        return receipt(json)
    }

    @JvmSynthetic
    internal fun receipt(json: RawJson): CompletionSignature {
        var kind = ""
        var algo = ""
        var address = ""
        var errorCode = ""
        var message = ""
        var text: String? = null
        var signature: String? = null
        var status: String? = null
        val read = GoStruct.decode(json, SIGNATURE_FIELDS) { field, value ->
            when (field) {
                "signature_kind" -> GoStruct.string(value) { kind = it }
                "text" -> GoStruct.optionalString(value) { text = it }
                "signature" -> GoStruct.optionalString(value) { signature = it }
                "signing_algo" -> GoStruct.string(value) { algo = it }
                "signing_address" -> GoStruct.string(value) { address = it }
                "error_code" -> GoStruct.string(value) { errorCode = it }
                "status" -> true.also { status = value.string }
                else -> GoStruct.string(value) { message = it }
            }
        }
        if (!read) throw AttestationDecoding.mismatch()
        if (errorCode.isNotEmpty()) {
            if (text != null || signature != null || algo.isNotEmpty() || address.isNotEmpty() || kind.isNotEmpty()) throw AttestationDecoding.invalid()
            throw NearAIException(ErrorCode.API_COMPLETION_SIGNATURE_UNAVAILABLE, mapOf("providerErrorCode" to errorCode, "providerMessage" to message))
        }
        if (status == "unavailable" && text == null && signature == null && algo.isEmpty() && address.isEmpty() && kind.isEmpty()) {
            throw NearAIException(
                ErrorCode.API_COMPLETION_SIGNATURE_UNAVAILABLE,
                mapOf("providerErrorCode" to "receipt_unavailable", "providerMessage" to "Model receipt unavailable"),
            )
        }
        val signedText = text ?: throw AttestationDecoding.invalid()
        val signatureHex = signature ?: throw AttestationDecoding.invalid()
        if (kind != "gateway" && kind != "provider_tee") throw AttestationDecoding.invalid()
        val signing = AttestationDecoding.signingBytes(algo, address) ?: throw AttestationDecoding.invalid()
        return CompletionSignature(SignatureKind(kind), signedText, signatureHex, SigningIdentity(signing.algorithm, address))
    }

    override fun toString(): String = "AttestationClient($base)"

    public companion object {
        public const val DEFAULT_BASE_URL: String = ServiceHosts.CLOUD_API

        internal const val MAX_BODY_BYTES: Int = 16 shl 20

        @JvmSynthetic
        // Hidden from Java too: an app must not fix the nonce of a fetch.
        internal fun withEntropy(apiKey: String?, baseUrl: String, headers: HttpHeaders, environment: SdkEnvironment, entropy: Entropy) =
            AttestationClient(apiKey, baseUrl, headers, environment, entropy)

        private val METADATA_FIELDS = listOf("metadata")
        private val CATALOG_FIELDS = listOf("providerType", "attestationSupported")
        private val GATEWAY_FIELDS = listOf("gateway_attestation", "ohttp_attestation")
        private val SIGNATURE_FIELDS = listOf("signature_kind", "text", "signature", "signing_algo", "signing_address", "error_code", "message", "status")

        private fun isAlphanumeric(c: Int) = c in 0x30..0x39 || c in 0x41..0x5a || c in 0x61..0x7a

        @JvmSynthetic
        internal fun canonicalName(name: String): String {
            val out = StringBuilder(name.length)
            var upper = true
            for (c in name) {
                if (!isAlphanumeric(c.code) && c !in "!#$%&'*+-.^_`|~") return name
                out.append(if (upper && c in 'a'..'z') c - 32 else if (!upper && c in 'A'..'Z') c + 32 else c)
                upper = c == '-'
            }
            return out.toString()
        }

        private const val HEX_UPPER = "0123456789ABCDEF"

        private fun escape(text: String, keep: String, spaceAsPlus: Boolean): String {
            val out = StringBuilder()
            for (b in Utf8.encode(text)) {
                val c = b.toInt() and 255
                when {
                    isAlphanumeric(c) || (c < 0x80 && (c.toChar() in "-_.~" || c.toChar() in keep)) -> out.append(c.toChar())
                    c == 0x20 && spaceAsPlus -> out.append('+')
                    else -> out.append('%').append(HEX_UPPER[c shr 4]).append(HEX_UPPER[c and 15])
                }
            }
            return out.toString()
        }

        @JvmSynthetic
        internal fun pathEscape(text: String): String = escape(text, keep = "$&+:=@", spaceAsPlus = false)

        @JvmSynthetic
        internal fun queryEscape(text: String): String = escape(text, keep = "", spaceAsPlus = true)
    }
}
