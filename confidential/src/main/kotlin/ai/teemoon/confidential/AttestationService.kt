// ports: teemoon/Confidential/AttestationService.swift, ModelCandidates.swift, Inference/HTTPClient.swift (iOS v1.2.1; backlog #10 part 2: each leg's answers noted while a FetchLegLog is bound; the list's failure; the answering address by an EventListener inside the fetch only)
// ports: teemoon/Confidential/AttestationService.swift (iOS v1.2.1; backlog #52: the enclave list is asked the moment the model key
//        arrives, beside the gateway and GPU legs; its key rejection counts only if the record adopts the list)
// ports: teemoon/Confidential/AttestationService+Model.swift (iOS v1.2.1; sendgate 0.9.3 modelNameRule: a key with a missing or empty model_name gives no key; another model's name is still rejected at once)
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.2.1; 1.1.2: the list request carries x-no-aliasing: true, the SDK's cloud_api.rs; requests.json attestationListRequest)
// ports: teemoon/Inference/HTTPClient.swift (iOS v1.2.1; 1.1.1 audit integ read item 4: data(for:limit:) is a client capability (LimitedHttp), never an identity check)
// ports: teemoon/Confidential/ModelCandidates.swift (iOS v1.2.1; 1.1.1 audit integ read item 1: candidateList: the list request is cancelled at its 15 s cap and with its caller (enqueue + cancel on cancellation))
//        teemoon/Confidential/AttestationService.swift, +Reports.swift, Inference/HTTPClient.swift (iOS v1.2.1; iOS release/1.1.1 only; brought to 1.2.0 from Android 549e6415: the gateway leg asks include_tls_fingerprint=true on its own connection and captures that connection's leaf SPKI)
// ports: teemoon/Confidential/AttestationService+Reports.swift, +Model.swift, +GPU.swift, AttestationService.swift (iOS v1.2.1; S37: advertised report_data per leg, the model leg's app_compose)
//        teemoon/Confidential/AttestationService.swift (iOS v1.2.1; 1.1.1 audit A11: the list's body is capped while it streams; HTTPClient.swift's data(for:limit:) is getLimited)
//        teemoon/Confidential/AttestationService.swift (iOS v1.2.1; C3a: fetchCandidateList, adoptCandidates; the list is asked only once the model leg yields a key)
//        teemoon/Confidential/AttestationService.swift (iOS v1.2.1; fetch: three independent legs; only a blackout throws)
//        teemoon/Confidential/AttestationService+Reports.swift (iOS v1.2.1)
//        teemoon/Confidential/AttestationService+Model.swift (iOS v1.2.1; a 4xx is final)
//        teemoon/Confidential/AttestationService+GPU.swift (iOS v1.2.1; status before decode; a 4xx is final)
//        teemoon/Confidential/AttestationService+Routing.swift (iOS v1.2.1)
//        teemoon/Inference/ConfidentialLanguageModel.swift (iOS v1.2.1; TEEContext only; sealedModels + noteSealedRequest (iOS v1.2.1))
//
// Orchestrates the near.ai remote attestation report: wire envelopes, host
// routing, the GPU node fetch, and the model Ed25519 race. The resulting data
// model is AttestationRecord. The network is a seam ([AttestationHttp]) so
// every path here runs offline under test.
package ai.teemoon.confidential

import ai.teemoon.providers.TeemoonHttp

import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.security.SecureRandom
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.io.IOException
import java.net.URLEncoder

/**
 * [AttestationHttp] for a request that goes out on a FRESH connection, whose leaf SPKI hash (hex) comes back as the third
 * value: the gateway leg's TLS evidence (C1). A seam with no connection returns null for the peer.
 */
typealias AttestationHttpCapturing = suspend (url: String, headers: Map<String, String>) -> Triple<Int, ByteArray, String?>
/** GET [url] with [headers] → (status, body). Throws on transport failure. */
typealias AttestationHttp = suspend (url: String, headers: Map<String, String>) -> Pair<Int, ByteArray>

/** A body that passed its limit while it streamed (1.1.1 audit A11; iOS HTTPBodyTooLarge). */
class HttpBodyTooLarge : IOException("body past its limit")

/**
 * Why a near.ai attestation or enclave-list fetch gave nothing (1.1.2, the maintainer via pm 2026-11-26). A 401/403 answered to a request
 * that carried a key is the key, not the enclaves: /attestation/report is served only to an authenticated key (SelfVerifyScript.kt),
 * so a bad key made the send ask "couldn't load near.ai's list of enclaves … retry verification", and the retry, asked with the
 * same key, could never pass. Everything else (a 5xx, a 404, a thrown transport error) is UNAVAILABLE and keeps that ask.
 * A typed value, never a string match on a message, so the iOS mapping lines up case for case.
 */
enum class AttestationFetchFailure {
    KEY_REJECTED, UNAVAILABLE;

    companion object {
        fun of(status: Int): AttestationFetchFailure = if (status == 401 || status == 403) KEY_REJECTED else UNAVAILABLE
        /** iOS AttestationFetchFailure(status:keyed:) (iOS v1.2.1): only a request that carried a key can have it rejected; a keyless 401 is unavailable. */
        fun of(status: Int, keyed: Boolean): AttestationFetchFailure = if (keyed) of(status) else UNAVAILABLE
        fun of(error: Throwable): AttestationFetchFailure = if (error is AttestationKeyRejected) KEY_REJECTED else UNAVAILABLE
    }
}

/** fetch() had no evidence from any leg, and near.ai rejected the key on the gateway or the list ([AttestationFetchFailure.KEY_REJECTED]). */
class AttestationKeyRejected(val status: Int) : IOException("near.ai rejected the api key (HTTP $status)")

object AttestationService {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val liveClient: OkHttpClient by lazy { TeemoonHttp.builder().callTimeout(15, TimeUnit.SECONDS).build() }   // lazy: class-init OkHttp fails under layoutlib (see EndpointDirectory.liveClient)

    /**
     * The capability a client has when it can stop a download at a byte limit (1.1.1 audit integ read, item 4; iOS
     * HTTPClient.data(for:limit:)). [fetchCandidateList] asks for it by type, never by which client object it was handed,
     * so a wrapped client keeps the A11 cap during the download instead of silently judging the body after it.
     */
    interface LimitedHttp {
        suspend fun getLimited(url: String, headers: Map<String, String>, limit: Int): Pair<Int, ByteArray>
    }

