// ports: teemoon/Confidential/GatewayTLS.swift (iOS v1.2.0; GatewayTLSEvidence, GatewayTLSBinding, GatewayBootLog, PeerSPKICapture) and
//        (iOS v1.2.0; GatewayPinRefused, GatewayPin, TEEContext.pinnedFingerprint)
// docs/NEARAI_SDK_C.md C1, C1b, C2; inference-sdk 9cc67f72 attestation_gateway.py; TLA+ GatewayPin (iOS release/1.1.1; its rows are not yet in docs/TLA_MAPPING.md, see STATE.md).
//
// (iOS release/1.1.1 only, never on a shipped iOS line; on Android from 549e6415, brought to 1.2.0 on fix/120-gateway-pin.
// iOS is rebuilding the chat-path pin for 1.2.0; align to its spec and kit when they land.)
//
// The gateway's attested TLS key and boot log. Pure: the fetch supplies the evidence, the session reads the verdict.
//
// WHERE THE PIN COMES FROM. Never a constant, never a list shipped in the app. It is the gateway attestation's own
// `gateway_attestation.tls_cert_fingerprint` (SHA-256 of its certificate's SPKI), asked for with include_tls_fingerprint=true
// on the gateway leg (AttestationService.fetchGatewayLeg, the same gateway host every attestation fetch already uses), and
// it becomes a pin ONLY when [GatewayTLSBinding.check] says Bound: the leg's TDX quote's report_data[0:32] is
// SHA256(signing_address ‖ fingerprint), and the fingerprint equals the leaf SPKI of the connection that served the leg
// when that was captured. The quote itself is the record's (TdxQuoteVerifier; DCAP judges it as before). The pin lives as
// long as its record: a refusal marks the record for refetch (ConfidentialSession.gatewayPinRefused), and the next record's
// fingerprint is a new pin (GatewayPin.session), never a re-pinned old one.
package ai.teemoon.confidential

import ai.teemoon.providers.TeemoonHttp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.IOException
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicInteger

/** What the gateway leg said about its TLS key, and the key of the connection that answered. */
data class GatewayTLSEvidence(
    /** `gateway_attestation.tls_cert_fingerprint`: SHA-256 of the certificate's SPKI, hex. null when the leg omitted it. */
    val fingerprint: String?,
    /** SHA-256 of the SPKI of the leaf that served the leg, hex. null when teemoon could not capture it. */
    val peerSPKI: String?,
)

sealed interface GatewayTLSBinding {
    data object Bound : GatewayTLSBinding
    data class Mismatch(val why: Why) : GatewayTLSBinding

    /** [rawValue] is Swift's case name: conformance tls.json's `gateway` cases (kit 0.7.2) name the outcomes "bound" and "mismatch:<rawValue>". */
    enum class Why(val rawValue: String) {
        FINGERPRINT_ABSENT("fingerprintAbsent"), FINGERPRINT_MALFORMED("fingerprintMalformed"), NOT_IN_REPORT_DATA("notInReportData"), PEER_DIFFERS("peerDiffers")
    }

    /** The kit's outcome string for this result. */
    val outcome: String get() = if (this is Mismatch) "mismatch:${why.rawValue}" else "bound"

    companion object {
        /** Approved 2026-11-18 (review card gateway-pin-mismatch). */
        const val REASON_LINE = "near.ai's gateway certificate doesn't match its attestation."

        /**
         * report_data[0:32] must be SHA256(signer ‖ fingerprint), and the fingerprint must be the peer's when the peer
         * was captured. Never accept on the peer alone: anyone can name the key of the connection they serve.
         *
         * A peer that was NOT captured (a seam with no connection, a handshake that exposed no leaf) is Bound on the quote
         * binding alone. That is the 1.2.0 rule (iOS's NEARAI_SDK_C.md rule 2, amended for 1.2.0: no soft couldn't-check here):
         * the capture on the attestation leg is only a cross-check, and the real check is the send-time pin
         * ([GatewayPin.Session.guard]), which refuses every chat and signature request whose leaf is not this fingerprint
         * before a byte of it is written.
         */
        fun check(reportData: ByteArray, signingAddress: String?, fingerprintHex: String?, peerSPKIHex: String?): GatewayTLSBinding {
            val fpHex = fingerprintHex?.removePrefix("0x") ?: return Mismatch(Why.FINGERPRINT_ABSENT)
            val fp = fpHex.hexToBytesOrNull()?.takeIf { it.size == 32 } ?: return Mismatch(Why.FINGERPRINT_MALFORMED)
            val addr = (signingAddress?.removePrefix("0x") ?: "").hexToBytesOrNull()
            if (addr == null || addr.size != 20 || reportData.size < 32 ||
                !reportData.copyOfRange(0, 32).contentEquals(MessageDigest.getInstance("SHA-256").digest(addr + fp))) return Mismatch(Why.NOT_IN_REPORT_DATA)
            if (peerSPKIHex != null && !peerSPKIHex.equals(fp.toHex(), ignoreCase = true)) return Mismatch(Why.PEER_DIFFERS)
            return Bound
        }
    }
}

