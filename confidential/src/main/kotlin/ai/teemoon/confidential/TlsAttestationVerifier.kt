// ports: teemoon/Confidential/TLSAttestationVerifier.swift (iOS v1.3.0; the verifier; TlsAttestation is its own file)
//        teemoon/Confidential/TLSAttestationVerifier.swift (iOS v1.3.0; backlog #10 part 2: check / readResponse / bindingOutcome, the typed outcome per row 57-69 and the probe's values)
//        teemoon/Confidential/TLSAttestationVerifier.swift (iOS v1.3.0; backlog #52 part 2: the probe quote's collateral from the disk cache)
//
// TLS attestation — proves the HTTPS connection terminates INSIDE the model
// TEE, so nothing between the device and the enclave (network, load
// balancers, near.ai's own infrastructure) can read the traffic.
//
// near.ai's documented flow (docs.near.ai/cloud/verification/tls):
//  1. Request `…/attestation/report?include_tls_fingerprint=true` from the
//     model's direct host, capturing the live server certificate over the
//     SAME TLS connection (a second connection could hit a different backend
//     and mismatch). CA validation is intentionally skipped — the enclave
//     self-signs; trust comes from the hardware attestation, not a CA.
//  2. With the flag, `report_data[0:32] == SHA256(signing_address ‖ tls_cert_fingerprint)`,
//     where `tls_cert_fingerprint` = SHA256(cert SubjectPublicKeyInfo), and
//     `report_data[32:64] == nonce`.
//  3. The live certificate's own SPKI hash must equal the attested
//     `tls_cert_fingerprint` — that's what proves the connection ends in the TEE.
//
// Because the flag changes the report_data[0:32] layout, this runs as a
// SEPARATE attestation request, independent of the main attestation flow.
package ai.teemoon.confidential

import ai.teemoon.providers.TeemoonHttp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** One probe's answer: the response body, and the leaf certificate of the connection it came over. */
data class TlsProbeResult(val status: Int, val body: ByteArray, val leafCertificateDer: ByteArray?)

/** The probe seam: GET [url] over a fresh connection, accepting ANY server certificate, never following redirects. */
fun interface TlsProbe {
    suspend fun get(url: String): TlsProbeResult
}

/**
 * The real probe. A dedicated client so accepting the enclave's self-signed
 * certificate is scoped to THIS request and never affects the app's other
 * traffic. Never follows redirects: the probe's evidence only means anything
 * on the ORIGINAL connection, and a client that accepts any server trust must
 * not be steerable to a different host.
 */
class OkHttpTlsProbe : TlsProbe {
    // NOTHING ABOUT A REQUEST IS KEPT HERE: the app has one probe, and two checks run on it at once when the model is switched. Until 2026-12-24 the last
    // handshake's certificate stood in a field, whichever request it was made for (TLA+ tls-probe).

