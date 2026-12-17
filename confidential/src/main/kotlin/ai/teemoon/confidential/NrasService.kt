// ports: teemoon/Confidential/NRASService.swift (iOS v1.2.1; the service; NrasVerification is its own file)
//        teemoon/Confidential/NRASService.swift (iOS v1.2.1; backlog #10 part 2: check / tokenOutcome, the typed outcome per row 47-56; a non-2xx keeps its status)
//        teemoon/Confidential/NRASService.swift (iOS v1.2.1; backlog #52 part 2: LiveNrasKeys keeps the key set on disk, the hour on both clocks)
//
// Verifies the GPU attestation evidence (`nvidia_payload`) from a near.ai
// model attestation against NVIDIA's Remote Attestation Service (NRAS) —
// the same check near.ai's own verifier performs (model_verifier.check_gpu):
//
//  1. The payload's embedded nonce must equal the nonce teemoon sent with
//     the attestation request (freshness — the evidence was generated for
//     this request, not replayed).
//  2. POST the payload to NRAS; the response is [["JWT", <overall>], {per-GPU}].
//     The overall JWT's `x-nvidia-overall-att-result` claim must be true.
//
//  3. The overall JWT is ES384-signed by a key in NVIDIA's JWKS, its `iss`
//     is NRAS, it is inside nbf..exp, and its `eat_nonce` is our nonce
//     (nearai/inference-sdk utils/nvidia.py).
//
// Fail-closed: unreachable NRAS, malformed payload/response, nonce
// mismatch, or a false verdict all yield a non-verified outcome (never
// silently green). near-gate-nvidia-tls-split (the maintainer 2026-11-06, iOS):
// only an outage (NRAS or its keys unreachable, a signing key still unknown
// after one refetch) or teemoon's own fault (no recorded nonce) is soft; a
// malformed GPU evidence blob and an unrecognised NVIDIA answer are evidence.
package ai.teemoon.confidential

import ai.teemoon.providers.TeemoonHttp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.doubleOrNull
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Minimal HTTP seam so tests can stub the NRAS response. Throws on transport failure or a non-2xx status. */
fun interface NrasHttpClient {
    suspend fun post(url: String, body: ByteArray): ByteArray
}

class OkHttpNrasHttp(private val client: OkHttpClient = TeemoonHttp.builder().callTimeout(60, TimeUnit.SECONDS).build()) : NrasHttpClient {
    override suspend fun post(url: String, body: ByteArray): ByteArray = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).post(body.toRequestBody("application/json".toMediaType())).header("Content-Type", "application/json").build()
        client.newCall(request).execute().use { r ->
            // the status is kept as a value (NrasOutcome.Unreachable); the message is the one this always threw
            if (r.code !in 200..299) throw HttpStatusException(r.code, "HTTP ${r.code} from NRAS")
            r.body.bytes()
        }
    }
}

/**
 * NVIDIA's signing keys. They rotate several times a day, so the live
 * source refetches on an unknown kid rather than pinning.
 */
fun interface NrasKeySource {
    /** The JWKS bytes; throws when the key set cannot be fetched. */
    suspend fun jwks(refresh: Boolean): ByteArray
}

/**
 * The live key set from NRAS itself (the §4 host already in use), kept for an hour: memory, then disk (once per process),
 * then NVIDIA. Both copies keep the 1 h rule on both clocks (backlog #52 part 2, iOS LiveNRASKeys (iOS v1.2.1)).
 */