/** C2: the gateway leg's boot event log against its own quote's RTMR3, as the model node's is checked. */
object GatewayBootLog {
    /** Approved 2026-11-18 (card gateway-pin-mismatch): the model node's banner names the model; this one names the gateway. */
    const val REASON_LINE = "the boot event log doesn't match the gateway's hardware quote."

    /** Reads only `info.tcb_info.event_log`, the list the quote proves; the leg's top-level `event_log` string differs. */
    fun check(leg: JsonObject): BootLogReplay {
        val quoteHex = (leg["intel_quote"] as? JsonPrimitive)?.contentOrNull ?: return BootLogReplay.Absent
        if (runCatching { QuoteParser.parseHex(quoteHex) }.isFailure) return BootLogReplay.Absent
        val info = leg["info"] as? JsonObject
        val tcb = when (val t = info?.get("tcb_info")) {
            is JsonObject -> t
            is JsonPrimitive -> t.contentOrNull?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
            else -> null
        }
        val osImage = (info?.get("os_image_hash") as? JsonPrimitive)?.contentOrNull
        return NearTrustScope.bootLogReplay(tcb, quoteHex, osImage)
    }
}

/** A chat request's pin failed: nothing was sent (TLA+ GatewayPin Send's refused branch). Never a hard verdict. */
class GatewayPinRefused : IOException("the gateway's certificate is outside its attested pin") {
    companion object {
        /** Approved 2026-11-18 (review card gateway-pin-mismatch). */
        const val USER_MESSAGE = "near.ai's gateway presented a certificate its attestation doesn't cover, so nothing was sent. send again to recheck."
    }
}

/**
 * The chat connection pinned to the gateway's attested key (C1b). CA and hostname checks stay on; the pin is on top.
 *
 * HOW, on OkHttp (iOS does it in a URLSession challenge delegate). OkHttp's CertificatePinner cannot express this: it pins
 * a host to a fixed list and gives no "system trust FIRST, then the pin" order and no count of refusals (the pin here is
 * the key the attestation just named, not a constant, and a refusal must be told apart from an ordinary TLS failure so the
 * turn reads "nothing was sent" and the record is refetched). A TrustManager wrapper could do it but would have to
 * re-implement hostname checking's ordering and sees refusals mid-handshake as SSL errors. A NETWORK interceptor runs
 * after the connection is up, so OkHttp's own trust evaluation (the system CAs) and hostname verification have ALREADY
 * passed — a chain the system refuses never reaches it, which is [Decision.REFUSE_UNTRUSTED] without code — and before a
 * byte of the request is written. It reads the connection's handshake and applies [decide] to the leaf. CA validation is
 * untouched: nothing here sets a trust manager.
 */
object GatewayPin {
    enum class Decision { ACCEPT, REFUSE_UNTRUSTED, REFUSE_OUTSIDE_PIN }

    /** The system's trust first, the pin second: a pinned key never excuses a chain the system refuses. */
    fun decide(trustPassed: Boolean, leafSPKI: String?, pins: Set<String>): Decision {
        if (!trustPassed) return Decision.REFUSE_UNTRUSTED
        if (leafSPKI == null || leafSPKI.lowercase() !in pins) return Decision.REFUSE_OUTSIDE_PIN
        return Decision.ACCEPT
    }

    /** One pin's guard, connection pool and refusal count. */
    class Session internal constructor(val pin: String) {
        private val count = AtomicInteger(0)

        /** Refusals this pin has made; a caller snapshots it before a request. */
        val refusals: Int get() = count.get()
        fun noteRefusal() { count.incrementAndGet() }

        /** The pin's own pool: a connection that refused is evicted, and no other client borrows one this pin accepted. */
        val pool = ConnectionPool()

        /** The leaf of a completed handshake against the pin; throws [GatewayPinRefused] (counted) when it is outside it. */
        fun inspect(chain: List<Certificate>) {
            val leaf = (chain.firstOrNull() as? X509Certificate)?.let { runCatching { it.encoded }.getOrNull() }?.let(TlsAttestationVerifier::spkiSha256)
            when (decide(trustPassed = true, leafSPKI = leaf, pins = setOf(pin))) {
                Decision.ACCEPT -> Unit
                Decision.REFUSE_OUTSIDE_PIN, Decision.REFUSE_UNTRUSTED -> { noteRefusal(); throw GatewayPinRefused() }
            }
        }