    /** The production client: plain GETs and capped GETs over one OkHttp client. */
    class OkHttpAttestation(private val client: () -> OkHttpClient) : suspend (String, Map<String, String>) -> Pair<Int, ByteArray>, LimitedHttp, CapturingHttp {
        // LegConnectionTap.forCall() is null outside a recorded attestation fetch: the client is then the one it always was.
        override suspend fun invoke(url: String, headers: Map<String, String>): Pair<Int, ByteArray> =
            callCancellable(LegConnectionTap.client(client(), LegConnectionTap.forCall()), url, headers) { resp, _ -> resp.code to resp.body.bytes() }
        override suspend fun getLimited(url: String, headers: Map<String, String>, limit: Int): Pair<Int, ByteArray> =
            AttestationService.getLimited(LegConnectionTap.client(client(), LegConnectionTap.forCall()), url, headers, limit)

        /**
         * The gateway leg's own connection (iOS HTTPClient.dataCapturingPeer (iOS v1.2.1)): its own pool, so the connection is new
         * and its certificate is the one that answered; CA and hostname validation stay on (nothing sets a trust manager or a
         * hostname verifier: the base client's are kept); a redirect is never followed, because the evidence belongs to the host
         * that answered. The host is the caller's (the gateway base URL, already an allowed destination): nothing here adds one.
         * Cancellable like every other leg (enqueue + cancel, [callCancellable]), never a blocking execute().
         */
        override suspend fun getCapturingPeer(url: String, headers: Map<String, String>): Triple<Int, ByteArray, String?> {
            val capture = PeerSpkiCapture(); val pool = okhttp3.ConnectionPool()
            val c = LegConnectionTap.client(client(), LegConnectionTap.forCall()).newBuilder().connectionPool(pool).followRedirects(false).followSslRedirects(false)
                .addNetworkInterceptor(capture.interceptor).build()
            try { return callCancellable(c, url, headers) { resp, _ -> Triple(resp.code, resp.body.bytes(), capture.spki) } }
            finally { pool.evictAll() }
        }
    }

    /**
     * The capability a client has when it can report the leaf SPKI of the fresh connection that served a request (C1). Asked
     * for by type, as [LimitedHttp] is (1.1.1 audit integ read, item 4), never by which client object [fetch] was handed.
     */
    interface CapturingHttp {
        suspend fun getCapturingPeer(url: String, headers: Map<String, String>): Triple<Int, ByteArray, String?>
    }

    val okHttp: AttestationHttp = OkHttpAttestation { liveClient }

