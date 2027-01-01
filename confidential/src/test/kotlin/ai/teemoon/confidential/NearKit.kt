// A stand-in near.ai for the fetch's tests. The answers are near.ai's own, recorded on 2026-11-19 (the gateway's report with its TLS key; the
// list for glm-5.3-flash, three Intel TDX enclaves), and near.ai's SDK decodes and checks them for real, at the nonces they were recorded
// with. One thing is stood in, because Intel's collateral for these quotes was not recorded: Intel's verdict, given by teemoon's own check
// of the quote's signature and certificate chain. Nothing here touches the network.
package ai.teemoon.confidential

import ai.near.inference.AttestationClient
import ai.near.inference.AttestationReport
import ai.near.inference.AttestationVerifier
import ai.near.inference.AuthenticatedQuote
import ai.near.inference.VerifiedEnvelope
import ai.near.inference.VerifierFailure
import ai.near.inference.verifier.RuntimeMeasurements
import ai.near.inference.verifier.VerifierException
import ai.near.inference.ClientBinding
import ai.near.inference.ErrorCode
import ai.near.inference.FixedIntelQuote
import ai.near.inference.HttpHeaders
import ai.near.inference.NearAIException
import ai.near.inference.SdkEnvironment
import ai.near.inference.TransportRequest
import ai.near.inference.crypto.Entropy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonObject
import java.util.Collections

internal object NearKit {
    /** A gateway's report with one digest of its boot log changed. */
    fun otherBootLog(leg: JsonObject): JsonObject {
        val info = leg.getValue("info").jsonObject
        val served = info.getValue("tcb_info"); val tcb = (served as? JsonObject) ?: Json.parseToJsonElement((served as JsonPrimitive).content).jsonObject
        val log = tcb.getValue("event_log").let { if (it is JsonPrimitive) Json.parseToJsonElement(it.content) else it } as JsonArray
        val at = log.indexOfLast { (it.jsonObject["imr"] as? JsonPrimitive)?.content == "3" }
        val event = JsonObject(log[at].jsonObject + ("digest" to JsonPrimitive("ab".repeat(48))) + ("event_payload" to JsonPrimitive("abab")))
        val edited = JsonObject(tcb + ("event_log" to JsonArray(log.toMutableList().also { it[at] = event })))
        return JsonObject(leg + ("info" to JsonObject(info + ("tcb_info" to if (served is JsonObject) edited else JsonPrimitive(edited.toString())))))
    }

    const val GATEWAY = "https://cloud-api.near.ai/v1"
    const val NODE = "https://node.invalid/v1"
    const val MODEL = "z-ai/glm-5.3-flash"
    val list: LiveCandidates.Capture by lazy { LiveCandidates.load() }
    val gateway: LiveGatewayTLS.Capture by lazy { LiveGatewayTLS.load() }