        val guard = Interceptor { chain ->
            val peers = chain.connection()?.handshake()?.peerCertificates.orEmpty()
            try { inspect(peers) } catch (e: GatewayPinRefused) { pool.evictAll(); throw e }
            chain.proceed(chain.request())
        }

        private val handed = AtomicInteger(0)

        /** Requests handed to a client of this pin (each then passes [guard] before a byte of it is written). */
        val requestsOnPin: Int get() = handed.get()

        /** First of the pinned client's interceptors, so it counts even a request a test's own interceptor answers. */
        private val counter = Interceptor { chain -> handed.incrementAndGet(); chain.proceed(chain.request()) }

        private var derived: Pair<OkHttpClient, OkHttpClient>? = null

        /**
         * [base] (the chat client: its timeouts) with this pin on top; the same client again for the same base, and always this
         * pin's own pool. No redirects: the pin is about one host and a redirect could only lead off it. No retry: OkHttp re-dials
         * a failed connection, which would knock again on a refused door and count it twice.
         */
        @Synchronized fun clientOver(base: OkHttpClient): OkHttpClient {
            derived?.let { (b, c) -> if (b === base) return c }
            return base.newBuilder().apply { interceptors().add(0, counter) }
                .connectionPool(pool).followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .addNetworkInterceptor(guard).build().also { derived = base to it }
        }
    }

    private val registry = HashMap<String, Session>()

    /** One session per pin, for the app's life: a renewed key gets a new session, never a re-pinned old one. */
    @Synchronized fun session(fingerprint: String): Session = fingerprint.lowercase().let { key -> registry.getOrPut(key) { Session(key) } }
}

/** The attested gateway key a sealed request is pinned to; null when the gateway's binding didn't hold (the gate blocks that record) or there was no gateway leg. */
val TeeContext.pinnedFingerprint: String?
    get() {
        if (attestation.gatewayTLSBinding != GatewayTLSBinding.Bound) return null
        return attestation.gatewayTLS?.fingerprint?.removePrefix("0x")?.lowercase()
    }

fun TeeContext.gatewayPinSession(): GatewayPin.Session? = pinnedFingerprint?.let(GatewayPin::session)

/** Records the leaf SPKI hash of a connection and leaves trust to the system: CA and hostname checks stay on. */
internal class PeerSpkiCapture {
    @Volatile var spki: String? = null; private set
    val interceptor = Interceptor { chain ->
        (chain.connection()?.handshake()?.peerCertificates?.firstOrNull() as? X509Certificate)?.let { leaf ->
            spki = runCatching { leaf.encoded }.getOrNull()?.let(TlsAttestationVerifier::spkiSha256)
        }
        chain.proceed(chain.request())
    }
}

/**
 * Rule 7 (the maintainer 2026-11-18: b; in 1.2.0 per iOS's 1.2.0 spec): no gateway evidence, so no pin. A soft ask before a sealed send.
 * Approved 2026-11-18T18:43:59Z (card gateway-no-evidence-ask, v2 body; private notes; iOS).
 * Trust copy is data: the screen renders these through [TierDowngradeAsk] and the session's reason, never composes them.
 */
object GatewayNoEvidence {
    const val REASON_LINE = "teemoon couldn't check near.ai's gateway."
    const val TITLE = "couldn't check near.ai's gateway"
    const val MESSAGE = "your message would still be sealed to the model's enclave key, but teemoon couldn't get near.ai's gateway proof, so the connection carrying it isn't locked to near.ai's gateway."
}

/**
 * Rule 7: a near.ai record that seals to a model key but carries no bound gateway binding gives no pin, so the send asks. Covers
 * a gateway leg that never answered (no gatewayTLS) and one that answered with no readable quote (binding null). A Mismatch is
 * not this: it is hard evidence ([AttestationRecord.gatewayEvidenceBroken]) and blocks.
 */
val ConfidentialSession.gatewayUnchecked: Boolean
    get() {
        val att = attestation ?: return false
        if (activeProvider?.isNearAI != true || att.modelEd25519PubKey == null) return false
        return att.gatewayTLSBinding == null
    }

/** The rule 7 sheet's words, when it is the only reason the send asks. Never on a hard block. */
val ConfidentialSession.gatewayUncheckedAsk: TierDowngradeAsk?
    get() {
        if (sendPolicy != TrustSendPolicy.CONFIRM || degradeIsHardFailure || e2eeDegradedReason != GatewayNoEvidence.REASON_LINE) return null
        return TierDowngradeAsk(GatewayNoEvidence.TITLE, GatewayNoEvidence.MESSAGE)
    }
