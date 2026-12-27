// Ported from nearai/inference-sdk go/quote.go, go/internal/dcap/fetch.go and
// go/internal/dcap/collateral.go (MIT, Copyright (c) 2026 NEAR AI; the collateral helpers there are
// adapted from Phala Network's DCAP QVL Go bindings, MIT: licenses/phala-dcap-qvl.LICENSE).
package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Bytes
import ai.teemoon.nearai.crypto.Hex
import ai.teemoon.nearai.json.GoJson
import ai.teemoon.nearai.json.JsonValue
import ai.teemoon.nearai.json.Utf8
import ai.teemoon.nearai.verifier.DcapVerifier
import ai.teemoon.nearai.verifier.HardwareClaims
import ai.teemoon.nearai.verifier.PckExtension
import ai.teemoon.nearai.verifier.Quote
import ai.teemoon.nearai.verifier.QuoteCollateralV3
import ai.teemoon.nearai.verifier.TcbPolicy
import ai.teemoon.nearai.verifier.VerifiedReport
import ai.teemoon.nearai.verifier.VerifierException
import ai.teemoon.nearai.verifier.VerifierLimits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.atomic.AtomicReference

/** Verifies Intel TDX quotes using Intel's production root and PCCS collateral. */
public class IntelCpuVerifier private constructor(
    private val function: suspend (String) -> QuoteVerificationResult,
    @get:JvmSynthetic internal val own: DefaultIntelCpuVerifier?,
) {
    public constructor(verify: suspend (quoteHex: String) -> QuoteVerificationResult) : this(verify, null)

    public suspend operator fun invoke(quoteHex: String): QuoteVerificationResult = function(quoteHex)

    public companion object {
        /** Omit the URL to use Intel's official PCS endpoint. */
        @JvmStatic
        @JvmOverloads
        @JvmName("createDefault")
        public fun default(pccsUrl: String? = null, environment: SdkEnvironment = SdkEnvironment.default): IntelCpuVerifier {
            val base = pccsUrl ?: NearAIHosts.INTEL_PCS
            val host = try {
                URI(base).host
            } catch (e: URISyntaxException) {
                null
            }
            val invalid = base.contains('#') || base.contains('?') || host.isNullOrEmpty()
            val own = DefaultIntelCpuVerifier.of(base, invalid, environment)
            return IntelCpuVerifier(own::verify, own)
        }

        @JvmSynthetic
        internal fun unhex(text: String): ByteArray? = Hex.decode(text)
    }
}

internal class DefaultIntelCpuVerifier private constructor(
    private val pccsUrl: String,
    private val invalidUrl: Boolean,
    private val environment: SdkEnvironment,
) {
    @JvmSynthetic
    suspend fun verify(quoteHex: String): QuoteVerificationResult {
        if (invalidUrl) throw invalidUrlError()
        val raw = IntelCpuVerifier.unhex(quoteHex)
            ?: throw NearAIException(ErrorCode.QUOTE_VERIFICATION_FAILED, cause = VerifierException.InvalidInput("the quote is not hex"))
        return QuoteVerificationResult.of(verify(raw))
    }

    @JvmSynthetic
    suspend fun verify(quote: ByteArray): VerifiedReport {
        if (invalidUrl) throw invalidUrlError()
        val environment = this.environment
        val engine = environment.verifierEngine ?: throw NearAIException.detail(ErrorCode.API_INVALID_INPUT, "field", "verifierEngine")
        val verifier: DcapVerifier
        val parsed: Quote
        try {
            val prepared = VerifierCall.run {
                val core = DcapVerifier(engine, environment.verifierLimits)
                core to core.parseQuote(quote)
            }
            verifier = prepared.first
            parsed = prepared.second
        } catch (e: Exception) {
            throw NearAIException.fromVerifierCall(e)
        }
        val client = IntelPcsClient(pccsUrl, environment)
        val request = client.request(parsed, quote) { pem -> VerifierCall.run { verifier.parsePckExtension(pem) } }
        val loader = CollateralLoader(environment.caches.intelCollateral)
        val embedded = IntelPcsClient.embeddedChain(parsed)
        try {
            return loader.verifyWith(
                listOf(request),
                evictOn = { error -> if (IntelRefusal.saysExpired(error)) setOf(0) else emptySet() },
            ) { entries ->
                var collateral = IntelPcsClient.decode(entries[0].value)
                // Always use the quote's own PCK chain, never a cached one.
                if (embedded != null) collateral = collateral.copy(pckCertificateChain = embedded)
                val ready = collateral
                val now = environment.clock.now().epochSecond.coerceAtLeast(0)
                VerifierCall.run { verifier.verify(quote, ready, now) }
            }
        } catch (e: Exception) {
            throw CollateralLoader.callerError(e)
        }
    }

    private fun invalidUrlError() = NearAIException(ErrorCode.INPUT_INVALID, mapOf("field" to "pccsURL", "reason" to "invalid_url"))

    companion object {
        @JvmSynthetic
        fun of(pccsUrl: String, invalidUrl: Boolean, environment: SdkEnvironment) = DefaultIntelCpuVerifier(pccsUrl, invalidUrl, environment)
    }
}