    /** Intel's verdict on a quote, stood in: teemoon's own check of its signature and chain, "up to date". */
    fun intel(quote: String): FixedIntelQuote {
        val v = runCatching { TdxQuoteVerifier.verify(quote) }.getOrNull()?.takeIf { it.isVerified } ?: throw NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED)
        val body = QuoteParser.parseHex(quote).body
        return FixedIntelQuote.of("UpToDate", emptyList(), false, v.measurements.reportData, v.measurements.mrConfigId, body.rtmr3)
    }
    fun intelUnreachable() = NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, mapOf("service" to "intel_pcs", "collateral" to "tcb_info", "reason" to "unreachable"), isRetryable = true)

    /**
     * The SDK over stand-ins: [intel] for a quote, and for an SEV-SNP report [amd], a check of teemoon's own shape (AMD's real one over the
     * day's certificates, SnpSynth's for a report rebuilt from a recorded one, or an answer by hand). Null: the SDK's own AMD check.
     */
    class Verifier(env: SdkEnvironment, intel: suspend (String) -> FixedIntelQuote, amd: SnpHardwareCheck? = null) : ReportVerifier {
        // what the app does around the SDK is the app's own here too
        private val app = ReportVerifier.Sdk(env) { report, seen -> AttestationVerifier.withFixed(env,
            fixedIntel = { quote -> intel(quote).also { if (quote == report.intelQuote) seen.tdx = signed(report).tdx } },
            fixedEnvelope = amd?.let { check -> { r, _ -> envelope(r, check).also { seen.snp = signed(r).snp } } }) }
        override suspend fun gateway(report: AttestationReport, binding: ClientBinding) = app.gateway(report, binding)
        override suspend fun model(report: AttestationReport, binding: ClientBinding) = app.model(report, binding)
        override suspend fun unlikeTeemoons(evidence: SnpEvidence): SnpAuth? = ReportVerifier.Sdk(SdkEnvironment()).unlikeTeemoons(evidence)
    }

    /** What a report's hardware signed, read off its bytes: for a stand-in that answers for the SDK. */
    fun signed(report: AttestationReport): SeenHardware =
        if (report.intelQuote.isNotEmpty()) QuoteParser.parseHex(report.intelQuote).body.let { SeenHardware(tdx = SeenHardware.Tdx(it.reportData, it.mrConfigId, it.rtmr3)) }
        else SnpEvidence.decode(report.dstackAttestation).report.let { SeenHardware(snp = SeenHardware.Snp(it.reportData, it.hostData, it.measurement)) }

    private suspend fun envelope(report: AttestationReport, check: SnpHardwareCheck): VerifiedEnvelope {
        fun collateral(reason: String) = NearAIException(ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE, mapOf("service" to "amd_kds", "collateral" to "vcek", "reason" to reason) + if (reason == "busy") mapOf("retryAfterMs" to AMD_WAIT_MS) else emptyMap(), isRetryable = true)
        val evidence = SnpEvidence.decode(report.dstackAttestation)
        val proof = when (val auth = check.check(evidence, AmdFixtures.CAPTURED_AT)) {
            is SnpAuth.Verified -> auth.proof
            is SnpAuth.Failed -> throw NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED, cause = VerifierException.Rejected("invalid SNP report signature"))
            is SnpAuth.Unreachable -> throw collateral("unreachable")
            is SnpAuth.Busy -> throw collateral("busy")
            is SnpAuth.CollateralUnusable -> throw collateral("body_too_large")
            is SnpAuth.Fault -> throw NearAIException.verifierFailure(VerifierFailure.entries.first())
            is SnpAuth.RevocationUnchecked -> throw NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED, cause = VerifierException.Rejected("AMD CRL outside validity period"))
        }
        val r = evidence.report
        // the SDK makes a quote from its own verifier's claims alone; a stand-in's is put together field by field, through its private constructor
        val quote = AuthenticatedQuote::class.java.declaredConstructors.first { it.parameterCount == 6 }.apply { isAccessible = true }
            .newInstance("UpToDate", emptyList<String>(), r.reportData, ByteArray(0), ByteArray(0), null) as AuthenticatedQuote
        val measured = try { proof.deployment(evidence.attestationHex, report.appCompose) } catch (e: SnpException) { throw NearAIException(ErrorCode.MEASUREMENT_APP_COMPOSE_MRCONFIGID_MISMATCH, cause = e) }
        return VerifiedEnvelope.of(quote, RuntimeMeasurements(composeHash = measured.composeHash, snpLaunchMeasurement = measured.launchMeasurement, osImageHash = measured.osImageHash))
    }

    /** [entry] as near.ai would list it for [nonce]: what the SDK holds to the request's nonce beside the hardware's own copy. */
    fun askedWith(entry: JsonObject, nonce: String): JsonObject {
        val payload = (entry["nvidia_payload"] as? JsonPrimitive)?.takeIf { it.isString }?.let { Json.parseToJsonElement(it.content).jsonObject }
        return JsonObject(entry + ("request_nonce" to JsonPrimitive(nonce)) + if (payload == null) emptyMap() else mapOf("nvidia_payload" to JsonPrimitive(JsonObject(payload + ("nonce" to JsonPrimitive(nonce))).toString())))
    }

    /** The SDK's client, asking with the recorded nonces. */
    fun asking(gatewayNonce: String = gateway.nonce, listNonce: String = list.nonce): (NearSdk.Leg, String?, String, SdkEnvironment) -> AttestationClient = { leg, key, base, e ->
        AttestationClient.withEntropy(key, base, HttpHeaders(), e, Entropy { (if (leg == NearSdk.Leg.GATEWAY) gatewayNonce else listNonce).hexToBytes() }) }

    /** teemoon's [NearReports], asking with the recorded nonces. [clock]: the two clocks a verified gateway's hour is read on, in ms. */
    fun reports(gatewayNonce: String = gateway.nonce, listNonce: String = list.nonce, env: () -> SdkEnvironment = { SdkEnvironment() }, clock: () -> Long = { 0 }, amd: SnpHardwareCheck? = null,
                intel: suspend (String) -> FixedIntelQuote = ::intel) =
        NearReports(env, log = { if (System.getenv("NEARKIT_LOG") != null) println(it) }, client = asking(gatewayNonce, listNonce),
            bootClockMs = clock, wallClockMs = clock, verifier = { Verifier(it, intel, amd) })

    /** One request near.ai saw. */
    class Ask(val leg: String, val url: String, val headers: Map<String, String>, /** The TLS key its connection was held to. */ val pin: String? = null) {
        val keyed: Boolean get() = headers.keys.any { it.equals("Authorization", ignoreCase = true) }
        override fun toString() = if (keyed) "$leg+key" else leg
    }

    /**
     * near.ai. [answer] says what each request gets (status, body), given how many of its kind came before; a throw is a dropped connection.
     * [peer]: the TLS key the connection shows, read at each request, so a pin to another key is refused before the request is seen.
     * [listFirst]: the gateway answers once the list was asked for. The two are asked at once, and here a gateway can answer and verify before
     * the other request has begun, which then rightly carries the key; no real one can.
     */
    class Near(var peer: () -> String? = { gateway.peerSPKI }, private val listFirst: Boolean = false, var answer: suspend (Ask, Int) -> Pair<Int, ByteArray> = { ask, _ -> answers(ask) }) {
        val asks: MutableList<Ask> = Collections.synchronizedList(ArrayList())
        /** Requests that never went out: the certificate was not the pin. */
        val refused: MutableList<Ask> = Collections.synchronizedList(ArrayList())
        fun legs(): List<String> = synchronized(asks) { asks.map { it.toString() } }
        fun count(leg: String) = synchronized(asks) { asks.count { it.leg == leg } }
        fun forgetAsks() { asks.clear(); postQuantumAsks.clear() }

        val postQuantumAsks: MutableList<Ask> = Collections.synchronizedList(ArrayList())
        var postQuantum: suspend (Ask) -> Pair<Int, ByteArray> = { NOT_OFFERED }

        private suspend fun take(url: String, headers: Map<String, String>, pin: String? = null): Pair<Int, ByteArray> {
            if (!url.startsWith(NODE) && "signing_algo=ml-dsa-65" in url) return Ask("post-quantum list", url, headers, pin).also { postQuantumAsks += it }.let { postQuantum(it) }
            val ask = Ask(when { url.startsWith(NODE) -> "node"; "signing_algo=ed25519" in url -> "list"; else -> "gateway" }, url, headers, pin)
            val before = synchronized(asks) { asks.count { it.leg == ask.leg }.also { asks += ask } }
            if (listFirst && ask.leg == "gateway") while (count("list") == 0 && postQuantumAsks.isEmpty()) kotlinx.coroutines.delay(1)
            return answer(ask, before)
        }
        val http: AttestationHttp = { url, headers -> take(url, headers) }
        val transport: (VerifyLeg, FetchLegLog?) -> ai.near.inference.HttpTransport = { _, _ -> object : ai.near.inference.HttpTransport {
            override suspend fun stream(request: TransportRequest) = error("nothing here streams")
            override suspend fun send(request: TransportRequest): ai.near.inference.TransportResponse {
                val pin = request.pinnedSpkiSha256?.toHex(); val key = peer()
                if (pin != null && pin != key) { refused += Ask("list", request.url, request.headers.associate { it.first to it.second }); throw NearAIException(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH) }
                return SeamTransport { u, h -> take(u, h, pin).let { Triple(it.first, it.second, key) } }.send(TransportRequest(request.method, request.url, request.headers, request.body, request.timeout, request.maxResponseBytes, null))
            }
        } }
    }

    val NOT_OFFERED = 400 to """{"error":{"message":"key_mode is not supported for this model","type":"invalid_request_error","param":"key_mode","code":null}}""".toByteArray()

    fun answers(ask: Ask): Pair<Int, ByteArray> = when (ask.leg) { "gateway" -> 200 to gateway.body; "list" -> 200 to list.body; else -> 404 to ByteArray(0) }

    /** The wait a busy AMD names here. */
    const val AMD_WAIT_MS = 12_000

    /** The recorded list with [edit] made to its entries. */
    fun listBody(edit: (MutableList<JsonObject>) -> Unit): ByteArray = JsonObject(mapOf("model_attestations" to JsonArray(list.list.toMutableList().also(edit)))).toString().toByteArray()

    fun behindTheGateway(base: String, http: AttestationHttp): AttestationHttpCapturing = { url, headers ->
        val own = url.startsWith("$base/attestation/report") && "model=" !in url
        (if (own) 200 to gateway.body else http(url, headers)).let { Triple(it.first, it.second, gateway.peerSPKI) }
    }

    suspend fun fetch(near: Near, reports: NearReports = reports(), key: String = "sk", model: String = MODEL, node: String? = null, log: (String) -> Unit = { if (System.getenv("NEARKIT_LOG") != null) println(it) }): AttestationRecord =
        AttestationService.fetch(GATEWAY, key, model, "id", node, http = near.http, directBase = { NODE }, reports = reports, transport = near.transport, log = log)
}
