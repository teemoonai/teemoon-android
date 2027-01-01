// Ported from nearai/inference-sdk go/gpu.go (MIT, Copyright (c) 2026 NEAR AI). The token rules
// are those of github.com/golang-jwt/jwt/v5 at the version near.ai pins (MIT).
package ai.near.inference

import ai.near.inference.crypto.Hex
import ai.near.inference.json.GoJson
import ai.near.inference.json.GoStruct
import ai.near.inference.json.JsonValue
import com.nimbusds.jose.JOSEException
import com.nimbusds.jose.crypto.ECDSAVerifier
import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jose.jwk.ECKey
import com.nimbusds.jose.proc.SecurityContext
import com.nimbusds.jose.util.Base64URL
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.nimbusds.jwt.proc.BadJWTException
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import java.net.URI
import java.net.URISyntaxException
import java.text.ParseException
import java.time.Instant
import java.util.Date
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.truncate
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Verifies NVIDIA evidence through NRAS. */
public class NvidiaGpuVerifier private constructor(
    private val function: suspend (String) -> Unit,
    @get:JvmSynthetic internal val own: DefaultNvidiaGpuVerifier?,
) {
    public constructor(verify: suspend (payload: String) -> Unit) : this(verify, null)

    public suspend fun verify(payload: String) {
        function(payload)
    }

    public companion object {
        public const val DEFAULT_NRAS_URL: String = "https://nras.attestation.nvidia.com/v3/attest/gpu"
        public const val DEFAULT_JWKS_URL: String = "https://nras.attestation.nvidia.com/.well-known/jwks.json"

        internal const val MAX_BODY_BYTES = 8 shl 20
        internal const val SERVICE = "nvidia_nras"
        internal const val ISSUER = "https://nras.attestation.nvidia.com"
        internal const val NONCE_BYTES = 32

        public val MAX_CLOCK_LEEWAY: Duration = 120.seconds

        /** Always allowed before the verdict's start. NVIDIA's clock can be ahead of a correct one. */
        public val START_LEEWAY: Duration = 5.seconds

        /** Omit the URLs to use NVIDIA's own service and keys. */
        @JvmStatic
        @JvmOverloads
        @JvmName("createDefault")
        public fun default(
            nrasUrl: String? = null,
            jwksUrl: String? = null,
            environment: SdkEnvironment = SdkEnvironment.default,
            clockLeeway: Duration = Duration.ZERO,
        ): NvidiaGpuVerifier {
            val nras = nrasUrl ?: DEFAULT_NRAS_URL
            val jwks = jwksUrl ?: DEFAULT_JWKS_URL
            val invalid = listOf("NRASURL" to nras, "JWKSURL" to jwks).firstOrNull { (_, url) -> url.contains('#') || !hasHost(url) }?.first
                ?: if (clockLeeway >= Duration.ZERO && clockLeeway <= MAX_CLOCK_LEEWAY) null else "clockLeeway"
            // An out-of-range leeway is refused later. Zero keeps it from widening anything here.
            val leeway = if (invalid == null) clockLeeway.inWholeNanoseconds / 1e9 else 0.0
            // Keys from a custom transport stay private to this verifier.
            val shared = (environment.transport as? UrlConnectionTransport)?.trustsThePlatformsRoots == true
            val keys = if (shared) environment.caches.nvidiaJwks else VerifiedCache(clock = environment.clock, scope = environment.caches.scope)
            val own = DefaultNvidiaGpuVerifier.of(nras, jwks, invalid, leeway, START_LEEWAY.inWholeNanoseconds / 1e9, environment, keys)
            return NvidiaGpuVerifier({ payload -> own.verify(payload) }, own)
        }

        private fun hasHost(url: String): Boolean = try {
            !URI(url).host.isNullOrEmpty()
        } catch (e: URISyntaxException) {
            false
        }

        @JvmSynthetic
        internal fun requestFailed(error: Throwable): Throwable = when {
            error is CollateralUnavailable ->
                if (error.reason == CollateralUnavailableReason.BODY_TOO_LARGE) {
                    NearAIException(ErrorCode.API_BODY_TOO_LARGE, cause = error)
                } else {
                    val isRetryable = error.status?.let { it == 408 || it == 429 || it >= 500 } ?: true
                    NearAIException(ErrorCode.GPU_NRAS_REQUEST_FAILED, error.toNearAIException().details, isRetryable, error.cause ?: error)
                }
            error is NearAIException ->
                if (error.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE) NearAIException(ErrorCode.GPU_NRAS_REQUEST_FAILED, isRetryable = true, cause = error) else error
            error is CancellationException -> error
            else -> NearAIException(ErrorCode.GPU_NRAS_REQUEST_FAILED, isRetryable = true, cause = error)
        }

        @JvmSynthetic
        internal fun nonce(payload: ByteArray): String? {
            val json = GoJson.read(payload) ?: return null
            if (json.isNull) return ""
            var nonce = ""
            for ((name, value) in json.members() ?: return null) {
                if (Hex.foldAscii(name) == "nonce" && !GoStruct.string(value) { nonce = it }) return null
            }
            return nonce
        }

        @JvmSynthetic
        internal fun token(reply: ByteArray): String? {
            val outer = GoJson.parse(reply, coerceInvalidUtf8 = true) as? JsonValue.Arr ?: return null
            val entry = outer.items.firstOrNull() as? JsonValue.Arr ?: return null
            if (entry.items.size < 2 || (entry.items[0] as? JsonValue.Str)?.value != "JWT") return null
            return (entry.items[1] as? JsonValue.Str)?.value?.takeIf { it.isNotEmpty() }
        }

        internal class TokenRefused(message: String) : Exception(message)

        private fun failed(reason: NvidiaVerdictFailure, why: String, vararg more: Pair<String, Any>) =
            NearAIException(ErrorCode.GPU_JWT_VERIFICATION_FAILED, mapOf("reason" to reason.code, *more), cause = TokenRefused(why))

        @JvmSynthetic
        internal suspend fun verifyVerdict(
            token: String, nonce: String, now: Instant, leewaySeconds: Double = 0.0, startLeewaySeconds: Double = 0.0,
            resolve: suspend (String) -> List<NvidiaJwks.Key>,
        ) {
            val unsigned = NvidiaVerdictFailure.SIGNATURE
            val said = NvidiaVerdictFailure.CLAIMS
            val method = NvidiaVerdictFailure.UNSUPPORTED_ALGORITHM
            val unknownKey = NvidiaVerdictFailure.KEY_NOT_FOUND
            val parts = token.split('.')
            if (parts.size != 3) throw failed(unsigned, "the token does not have three segments")
            val header = Base64Url.decode(parts[0])?.let { GoJson.parse(it, coerceInvalidUtf8 = true) } as? JsonValue.Obj
                ?: throw failed(unsigned, "the header is not a JSON object")
            val claims = when (val parsed = Base64Url.decode(parts[1])?.let { GoJson.parse(it, coerceInvalidUtf8 = true) }) {
                null -> throw failed(said, "the claims are not JSON")
                is JsonValue.Obj -> parsed
                JsonValue.Null -> JsonValue.Obj(LinkedHashMap())
                else -> throw failed(said, "the claims are not a JSON object")
            }
            val alg = (header.nonNull("alg") as? JsonValue.Str)?.value
            if (alg == null || alg !in KNOWN_ALGORITHMS) throw failed(method, "no signing method the token library knows")
            if (Base64Url.decode(parts[2]) == null) throw failed(unsigned, "the signature is not base64url")
            if (alg != "ES384") throw failed(method, "the signing method is not ES384")

            val kid = (header.nonNull("kid") as? JsonValue.Str)?.value
            if (kid.isNullOrEmpty()) throw failed(unknownKey, "no kid", "kid" to "absent")
            val names = GoJson.rawMembers(Base64Url.decode(parts[0])!!)!!.map { it.first }
            if (names.toSet().size != names.size || listOf("typ", "cty", "jku", "x5u", "x5t", "x5t#S256").any { header.nonNull(it).let { v -> v != null && v !is JsonValue.Str } } ||
                listOf("b64", "crit", "jwk", "enc").any { it in header.fields }
            ) {
                throw failed(unsigned, "the header names a member twice, or has one that is refused")
            }
            val keys = resolve(kid)
            var selected: ECKey? = null
            for (key in keys) {
                if (key.kid != kid || key.kty != "EC" || key.crv != "P-384" || (key.alg.isNotEmpty() && key.alg != "ES384") ||
                    (key.use.isNotEmpty() && key.use != "sig")
                ) {
                    continue
                }
                val x = Base64Url.decode(key.x, ignoringLineBreaks = true)
                val y = Base64Url.decode(key.y, ignoringLineBreaks = true)
                if (x == null || y == null) throw failed(unsigned, "a key coordinate is not base64url")
                if (selected != null || x.size != 48 || y.size != 48) throw failed(unsigned, "a coordinate is not 48 bytes, or two keys share the kid")
                selected = try {
                    ECKey.Builder(Curve.P_384, Base64URL.encode(x), Base64URL.encode(y)).build()
                } catch (e: IllegalStateException) {
                    throw failed(unsigned, "the key is not a point of P-384")
                }
            }
            if (selected == null) throw failed(unknownKey, "no key for the kid", "kid" to "unknown")
            val verified = try {
                SignedJWT.parse(token).verify(ECDSAVerifier(selected.toECPublicKey()))
            } catch (e: ParseException) {
                throw failed(unsigned, "the token library does not read it: ${e.message}")
            } catch (e: JOSEException) {
                throw failed(unsigned, "the token library refuses it: ${e.message}")
            }
            if (!verified) throw failed(unsigned, "the signature does not verify")

            if ((claims.fields["iss"] as? JsonValue.Str)?.value != ISSUER) throw failed(said, "the issuer is not NVIDIA's")
            val (iat, nbf, exp) = listOf("iat", "nbf", "exp").map { name ->
                val seconds = (claims.fields[name] as? JsonValue.Number)?.text?.toDoubleOrNull()
                if (seconds == null || seconds != truncate(seconds) || abs(seconds) > MAX_WHOLE_SECONDS) throw failed(said, "$name is not a whole number")
                Date(seconds.toLong() * 1000)
            }
            val claimed = (claims.fields["eat_nonce"] as? JsonValue.Str)?.value?.let(IntelCpuVerifier::unhex)
            if (claimed == null || !claimed.contentEquals(IntelCpuVerifier.unhex(nonce))) throw failed(NvidiaVerdictFailure.NONCE_MISMATCH, "the nonce is not this request's")
            val start = JWTClaimsSet.Builder().notBeforeTime(maxOf(iat, nbf)).build()
            val end = JWTClaimsSet.Builder().expirationTime(exp).build()
            val milliseconds = now.toEpochMilli()
            val late = when {
                !goodAt(Date(milliseconds - (leewaySeconds * 1000).toLong()), end) -> NvidiaVerdictFailure.EXPIRED
                !goodAt(Date(milliseconds + (maxOf(leewaySeconds, startLeewaySeconds) * 1000).toLong() + 1), start) -> NvidiaVerdictFailure.NOT_YET_VALID
                else -> null
            }
            if ((claims.fields["x-nvidia-overall-att-result"] as? JsonValue.Bool)?.value != true) {
                throw if (late == null) NearAIException(ErrorCode.GPU_ATTESTATION_REJECTED) else failed(said, "NVIDIA's result is negative, and the times are not good")
            }
            if (late != null) throw failed(late, "authentic and good, but for the clock")
        }

        private fun goodAt(time: Date, claims: JWTClaimsSet): Boolean {
            val verifier = object : DefaultJWTClaimsVerifier<SecurityContext>() {
                override fun currentTime(): Date = time
            }
            verifier.maxClockSkew = 0
            return try {
                verifier.verify(claims, null)
                true
            } catch (e: BadJWTException) {
                false
            }
        }

        private const val MAX_WHOLE_SECONDS = 9_007_199_254_740_992.0

        private val KNOWN_ALGORITHMS = listOf(
            "ES256", "ES384", "ES512", "HS256", "HS384", "HS512", "RS256", "RS384", "RS512", "PS256", "PS384", "PS512", "EdDSA", "none",
        )
    }
}