class LiveNrasKeys(
    /** GETs the key set; throws unless NVIDIA answered 200. */
    private val fetch: suspend (String) -> ByteArray = ::fetchJwks,
    private val disk: NrasKeysDiskCache? = null,
    private val clock: AttestationClock = AttestationClock.system,
) : NrasKeySource {
    private val lock = Mutex()
    private var cached: Pair<ByteArray, AttestationClock.Reading>? = null
    private var diskTried = false

    override suspend fun jwks(refresh: Boolean): ByteArray = lock.withLock {
        if (!refresh) {
            cached?.let { (data, fetched) -> if (usable(fetched, clock.read())) return@withLock data }
            if (!diskTried) {
                diskTried = true
                disk?.keys()?.let { kept -> cached = kept.data to kept.fetched; return@withLock kept.data }
            }
        }
        val data = fetch(URL)
        val fetched = clock.read()
        cached = data to fetched
        disk?.store(data, fetched)
        data
    }

    companion object {
        const val URL = "https://nras.attestation.nvidia.com/.well-known/jwks.json"
        /** Memory only, for callers not wired to the app's files (production passes the disk: AppState). */
        val shared: LiveNrasKeys by lazy { LiveNrasKeys() }
        private val client by lazy { TeemoonHttp.builder().callTimeout(60, TimeUnit.SECONDS).build() }

        private suspend fun fetchJwks(url: String): ByteArray = withContext(Dispatchers.IO) {
            client.newCall(Request.Builder().url(url).get().build()).execute().use { r ->
                if (r.code != 200) throw HttpStatusException(r.code, "HTTP ${r.code} from NRAS JWKS")
                r.body.bytes()
            }
        }

        /** The disk rule; with no boot to name on either side, the wall clock alone, as before. */
        fun usable(fetched: AttestationClock.Reading, now: AttestationClock.Reading): Boolean {
            if (fetched.boot == null && now.boot == null) return now.wall >= fetched.wall && now.wall - fetched.wall < NrasKeysDiskCache.MAX_AGE
            return NrasKeysDiskCache.usable(fetched, now)
        }
    }
}

/**
 * [now] is the clock the token's validity window is checked against, in unix
 * seconds; tests pin it to the capture instant.
 */
