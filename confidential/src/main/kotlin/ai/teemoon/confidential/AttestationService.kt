// android leads (docs/SDK_ADOPTION.md, step 5, 2026-12-22; iOS port pending (1.2.2)): the gateway's report and near.ai's list are fetched and
//        verified by near.ai's shared SDK (NearReports.kt). The separate request for the model's key, raced over the direct host and the
//        gateway, is gone: the key comes from the list, and from a report that verified. What stays here is the order of a fetch, the
//        direct node's own leg, the record it makes, and the context a request is sealed with.
// ports: teemoon/Confidential/AttestationService+GPU.swift (iOS v1.3.2; status before decode; a 4xx is final), (iOS port pending (1.2.2); cause 5:
//        the GPU leg's failure kind); Inference/HTTPClient.swift (iOS port pending (1.2.2); a fresh client per fetch)
//        teemoon/Confidential/AttestationService.swift (iOS v1.3.2; fetch: independent legs; only a blackout throws)
//        (each leg's answers noted while a FetchLegLog is bound)
//        teemoon/Confidential/AttestationService+Model.swift (iOS v1.2.1; sendgate 0.9.3 modelNameRule: a key with a missing or empty
//        model_name gives no key; another model's name is rejected)
//        teemoon/Confidential/AttestationService+Routing.swift (iOS v1.3.2)
//        teemoon/Inference/ConfidentialLanguageModel.swift (iOS v1.3.2; TEEContext only; sealedModels + noteSealedRequest (iOS v1.3.2))
//
// Orchestrates the near.ai remote attestation report: wire envelopes, host
// routing, the GPU node fetch, and the model Ed25519 race. The resulting data
// model is AttestationRecord. The network is a seam ([AttestationHttp]) so
// every path here runs offline under test.
package ai.teemoon.confidential

import ai.teemoon.providers.NearKeyWire
import ai.teemoon.providers.TeemoonHttp

import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.selects.select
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
import ai.near.inference.HttpTransport
import ai.near.inference.okhttp.OkHttpTransport
import java.net.URI
import java.security.SecureRandom
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.io.IOException
import java.net.URLEncoder

/**
 * [AttestationHttp] for a request that goes out on a FRESH connection, whose leaf SPKI hash (hex) comes back as the third
 * value: the gateway leg's TLS evidence. A seam with no connection returns null for the peer.
 */
typealias AttestationHttpCapturing = suspend (url: String, headers: Map<String, String>) -> Triple<Int, ByteArray, String?>
/** GET [url] with [headers] → (status, body). Throws on transport failure. */
typealias AttestationHttp = suspend (url: String, headers: Map<String, String>) -> Pair<Int, ByteArray>

/** A body that passed its limit while it streamed (iOS HTTPBodyTooLarge). */
class HttpBodyTooLarge : IOException("body past its limit")

/**
 * Why a near.ai attestation or enclave-list fetch gave nothing. A 401/403 to a request that carried a key
 * is the key, not the enclaves: near.ai refuses a wrong one, and the send then asked "couldn't load near.ai's list of enclaves … retry
 * verification", which could never pass with the same key. To a request without one it says nothing about the key (the reports are served to
 * anyone, 2026-12-22). Everything else (a 5xx, a 404, a thrown transport error) is UNAVAILABLE and keeps that ask.
 * A typed value, never a string match on a message, so the iOS mapping lines up case for case.
 */
enum class AttestationFetchFailure {
    KEY_REJECTED, UNAVAILABLE;

    companion object {
        fun of(status: Int): AttestationFetchFailure = if (status == 401 || status == 403) KEY_REJECTED else UNAVAILABLE
        /** iOS AttestationFetchFailure(status:keyed:) (iOS v1.3.2): only a request that carried a key can have it rejected; a keyless 401 is unavailable. */
        fun of(status: Int, keyed: Boolean): AttestationFetchFailure = if (keyed) of(status) else UNAVAILABLE
        fun of(error: Throwable): AttestationFetchFailure = if (error is AttestationKeyRejected) KEY_REJECTED else UNAVAILABLE
    }
}

/** fetch() had no evidence from any leg, and near.ai rejected the key on the gateway or the list ([AttestationFetchFailure.KEY_REJECTED]). */
class AttestationKeyRejected(val status: Int) : IOException("near.ai rejected the api key (HTTP $status)")

object AttestationService {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Test seams: where a fetch's pool is evicted and a call is cancelled, so a test can see the thread. Production: OkHttp's own. */
    internal var evictPool: (okhttp3.ConnectionPool) -> Unit = { it.evictAll() }
    internal var cancelCall: (okhttp3.Call) -> Unit = { it.cancel() }

    private val liveClient: OkHttpClient by lazy { TeemoonHttp.builder().callTimeout(15, TimeUnit.SECONDS).build() }   // lazy: class-init OkHttp fails under layoutlib (see EndpointDirectory.liveClient)