internal class DefaultNvidiaGpuVerifier private constructor(
    private val nrasUrl: String,
    private val jwksUrl: String,
    private val invalidField: String?,
    private val leewaySeconds: Double,
    private val startLeewaySeconds: Double,
    private val environment: SdkEnvironment,
    @get:JvmSynthetic val keys: VerifiedCache<String, ByteArray>,
) {
    private val downloads = ServiceDownloads(
        service = NvidiaGpuVerifier.SERVICE,
        holds = environment.caches.nvidiaHolds,
        budget = environment.timeouts.nvidia,
        maxBodyBytes = NvidiaGpuVerifier.MAX_BODY_BYTES,
        retry = ServiceDownloads.RetryRule.NEVER,
        accepts = { it in 200..299 },
        transport = environment.transport,
        clock = environment.clock,
        scope = environment.caches.scope,
    )

    @JvmSynthetic
    suspend fun verify(payload: String, nonce: String? = null) {
        invalidField?.let {
            throw NearAIException(ErrorCode.INPUT_INVALID, mapOf("field" to it, "reason" to if (it == "clockLeeway") "out_of_range" else "invalid_url"))
        }
        val sent = payload.toByteArray(Charsets.UTF_8)
        val expected = nonce ?: NvidiaGpuVerifier.nonce(sent) ?: throw NearAIException(ErrorCode.GPU_NRAS_RESPONSE_INVALID)
        if (IntelCpuVerifier.unhex(expected)?.size != NvidiaGpuVerifier.NONCE_BYTES) throw NearAIException(ErrorCode.INPUT_INVALID)

        val cached = keys.peek(jwksUrl)
        downloads.heldPastBudget(nrasUrl, "verdict")?.let { held -> throw NvidiaGpuVerifier.requestFailed(held) }
        if (cached == null) downloads.heldPastBudget(jwksUrl, "jwks")?.let { held -> throw NvidiaGpuVerifier.requestFailed(held) }

        val loadKeys: suspend () -> Download<String, ByteArray> = {
            try {
                keys.get(jwksUrl) {
                    val body = downloads.download(jwksUrl, key = jwksUrl, piece = "jwks", headers = JSON).body
                    if (NvidiaJwks.parse(body) == null) throw NearAIException(ErrorCode.GPU_NRAS_RESPONSE_INVALID)
                    body
                }
            } catch (e: Exception) {
                throw NvidiaGpuVerifier.requestFailed(e)
            }
        }
        val (token, loaded) = coroutineScope {
            val verdict = async {
                try {
                    val response = downloads.download(nrasUrl, key = nrasUrl, piece = "verdict", method = "POST", headers = JSON, body = sent)
                    NvidiaGpuVerifier.token(response.body) ?: throw NearAIException(ErrorCode.GPU_NRAS_RESPONSE_INVALID)
                } catch (e: Exception) {
                    throw NvidiaGpuVerifier.requestFailed(e)
                }
            }
            val fetched = if (cached == null) async { loadKeys() } else null
            verdict.await() to fetched?.await()
        }
        coroutineContext.ensureActive()
        var entry = cached ?: loaded ?: throw NearAIException(ErrorCode.GPU_NRAS_RESPONSE_INVALID)
        var fromMemory = cached != null
        val clock = environment.clock
        NvidiaGpuVerifier.verifyVerdict(token, expected, clock.now(), leewaySeconds, startLeewaySeconds) { kid ->
            // Reload an expired entry, or one without this key, once.
            val current = entry
            if (clock.monotonicNanos() >= current.expiresNanos || NvidiaJwks.parse(current.value)?.any { it.kid == kid } != true) {
                keys.evict(current)
                entry = loadKeys()
                fromMemory = false
            }
            NvidiaJwks.parse(entry.value) ?: emptyList()
        }
        if (!fromMemory) keys.remember(entry)
    }

    companion object {
        private val JSON = HttpHeaders.of("Content-Type" to "application/json")

        @JvmSynthetic
        fun of(
            nrasUrl: String, jwksUrl: String, invalidField: String?, leewaySeconds: Double, startLeewaySeconds: Double, environment: SdkEnvironment,
            keys: VerifiedCache<String, ByteArray>,
        ) = DefaultNvidiaGpuVerifier(nrasUrl, jwksUrl, invalidField, leewaySeconds, startLeewaySeconds, environment, keys)
    }
}