class NrasService(
    private val http: NrasHttpClient = OkHttpNrasHttp(),
    private val keys: NrasKeySource = LiveNrasKeys.shared,
    private val now: () -> Double = { System.currentTimeMillis() / 1000.0 },
    private val log: (String) -> Unit = {},
) {

    /**
     * Verifies one `nvidia_payload` JSON string. [expectedNonceHex] is the
     * nonce teemoon sent with the attestation request that returned this
     * payload; without it freshness cannot be proven, so the check can't pass — and since losing it is teemoon's
     * own fault, it asks with the approved line rather than blocking.
     */
    /** Main-safe: the payload parse and the JWT check run on [VerifyWork]. */
    suspend fun verify(payloadJson: String, expectedNonceHex: String?): NrasVerification = check(payloadJson, expectedNonceHex).verification

    /** [verify], typed by catalogue row. The gates read only its `verification`. Main-safe, as [verify]. */
    suspend fun check(payloadJson: String, expectedNonceHex: String?): NrasOutcome = withContext(VerifyWork.dispatcher) { checkHere(payloadJson, expectedNonceHex) }

    private suspend fun checkHere(payloadJson: String, expectedNonceHex: String?): NrasOutcome {
        val payloadNonce = runCatching { (Json.parseToJsonElement(payloadJson) as? JsonObject)?.get("nonce") }.getOrNull()
            ?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull }
            ?: return NrasOutcome.PayloadUnparseable
        // teemoon lost its own nonce: our fault, not evidence and not an outage — soft, with the approved line
        if (expectedNonceHex == null) return NrasOutcome.NonceNotRecorded
        if (!payloadNonce.equals(expectedNonceHex, ignoreCase = true)) {
            log("[nras] evidence nonce mismatch — possible replay")
            return NrasOutcome.PayloadNonce
        }
        val response = try { http.post(ENDPOINT, payloadJson.toByteArray(Charsets.UTF_8)) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            log("[nras] unreachable: $e")
            return NrasOutcome.Unreachable(TransportStatus.of(e))
        }
        val jwt = overallJwt(response) ?: return NrasOutcome.Response
        tokenOutcome(jwt, payloadNonce)?.let { return it }
        val verdict = overallVerdict(response) ?: return NrasOutcome.Response
        if (!verdict) { log("[nras] NVIDIA verdict: FAIL"); return NrasOutcome.VerdictFail }
        log("[nras] GPU attestation verified — verdict PASS, nonce matched")
        return NrasOutcome.Verified
    }

    /** null when the overall token is authentic, fresh and ours; otherwise the verdict to return. */
    suspend fun checkToken(jwt: String, nonceHex: String): NrasVerification? = tokenOutcome(jwt, nonceHex)?.verification

    /** [checkToken], typed. */
    suspend fun tokenOutcome(jwt: String, nonceHex: String): NrasOutcome? {
        val segments = jwt.split('.')
        val header = segments.takeIf { it.size == 3 }?.let { base64UrlDecode(it[0]) }
            ?.let { runCatching { Json.parseToJsonElement(String(it, Charsets.UTF_8)) as? JsonObject }.getOrNull() }
        val claims = decodeJwtClaims(jwt)
        val signature = segments.takeIf { it.size == 3 }?.let { base64UrlDecode(it[2]) }
        if (header == null || claims == null || signature == null) return NrasOutcome.Token(NrasOutcome.TokenProblem.UNRECOGNIZED)
        if (string(header, "alg") != "ES384") return NrasOutcome.Token(NrasOutcome.TokenProblem.NOT_ES384)
        val kid = string(header, "kid") ?: return NrasOutcome.Token(NrasOutcome.TokenProblem.NO_KID)
        if (string(claims, "iss") != ISSUER) return NrasOutcome.Token(NrasOutcome.TokenProblem.ISSUER)
        val nonce = string(claims, "eat_nonce")
        if (nonce == null || !nonce.equals(nonceHex, ignoreCase = true)) return NrasOutcome.Token(NrasOutcome.TokenProblem.NONCE)
        val nbf = number(claims, "nbf"); val exp = number(claims, "exp")
        if (nbf == null || exp == null || number(claims, "iat") == null) return NrasOutcome.Token(NrasOutcome.TokenProblem.NO_WINDOW)
        val t = now()
        if (!(t + LEEWAY >= nbf && t - LEEWAY <= exp)) return NrasOutcome.Token(NrasOutcome.TokenProblem.OUTSIDE_WINDOW)

        var key: PublicKey? = null
        for (refresh in listOf(false, true)) {
            if (key != null) break
            val data = try { keys.jwks(refresh) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                log("[nras] signing keys unreachable: $e")
                return NrasOutcome.JwksUnreachable(TransportStatus.of(e))
            }
            key = publicKey(kid, data)
        }
        if (key == null) return NrasOutcome.JwksKeyMissing(kid)
        val signed = "${segments[0]}.${segments[1]}".toByteArray(Charsets.UTF_8)
        val valid = joseToDer(signature)?.let { der ->
            runCatching { Signature.getInstance("SHA384withECDSA").run { initVerify(key); update(signed); verify(der) } }.getOrDefault(false)
        } ?: false
        if (!valid) {
            log("[nras] token signature invalid")
            return NrasOutcome.Signature
        }
        return null
    }

    companion object {
        const val ENDPOINT = "https://nras.attestation.nvidia.com/v3/attest/gpu"
        const val ISSUER = "https://nras.attestation.nvidia.com"
        /** Clock skew allowed on nbf/exp, seconds. */
        const val LEEWAY = 120.0

        private fun string(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        private fun number(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

        private val p384: ECParameterSpec by lazy {
            AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp384r1")) }.getParameterSpec(ECParameterSpec::class.java)
        }

        /** The P-384 key [kid] names in [jwks], or null (absent, not EC P-384, or not a point on the curve). */
        fun publicKey(kid: String, jwks: ByteArray): PublicKey? {
            val obj = runCatching { Json.parseToJsonElement(String(jwks, Charsets.UTF_8)) as? JsonObject }.getOrNull() ?: return null
            val jwk = (obj["keys"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.firstOrNull { string(it, "kid") == kid } ?: return null
            if (string(jwk, "kty") != "EC" || string(jwk, "crv") != "P-384") return null
            val x = string(jwk, "x")?.let(::base64UrlDecode)?.takeIf { it.size == 48 } ?: return null
            val y = string(jwk, "y")?.let(::base64UrlDecode)?.takeIf { it.size == 48 } ?: return null
            val point = ECPoint(BigInteger(1, x), BigInteger(1, y))
            // CryptoKit's x963 import rejects an off-curve point; the JDK's KeyFactory does not, so check here.
            val curve = p384.curve
            val prime = (curve.field as ECFieldFp).p
            if (point.affineX >= prime || point.affineY >= prime) return null
            val lhs = point.affineY.modPow(BigInteger.valueOf(2), prime)
            val rhs = point.affineX.pow(3).add(curve.a.multiply(point.affineX)).add(curve.b).mod(prime)
            if (lhs != rhs) return null
            return runCatching { KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, p384)) }.getOrNull()
        }

        /** JOSE's raw r||s (48 + 48 bytes for ES384) as the DER SEQUENCE the JDK's ECDSA verifier takes. */
        fun joseToDer(raw: ByteArray): ByteArray? {
            if (raw.size != 96) return null
            fun integer(half: ByteArray): ByteArray {
                val v = half.dropWhile { it == 0.toByte() }.toByteArray().let { if (it.isEmpty()) byteArrayOf(0) else it }
                val body = if (v[0].toInt() and 0x80 != 0) byteArrayOf(0) + v else v
                return byteArrayOf(0x02, body.size.toByte()) + body
            }
            val seq = integer(raw.copyOfRange(0, 48)) + integer(raw.copyOfRange(48, 96))
            return byteArrayOf(0x30, seq.size.toByte()) + seq // at most 102 bytes: short-form length suffices
        }

        fun base64UrlDecode(s: String): ByteArray? {
            var b = s.replace('-', '+').replace('_', '/')
            while (b.length % 4 != 0) b += "="
            return runCatching { Base64.getDecoder().decode(b) }.getOrNull()
        }

        /** The overall JWT from `[["JWT", <token>], {per-GPU tokens}]`. */
        fun overallJwt(response: ByteArray): String? {
            val array = runCatching { Json.parseToJsonElement(String(response, Charsets.UTF_8)) as? JsonArray }.getOrNull() ?: return null
            for (element in array) {
                val pair = (element as? JsonArray)?.takeIf { it.size == 2 } ?: continue
                val label = (pair[0] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                val token = (pair[1] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                if (label == "JWT" && token != null) return token
            }
            return null
        }

        /** Extracts `x-nvidia-overall-att-result` from the overall JWT in an NRAS response (`[["JWT", <token>], {per-GPU tokens}]`). */
        fun overallVerdict(response: ByteArray): Boolean? {
            val array = runCatching { Json.parseToJsonElement(String(response, Charsets.UTF_8)) as? JsonArray }.getOrNull() ?: return null
            for (element in array) {
                val pair = (element as? JsonArray)?.takeIf { it.size == 2 } ?: continue
                val label = (pair[0] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                val token = (pair[1] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                if (label != "JWT" || token == null) continue
                val claims = decodeJwtClaims(token) ?: return null
                val result = claims["x-nvidia-overall-att-result"] as? JsonPrimitive ?: return null
                return if (result.isString) (result.content.uppercase() == "PASS" || result.content.lowercase() == "true") else result.booleanOrNull
            }
            return null
        }

        /** Decodes a JWT's payload segment. Reads claims only; [checkToken] verifies. */
        fun decodeJwtClaims(jwt: String): JsonObject? {
            val segments = jwt.split('.')
            if (segments.size != 3) return null
            val data = runCatching { Base64.getUrlDecoder().decode(segments[1]) }.getOrNull() ?: return null
            return runCatching { Json.parseToJsonElement(String(data, Charsets.UTF_8)) as? JsonObject }.getOrNull()
        }
    }
}