    /** The production client of the direct node's leg: plain GETs over one OkHttp client. No redirect, and no key ([NearKeyWire.noKeyToNear]). */
    class OkHttpAttestation(private val client: () -> OkHttpClient) : suspend (String, Map<String, String>) -> Pair<Int, ByteArray> {
        // LegConnectionTap.forCall() is null outside a recorded attestation fetch: the client is then the one it always was.
        override suspend fun invoke(url: String, headers: Map<String, String>): Pair<Int, ByteArray> =
            callCancellable(LegConnectionTap.client(client(), LegConnectionTap.forCall()).newBuilder().addInterceptor(NearKeyWire.noKeyToNear).followRedirects(false).followSslRedirects(false).build(), url, headers) { resp, _ -> resp.code to resp.body.bytes() }
    }

    val okHttp: AttestationHttp = OkHttpAttestation { liveClient }

    /**
     * One attestation fetch's HTTP: the client its legs share, and what ends it. [close] runs when the fetch
     * ends, success, failure or cancel alike.
     */
    class FetchHttp(val http: AttestationHttp, /** What near.ai's SDK asks one leg's reports over: a client of its own, so the gateway's certificate is the one that answered. */
                    val reports: (VerifyLeg, FetchLegLog?) -> HttpTransport = { _, _ -> SeamTransport(http.uncaptured()) }, private val onClose: () -> Unit = {}) : java.io.Closeable {
        override fun close() = onClose()
    }

    /**
     * A client for ONE attestation fetch (iOS port pending (1.2.2)): [base]'s settings (the cleartext gate, the key-header
     * guard, the 15 s call cap) over a connection pool of its own, evicted when the fetch closes it.
     *
     * Why: one pooled client carried every attestation fetch, and OkHttp hands a new request to an idle kept-alive connection to the
     * same host. A near.ai replica that stopped answering kept the connection every retry, every re-verify and every return rode, so
     * "couldn't reach the attestation server" stayed until a relaunch dropped the pool. A fresh pool dials again, so the load balancer
     * picks again. The SDK's two legs, the gateway's report and the list, dial their own ([OkHttpTransport] keeps a pool per instance and per
     * pin; its idle connections close by themselves). The chat client is untouched: its pool is the chat's alone.
     */
    fun openFetchHttp(base: OkHttpClient): FetchHttp {
        val pool = okhttp3.ConnectionPool()
        val client = base.newBuilder().connectionPool(pool).build()
        val reports = { leg: VerifyLeg, log: FetchLegLog? -> OkHttpTransport(if (log == null) base else base.newBuilder().eventListener(LegConnectionTap(log, leg)).build()) }
        return FetchHttp(OkHttpAttestation { client }, reports) { evictPool(pool) }
    }

    /** The production fetch client, opened once per record fetch ([recordFetcher]). */
    val liveFetchHttp: () -> FetchHttp = { openFetchHttp(liveClient) }