public enum class NvidiaVerdictFailure(public val code: String) {
    NOT_YET_VALID("not_yet_valid"),

    EXPIRED("expired"),

    SIGNATURE("invalid_signature"),

    CLAIMS("invalid_claims"),

    NONCE_MISMATCH("nonce_mismatch"),

    KEY_NOT_FOUND("key_not_found"),

    UNSUPPORTED_ALGORITHM("unsupported_algorithm"),
    ;

    public companion object {
        @JvmField public val ISSUED_IN_FUTURE: NvidiaVerdictFailure = NOT_YET_VALID

        @JvmField public val SHAPE: NvidiaVerdictFailure = CLAIMS
    }
}

internal object NvidiaJwks {
    data class Key(
        val kty: String = "",
        val crv: String = "",
        val x: String = "",
        val y: String = "",
        val kid: String = "",
        val alg: String = "",
        val use: String = "",
    )

    fun parse(body: ByteArray): List<Key>? {
        if (GoJson.parse(body, coerceInvalidUtf8 = true) === JsonValue.Null) return emptyList()
        val members = GoJson.rawMembers(body) ?: return null
        var keys: List<Key> = emptyList()
        // Refuse a repeated name: readers disagree on what it means.
        if (members.count { (name, _) -> Hex.foldAscii(name) == "keys" } > 1) return null
        for ((name, raw) in members) {
            if (Hex.foldAscii(name) != "keys") continue
            if (GoJson.parse(raw, coerceInvalidUtf8 = true) === JsonValue.Null) continue
            val elements = GoJson.rawElements(raw) ?: return null
            val list = ArrayList<Key>(elements.size)
            for (element in elements) {
                if (GoJson.parse(element, coerceInvalidUtf8 = true) === JsonValue.Null) {
                    list.add(Key())
                    continue
                }
                val fields = GoJson.rawMembers(element) ?: return null
                var key = Key()
                for ((field, fieldValue) in fields) {
                    val known = Hex.foldAscii(field)
                    if (known !in FIELDS) continue
                    val text = when (val parsed = GoJson.parse(fieldValue, coerceInvalidUtf8 = true)) {
                        is JsonValue.Str -> parsed.value
                        JsonValue.Null -> continue
                        else -> return null
                    }
                    key = when (known) {
                        "kty" -> key.copy(kty = text)
                        "crv" -> key.copy(crv = text)
                        "x" -> key.copy(x = text)
                        "y" -> key.copy(y = text)
                        "kid" -> key.copy(kid = text)
                        "alg" -> key.copy(alg = text)
                        else -> key.copy(use = text)
                    }
                }
                list.add(key)
            }
            keys = list
        }
        return keys
    }

    private val FIELDS = setOf("kty", "crv", "x", "y", "kid", "alg", "use")
}

internal object Base64Url {
    fun decode(text: String, ignoringLineBreaks: Boolean = false): ByteArray? {
        val out = java.io.ByteArrayOutputStream(text.length * 3 / 4)
        var buffer = 0
        var bits = 0
        var count = 0
        for (c in text) {
            val value = when (c) {
                in 'A'..'Z' -> c - 'A'
                in 'a'..'z' -> c - 'a' + 26
                in '0'..'9' -> c - '0' + 52
                '-' -> 62
                '_' -> 63
                '\n', '\r' -> if (ignoringLineBreaks) continue else return null
                else -> return null
            }
            buffer = (buffer shl 6) or value
            bits += 6
            count++
            if (bits >= 8) {
                bits -= 8
                out.write((buffer shr bits) and 0xff)
            }
        }
        return if (count % 4 == 1) null else out.toByteArray()
    }
}