internal object IntelRefusal {
    fun saysExpired(error: Throwable): Boolean = (error as? VerifierException.Rejected)?.message?.lowercase()?.contains("expired") ?: false
}

internal class IntelDocument(val headers: HttpHeaders, val body: ByteArray) {
    val weight: Int = body.size + headers.sumOf { (name, value) -> name.length + value.length }
}

internal class IntelPcsClient(
    val pccsUrl: String,
    private val environment: SdkEnvironment,
) {
    val base: String = pccsUrl.trimEnd('/').removeSuffix("/sgx/certification/v4").removeSuffix("/tdx/certification/v4")

    val isPcs: Boolean get() = base.startsWith(NearAIHosts.INTEL_PCS)

    val downloads = ServiceDownloads(
        service = SERVICE,
        holds = environment.caches.intelPcsHolds,
        budget = environment.timeouts.intelPcs,
        maxBodyBytes = MAX_BODY_BYTES,
        retry = ServiceDownloads.RetryRule.NEVER,
        purpose = RequestPurpose.INTEL_PCS,
        accepts = { it in 200..299 },
        transport = environment.transport,
        clock = environment.clock,
        scope = environment.caches.scope,
    )

    fun cacheKey(quote: Quote, raw: ByteArray): String {
        val embedded = embeddedChain(quote)
        val digest = Hex.encode(Bytes.sha256(embedded?.toByteArray(Charsets.UTF_8) ?: raw))
        return "intel-collateral-v1\n$pccsUrl\n${quote.header.teeType}\n${embedded != null}\n$digest"
    }

    fun request(quote: Quote, raw: ByteArray, pckExtension: suspend (ByteArray) -> PckExtension): CollateralRequest =
        CollateralRequest.ofParts(
            cacheKey(quote, raw),
            forget = documents::clear,
            verified = { used.getAndSet(emptyList()).forEach(documents::remember) },
            preflight = {
                val plan = try {
                    plan(quote)
                } catch (e: CollateralUnavailable) {
                    null
                }
                for ((piece, url) in plan?.known ?: emptyList()) {
                    if (piece == "root_ca_crl" || inMemory(url)) continue
                    downloads.heldPastBudget(url, piece)?.let { held -> throw held }
                }
            },
            fetch = { fetchCollateral(quote, pckExtension) },
        )

    private fun documentLimit(weight: Int): Int = Allowance(maxCollateralBytes(environment.verifierLimits).toLong()).limit(weight)

    private fun documentKey(url: String, limit: Int) = "$limit\n$url"

    private fun inMemory(url: String): Boolean = listOf(1, 2).any { documents.peek(documentKey(url, documentLimit(it))) != null }

    private val used = AtomicReference<List<Download<String, IntelDocument>>>(emptyList())

    private val documents get() = environment.caches.intelDocuments

    class Plan(
        val tee: String,
        val pckCertificate: String?,
        val lookup: Lookup?,
        val known: List<Pair<String, String>>,
    )

    class Lookup(val fmspc: String, val ca: String)

    class Refused(message: String) : Exception(message)

    fun invalid(message: String, piece: String? = null, cause: Throwable? = null): CollateralUnavailable =
        downloads.failure(CollateralUnavailableReason.INVALID, piece, cause = cause ?: Refused(message))

    private fun endpoint(tee: String, path: String, piece: String): String {
        val text = "$base/$tee/certification/v4/$path"
        try {
            URI(text)
        } catch (e: URISyntaxException) {
            throw invalid("invalid PCCS URL", piece, e)
        }
        return text
    }

    fun urls(tee: String, fmspc: String, ca: String): List<Pair<String, String>> {
        val all = mutableListOf(
            "pck_crl" to endpoint("sgx", "pckcrl?ca=$ca&encoding=der", "pck_crl"),
            "tcb_info" to endpoint(tee, "tcb?fmspc=$fmspc", "tcb_info"),
            "qe_identity" to endpoint(tee, "qe/identity?update=standard", "qe_identity"),
        )
        if (!isPcs) all += "root_ca_crl" to endpoint("sgx", "rootcacrl", "root_ca_crl")
        return all
    }

    fun plan(quote: Quote): Plan {
        val tee = if (quote.quoteType == "SGX") "sgx" else "tdx"
        when (quote.certType) {
            5 -> {
                val fmspc = quote.fmspc?.uppercase()
                val ca = quote.ca
                if (embeddedChain(quote) == null || fmspc == null || ca == null || fmspc.toByteArray(Charsets.UTF_8).size != 12 ||
                    !isHex(fmspc) || (ca != "processor" && ca != "platform")
                ) {
                    throw invalid("dcap: failed to extract FMSPC/CA")
                }
                return Plan(tee, pckCertificate = null, lookup = Lookup(fmspc, ca), known = urls(tee, fmspc, ca))
            }
            2, 3 -> {
                val pcesvn = quote.certPceSvn ?: throw invalid("dcap: cert_type ${quote.certType} but missing encrypted PPID params")
                val fields = listOf(quote.qeId, quote.encryptedPpid, quote.certCpuSvn, quote.certPceId).map { (it ?: "").uppercase() }
                if (!fields.all(::isHex) || pcesvn !in 0..0xffff) throw invalid("dcap: failed to fetch PCK certificate", "pck_certificate")
                val svn = Hex.encode(byteArrayOf((pcesvn and 0xff).toByte(), (pcesvn shr 8).toByte())).uppercase()
                val url = endpoint(
                    "sgx", "pckcert?qeid=${fields[0]}&encrypted_ppid=${fields[1]}&cpusvn=${fields[2]}&pcesvn=$svn&pceid=${fields[3]}",
                    "pck_certificate",
                )
                return Plan(tee, pckCertificate = url, lookup = null, known = listOf("pck_certificate" to url))
            }
            else -> throw invalid("dcap: unsupported cert_type ${quote.certType}")
        }
    }

    private class Allowance(var left: Long) {
        fun limit(weight: Int): Int = minOf(MAX_BODY_BYTES.toLong(), left / weight).toInt()

        fun take(bytes: Int, weight: Int = 1) {
            left -= bytes.toLong() * weight
        }
    }

    suspend fun getCollateral(quote: Quote, pckExtension: suspend (ByteArray) -> PckExtension): ByteArray = fetchCollateral(quote, pckExtension).bytes

    private suspend fun fetchCollateral(quote: Quote, pckExtension: suspend (ByteArray) -> PckExtension): Fetched {
        val began = documents.monotonicNanos()

        suspend fun document(url: String, piece: String, weight: Int): Document {
            val most = documentLimit(weight)
            val key = documentKey(url, most)
            val known = documents.peek(key)
            val entry = known ?: documents.get(key) {
                val response = downloads.download(url, key = url, piece = piece, maxBodyBytes = most)
                IntelDocument(response.headers, response.body)
            }
            return Document(entry, documents.arrived(entry).takeIf { known != null || it < began })
        }
        val limit = maxCollateralBytes(environment.verifierLimits)
        val allowance = Allowance(limit.toLong())
        val plan = plan(quote)

        suspend fun get(piece: String, url: String, weight: Int = 1): Reply {
            if (allowance.limit(weight) <= 0) throw downloads.failure(CollateralUnavailableReason.BODY_TOO_LARGE, piece)
            val response = downloads.download(url, key = url, piece = piece, maxBodyBytes = allowance.limit(weight))
            val body = response.body
            allowance.take(body.size, weight)
            return Reply(response.headers, body)
        }
        fun chain(reply: Reply, vararg names: String, piece: String): String {
            val chain = issuerChain(reply.headers, names.asList()) ?: throw invalid("missing header \"${names[0]}\"", piece)
            allowance.take(chain.toByteArray(Charsets.UTF_8).size)
            return chain
        }

        var pckChain: String? = null
        var lookup = plan.lookup
        if (plan.pckCertificate != null) {
            val reply = get("pck_certificate", plan.pckCertificate)
            val fetched = decodePckCertificate(quote, reply.headers, reply.body)
            val pem = fetched.toByteArray(Charsets.UTF_8)
            allowance.take(pem.size)
            val platform = CertificateFields.pemCertificates(fetched).firstOrNull()?.let(CertificateFields::issuerNamesThePlatformCa)
                ?: throw invalid("dcap: failed to extract FMSPC/CA", "pck_certificate")
            val fmspc = try {
                pckExtension(pem).fmspc.uppercase()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw invalid("dcap: failed to extract FMSPC/CA", "pck_certificate", cause = e)
            }
            if (fmspc.toByteArray(Charsets.UTF_8).size != 12 || !isHex(fmspc)) throw invalid("dcap: failed to extract FMSPC/CA", "pck_certificate")
            lookup = Lookup(fmspc, if (platform) "platform" else "processor")
            pckChain = fetched
        }
        if (lookup == null) throw invalid("dcap: failed to extract FMSPC/CA")
        val urls = urls(plan.tee, lookup.fmspc, lookup.ca)

        // These documents do not depend on each other.
        val pckCrl: Reply
        val pckCrlIssuerChain: String
        val tcb: Reply
        val tcbInfoIssuerChain: String
        val qe: Reply
        val qeIdentityIssuerChain: String
        var rootCaCrl: ByteArray? = null
        var root: Reply? = null
        coroutineScope {
            val startLeft = allowance.left
            fun fetch(piece: String, url: String, weight: Int): Deferred<Result<Reply>> {
                return async {
                    if (Allowance(startLeft).limit(weight) <= 0) return@async Result.failure(downloads.failure(CollateralUnavailableReason.BODY_TOO_LARGE, piece))
                    try {
                        Result.success(Reply(document(url, piece, weight)))
                    } catch (e: Throwable) {
                        Result.failure(e)
                    }
                }
            }
            fun taken(outcome: Result<Reply>, piece: String, weight: Int): Reply {
                val reply = outcome.getOrThrow()
                if (reply.body.size > allowance.limit(weight)) throw downloads.failure(CollateralUnavailableReason.BODY_TOO_LARGE, piece)
                allowance.take(reply.body.size, weight)
                return reply
            }
            val pckCrlOutcome = fetch(urls[0].first, urls[0].second, weight = 2)
            val tcbOutcome = fetch(urls[1].first, urls[1].second, weight = 1)
            val qeOutcome = fetch(urls[2].first, urls[2].second, weight = 1)
            val pccsRootOutcome = if (!isPcs) fetch(urls[3].first, urls[3].second, weight = 1) else null

            pckCrl = taken(pckCrlOutcome.await(), urls[0].first, weight = 2)
            pckCrlIssuerChain = chain(pckCrl, "SGX-PCK-CRL-Issuer-Chain", piece = "pck_crl")
            tcb = taken(tcbOutcome.await(), urls[1].first, weight = 1)
            tcbInfoIssuerChain = chain(tcb, "SGX-TCB-Info-Issuer-Chain", "TCB-Info-Issuer-Chain", piece = "tcb_info")
            qe = taken(qeOutcome.await(), urls[2].first, weight = 1)
            qeIdentityIssuerChain = chain(qe, "SGX-Enclave-Identity-Issuer-Chain", piece = "qe_identity")

            if (pccsRootOutcome != null) {
                // Fall back to Intel's own copy when the PCCS cannot serve the root CRL.
                rootCaCrl = try {
                    val reply = taken(pccsRootOutcome.await(), urls[3].first, weight = 1)
                    root = reply
                    Hex.decodePlain(String(reply.body, Charsets.UTF_8))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
            }
        }
        currentCoroutineContext().ensureActive()
        if (rootCaCrl == null) {
            val certificate = CertificateFields.pemCertificates(qeIdentityIssuerChain).lastOrNull()
                ?: throw invalid("no certificates in QE identity issuer chain", "root_ca_crl")
            val named = CertificateFields.firstCrlDistributionPoint(certificate) ?: throw invalid("failed to extract CRL URL from root cert", "root_ca_crl")
            val url = trustedRootCrlUrl(named) ?: throw invalid("untrusted root CA CRL URL", "root_ca_crl")
            if (allowance.limit(2) <= 0) throw downloads.failure(CollateralUnavailableReason.BODY_TOO_LARGE, "root_ca_crl")
            val reply = Reply(document(url, "root_ca_crl", 2))
            if (reply.body.size > allowance.limit(2)) throw downloads.failure(CollateralUnavailableReason.BODY_TOO_LARGE, "root_ca_crl")
            allowance.take(reply.body.size, weight = 2)
            root = reply
            rootCaCrl = reply.body
        }

        val tcbDocument = signedDocument(tcb.body, "tcbInfo") ?: throw invalid("failed to parse TCB info JSON", "tcb_info")
        val qeDocument = signedDocument(qe.body, "enclaveIdentity") ?: throw invalid("failed to parse QE identity JSON", "qe_identity")
        val collateral = QuoteCollateralV3(
            pckCrlIssuerChain = pckCrlIssuerChain, rootCaCrl = Hex.encode(rootCaCrl), pckCrl = Hex.encode(pckCrl.body),
            tcbInfoIssuerChain = tcbInfoIssuerChain, tcbInfo = tcbDocument.document, tcbInfoSignature = Hex.encode(tcbDocument.signature),
            qeIdentityIssuerChain = qeIdentityIssuerChain, qeIdentity = qeDocument.document, qeIdentitySignature = Hex.encode(qeDocument.signature),
            pckCertificateChain = pckChain,
        )
        val encoded = encode(collateral)
        if (encoded.size > limit) throw downloads.failure(CollateralUnavailableReason.BODY_TOO_LARGE, null)
        val parts = listOfNotNull(pckCrl, tcb, qe, root).mapNotNull { it.document }
        used.set(parts.map { it.entry })
        return Fetched(encoded, since = parts.mapNotNull { it.since }.minOrNull())
    }

    private class Document(val entry: Download<String, IntelDocument>, val since: Long?)

    private class Reply(val headers: HttpHeaders, val body: ByteArray, val document: Document? = null) {
        constructor(document: Document) : this(document.entry.value.headers, document.entry.value.body, document)
    }

    fun decodePckCertificate(quote: Quote, headers: HttpHeaders, body: ByteArray): String {
        val piece = "pck_certificate"
        val pcesvn = quote.certPceSvn
        val cpusvn = Hex.decode(quote.certCpuSvn ?: "")
        if (pcesvn == null || cpusvn == null || cpusvn.size != 16) throw invalid("expected an encrypted PPID quote", piece)
        val levels = headers.values("SGX-TCBm")
        if (levels.isNotEmpty()) {
            val level = if (levels.size == 1) Hex.decodePlain(levels[0]) else null
            if (level == null || level.size != 18) throw invalid("invalid SGX-TCBm header", piece)
            val named = (level[16].toInt() and 0xff) or ((level[17].toInt() and 0xff) shl 8)
            if (!level.copyOf(16).contentEquals(cpusvn) || named != pcesvn) {
                throw invalid("SGX-TCBm does not match quote CPU and PCE versions", piece)
            }
        }
        val chain = issuerChain(headers, listOf("SGX-PCK-Certificate-Issuer-Chain"))
            ?: throw invalid("missing header \"SGX-PCK-Certificate-Issuer-Chain\"", piece)
        val text = Utf8.decode(body) ?: throw invalid("the PCK certificate is not text", piece)
        return Utf8.trimGoSpace(text) + "\n" + chain
    }

    class SignedDocument(val document: String, val signature: ByteArray)

    companion object {
        const val SERVICE = "intel_pcs"

        const val MAX_BODY_BYTES = 16 shl 20

        const val CERTIFICATE_SERVICE = NearAIHosts.INTEL_CERTIFICATES

        fun maxCollateralBytes(limits: VerifierLimits): Int = minOf(MAX_BODY_BYTES, limits.maxInputBytes)

        fun embeddedChain(quote: Quote): String? = quote.certChainPem?.takeIf { quote.certType == 5 && it.isNotEmpty() }

        fun isHex(text: String): Boolean =
            text.length % 2 == 0 && text.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' }

        private const val PCK_CRL_ISSUER_CHAIN = "pck_crl_issuer_chain"
        private const val ROOT_CA_CRL = "root_ca_crl"
        private const val PCK_CRL = "pck_crl"
        private const val TCB_INFO_ISSUER_CHAIN = "tcb_info_issuer_chain"
        private const val TCB_INFO = "tcb_info"
        private const val TCB_INFO_SIGNATURE = "tcb_info_signature"
        private const val QE_IDENTITY_ISSUER_CHAIN = "qe_identity_issuer_chain"
        private const val QE_IDENTITY = "qe_identity"
        private const val QE_IDENTITY_SIGNATURE = "qe_identity_signature"
        private const val PCK_CERTIFICATE_CHAIN = "pck_certificate_chain"

        fun encode(collateral: QuoteCollateralV3): ByteArray {
            val fields = LinkedHashMap<String, JsonValue>()
            fields[PCK_CRL_ISSUER_CHAIN] = JsonValue.Str(collateral.pckCrlIssuerChain)
            fields[ROOT_CA_CRL] = JsonValue.Str(collateral.rootCaCrl)
            fields[PCK_CRL] = JsonValue.Str(collateral.pckCrl)
            fields[TCB_INFO_ISSUER_CHAIN] = JsonValue.Str(collateral.tcbInfoIssuerChain)
            fields[TCB_INFO] = JsonValue.Str(collateral.tcbInfo)
            fields[TCB_INFO_SIGNATURE] = JsonValue.Str(collateral.tcbInfoSignature)
            fields[QE_IDENTITY_ISSUER_CHAIN] = JsonValue.Str(collateral.qeIdentityIssuerChain)
            fields[QE_IDENTITY] = JsonValue.Str(collateral.qeIdentity)
            fields[QE_IDENTITY_SIGNATURE] = JsonValue.Str(collateral.qeIdentitySignature)
            collateral.pckCertificateChain?.let { fields[PCK_CERTIFICATE_CHAIN] = JsonValue.Str(it) }
            return GoJson.encode(JsonValue.Obj(fields))
        }

        fun decode(bytes: ByteArray): QuoteCollateralV3 {
            val refused = VerifierException.InvalidInput("the cached Intel collateral is not one QuoteCollateralV3 JSON object")
            val fields = GoJson.parseObject(bytes) ?: throw refused
            fun text(name: String): String = (fields[name] as? JsonValue.Str)?.value ?: throw refused
            val chain = when (val value = fields[PCK_CERTIFICATE_CHAIN]) {
                null, JsonValue.Null -> null
                is JsonValue.Str -> value.value
                else -> throw refused
            }
            return QuoteCollateralV3(
                pckCrlIssuerChain = text(PCK_CRL_ISSUER_CHAIN), rootCaCrl = text(ROOT_CA_CRL), pckCrl = text(PCK_CRL),
                tcbInfoIssuerChain = text(TCB_INFO_ISSUER_CHAIN), tcbInfo = text(TCB_INFO), tcbInfoSignature = text(TCB_INFO_SIGNATURE),
                qeIdentityIssuerChain = text(QE_IDENTITY_ISSUER_CHAIN), qeIdentity = text(QE_IDENTITY), qeIdentitySignature = text(QE_IDENTITY_SIGNATURE),
                pckCertificateChain = chain,
            )
        }

        fun issuerChain(headers: HttpHeaders, names: List<String>): String? {
            for (name in names) {
                val value = headers[name]
                if (value.isNullOrEmpty()) continue
                val decoded = pathUnescape(value)
                    ?: throw CollateralUnavailable(CollateralUnavailableReason.INVALID, SERVICE, collateral = null, cause = Refused("invalid URL escape in $name"))
                return decoded
                    .replace("-----BEGIN+CERTIFICATE-----", "-----BEGIN CERTIFICATE-----")
                    .replace("-----END+CERTIFICATE-----", "-----END CERTIFICATE-----")
            }
            return null
        }

        fun pathUnescape(text: String): String? {
            val bytes = text.toByteArray(Charsets.UTF_8)
            val out = java.io.ByteArrayOutputStream(bytes.size)
            var i = 0
            while (i < bytes.size) {
                if (bytes[i].toInt() == '%'.code) {
                    if (i + 2 >= bytes.size) return null
                    val high = hexDigit(bytes[i + 1])
                    val low = hexDigit(bytes[i + 2])
                    if (high < 0 || low < 0) return null
                    out.write((high shl 4) or low)
                    i += 3
                } else {
                    out.write(bytes[i].toInt())
                    i++
                }
            }
            return Utf8.decode(out.toByteArray())
        }

        private fun hexDigit(b: Byte): Int = when (val c = b.toInt().toChar()) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }

        fun signedDocument(body: ByteArray, field: String): SignedDocument? {
            if (GoJson.parse(body, coerceInvalidUtf8 = true) === JsonValue.Null) return SignedDocument("", ByteArray(0))
            val members = GoJson.rawMembers(body) ?: return null
            var document = ""
            var signature = ""
            for ((name, value) in members) {
                if (Hex.foldAscii(name) == Hex.foldAscii(field)) {
                    document = String(value, Charsets.UTF_8)
                } else if (Hex.foldAscii(name) == "signature") {
                    when (val parsed = GoJson.parse(value, coerceInvalidUtf8 = true)) {
                        is JsonValue.Str -> signature = parsed.value
                        JsonValue.Null -> {}
                        else -> return null
                    }
                }
            }
            val decoded = Hex.decodePlain(signature) ?: return null
            return SignedDocument(document, decoded)
        }

        /** Only Intel's certificate service may serve the root CRL that a certificate names. */
        fun trustedRootCrlUrl(named: String): String? {
            val host = URI(CERTIFICATE_SERVICE).host
            for (scheme in listOf("https://", "http://")) {
                if (!named.startsWith(scheme + host)) continue
                var rest = named.substring(scheme.length + host.length)
                var port = ""
                for (allowed in listOf(":443", ":80")) {
                    if (port.isNotEmpty() || !rest.startsWith(allowed)) continue
                    // ":80" must not match ":8080".
                    val after = rest.substring(allowed.length)
                    if (after.isEmpty() || after.startsWith("/")) {
                        port = allowed
                        rest = after
                    }
                }
                if (rest.isNotEmpty() && !rest.startsWith("/")) return null
                val path = rest
                if (path.contains('#') || path.contains('\\') || path.startsWith("//") || !path.all { it.code > 0x20 && it.code < 0x7f } ||
                    SnpCollateralClient.hasDotSegment(path)
                ) {
                    return null
                }
                val url = CERTIFICATE_SERVICE + port + path
                return try {
                    URI(url)
                    url
                } catch (e: URISyntaxException) {
                    null
                }
            }
            return null
        }
    }
}