    /**
     * One GET that ends WITH its coroutine (1.1.1 audit integ read, item 1; iOS ModelCandidates.candidateList (iOS v1.3.2): "the
     * request is cancelled at the cap and when the caller is"). A blocking execute() inside withContext(IO) cannot be cancelled:
     * withTimeoutOrNull waited out OkHttp's own timeouts, so a stalled key-bearing request outlived the 15 s cap and a model
     * switch. enqueue + invokeOnCancellation { call.cancel() } closes the connection the moment the coroutine is cancelled; the
     * body is read on OkHttp's thread, where the same cancel makes the read throw. The request bytes are the caller's, unchanged.
     */
    private suspend fun <T> callCancellable(client: OkHttpClient, url: String, headers: Map<String, String>, read: (okhttp3.Response, okhttp3.Call) -> T): T {
        // a refused answer's retry hint, noted for the leg that asked ([RetryHint]); read on the callback's thread
        var hint: RetryAfter = RetryAfter.Absent
        val answer = suspendCancellableCoroutine { cont ->
            val b = Request.Builder().url(url).get(); headers.forEach { (k, v) -> b.header(k, v) }
            val call = client.newCall(b.build())
            // A model switch cancels from the main thread, and OkHttp's cancel can close the connection's socket. It is
            // handed to IO at once; the coroutine is already cancelled, so a reply that lands meanwhile is dropped (its body closed by use).
            cont.invokeOnCancellation { Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext, Runnable { cancelCall(call) }) }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) { cont.resumeWithException(e) }
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    if (response.code in RETRYABLE_4XX) hint = RetryAfter.read(response.header("Retry-After-Ms"), response.header("Retry-After"), System.currentTimeMillis())
                    val r = try { response.use { read(it, call) } } catch (t: Throwable) { cont.resumeWithException(t); return }
                    cont.resume(r)
                }
            })
        }
        RetryHint.note(hint)
        return answer
    }

    /**
     * A list larger than this is a list that didn't load (audit 1.1.1 A11): every entry costs a DCAP verify inside the send's
     * pending hold. The live glm-5.3-flash list is 3 entries, ~0.8 MB.
     */
    const val MAX_LIST_BYTES = 4_000_000
    /**
     * The retry hint a near.ai attestation leg waits for only when shorter (a hint of exactly 15 s was
     * waited, and can't finish inside them either): the list's and the model leg's own caps are 15 s, so a wait this long can't land
     * inside them. This long or longer, or over two minutes ([RetryAfter.TooLong]): final, as before.
     */
    const val MAX_HINTED_WAIT_MS = 15_000L
    /** The refusals a near.ai attestation leg retries: request timeout, too early, too many requests. Any other 4xx is final. */
    val RETRYABLE_4XX = setOf(408, 425, 429)

    /**
     * The wait before retrying a refused attestation answer, or null when [status] is final (near.ai's inference SDK,
     * go/api.go get and go/retry.go responseRetryDelay, read 2026-12-19): 408, 425 and 429 are retried after their hint, or the leg's
     * own backoff ([backoffMs]) when they name none; a hint over [MAX_HINTED_WAIT_MS] or over two minutes, one that is there but
     * unreadable, and every other 4xx, are final, as every 4xx was. A leg asks only when it has an attempt left, so its last answer ends it as before.
     */
    fun hintedRetryWait(status: Int, hint: RetryAfter, backoffMs: Long): Long? {
        if (status !in RETRYABLE_4XX) return null
        // a hint that is there but unreadable is final, as upstream reads it and as AMD's legs do (as
        // upstream does); before, it took the leg's own backoff
        return when (hint) { is RetryAfter.Delay -> hint.ms.takeIf { it < MAX_HINTED_WAIT_MS }; RetryAfter.Absent -> backoffMs; RetryAfter.TooLong, RetryAfter.Unreadable -> null }
    }
    /** The entry-count half of the same cap (iOS maxListedEnclaves, 6c23e9bf): over it the list counts as failed (listFailed). */
    const val MAX_LISTED_ENCLAVES = 8

    fun randomNonce(): String = ByteArray(32).also { SecureRandom().nextBytes(it) }.toHex()

    /** The attestation URL carrying a fresh random nonce, so the caller can verify its echo in report_data[32..64] (anti-replay). */
    fun attestationUrl(baseUrl: String, nonce: String, signingAlgo: String = "ecdsa", model: String? = null, includeTlsFingerprint: Boolean = false): String {
        val base = baseUrl.trimEnd('/') + "/attestation/report"
        val params = buildList {
            if (model != null) add("model=" + URLEncoder.encode(model, "UTF-8"))
            add("signing_algo=$signingAlgo"); add("nonce=$nonce")
            // The gateway's report_data then commits to its TLS key: SHA256(signer ‖ fingerprint) ‖ nonce.
            if (includeTlsFingerprint) add("include_tls_fingerprint=true")
        }
        return base + "?" + params.joinToString("&")
    }

    // MARK: - Wire envelopes (+Reports)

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

    // MARK: - Fetch

    /**
     * Fetches what near.ai says about the gateway and every enclave it lists for the model, and what the direct node says of itself, as
     * independent claims, and makes the record of it. Each part may be missing; its fields are then null or empty. Throws only when no part
     * gave anything.
     *
     * The order (docs/SDK_ADOPTION.md, section 3.1): the gateway's report, the list and the direct node are asked at once. When the list
     * lands its GPU evidence is announced ([FetchLinks.onList]), so NVIDIA is asked beside the rest, and every entry is checked at once. The
     * record is made when the gateway's and every listed report's own check have ended; NVIDIA's answers are never waited for here.
     */
    suspend fun fetch(
        baseUrl: String, apiKey: String, model: String = "", providerID: String, gpuNodeUrl: String? = null,
        http: AttestationHttp = okHttp, gatewayHttp: AttestationHttpCapturing? = null, directBase: suspend (String) -> String? = { NearAIModelCatalog.endpointDirectory.directBase(it) },
        now: () -> Instant = { Instant.now() }, log: (String) -> Unit = {}, snp: SnpHardwareCheck? = snpHardware,
        reports: NearReports = this.reports, transport: ((VerifyLeg, FetchLegLog?) -> HttpTransport)? = null,
    // Main-safe: every decode and check runs off the caller's thread (its scope, as coroutineScope gave, for the legs' async)
    ): AttestationRecord = withContext(Dispatchers.Default) {
        // Each leg's answers are noted only while a FetchLegLog is bound; otherwise nothing is wrapped.
        val legLog = FetchLegLog.current(); val front = AppFront.current(); val links = FetchLinks.current(); val askedAt = now()
        val over = transport ?: { _, _ -> SeamTransport(gatewayHttp ?: http.uncaptured()) }
        fun leg(leg: VerifyLeg): HttpTransport = TimedTransport(over(leg, legLog)).let { if (legLog == null) it else RecordingTransport(it, leg, legLog) }
        // why the GPU leg gave no report: written by the GPU task alone, read after its await
        var gpuFailure: GpuLegFailure? = null
        val asksNode = gpuNodeUrl != null || links?.nodeHost != null
        // The node's leg, when an SEV-SNP guest answered it (1.2.2), checked under AMD's signature for what its TDX quote would bind: the ECDSA
        // address, twelve zero bytes, its nonce. Beside the other checks, not after them: a chip AMD is asked about can take seconds.
        suspend fun node(asked: Pair<String, GpuNodeData?>) = Triple(asked.first, asked.second, asked.second?.let { gpu -> gpu.report?.let {
            CheckTimes.timed("the node's own report checked") { snpLeg(it, nodeBinding(gpu.signingAddress), gpu.nonce.orEmpty(), snp, now().epochSecond) } } })
        val gpuTask = if (!asksNode) null else async {
            val url = gpuNodeUrl ?: links?.nodeHost?.invoke() ?: return@async null
            val timedHttp: AttestationHttp = { u, h -> CheckTimes.timed("request ${CheckTimes.host(u)}") { http(u, h) } }
            val gpuHttp = LegRecordingHttp.wrap(timedHttp, VerifyLeg.GpuNode)
            suspend fun ask(host: String) = host to front.leg({ it == null && gpuFailure is GpuLegFailure.Unreachable }) { gpuFailure = null; fetchGpuData(host, model, gpuHttp, directBase, log, onFailure = { gpuFailure = it }) }
            // started on a saved directory copy: when the directory names another host first, the node is asked there instead
            val first = async { ask(url) }
            val moved = links?.movedHost?.let { m -> async { m() } }
            val host = moved?.let { select { first.onAwait { null }; it.onAwait { h -> h } } }
            node(if (host == null) { moved?.cancel(); first.await() } else { first.cancel(); ask(host) })
        }
        val gatewayTask = async { front.leg({ it == null || it.check.unanswered }) { reports.gateway(baseUrl, leg(VerifyLeg.Gateway)) } }
        val listTask = if (model.isEmpty()) null else async {
            front.leg({ it is NearReports.Listed.None && it.unanswered }) {
                withTimeoutOrNull(LIST_MS) { reports.list(baseUrl, model, apiKey, leg(VerifyLeg.EnclaveList), links?.onList, confirmOver = TimedTransport(over(VerifyLeg.EnclaveList, legLog))) { gatewayTask.await()?.keyPin } }
                    ?: NearReports.Listed.None(true)
            }
        }
        val checksTask = listTask?.let { task -> async {
            val list = task.await() as? NearReports.Listed.Given ?: return@async null
            list to list.reports.map { report -> async { front.leg({ it.unanswered }) { reports.check(report, list.binding) } } }.awaitAll()
        } }

        val gateway = gatewayTask.await()
        val (nodeUrl, gpu, gpuSnp) = gpuTask?.await() ?: Triple(gpuNodeUrl, null, null)
        val (list, ended) = checksTask?.await() ?: (null to emptyList())
        // The node's leg may have got from AMD, after the list's checks ended, what one of them was refused.
        val checks = if (list == null) ended else reports.again(list, ended)
        // near.ai rejecting the key is read on the request that carried it, to a verified gateway: never on a keyless one
        val rejectedStatus = (listTask?.await() as? NearReports.Listed.KeyRejected)?.status
        log("fetch() results: gateway=${gateway?.check ?: "unavailable"}, list=${list?.entries?.size ?: "unavailable"}, gpu=${gpu != null}")

        if (gateway == null && list == null && gpu == null) {
            rejectedStatus?.let { throw AttestationKeyRejected(it) }
            throw IOException("Attestation fetch failed: no evidence from the gateway, the model node, or the GPU node")
        }

        // Every gateway field below reads through `gw`; a missing gateway must
        // leave them null/empty — never verify or report a quote it did not serve.
        val gw = gateway?.leg?.let(::Leg)
        // C3a: every enclave near.ai lists for the model holds the key a request is sealed to; the key is the list's own, and only for the model asked for
        val listKey = list?.let { ModelCandidates.sealedKey(it.entries, model, it.encryption) ?: run { log("[list] no key for $model beside its reports"); null } }
        val candidates = if (list == null || listKey == null) null else ModelCandidates.enclaves(list.entries, list.nonce, listKey, model, if (snp == null) null else emptyMap(), checks)
        legLog?.settleListFailure(listLoaded = list != null)
        // The entry whose quote, compose and evidence the record carries as the model's: the read enclave's own, else one that passed, else the first.
        val readID = gpu?.report?.let { r -> Rtmr3Replay.instanceID(r, Leg(r).str("intel_quote")) } ?: gpuSnp?.instanceId
        val at = candidates?.enclaves?.let { es -> es.indexOfFirst { readID != null && it.instanceID == readID && it.result == ModelCandidates.Result.Clean }.takeIf { it >= 0 }
            ?: es.indexOfFirst { it.result == ModelCandidates.Result.Clean }.takeIf { it >= 0 } ?: 0 }
        val chosen = at?.let { candidates.enclaves[it] }; val entry = at?.let { Leg(list!!.entries[it]) }
        val key = if (listKey?.encryption == NearEncryption.POST_QUANTUM) chosen?.sealedKey else listKey
        val keyReportData = if (chosen == null || key == null) null else ModelCandidates.reportData(list!!.entries[at], key, model, list.nonce)
        val modelSnp = chosen?.snp?.let { auth -> ModelCandidates.snpLeg(list!!.entries[at], key?.takeIf { it.encryption == NearEncryption.TODAY }?.id?.hexToBytesOrNull(), list.nonce, auth,
            keyReportData.takeIf { key?.encryption == NearEncryption.POST_QUANTUM }) }
        fun parsed(quote: String?) = quote?.takeIf { it.isNotEmpty() }?.let { runCatching { TdxQuoteVerifier.verify(it) }.getOrNull() }
        AttestationRecord(
            composeHash = gw?.info("compose_hash") ?: "", mrtd = gw?.tcb?.str("mrtd") ?: "", osImageHash = gw?.info("os_image_hash") ?: "",
            intelQuote = gw?.str("intel_quote") ?: "", composeManifest = gw?.tcb?.str("app_compose"),
            // Prefer GPU arch from the model attestation (always available from the gateway), fall back to the direct GPU node.
            gpuArch = chosen?.nvidiaPayload?.let(::arch) ?: gpu?.arch,
            gpuNodeComposeHash = gpu?.composeHash, modelFileHash = gpu?.modelFileHash,
            gpuNodeHost = if (gpu == null) null else runCatching { URI(nodeUrl).host }.getOrNull(),
            signingAddress = gw?.str("signing_address"), gpuSigningAddress = gpu?.signingAddress, sealedKey = key, modelKeyReportData = keyReportData,
            // an SNP leg in the shape the gates read ([SnpLeg.verification]): verified only when every SNP check held
            quoteVerification = parsed(gw?.str("intel_quote")), gpuQuoteVerification = gpu?.quoteVerification ?: gpuSnp?.verification,
            modelQuoteVerification = parsed(chosen?.quoteHex) ?: modelSnp?.verification, modelSnp = modelSnp, gpuSnp = gpuSnp,
            fetchedAt = askedAt, providerID = providerID,
            // The gateway's own report never carries the model node's hash; only a listed report can supply it.
            modelOSImageHash = entry?.info("os_image_hash"), modelIntelQuote = chosen?.quoteHex?.takeIf { it.isNotEmpty() }, gpuIntelQuote = gpu?.intelQuote,
            gatewayNonce = gateway?.nonce, modelNonce = list?.nonce?.takeIf { chosen != null }, gpuNonce = gpu?.nonce, nvidiaPayload = chosen?.nvidiaPayload,
            gpuNodeComposeManifest = gpu?.composeManifest, modelComposePath = gpu?.modelComposePath, modelComposeCommit = gpu?.modelComposeCommit,
            modelComposeTag = gpu?.modelComposeTag, modelDeployedAt = gpu?.modelDeployedAt, modelPreviouslyDeployedAt = gpu?.modelPreviouslyDeployedAt, model = model,
            gpuNodeReport = gpu?.report,
            // kept for the record's readers; the gate reads readReportUnreached whatever the kind
            gpuNodeFailure = if (asksNode && gpu == null) gpuFailure ?: GpuLegFailure.Unreachable else null,
            // S37 B2/B3: what each leg advertises beside its quote, and the listed report's own measured compose
            gatewayAdvertisedReportData = gw?.str("report_data"), modelAdvertisedReportData = chosen?.advertisedReportData, attestedModelName = entry?.str("model_name"),
            gpuAdvertisedReportData = gpu?.advertisedReportData, modelComposeManifest = entry?.tcb?.str("app_compose"),
            modelCandidates = candidates, modelCandidatesListFailed = model.isNotEmpty() && list == null,
            keyRejected = rejectedStatus != null,
            // C1/C2: the gateway's TLS key beside the key of the connection that answered, and its own boot log
            gatewayTLS = gateway?.takeIf { it.leg != null }?.let { GatewayTLSEvidence(gw?.str("tls_cert_fingerprint"), it.peerSpki) }, gatewayBootLog = gateway?.leg?.let { GatewayBootLog.check(it, gateway.check) },
            gatewayCheck = gateway?.check, modelCheck = chosen?.check,
            // display only (docs/REVERIFY.md): no check or gate reads it
            fetchValues = legLog?.snapshot)
    }

    /** A report's JSON as served, read for display and for teemoon's own checks: an unexpected type costs that field alone. */
    private class Leg(private val o: JsonObject) {
        fun str(k: String): String? = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        private val info = o["info"] as? JsonObject
        fun info(k: String): String? = info?.let(::Leg)?.str(k)
        val tcb: Leg? get() = when (val t = info?.get("tcb_info")) {
            is JsonObject -> Leg(t)
            is JsonPrimitive -> t.contentOrNull?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }?.let(::Leg)
            else -> null
        }
    }

    private fun arch(payload: String): String? = runCatching { (Json.parseToJsonElement(payload).jsonObject["arch"] as? JsonPrimitive)?.contentOrNull }.getOrNull()

    /** How long the list may take, its retries and its wait for a verified gateway included. Over it there is no list. */
    const val LIST_MS = 30_000L

    /** The process's near.ai reports. AppState puts the app's own here at launch; tests plant theirs. */
    var reports: NearReports
        get() = plantedReports ?: NearSdkHardware.inMemory.reports   // read late: class-init OkHttp fails under layoutlib, as [liveClient]
        set(value) { plantedReports = value }
    @Volatile private var plantedReports: NearReports? = null

    /** A plain seam as a capturing one that captured nothing: the peer is null, and the binding then rests on the quote alone. */
    private fun AttestationHttp.uncaptured(): AttestationHttpCapturing = { u, h -> this(u, h).let { Triple(it.first, it.second, null) } }

    /**
     * One read leg's SEV-SNP report, asked about and checked ([ModelCandidates.snpLeg]); null when the leg carries a TDX quote or no
     * SNP report, or no check is wired. [bound]: what the first 32 bytes of its report_data must be.
     */
    suspend fun snpLeg(leg: JsonObject, bound: ByteArray?, nonceHex: String, check: SnpHardwareCheck?, nowSecs: Long): SnpLeg? {
        if (check == null) return null
        val hex = ModelCandidates.snpEvidenceHex(leg) ?: return null
        val auth = runCatching { SnpEvidence.decode(hex) }.fold({ check.check(it, nowSecs) }, { SnpAuth.Failed(it.message ?: "invalid dstack attestation") })
            // verify_deployment asked here, interruptibly, for the compose this leg serves; checkSnp reads the answer
            .withDeployment(ModelCandidates.snpCompose(leg))
        return ModelCandidates.snpLeg(leg, bound, nonceHex, auth)
    }

    /** What the node leg's report_data starts with: the 20-byte ECDSA address, then twelve zero bytes. Null for anything else. */
    fun nodeBinding(signingAddress: String?): ByteArray? =
        signingAddress?.removePrefix("0x")?.hexToBytesOrNull()?.takeIf { it.size == 20 }?.let { it + ByteArray(12) }

    /** What the TLS leg's report_data starts with: sha256(signing address ‖ the certificate's key fingerprint). Null when either is not hex. */
    fun tlsBinding(signingAddress: String?, fingerprintHex: String?): ByteArray? {
        val address = signingAddress?.removePrefix("0x")?.hexToBytesOrNull() ?: return null
        val fingerprint = fingerprintHex?.hexToBytesOrNull() ?: return null
        return java.security.MessageDigest.getInstance("SHA-256").digest(address + fingerprint)
    }

    /**
     * The check of an SEV-SNP report against AMD's key server: switched ON. The app replaces
     * it at launch with the same check keeping its certificates across launches (AppState); tests plant their own. Null wires no
     * check: an SEV-SNP report is then not read, and its enclave stays blocked as one with no Intel TDX quote.
     */
    @Volatile var snpHardware: SnpHardwareCheck? = SnpHardwareCheck { evidence, nowSecs -> NearSdkHardware.inMemory.amd.check(evidence, nowSecs) }

    /**
     * The shape ConfidentialSession.Services.fetchRecord takes. Main-safe, open to close: the session calls it from the app's main
     * scope.
     *
     * Android-only (threading only, nothing verified or asked differs): the fetch's own client is opened, used and CLOSED on
     * [Dispatchers.IO]. Closing it evicts its pool ([openFetchHttp]), and evicting closes the TLS sockets the legs left idle: a
     * close_notify write, which Android counts as network. `use` ran that close in the caller's context, the main thread, so every
     * fetch on a phone ended in NetworkOnMainThreadException (OkHttp's closeQuietly rethrows a RuntimeException), and the record every
     * leg had verified was replaced by "Attestation fetch failed" and "can't verify". A failure still fails: once fetch returned a
     * record, a close that throws is logged and the record stands; a fetch that throws still closes its pool and throws its own
     * failure, the close's riding along as suppressed.
     */
    fun recordFetcher(http: AttestationHttp? = null, log: (String) -> Unit = {}, openHttp: () -> FetchHttp = liveFetchHttp): suspend (String, String, String, String, String) -> AttestationRecord =
        { baseUrl, apiKey, model, providerID, gpuNodeUrl ->
            // a saved key that is not one key goes nowhere: it is the rejected key it would be
            if (apiKey.isNotBlank() && !ai.teemoon.providers.CredentialHeaders.isSendable(apiKey.trim())) throw AttestationKeyRejected(401)
            // A planted seam is the caller's to manage; otherwise this fetch's own client, closed when the fetch ends.
            if (http != null) fetch(baseUrl, apiKey, model, providerID, gpuNodeUrl.ifEmpty { null }, http = http, log = log)
            else withContext(Dispatchers.IO) {
                val transport = openHttp()
                val record = try { fetch(baseUrl, apiKey, model, providerID, gpuNodeUrl.ifEmpty { null }, http = transport.http, log = log, transport = transport.reports) }
                catch (e: Throwable) {
                    // the fetch's own failure stands (fail closed); a close that also throws rides along, never in its place
                    runCatching { transport.close() }.exceptionOrNull()?.let(e::addSuppressed)
                    throw e
                }
                // a record every leg answered stands: the pool's eviction is housekeeping, never evidence
                try { transport.close() } catch (e: Exception) { log("[attest] closing the fetch's connections failed after a record: $e") }
                record
            }
        }

    // MARK: - GPU node (+GPU)

    /** An older node with no signing_address: the address lives in the first 20 bytes of report_data. */
    private fun addressFromReportData(quoteHex: String?): String? {
        val quote = quoteHex?.let { runCatching { QuoteParser.parseHex(it) }.getOrNull() } ?: return null
        val rd = quote.body.reportData
        if (rd.size < 20 || rd.copyOfRange(0, 20).all { it == 0.toByte() }) return null
        return "0x" + rd.copyOfRange(0, 20).toHex()
    }

    /**
     * Fetches GPU attestation data from a direct model inference node, without the API key: the node answers anyone (measured 2026-12-22 and 23),
     * and nothing has verified it when it is asked (rule). Retries up to 3 times (1s, 2s, 4s) to handle cold-start delays.
     */
    suspend fun fetchGpuData(nodeUrl: String, expectedModel: String, http: AttestationHttp, directBase: suspend (String) -> String?, log: (String) -> Unit = {},
                             onFailure: (GpuLegFailure) -> Unit = {}): GpuNodeData? {
        // The last try's kind: a 4xx ends at once as rejected; otherwise what the last try met.
        var failure: GpuLegFailure = GpuLegFailure.Unreachable
        var hintedWait: Long? = null
        for (attempt in 0 until 3) {
            if (attempt > 0) delay(hintedWait ?: (1_000L * (1 shl (attempt - 1))))
            hintedWait = null
            val nonce = randomNonce()
            val (answer, hint) = try { RetryHint.hinted { http(attestationUrl(nodeUrl, nonce), emptyMap()) } } catch (e: CancellationException) { throw e } catch (e: Exception) {
                log("GPU fetch attempt ${attempt + 1} failed for ${host(nodeUrl)}: ${e.message}"); failure = GpuLegFailure.Unreachable; continue
            }
            val (status, data) = answer
            // 408/425/429 with an attempt left: retried after its hint
            if (attempt < 2) hintedRetryWait(status, hint, 1_000L shl attempt)?.let { log("GPU fetch attempt ${attempt + 1} HTTP $status: retrying in ${it}ms"); hintedWait = it; continue }
            // Same taxonomy as the gateway and model legs. Check the status BEFORE decoding: every field of
            // GpuNodeReport is optional, so an error body decodes cleanly into empty "evidence".
            if (status >= 500) { log("GPU fetch attempt ${attempt + 1} HTTP $status: server error"); failure = GpuLegFailure.Unreachable; continue }
            if (status >= 400) { log("GPU fetch HTTP $status: no GPU attestation"); onFailure(GpuLegFailure.Rejected(status)); return null }
            val report = GpuNodeReport.decode(data)
            if (report == null) { log("GPU fetch attempt ${attempt + 1} HTTP $status — decode failed"); failure = GpuLegFailure.Unreachable; continue }
            // Reject a misrouted node before trusting anything in the report. A retry re-rolls the load balancer; if every attempt
            // misroutes, null leaves the model-layer fields empty (honest) rather than displaying another model's attested stack.
            if (report.modelName != null && !report.modelName.equals(expectedModel, ignoreCase = true)) {
                val servedHost = directBase(report.modelName)?.let(::host); val expectedHost = directBase(expectedModel)?.let(::host)
                if (!gpuReportServesExpectedModel(report.modelName, expectedModel, expectedHost, servedHost)) {
                    log("GPU node ${host(nodeUrl)} attempt ${attempt + 1} serves ${report.modelName}, expected $expectedModel — rejected (misrouted node)")
                    failure = GpuLegFailure.Misrouted; continue
                }
            }
            val gpuQuoteVerification = report.intelQuote?.let { runCatching { TdxQuoteVerifier.verify(it) }.getOrNull() }
            val resolvedAddr = report.signingAddress ?: addressFromReportData(report.intelQuote)
            val (latest, previous) = report.composeUpTimestamps
            return GpuNodeData(report.arch, report.composeHash, report.composeManifest, report.latestModelFileHash, report.latestComposeUp?.file,
                report.latestComposeUp?.commit, report.latestComposeUp?.tag, latest, previous, resolvedAddr, gpuQuoteVerification, report.intelQuote, nonce,
                runCatching { Json.parseToJsonElement(String(data, Charsets.UTF_8)).jsonObject }.getOrNull(), advertisedReportData = report.reportData)
        }
        onFailure(failure)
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

}