    /**
     * Its own SSLContext and client, so no session is resumed (a resumed one shows no certificate) and no pooled connection answers. [leaf] is told the
     * certificate of the connection each answer came over, read from that connection itself: a retry's is the one it was answered on.
     */
    private fun freshClient(leaf: (ByteArray?) -> Unit): OkHttpClient {
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), SecureRandom()) }
        // Its own dispatcher too, not only its own pool: get() shuts the executor down after the probe, and the builder's
        // default is the ONE dispatcher every client in the app shares. Shutting that one down made every later enqueued
        // call fail "executor rejected" (re-verify after the first probe, 1.1.1 frame-5 capture, 2026-11-22).
        return TeemoonHttp.builder().sslSocketFactory(ctx.socketFactory, trustAll).hostnameVerifier { _, _ -> true }
            .followRedirects(false).followSslRedirects(false).callTimeout(20, TimeUnit.SECONDS)
            .dispatcher(okhttp3.Dispatcher())
            .connectionPool(okhttp3.ConnectionPool(0, 1, TimeUnit.NANOSECONDS))
            // The socket's session, not OkHttp's handshake: that one lists only certificates a trusted root leads to, and this client trusts none
            .addNetworkInterceptor { chain ->
                leaf(null)
                val own = runCatching { (chain.connection()?.socket() as? SSLSocket)?.session?.peerCertificates?.firstOrNull()?.encoded }.getOrNull()
                chain.proceed(chain.request()).also { leaf(own) }
            }.build()
    }

    override suspend fun get(url: String): TlsProbeResult = withContext(Dispatchers.IO) {
        var leaf: ByteArray? = null
        val client = freshClient { leaf = it }
        try {
            val call = client.newCall(TlsAttestationVerifier.makeProbeRequest(url))
            // a check that is stopped (the model switched) ends its request with it
            coroutineScope {
                val watch = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
                try { call.execute().use { r -> TlsProbeResult(r.code, r.body.bytes(), leaf) } } catch (e: IOException) { ensureActive(); throw e } finally { watch.cancel() }
            }
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}

class TlsAttestationVerifier(
    private val probe: TlsProbe = OkHttpTlsProbe(),
    private val log: (String) -> Unit = {},
    /** What verifies the probe's quote: the check the record's quotes go through (AppState passes the same one). */
    private val quotes: TdxQuoteCheck = TdxQuoteCheck { quote, pck -> NearSdkHardware.inMemory.tdx.check(quote, pck) },
    /**
     * The probe quote goes through DCAP like the record's quotes (iOS): a quote that is only parsed binds a
     * fingerprint anyone could have written.
     */
    private val quoteCheck: suspend (String) -> DcapOutcome = { hex -> DcapVerifier(quotes, log).check(hex) },
    /**
     * AMD's check for a probe an SEV-SNP guest answers (1.2.2, android leads; iOS port pending (1.2.2)): the one the fetch uses. With
     * none wired the probe reads TDX only, and an SNP answer fails as a quote that does not parse.
     */
    private val snp: () -> SnpHardwareCheck? = { AttestationService.snpHardware },
    private val nowSecs: () -> Long = { System.currentTimeMillis() / 1000 },
    private val nonces: () -> String = { AttestationService.randomNonce() },
    /** The log [quotes] and AMD's check note their errors in; null: nothing is noted. */
    private val failures: NearFailureLog? = null,
) {

    /** Fetches attestation with `include_tls_fingerprint=true` over a fresh TLS connection to [directBaseUrl], captures that connection's certificate, and verifies the bindings. */
    /** What the SDK said of the probe's own report, for the trust page alone: the record never carries that report. */
    private fun noteProbe(host: String?, evidence: String?) {
        val log = failures ?: return
        log.note(NearFailureLog.Subject.Probe(host ?: return), evidence?.let { log.failures(NearFailureLog.evidence(it)) }.orEmpty())
    }

    /** Main-safe: the report's bindings and its quote's DCAP check run off the caller's thread. */
    // An SEV-SNP guest's probe is complete only once its guest is matched to the record's list, which the session does from [check]'s
    // answer. This verdict-only form cannot be matched to anything, so such a probe fails here rather than pass unmatched (1.2.2).
    suspend fun verify(directBaseUrl: String): TlsAttestation =
        check(directBaseUrl).let { if (it.snp && it.outcome == TlsProbeOutcome.Verified) TlsProbeOutcome.SnpUnlisted.verification else it.verification }

    /**
     * [verify], typed by catalogue row, with what the probe saw (both keys, the status, the host). The gates read only its
     * `verification`. Main-safe, as [verify].
     */
    suspend fun check(directBaseUrl: String): TlsProbeCheck = withContext(kotlinx.coroutines.Dispatchers.Default) { checkHere(directBaseUrl) }

    private suspend fun checkHere(directBaseUrl: String): TlsProbeCheck {
        val nonce = nonces()
        val url = directBaseUrl.trimEnd('/') + "/attestation/report?include_tls_fingerprint=true&signing_algo=ecdsa&nonce=$nonce"
        val probeCheck = TlsProbeCheck(TlsProbeOutcome.TeemoonFault, host = directBaseUrl.toHttpUrlOrNull()?.host)
        // An address teemoon can't build is teemoon's fault (iOS: URLComponents fails), not an outage: it asks with the approved line.
        if (url.toHttpUrlOrNull() == null) return probeCheck
        noteProbe(probeCheck.host, null)
        val result = try { CheckTimes.timed("request ${probeCheck.host} (the probe)") { probe.get(url) } } catch (e: CancellationException) { throw e } catch (e: Exception) {
            return probeCheck.copy(outcome = TlsProbeOutcome.RequestFailed, status = TransportStatus.of(e))
        }
        val answered = probeCheck.copy(status = TransportStatus.Http(result.status))
        if (result.status != 200) return answered.copy(outcome = TlsProbeOutcome.RequestFailed)
        val amd = snp()
        val read = readResponse(result.body, result.leafCertificateDer, nonce, snpWired = amd != null)
        var check = answered.copy(outcome = read.outcome, fingerprint = read.fingerprint, liveSPKI = read.liveSPKI)
        // An SEV-SNP guest answered: the live certificate is the attested one (readResponse); now the report itself, as the fetch checks a
        // leg: AMD's signature, sha256(address ‖ fingerprint) then this probe's nonce, and the launch. Anything short of all of them
        // fails the probe, AMD not answering included. The session then matches the guest, and the key service it names, to the list.
        if (read.snpLeg != null && amd != null && read.outcome == TlsProbeOutcome.Verified) {
            val address = (read.snpLeg["signing_address"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            val leg = AttestationService.snpLeg(read.snpLeg, AttestationService.tlsBinding(address, read.fingerprint), nonce, amd, nowSecs())
            noteProbe(probeCheck.host, ModelCandidates.snpEvidenceHex(read.snpLeg))
            check = when {
                leg == null -> check.copy(outcome = TlsProbeOutcome.MissingFields)
                leg.clean -> check.copy(snp = true, snpInstanceId = leg.instanceId, snpKeyProviderId = leg.keyProviderId, quoteDCAP = leg.dcap)
                else -> check.copy(outcome = TlsProbeOutcome.Snp(leg.why ?: ModelCandidates.Why.QUOTE_INVALID), snp = true, quoteDCAP = leg.dcap)
            }
        }
        if (read.outcome == TlsProbeOutcome.Verified && read.quote != null) {
            val dcap = CheckTimes.timed("the probe's quote checked") { quoteCheck(read.quote) }
            noteProbe(probeCheck.host, read.quote)
            check = check.copy(outcome = withQuoteCheck(read.outcome, dcap.verification), quoteDCAP = dcap)
        }
        val outcome = check.verification
        if (outcome is TlsAttestation.Failed) log("[tls] ${outcome.reason}")
        return check
    }

    companion object {
        /**
         * Builds the probe request. DELIBERATELY UNAUTHENTICATED — no
         * Authorization header, ever. The attestation report is public
         * evidence, and this request rides a client that accepts ANY server
         * trust *before* the fingerprint binding is checked — so a bearer
         * token attached here would be handed to whoever answers, including an
         * on-path attacker.
         */
        fun makeProbeRequest(url: String): Request = Request.Builder().url(url).get().build()

        /**
         * Bindings first, then DCAP on the same quote. A DCAP hard failure (bad quote, collateral unreachable, TCB
         * outside the allow-list) fails the check, as it does for the record's quotes. Until 1.0.6 the probe quote was
         * parsed for its report_data and never DCAP-verified.
         */
        fun withQuoteCheck(bindings: TlsAttestation, dcap: DcapVerification): TlsAttestation {
            if (bindings != TlsAttestation.Verified) return bindings
            return withQuoteCheck(TlsProbeOutcome.Verified, dcap).verification
        }

        /** [withQuoteCheck], typed: row 69's three cases. */
        fun withQuoteCheck(bindings: TlsProbeOutcome, dcap: DcapVerification): TlsProbeOutcome {
            if (bindings != TlsProbeOutcome.Verified) return bindings
            return when (dcap) {
                // Not hard is not verified: a quote Intel couldn't check proves nothing about the connection (iOS)
                is DcapVerification.Unchecked -> TlsProbeOutcome.QuoteUnchecked(dcap.reason)
                is DcapVerification.Failed -> TlsProbeOutcome.QuoteFailed(dcap.reason, dcap.couldntCheck)
                is DcapVerification.Verified -> if (dcap.isHardFailure) TlsProbeOutcome.QuoteTCB(dcap.tcbStatus) else TlsProbeOutcome.Verified
            }
        }

        /** The probe's 200 body against the live certificate; the quote comes back for the DCAP step. */
        fun verifyResponse(body: ByteArray, liveCertDer: ByteArray?, nonceHex: String): Pair<TlsAttestation, String?> =
            readResponse(body, liveCertDer, nonceHex).let { it.outcome.verification to it.quote }

        /** [verifyResponse], typed, with both keys it read: the attested fingerprint and the live certificate's SPKI hash. */
        data class ProbeRead(val outcome: TlsProbeOutcome, val quote: String?, val fingerprint: String?, val liveSPKI: String?,
            /** The answer itself, when an SEV-SNP guest gave it and its certificate matched: [outcome] Verified then says only that much. */
            val snpLeg: JsonObject? = null)

        fun readResponse(body: ByteArray, liveCertDer: ByteArray?, nonceHex: String, snpWired: Boolean = false): ProbeRead {
            // Not captured is our capture or the connection: soft. A captured certificate that won't parse is evidence.
            if (liveCertDer == null) return ProbeRead(TlsProbeOutcome.NoCertCaptured, null, null, null)
            // the live key is recorded even when the report is short (row 61 keeps it too)
            val liveSpki = spkiSha256(liveCertDer)
            val report = runCatching { Json.parseToJsonElement(String(body, Charsets.UTF_8)) as? JsonObject }.getOrNull()
            fun field(k: String) = (report?.get(k) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            val quote = field("intel_quote"); val address = field("signing_address"); val fingerprint = field("tls_cert_fingerprint")
            // No TDX quote and an SNP report beside it (1.2.2): the certificate is compared here, the report by the caller under AMD's check.
            if (snpWired && quote.isNullOrEmpty() && address != null && fingerprint != null && report != null && ModelCandidates.snpEvidenceHex(report) != null) {
                if (liveSpki == null) return ProbeRead(TlsProbeOutcome.SpkiUnreadable, null, fingerprint, null)
                if (!liveSpki.equals(fingerprint, ignoreCase = true)) return ProbeRead(TlsProbeOutcome.LiveCertDiffers, null, fingerprint, liveSpki)
                return ProbeRead(TlsProbeOutcome.Verified, null, fingerprint, liveSpki, snpLeg = report)
            }
            if (quote == null || address == null || fingerprint == null) return ProbeRead(TlsProbeOutcome.MissingFields, null, null, liveSpki)
            return ProbeRead(bindingOutcome(quote, address, field("signing_algo") ?: "ecdsa", fingerprint, liveCertDer, nonceHex), quote, fingerprint, liveSpki)
        }

        /** Verifies the three TLS-attestation bindings. Pure — no network. */
        fun verifyBindings(quoteHex: String, signingAddress: String, signingAlgo: String, tlsCertFingerprintHex: String, liveCertDer: ByteArray, nonceHex: String): TlsAttestation =
            bindingOutcome(quoteHex, signingAddress, signingAlgo, tlsCertFingerprintHex, liveCertDer, nonceHex).verification

        /** [verifyBindings], typed by catalogue row (62-68). */
        fun bindingOutcome(quoteHex: String, signingAddress: String, signingAlgo: String, tlsCertFingerprintHex: String, liveCertDer: ByteArray, nonceHex: String): TlsProbeOutcome {
            // 1. The live certificate's SPKI hash must equal the attested value — this is what proves the connection terminates in the TEE.
            //    The hash covers the whole SPKI whatever its key type, so null here is malformed DER, never "unsupported".
            val liveSpki = spkiSha256(liveCertDer) ?: return TlsProbeOutcome.SpkiUnreadable
            if (!liveSpki.equals(tlsCertFingerprintHex, ignoreCase = true)) return TlsProbeOutcome.LiveCertDiffers
            // 2. report_data[0:32] == SHA256(signing_address ‖ tls_cert_fingerprint)
            val reportData = runCatching { QuoteParser.parseHex(quoteHex).body.reportData }.getOrNull()
                ?: return TlsProbeOutcome.QuoteUnparseable
            if (reportData.size < 64) return TlsProbeOutcome.ReportDataShort
            val addrHex = if (signingAlgo.lowercase() == "ecdsa" && signingAddress.startsWith("0x")) signingAddress.substring(2) else signingAddress
            val addrBytes = addrHex.hexToBytesOrNull(); val fpBytes = tlsCertFingerprintHex.hexToBytesOrNull()
            if (addrBytes == null || fpBytes == null) return TlsProbeOutcome.Encoding
            val expected = MessageDigest.getInstance("SHA-256").digest(addrBytes + fpBytes)
            if (!reportData.copyOfRange(0, 32).contentEquals(expected)) return TlsProbeOutcome.NotInReportData
            // 3. report_data[32:64] == nonce (freshness)
            val nonceBytes = nonceHex.hexToBytesOrNull()
            if (nonceBytes == null || !reportData.copyOfRange(32, 64).contentEquals(nonceBytes)) return TlsProbeOutcome.Nonce
            return TlsProbeOutcome.Verified
        }

        /**
         * SHA-256 of the certificate's SubjectPublicKeyInfo, hex. The same DER
         * walk as iOS (Certificate → tbsCertificate → skip [0]version?, serial,
         * sigAlg, issuer, validity, subject → SPKI), so both platforms refuse
         * the same malformed blobs.
         */
        fun spkiSha256(certDer: ByteArray): String? {
            val b = certDer
            val cert = readTlv(b, 0) ?: return null
            val tbs = readTlv(b, cert.contentStart) ?: return null
            var i = tbs.contentStart
            val first = readTlv(b, i) ?: return null
            if (first.tag == 0xA0) i = first.next   // optional explicit version [0]
            repeat(5) { val e = readTlv(b, i) ?: return null; i = e.next }   // serial, sigAlg, issuer, validity, subject
            val spki = readTlv(b, i) ?: return null
            if (spki.next > b.size) return null
            return MessageDigest.getInstance("SHA-256").digest(b.copyOfRange(i, spki.next)).toHex()
        }

        private class Tlv(val tag: Int, val contentStart: Int, val contentLen: Int, val next: Int)

        /** Reads one DER TLV at [i]. */
        private fun readTlv(b: ByteArray, i: Int): Tlv? {
            if (i + 1 >= b.size) return null
            val tag = b[i].toInt() and 0xFF
            var j = i + 1
            var len = b[j].toInt() and 0xFF; j += 1
            if (len and 0x80 != 0) {
                val n = len and 0x7F
                if (n == 0 || n > 4 || j + n > b.size) return null
                len = 0
                repeat(n) { k -> len = (len shl 8) or (b[j + k].toInt() and 0xFF) }
                j += n
            }
            if (j + len > b.size) return null
            return Tlv(tag, j, len, j + len)
        }
    }
}