    /**
     * GET with a body limit (1.1.1 audit A11; iOS URLSessionHTTP.data(for:limit:)): streams the body and cancels the
     * transfer once it passes [limit] (or at once when Content-Length says so), so an oversize answer is never downloaded
     * whole. Throws [HttpBodyTooLarge].
     */
    suspend fun getLimited(client: OkHttpClient, url: String, headers: Map<String, String>, limit: Int): Pair<Int, ByteArray> =
        callCancellable(client, url, headers) { resp, call ->
            if (resp.body.contentLength() > limit) { call.cancel(); throw HttpBodyTooLarge() }
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            resp.body.byteStream().use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > limit) { call.cancel(); throw HttpBodyTooLarge() }
                }
            }
            resp.code to out.toByteArray()
        }

    /**
     * One GET that ends WITH its coroutine (1.1.1 audit integ read, item 1; iOS ModelCandidates.candidateList (iOS v1.2.1): "the
     * request is cancelled at the cap and when the caller is"). A blocking execute() inside withContext(IO) cannot be cancelled:
     * withTimeoutOrNull waited out OkHttp's own timeouts, so a stalled key-bearing request outlived the 15 s cap and a model
     * switch. enqueue + invokeOnCancellation { call.cancel() } closes the connection the moment the coroutine is cancelled; the
     * body is read on OkHttp's thread, where the same cancel makes the read throw. The request bytes are the caller's, unchanged.
     */
    private suspend fun <T> callCancellable(client: OkHttpClient, url: String, headers: Map<String, String>, read: (okhttp3.Response, okhttp3.Call) -> T): T =
        suspendCancellableCoroutine { cont ->
            val b = Request.Builder().url(url).get(); headers.forEach { (k, v) -> b.header(k, v) }
            val call = client.newCall(b.build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) { cont.resumeWithException(e) }
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    val r = try { response.use { read(it, call) } } catch (t: Throwable) { cont.resumeWithException(t); return }
                    cont.resume(r)
                }
            })
        }

    /**
     * A list larger than this is a list that didn't load (audit 1.1.1 A11): every entry costs a DCAP verify inside the send's
     * pending hold. The live glm-5.3-flash list is 3 entries, ~0.8 MB.
     */
    const val MAX_LIST_BYTES = 4_000_000
    /** The entry-count half of the same cap (iOS maxListedEnclaves, 6c23e9bf): over it the list counts as failed (listFailed). */
    const val MAX_LISTED_ENCLAVES = 8

    fun randomNonce(): String = ByteArray(32).also { SecureRandom().nextBytes(it) }.toHex()

    /** The attestation URL carrying a fresh random nonce, so the caller can verify its echo in report_data[32..64] (anti-replay). */
    fun attestationUrl(baseUrl: String, nonce: String, signingAlgo: String = "ecdsa", model: String? = null, includeTlsFingerprint: Boolean = false): String {
        val base = baseUrl.trimEnd('/') + "/attestation/report"
        val params = buildList {
            if (model != null) add("model=" + URLEncoder.encode(model, "UTF-8"))
            add("signing_algo=$signingAlgo"); add("nonce=$nonce")
            // The gateway's report_data then commits to its TLS key (C1): SHA256(signer ‖ fingerprint) ‖ nonce.
            if (includeTlsFingerprint) add("include_tls_fingerprint=true")
        }
        return base + "?" + params.joinToString("&")
    }

    private fun authHeaders(apiKey: String) = if (apiKey.isEmpty()) emptyMap() else mapOf("Authorization" to "Bearer $apiKey")

    /** The SDK's list request (cloud_api.rs): the gateway answers for this model, never an alias. Never drop it (requests.json attestationListRequest). */
    private const val NO_ALIASING = "x-no-aliasing"

    // MARK: - Wire envelopes (+Reports)

    /** `/v1/attestation/report`: `{ "gateway_attestation": { "intel_quote", "signing_address", "info": { "compose_hash", "os_image_hash", "tcb_info": { "mrtd", "app_compose" } } } }` */
    @Serializable data class Report(@SerialName("gateway_attestation") val gatewayAttestation: GatewayAttestation)
    @Serializable data class GatewayAttestation(@SerialName("intel_quote") val intelQuote: String? = null, val info: Info? = null, @SerialName("signing_address") val signingAddress: String? = null,
        /** The report_data the gateway advertises beside its quote (S37 B2); read untyped so an unexpected type costs only this field. */
        @SerialName("report_data") val reportDataField: kotlinx.serialization.json.JsonElement? = null,
        /** SHA-256 of the gateway certificate's SPKI, asked with include_tls_fingerprint=true (C1); untyped for the same reason. */
        @SerialName("tls_cert_fingerprint") val tlsCertFingerprintField: kotlinx.serialization.json.JsonElement? = null) {
        val tlsCertFingerprint: String? get() = (tlsCertFingerprintField as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        val reportData: String? get() = (reportDataField as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    }
    @Serializable data class Info(@SerialName("compose_hash") val composeHash: String? = null, @SerialName("os_image_hash") val osImageHash: String? = null, @SerialName("tcb_info") val tcbInfo: TcbInfo? = null)
    @Serializable data class TcbInfo(val mrtd: String? = null, @SerialName("app_compose") val appCompose: String? = null)

    /** Flat response from a direct GPU inference node. `nvidia_payload` arrives as a JSON-encoded string OR an object; both are read. */
    class GpuNodeReport(
        val arch: String?, val composeHash: String?, val composeManifest: String?, val actions: List<CmAction>,
        val signingAddress: String?, val intelQuote: String?,
        /** The model this node says it serves — verified against the requested model before any of the report's data is trusted. */
        val modelName: String?,
        /** The report_data the node advertises beside its quote (S37 B2). */
        val reportData: String? = null,
    ) {
        @Serializable data class CmAction(val action: String? = null, val file: String? = null, val commit: String? = null, val tag: String? = null, val timestamp: String? = null, @SerialName("file_sha256") val fileSha256: String? = null)
        /** The most recent compose_up action (the currently running model YAML). */
        val latestComposeUp: CmAction? get() = actions.lastOrNull { it.action == "compose_up" }
        /** Newest and previous compose_up timestamps — the operator's clock inside the signed action log. */
        val composeUpTimestamps: Pair<String?, String?> get() { val ups = actions.filter { it.action == "compose_up" }.mapNotNull { it.timestamp }; return ups.lastOrNull() to ups.getOrNull(ups.size - 2) }
        val latestModelFileHash: String? get() = latestComposeUp?.fileSha256

        companion object {
            fun decode(data: ByteArray): GpuNodeReport? {
                val o = runCatching { Json.parseToJsonElement(String(data, Charsets.UTF_8)).jsonObject }.getOrNull() ?: return null
                fun str(obj: JsonObject?, k: String) = (obj?.get(k) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                val payload = when (val p = o["nvidia_payload"]) {
                    is JsonPrimitive -> p.contentOrNull?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
                    is JsonObject -> p
                    else -> null
                }
                val info = o["info"] as? JsonObject
                val actions = (o["compose_manager_attestation"] as? JsonObject)?.get("actions")?.let { a -> runCatching { a.jsonArray.map { json.decodeFromJsonElement(CmAction.serializer(), it) } }.getOrNull() } ?: emptyList()
                return GpuNodeReport(str(payload, "arch"), str(info, "compose_hash"), str(info?.get("tcb_info") as? JsonObject, "app_compose"), actions,
                    str(o, "signing_address"), str(o, "intel_quote"), str(o, "model_name"), str(o, "report_data"))
            }
        }
    }

    /** Data extracted from a GPU inference node attestation report. */
    data class GpuNodeData(
        val arch: String?, val composeHash: String?, val composeManifest: String?, val modelFileHash: String?, val modelComposePath: String?,
        val modelComposeCommit: String?, val modelComposeTag: String?, val modelDeployedAt: String?, val modelPreviouslyDeployedAt: String?,
        val signingAddress: String?, val quoteVerification: TdxVerificationResult?, val intelQuote: String?, val nonce: String?,
        /** The node's report as it answered: the action log, its manager quote and the boot event log (NearTrustScope). */
        val report: JsonObject? = null,
        val advertisedReportData: String? = null,
    )

    /** `/v1/attestation/report?signing_algo=ed25519[&model=…]`: the current format (top-level + `all_attestations`) and the legacy `model_attestations` array. */
    @Serializable data class Ed25519Report(
        @SerialName("model_name") val modelName: String? = null, @SerialName("signing_public_key") val signingPublicKey: String? = null,
        @SerialName("intel_quote") val intelQuote: String? = null, @SerialName("nvidia_payload") val nvidiaPayload: String? = null,
        val info: NodeInfo? = null, @SerialName("all_attestations") val allAttestations: List<ModelAttestation>? = null,
        @SerialName("model_attestations") val modelAttestations: List<ModelAttestation>? = null,
    ) {
        @Serializable data class NodeInfo(@SerialName("os_image_hash") val osImageHash: String? = null)
        @Serializable data class ModelAttestation(
            @SerialName("model_name") val modelName: String? = null, @SerialName("signing_public_key") val signingPublicKey: String? = null,
            @SerialName("intel_quote") val intelQuote: String? = null, @SerialName("nvidia_payload") val nvidiaPayload: String? = null, val info: NodeInfo? = null)
        private val first get() = allAttestations?.firstOrNull() ?: modelAttestations?.firstOrNull()
        val resolvedModelName get() = modelName ?: first?.modelName
        val resolvedKey get() = signingPublicKey ?: first?.signingPublicKey
        val resolvedQuote get() = intelQuote ?: first?.intelQuote
        val resolvedNvidiaPayload get() = nvidiaPayload ?: first?.nvidiaPayload
        /** Model-node OS image hash from whichever shape arrived: flat `info.os_image_hash` or `model_attestations[0].info.os_image_hash`. */
        val resolvedOSImageHash get() = info?.osImageHash ?: first?.info?.osImageHash
    }

    /** Result of fetching the model's Ed25519 attestation data. */
    data class ModelAttestationData(val ed25519PubKey: ByteArray, val quoteVerification: TdxVerificationResult?, val gpuArch: String?, val intelQuote: String?, val nonce: String?, val nvidiaPayload: String?, val osImageHash: String?,
                                    val advertisedReportData: String? = null, val appCompose: String? = null,
                                    /** The attestation JSON's `model_name` beside the key, verbatim; the quote does not bind it (the fetch checks it against the requested id, case-blind). */
                                    val servedModel: String? = null)

    /**
     * A string field of the attestation the model leg's quote came from, never a sibling's (iOS Ed25519Report.quoteLegString
     * (iOS v1.2.1)); read untyped so an unexpected shape costs only this field, never the model leg.
     */
    fun quoteLegString(path: List<String>, data: ByteArray): String? {
        val root = runCatching { Json.parseToJsonElement(String(data, Charsets.UTF_8)).jsonObject }.getOrNull() ?: return null
        val legs = listOf(root) + listOf("all_attestations", "model_attestations").mapNotNull { (root[it] as? kotlinx.serialization.json.JsonArray)?.firstOrNull() as? JsonObject }
        val leg = legs.firstOrNull { (it["intel_quote"] as? JsonPrimitive)?.isString == true } ?: return null
        var cur: kotlinx.serialization.json.JsonElement? = leg
        for (k in path) cur = (cur as? JsonObject)?.get(k)
        return (cur as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    }

    /** Test hook (not debug-gated on Android): the model node's `os_image_hash` from a raw model-attestation body, both wire shapes. */
    fun modelOSImageHash(fromModelReport: ByteArray): String? = runCatching { json.decodeFromString(Ed25519Report.serializer(), String(fromModelReport, Charsets.UTF_8)) }.getOrNull()?.resolvedOSImageHash

    // MARK: - Fetch

    /**
     * Fetches the attestation report as three independent claims — the
     * gateway's own quote, the model node's quote + Ed25519 key, the GPU
     * node's evidence. Any leg may be missing; its fields are then null/empty.
     * Throws only when no leg produced anything. The model leg's wait is
     * BOUNDED ([modelWaitMs]): the gateway record verifies in <1s, while the
     * model endpoint can be slow (TEE cold start) or down independently.
     */
    suspend fun fetch(
        baseUrl: String, apiKey: String, model: String = "", providerID: String, gpuNodeUrl: String? = null,
        http: AttestationHttp = okHttp, gatewayHttp: AttestationHttpCapturing? = null, directBase: suspend (String) -> String? = { NearAIModelCatalog.endpointDirectory.directBase(it) },
        now: () -> Instant = { Instant.now() }, modelWaitMs: Long = 15_000, log: (String) -> Unit = {},
    // Main-safe: the report decodes and the TDX chain checks between the fetches run on VerifyWork (its scope, as
    // coroutineScope gave, for the legs' async)
    ): AttestationRecord = withContext(VerifyWork.dispatcher) {
        // Each leg's answers are noted only while a FetchLegLog is bound; otherwise `wrap` returns `http` itself.
        val legLog = FetchLegLog.current()
        val gpuHttp = LegRecordingHttp.wrap(http, VerifyLeg.GpuNode); val modelHttp = LegRecordingHttp.wrap(http, VerifyLeg.Model)
        val gatewayLegHttp = LegRecordingHttp.wrap(http, VerifyLeg.Gateway); val listHttp = LegRecordingHttp.wrap(http, VerifyLeg.EnclaveList)
        val gpuTask = gpuNodeUrl?.let { url -> async { fetchGpuData(url, apiKey, model, gpuHttp, directBase, log) } }
        val modelAttTask = if (model.isEmpty()) null else async { fetchModelAttestation(baseUrl, model, apiKey, modelHttp, directBase, log) }

        // 1.1.2: a 401/403 from the gateway or the list, asked WITH a key, is near.ai rejecting the key (AttestationFetchFailure). A keyless
        // 401 is a missing key and keeps today's path (AttestationLegIndependenceTest.gateway401DoesNotDiscardTheModelKey).
        var rejectedStatus: Int? = null
        val rejected: (Int) -> Unit = { if (AttestationFetchFailure.of(it, keyed = apiKey.isNotEmpty()) == AttestationFetchFailure.KEY_REJECTED && rejectedStatus == null) rejectedStatus = it }
        // The gateway leg rides its own capturing connection (C1), by capability. A seam with no connection captures no peer (null).
        val capturing: AttestationHttpCapturing = gatewayHttp?.let { LegRecordingHttp.wrapCapturing(it, VerifyLeg.Gateway) }
            ?: (gatewayLegHttp as? CapturingHttp)?.let { c -> { u, h -> c.getCapturingPeer(u, h) } } ?: gatewayLegHttp.uncaptured()
        // The list is asked the moment a key arrives, beside the gateway and GPU legs (backlog #52: it waited for all three, ~0.4-0.8 s
        // on the path to "allowed"). Its rejection counts only if the record adopts it below, so a list asked for a key the record
        // drops changes nothing. Written by the list task alone and read after its await. It rides listHttp, so a bound FetchLegLog
        // records it like every other leg (backlog #10 part 2; the async inherits the log from this scope).
        var listRejectedStatus: Int? = null
        val listTask = modelAttTask?.let { task -> async {
            task.await() ?: return@async null
            candidateList(baseUrl, model, apiKey, listHttp, onRejected = { if (listRejectedStatus == null) listRejectedStatus = it })
        } }
        // A list nobody adopts is cancelled (iOS `defer { listTask?.cancel() }`): no key-bearing request outlives the fetch, and the
        // scope does not wait on it.
        try {
        val gateway = fetchGatewayLeg(baseUrl, apiKey, capturing, log, onRejected = rejected)
        val gpu = gpuTask?.await()
        // Do not block the record on the model leg's full retry budget: what
        // the other legs proved is usable now; refreshAttestationIfStale refetches.
        val modelAtt = modelAttTask?.let { task -> withTimeoutOrNull(modelWaitMs) { task.await() } ?: run { task.cancel(); null } }
        log("fetch() results: gateway=${if (gateway != null) "ok" else "unavailable"}, modelAtt=${if (modelAtt != null) "key present" else "unavailable"}, gpu=${gpu != null}")

        if (gateway == null && modelAtt == null && gpu == null) {
            rejectedStatus?.let { throw AttestationKeyRejected(it) }
            throw IOException("Attestation fetch failed: no evidence from the gateway, the model node, or the GPU node")
        }

        // Every gateway field below reads through `gw`; a missing gateway must
        // leave them null/empty — never verify or report a quote it did not serve.
        val gw = gateway?.report?.gatewayAttestation
        // C3a: every enclave near.ai lists for the model holds the key the request is sealed to. Asked only once a key exists
        // to check against: a leg that gave nothing costs no extra request. Same gateway host as every attestation fetch.
        val key = modelAtt?.ed25519PubKey
        var candidates: ModelCandidates.Listed? = null
        var candidatesAsked = false
        if (model.isNotEmpty() && key != null) {
            candidatesAsked = true
            // A cancelled model leg (its 15 s cap) gives no key, so the list awaited here belongs to the key in hand.
            val listed = listTask?.await()
            listRejectedStatus?.let(rejected)
            listed?.let { (body, nonce) -> candidates = adoptCandidates(body, nonce, key) }
            legLog?.settleListFailure(listLoaded = candidates != null)
        }
        val quoteVerification = gw?.intelQuote?.takeIf { it.isNotEmpty() }?.let { runCatching { TdxQuoteVerifier.verify(it) }.getOrNull() }
        AttestationRecord(
            composeHash = gw?.info?.composeHash ?: "", mrtd = gw?.info?.tcbInfo?.mrtd ?: "", osImageHash = gw?.info?.osImageHash ?: "",
            intelQuote = gw?.intelQuote ?: "", composeManifest = gw?.info?.tcbInfo?.appCompose,
            // Prefer GPU arch from the model attestation (always available from the gateway), fall back to the direct GPU node.
            gpuArch = modelAtt?.gpuArch ?: gpu?.arch,
            gpuNodeComposeHash = gpu?.composeHash, modelFileHash = gpu?.modelFileHash,
            gpuNodeHost = if (gpu == null) null else runCatching { URI(gpuNodeUrl).host }.getOrNull(),
            signingAddress = gw?.signingAddress, gpuSigningAddress = gpu?.signingAddress, modelEd25519PubKey = modelAtt?.ed25519PubKey,
            quoteVerification = quoteVerification, gpuQuoteVerification = gpu?.quoteVerification, modelQuoteVerification = modelAtt?.quoteVerification,
            fetchedAt = now(), providerID = providerID,
            // The gateway's own report never carries the model node's hash (no `model=` param is sent); only the model leg can supply it.
            modelOSImageHash = modelAtt?.osImageHash, modelIntelQuote = modelAtt?.intelQuote, gpuIntelQuote = gpu?.intelQuote,
            gatewayNonce = gateway?.nonce, modelNonce = modelAtt?.nonce, gpuNonce = gpu?.nonce, nvidiaPayload = modelAtt?.nvidiaPayload,
            gpuNodeComposeManifest = gpu?.composeManifest, modelComposePath = gpu?.modelComposePath, modelComposeCommit = gpu?.modelComposeCommit,
            modelComposeTag = gpu?.modelComposeTag, modelDeployedAt = gpu?.modelDeployedAt, modelPreviouslyDeployedAt = gpu?.modelPreviouslyDeployedAt, model = model,
            gpuNodeReport = gpu?.report,
            // S37 B2/B3: what each leg advertises beside its quote, and the model leg's own measured compose
            gatewayAdvertisedReportData = gw?.reportData, modelAdvertisedReportData = modelAtt?.advertisedReportData, attestedModelName = modelAtt?.servedModel,
            gpuAdvertisedReportData = gpu?.advertisedReportData, modelComposeManifest = modelAtt?.appCompose,
            modelCandidates = candidates, modelCandidatesListFailed = candidatesAsked && candidates == null,
            keyRejected = rejectedStatus != null,
            // C1/C2: the gateway's TLS key beside the key of the connection that answered, and its own boot log
            gatewayTLS = gateway?.let { GatewayTLSEvidence(gw?.tlsCertFingerprint, it.peerSPKI) }, gatewayBootLog = gateway?.leg?.let(GatewayBootLog::check),
            // display only (docs/REVERIFY.md): no check or gate reads it
            fetchValues = legLog?.snapshot)
        } finally { listTask?.cancel() }
    }

    /**
     * The list within [timeoutMs]; the request is cancelled at the cap and when the caller is (a model switch), so no
     * key-bearing request outlives the fetch that asked for it (1.1.1 audit integ read, item 1; iOS
     * ModelCandidates.candidateList (iOS v1.2.1)).
     */
    suspend fun candidateList(baseUrl: String, model: String, apiKey: String, http: AttestationHttp, timeoutMs: Long = 15_000): Pair<ByteArray, String>? =
        candidateList(baseUrl, model, apiKey, http, onRejected = {}, timeoutMs = timeoutMs)

    /** The same, telling [onRejected] the status of a 401/403 answer (1.1.2, [AttestationFetchFailure.KEY_REJECTED]). */
    suspend fun candidateList(baseUrl: String, model: String, apiKey: String, http: AttestationHttp, onRejected: (Int) -> Unit, timeoutMs: Long = 15_000): Pair<ByteArray, String>? =
        withTimeoutOrNull(timeoutMs) { fetchCandidateList(baseUrl, model, apiKey, http, onRejected) }

    /**
     * The gateway's full list for [model] with a fresh nonce: up to 3 attempts, like the gateway leg (a thrown error or a 5xx
     * retries; a 4xx or an answer listing nothing is final). Null when it never came — an outage, never a verdict.
     */
    suspend fun fetchCandidateList(baseUrl: String, model: String, apiKey: String, http: AttestationHttp): Pair<ByteArray, String>? =
        fetchCandidateList(baseUrl, model, apiKey, http, onRejected = {})

    /** The same, telling [onRejected] the status of a 401/403 answer, which is final like every 4xx (1.1.2). */
    suspend fun fetchCandidateList(baseUrl: String, model: String, apiKey: String, http: AttestationHttp, onRejected: (Int) -> Unit): Pair<ByteArray, String>? {
        // The real client streams and stops at the cap; a planted-bytes seam hands back whole bodies, so the limit is checked on what it returns.
        val limited: suspend (String, Map<String, String>, Int) -> Pair<Int, ByteArray> =
            // 1.1.1 audit integ read, item 4 (iOS HTTPClient.data(for:limit:), a protocol requirement): by capability, never by identity
            if (http is LimitedHttp) { u, h, l -> http.getLimited(u, h, l) }
            else { u, h, l -> http(u, h).also { if (it.second.size > l) throw HttpBodyTooLarge() } }
        for (attempt in 0 until 3) {
            if (attempt > 0) delay(1_000L * (1 shl (attempt - 1)))
            val nonce = randomNonce()
            val (status, body) = try { limited(attestationUrl(baseUrl, nonce, "ed25519", model), authHeaders(apiKey) + (NO_ALIASING to "true"), MAX_LIST_BYTES) }
                catch (e: CancellationException) { throw e } catch (e: HttpBodyTooLarge) { return null } catch (e: Exception) { continue }
            if (status >= 500) continue
            if (status >= 400) { if (AttestationFetchFailure.of(status) == AttestationFetchFailure.KEY_REJECTED) onRejected(status); return null }
            val list = ModelCandidates.list(body)
            if (list.isEmpty() || list.size > MAX_LISTED_ENCLAVES) {
                FetchLegLog.current()?.note(if (list.isEmpty()) ListFailure.EMPTY else ListFailure.OVER8)
                return null
            }
            return body to nonce
        }
        return null
    }

    /**
     * The gateway's own attestation and the nonce it must echo, or null when
     * the gateway gave nothing usable. Up to 3 attempts (1s, 2s backoff) for
     * a thrown transport error or a 5xx; a 4xx or an undecodable body is
     * final on the first answer — retrying a 401 cannot succeed. Never throw
     * from here: a gateway failure must not discard the other legs (iOS —
     * a Mac send refused "E2EE could not be established" while the direct host
     * had ALREADY served a valid key: an answered 401's body reached the decoder,
     * and the decode error escaped with the good key).
     */
    suspend fun fetchGatewayAttestation(baseUrl: String, apiKey: String, http: AttestationHttp, log: (String) -> Unit = {}): GatewayFetch? =
        fetchGatewayLeg(baseUrl, apiKey, http.uncaptured(), log, onRejected = {})

    /** The same, telling [onRejected] the status of a 401/403 answer (1.1.2, [AttestationFetchFailure.KEY_REJECTED]). */
    suspend fun fetchGatewayAttestation(baseUrl: String, apiKey: String, http: AttestationHttp, log: (String) -> Unit = {}, onRejected: (Int) -> Unit): GatewayFetch? =
        fetchGatewayLeg(baseUrl, apiKey, http.uncaptured(), log, onRejected)

    /** A plain seam as a capturing one that captured nothing: the peer is null, and the binding then rests on the quote alone. */
    private fun AttestationHttp.uncaptured(): AttestationHttpCapturing = { u, h -> this(u, h).let { Triple(it.first, it.second, null) } }

    /** The gateway leg on [http], a connection whose leaf SPKI comes back with the answer (C1). */
    suspend fun fetchGatewayLeg(baseUrl: String, apiKey: String, http: AttestationHttpCapturing, log: (String) -> Unit = {}, onRejected: (Int) -> Unit): GatewayFetch? {
        for (attempt in 0 until 3) {
            if (attempt > 0) delay(1_000L * (1 shl (attempt - 1)))
            val nonce = randomNonce()
            val (status, data, peerSPKI) = try { http(attestationUrl(baseUrl, nonce, includeTlsFingerprint = true), authHeaders(apiKey)) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                log("Gateway fetch attempt ${attempt + 1} failed: ${e.message}"); continue
            }
            if (status >= 500) { log("Gateway fetch attempt ${attempt + 1} HTTP $status: server error"); continue }
            if (status >= 400) {
                log("Gateway fetch HTTP $status: no gateway attestation")
                if (AttestationFetchFailure.of(status) == AttestationFetchFailure.KEY_REJECTED) onRejected(status)
                return null
            }
            val report = runCatching { json.decodeFromString(Report.serializer(), String(data, Charsets.UTF_8)) }.getOrNull()
                ?: run { log("Gateway fetch HTTP $status: decode failed"); return null }
            val leg = runCatching { Json.parseToJsonElement(String(data, Charsets.UTF_8)).jsonObject["gateway_attestation"] as? JsonObject }.getOrNull()
            return GatewayFetch(report, nonce, peerSPKI, leg)
        }
        log("Gateway attestation unavailable after 3 attempt(s)")
        return null
    }

    fun adoptCandidates(body: ByteArray, nonce: String, sealedKey: ByteArray): ModelCandidates.Listed? = ModelCandidates.enclaves(body, nonce, sealedKey)

    /** One answered gateway leg: the decoded report, its nonce, the leaf SPKI of the connection that served it, and the leg's raw JSON (for C2's boot log). */
    class GatewayFetch(val report: Report, val nonce: String, val peerSPKI: String?, val leg: JsonObject?)

    /** The shape ConfidentialSession.Services.fetchRecord takes. */
    fun recordFetcher(http: AttestationHttp = okHttp, log: (String) -> Unit = {}): suspend (String, String, String, String, String) -> AttestationRecord =
        { baseUrl, apiKey, model, providerID, gpuNodeUrl -> fetch(baseUrl, apiKey, model, providerID, gpuNodeUrl.ifEmpty { null }, http = http, log = log) }

    // MARK: - The model Ed25519 race (+Model)

    /**
     * Fetches the model's Ed25519 E2EE key + TDX attestation, racing the
     * documented sources and returning the first VALID attestation: the direct
     * completions host (the host *is* the model — no DB-backed resolution) and
     * the gateway (`?model=`) as a concurrent fallback. A fast failure never
     * beats a slower success. The winner's own nonce is returned.
     */
    suspend fun fetchModelAttestation(
        baseUrl: String, model: String, apiKey: String, http: AttestationHttp, directBase: suspend (String) -> String?, log: (String) -> Unit = {},
    ): ModelAttestationData? {
        val sources = directSources(model, directBase)
        return firstSuccess(sources.map { src -> suspend { fetchModelAttestation(src.base, false, model, apiKey, if (src.authoritative) 8 else 1, src.label, http, log) } } +
            listOf(suspend { fetchModelAttestation(baseUrl, true, model, apiKey, 8, "gateway", http, log) }))
    }

    data class DirectSource(val base: String, val label: String, val authoritative: Boolean)

    /** The direct hosts to try for [model], most-trusted first: the endpoints directory, else best-effort candidates derived from the id — all gated by the model_name check. */
    suspend fun directSources(model: String, directBase: suspend (String) -> String?): List<DirectSource> {
        directBase(model)?.let { return listOf(DirectSource(it, "direct", true)) }
        return derivedDirectHostSlugs(model).map { slug -> DirectSource("https://$slug.completions.near.ai/v1", "direct?$slug", false) }
    }

    /** One model-attestation source: the retry loop against a single endpoint. The response's `model_name` must be `expectedModel`; a missing, empty or other name gives no key, so E2EE never binds to the wrong model. */
    suspend fun fetchModelAttestation(
        endpoint: String, includeModelParam: Boolean, expectedModel: String, apiKey: String, maxAttempts: Int, label: String, http: AttestationHttp, log: (String) -> Unit = {},
    ): ModelAttestationData? {
        val nonce = randomNonce()
        val url = attestationUrl(endpoint, nonce, "ed25519", if (includeModelParam) expectedModel else null)
        for (attempt in 0 until maxOf(1, maxAttempts)) {
            if (!currentCoroutineContext().isActive) return null
            if (attempt > 0) { delay(minOf(2_000L * (1L shl minOf(attempt - 1, 3)), 8_000L)); if (!currentCoroutineContext().isActive) return null }
            val (status, data) = try { http(url, authHeaders(apiKey)) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                log("[$label] model attestation attempt ${attempt + 1}: network request failed"); continue
            }
            if (status >= 500) { log("[$label] model attestation attempt ${attempt + 1} HTTP $status: server error"); continue }
            // Retry taxonomy, shared with fetchGatewayAttestation: a thrown transport error or a 5xx is retried; a 4xx
            // is final — a 401 cannot succeed on retry. A 2xx without a key yet (TEE cold start) stays transient.
            if (status >= 400) { log("[$label] model attestation HTTP $status: no attestation from this source"); return null }
            val report = runCatching { json.decodeFromString(Ed25519Report.serializer(), String(data, Charsets.UTF_8)) }.getOrNull()
            if (report == null) { log("[$label] model attestation attempt ${attempt + 1} HTTP $status: decode failed"); continue }
            // A host serving another model is rejected at once: E2EE would encrypt to the wrong model's key. (near.ai's direct hosts can be
            // repurposed — a stale mapping is a live example — so this gate is what makes hardcoded and derived hosts alike safe.)
            val served = report.resolvedModelName.orEmpty()
            if (served.isNotEmpty() && !served.equals(expectedModel, ignoreCase = true)) { log("[$label] model attestation: host serves $served, expected $expectedModel — rejected"); return null }
            val hex = report.resolvedKey
            if (hex == null) { log("[$label] model attestation attempt ${attempt + 1} HTTP $status: signing_public_key missing"); continue }
            // A key with no model name proves nothing about which model holds it (sendgate.json modelNameRule, 0.9.3; iOS). The host
            // answered, so this is not retried. The GPU leg's nil-name pass is unchanged: it feeds NVIDIA and provenance, never the key.
            if (served.isEmpty()) { log("[$label] model attestation: no model_name beside the key, expected $expectedModel — rejected"); return null }
            val keyData = hex.hexToBytesOrNull()?.takeIf { it.size == 32 }
            if (keyData == null) { log("[$label] model attestation attempt ${attempt + 1}: invalid key hex"); continue }
            val quoteVerification = report.resolvedQuote?.let { runCatching { TdxQuoteVerifier.verify(it) }.getOrNull() }
            val gpuArch = report.resolvedNvidiaPayload?.let { p -> runCatching { (Json.parseToJsonElement(p).jsonObject["arch"] as? JsonPrimitive)?.contentOrNull }.getOrNull() }
            quoteVerification?.let { qv ->
                val bound = qv.measurements.reportData.size >= 32 && qv.measurements.reportData.copyOfRange(0, 32).contentEquals(keyData)
                log("[$label] model attestation: quote ${if (qv.isVerified) "verified" else "FAILED"}, key bound: $bound, gpu: ${gpuArch ?: "nil"}")
            }
            return ModelAttestationData(keyData, quoteVerification, gpuArch, report.resolvedQuote, nonce, report.resolvedNvidiaPayload, report.resolvedOSImageHash,
                advertisedReportData = quoteLegString(listOf("report_data"), data), appCompose = quoteLegString(listOf("info", "tcb_info", "app_compose"), data),
                servedModel = served)
        }
        log("[$label] model attestation: Ed25519 key unavailable after ${maxOf(1, maxAttempts)} attempt(s)")
        return null
    }

    /** Awaits the first task to produce a non-null value, then cancels the rest. A task that finishes with null does not win. Null only if all fail. */
    suspend fun <T : Any> firstSuccess(tasks: List<suspend () -> T?>): T? = coroutineScope {
        if (tasks.isEmpty()) return@coroutineScope null
        val results = Channel<T?>(tasks.size)
        val jobs = tasks.map { t -> launch { results.send(try { t() } catch (e: CancellationException) { null } catch (_: Exception) { null }) } }
        var winner: T? = null
        for (i in tasks.indices) { val v = results.receive(); if (v != null) { winner = v; break } }
        jobs.forEach { it.cancel() }
        winner
    }

    // MARK: - GPU node (+GPU)

    /** An older node with no signing_address: the address lives in the first 20 bytes of report_data. */
    private fun addressFromReportData(quoteHex: String?): String? {
        val quote = quoteHex?.let { runCatching { QuoteParser.parseHex(it) }.getOrNull() } ?: return null
        val rd = quote.body.reportData
        if (rd.size < 20 || rd.copyOfRange(0, 20).all { it == 0.toByte() }) return null
        return "0x" + rd.copyOfRange(0, 20).toHex()
    }

    /** Fetches GPU attestation data from a direct model inference node. Retries up to 3 times (1s, 2s, 4s) to handle cold-start delays. */
    suspend fun fetchGpuData(nodeUrl: String, apiKey: String, expectedModel: String, http: AttestationHttp, directBase: suspend (String) -> String?, log: (String) -> Unit = {}): GpuNodeData? {
        for (attempt in 0 until 3) {
            if (attempt > 0) delay(1_000L * (1 shl (attempt - 1)))
            val nonce = randomNonce()
            val (status, data) = try { http(attestationUrl(nodeUrl, nonce), authHeaders(apiKey)) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                log("GPU fetch attempt ${attempt + 1} failed for ${host(nodeUrl)}: ${e.message}"); continue
            }
            // Same taxonomy as the gateway and model legs. Check the status BEFORE decoding: every field of
            // GpuNodeReport is optional, so an error body decodes cleanly into empty "evidence".
            if (status >= 500) { log("GPU fetch attempt ${attempt + 1} HTTP $status: server error"); continue }
            if (status >= 400) { log("GPU fetch HTTP $status: no GPU attestation"); return null }
            val report = GpuNodeReport.decode(data)
            if (report == null) { log("GPU fetch attempt ${attempt + 1} HTTP $status — decode failed"); continue }
            // Reject a misrouted node before trusting anything in the report. A retry re-rolls the load balancer; if every attempt
            // misroutes, null leaves the model-layer fields empty (honest) rather than displaying another model's attested stack.
            if (report.modelName != null && !report.modelName.equals(expectedModel, ignoreCase = true)) {
                val servedHost = directBase(report.modelName)?.let(::host); val expectedHost = directBase(expectedModel)?.let(::host)
                if (!gpuReportServesExpectedModel(report.modelName, expectedModel, expectedHost, servedHost)) {
                    log("GPU node ${host(nodeUrl)} attempt ${attempt + 1} serves ${report.modelName}, expected $expectedModel — rejected (misrouted node)"); continue
                }
            }
            val gpuQuoteVerification = report.intelQuote?.let { runCatching { TdxQuoteVerifier.verify(it) }.getOrNull() }
            val resolvedAddr = report.signingAddress ?: addressFromReportData(report.intelQuote)
            val (latest, previous) = report.composeUpTimestamps
            return GpuNodeData(report.arch, report.composeHash, report.composeManifest, report.latestModelFileHash, report.latestComposeUp?.file,
                report.latestComposeUp?.commit, report.latestComposeUp?.tag, latest, previous, resolvedAddr, gpuQuoteVerification, report.intelQuote, nonce,
                runCatching { Json.parseToJsonElement(String(data, Charsets.UTF_8)).jsonObject }.getOrNull(), advertisedReportData = report.reportData)
        }
        return null
    }

    private fun host(url: String): String = runCatching { URI(url).host }.getOrNull() ?: url

    // MARK: - Routing (+Routing)

    /**
     * Whether a GPU node report may be trusted for [expected], given the model
     * the node says it serves and where the directory maps that served id.
     * Rules: no expectation, or the node doesn't say → accept; case-insensitive
     * id match → accept; served id is a directory ALIAS of the expected one
     * (both resolve to the SAME host) → accept; anything else → misrouted, reject.
     *
     * The alias check compares the served host to the EXPECTED model's host,
     * NOT to whatever host we happened to query: a fallback that landed on a
     * different model's host would otherwise let that model authenticate itself.
     */
    fun gpuReportServesExpectedModel(served: String?, expected: String, expectedModelHost: String?, servedModelHost: String?): Boolean {
        if (expected.isEmpty() || served.isNullOrEmpty()) return true
        if (served.equals(expected, ignoreCase = true)) return true
        if (expectedModelHost != null && servedModelHost != null && expectedModelHost == servedModelHost) return true
        return false
    }

    /** Best-effort direct-host slug candidates from a model id: `zai-org/GLM-5.1-FP8` → `glm-5-1`, `Qwen/Qwen3.5-122B-A10B` → `qwen35-122b`. The model_name check picks the right one. */
    fun derivedDirectHostSlugs(model: String): List<String> {
        val name = (model.split('/').lastOrNull { it.isNotEmpty() } ?: model).lowercase()
        val base = name.replace(Regex("(-fp8|-fp16|-bf16|-int8|-int4|-a\\d+b|-\\d{4})+$"), "")
        val slugs = ArrayList<String>()
        for (variant in listOf(base.replace(".", "-"), base.replace(".", ""), base)) {
            val slug = variant.filter { it.isLetterOrDigit() || it == '-' }
            if (slug.isNotEmpty() && slug !in slugs) slugs.add(slug)
        }
        return slugs
    }
}

/** Everything a TEE-attested request needs beyond the plain provider config. */
class TeeContext(
    val baseUrl: String,
    val model: String,
    val apiKey: String,
    val attestation: AttestationRecord,
    /** Direct GPU node URL for re-fetching attestation on signing key rotation. */
    val gpuNodeUrl: String?,
    /** E2EE peer; null when the model has no Ed25519 public key (or it converts to a low-order point). */
    val e2eePeer: E2EEPeer?,
) {
    /** near.ai only, set by `ConfidentialSession.currentTeeContext`: where a sealed request arms its model (iOS). */
    var sealedModels: SealedModels? = null

    /** The transport calls this as a sealed request goes to the network; never for a plain one (TIER_DOWNGRADE.md rule 1). */
    fun noteSealedRequest() { sealedModels?.arm(model) }

    companion object {
        /**
         * Derives the context for one attested request. Completions are routed
         * through the gateway, which generates and stores ECDSA signatures;
         * direct GPU-node URLs do not reliably sign.
         */
        fun from(provider: Provider, apiKey: String, attestation: AttestationRecord, log: (String) -> Unit = {}): TeeContext? {
            val gwBase = provider.openAIBaseUrl ?: return null
            val peer = attestation.modelEd25519PubKey?.let { key ->
                try { E2EEPeer(key) } catch (e: Exception) { log("[E2EE] peer creation failed: $e"); null }
            }
            return TeeContext(gwBase, provider.model, apiKey, attestation, provider.directGPUNodeUrl, peer)
        }
    }
}