/** Everything a TEE-attested request needs beyond the plain provider config. */
/**
 * A request refused where it is sealed ([TeeContext.refusalAtSeal]): the gate stopped holding between its last read and the seal.
 * [afterARequest] false: the turn's first request, so nothing was sent. True: an earlier request of the turn did leave.
 */
class SealRevoked(val reason: String, val afterARequest: Boolean) : java.io.IOException(reason)

class TeeContext(
    val baseUrl: String,
    val model: String,
    val apiKey: String,
    val attestation: AttestationRecord,
    /** Direct GPU node URL for re-fetching attestation on signing key rotation. */
    val gpuNodeUrl: String?,
    /** What the turn is sealed to: the record's verified key; null when there is none that can be sealed to ([E2EEPeer.of]). */
    val e2eePeer: E2EEPeer?,
) {
    /** near.ai only, set by `ConfidentialSession.currentTeeContext`: where a sealed request arms its model (iOS). */
    var sealedModels: SealedModels? = null

    /** The saved setup this context was derived for (its id), so a sealed request marks the setup as well as the model (1.2.2). */
    var setupID: String? = null

    /** The transport calls this as a sealed request goes to the network; never for a plain one (TIER_DOWNGRADE.md rule 1). */
    fun noteSealedRequest() { sealedModels?.arm(model, setupID) }

    // Word left for the thread that seals (1.2.2, android leads; iOS port pending (1.2.2)). The gate is read on the main thread and the
    // request is built and sealed on an IO thread a few milliseconds later; the session cannot be read from there. The turn's owner
    // watches the session and writes here; the transport reads here, last thing before the request is handed to the network.
    // Volatile fields of this one turn's context: no lock, no wait. A title's context is marked the same way until its request leaves.

    /** A request of this turn has been handed to the network (set by the transport; carried to the context a later round is sealed with). */
    @Volatile var requestLeft = false
        private set
    /** Before the first request: why the gate no longer lets this context's send out (the refusal to show). Nothing was sent. */
    @Volatile var revokedBecause: String? = null
    /** After a request left: a hard failure since, which stops the turn's next request (the hard block's message). */
    @Volatile var stoppedBecause: String? = null
    /**
     * The same for one try after "near.ai is busy" (TLA+ busy-retry): a try is held to all a first send is, so a check that began or a soft
     * change stops it too, where it does not stop a running turn. The owner clears it before the turn's next round.
     */
    @Volatile var tryStoppedBecause: String? = null

    /** The transport's last read before a request is handed to the network: non-null refuses it. */
    fun refusalAtSeal(): SealRevoked? = if (requestLeft) (stoppedBecause ?: tryStoppedBecause)?.let { SealRevoked(it, afterARequest = true) } else revokedBecause?.let { SealRevoked(it, afterARequest = false) }

    /**
     * The owner's whole gate, asked for this request once its connection is up: up to 15 s have passed since the gate was read, and what only the clock changes
     * (a record past its hour) or what stops no running turn (a soft change) leaves no word above. The argument: a request of the turn had left before this one.
     * Called on the connection's own thread; it may wait for the main thread there. Null lets the request go.
     */
    @Volatile var atTheConnection: ((earlier: Boolean) -> String?)? = null

    /**
     * Read once more on the request's own connection, before its first byte ([NearWire.Departures]): a stop that landed since the request was
     * handed over, then the gate itself ([atTheConnection]). [earlier]: a request of the turn had left before this one; without one, nothing was sent.
     */
    fun refusalBeforeTheFirstByte(earlier: Boolean): SealRevoked? =
        (stoppedBecause ?: tryStoppedBecause ?: atTheConnection?.invoke(earlier))?.let { SealRevoked(it, afterARequest = earlier) }

    var staleKeys = StaleKeys()

    /** The transport hands a request to the network. */
    fun noteRequestLeaves() { requestLeft = true }

    companion object {
        /**
         * Derives the context for one attested request. Completions are routed
         * through the gateway, which generates and stores ECDSA signatures;
         * direct GPU-node URLs do not reliably sign.
         */
        fun from(provider: Provider, apiKey: String, attestation: AttestationRecord, log: (String) -> Unit = {}): TeeContext? {
            val gwBase = provider.openAIBaseUrl ?: return null
            val peer = E2EEPeer.of(attestation)
            if (peer == null && attestation.sealedKey != null) log("[E2EE] the record's key has no verified report to seal with")
            return TeeContext(gwBase, provider.model, apiKey, attestation, provider.directGPUNodeUrl, peer)
        }
    }
}
