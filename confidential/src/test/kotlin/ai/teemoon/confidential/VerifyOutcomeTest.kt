// ports: teemoonTests/VerifyOutcomeTests.swift (iOS, not in its public tree; part 2: a typed outcome per catalogue row, driven by the fixtures the
//        verifier tests already use; the reason strings frozen by hand from the Android verifiers as they stood on 41a3fc30)
//
// The DCAP, NRAS and TLS-probe verifiers answer with a typed outcome per catalogue row (docs/VERIFY_FAILURES.md 31-39, 47-69)
// beside the verdict the gates read. The strings below were copied from the Android verifiers BEFORE any outcome was typed:
// a typed case must map to exactly those bytes (Android's own where they already differed from iOS's).
package ai.teemoon.confidential

import ai.teemoon.confidential.KitFixtures.s
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.URI
import java.time.Instant

/** Every reason string the three Android verifiers printed before typing, byte for byte (41a3fc30). */
object FrozenReasons {
    val dcap: List<Pair<DcapOutcome, DcapVerification>> = listOf(
        DcapOutcome.DebugTD to DcapVerification.Failed("Debug mode is enabled"),
        DcapOutcome.AdvertisedReportData to DcapVerification.Failed("measurement cross-check mismatch between verifiers"),
        DcapOutcome.QuoteHex to DcapVerification.Failed("quote hex undecodable"),
        DcapOutcome.CollateralEvidence(PcsStatus(), "HTTP 404 from api.trustedservices.intel.com (tcb)") to
            DcapVerification.Failed("collateral: HTTP 404 from api.trustedservices.intel.com (tcb)"),
        DcapOutcome.CollateralOutage(PcsStatus(), "HTTP 500 from api.trustedservices.intel.com (identity)") to
            DcapVerification.Unchecked("collateral: HTTP 500 from api.trustedservices.intel.com (identity)"),
        DcapOutcome.VerifyFailed("Signature is invalid for qe_report in quote") to DcapVerification.Failed("Signature is invalid for qe_report in quote"),
        DcapOutcome.CrossCheck to DcapVerification.Failed("measurement cross-check mismatch between verifiers"),
        DcapOutcome.ListedNoQuote to DcapVerification.Failed("listed enclave carries no quote"),
        DcapOutcome.Verified(DcapTcbStatus.REVOKED, "01", "aa") to DcapVerification.Verified(DcapTcbStatus.REVOKED, "01", "aa"),
    )

    val nras: List<Pair<NrasOutcome, NrasVerification>> = listOf(
        NrasOutcome.Verified to NrasVerification.Verified,
        NrasOutcome.EvidenceAbsent to NrasVerification.Inconclusive("the model's hardware attestation is unavailable."),
        NrasOutcome.PayloadUnparseable to NrasVerification.Failed("GPU evidence payload unparseable"),
        NrasOutcome.NonceNotRecorded to NrasVerification.Inconclusive("this check failed inside teemoon, so it proves nothing."),
        NrasOutcome.PayloadNonce to NrasVerification.Failed("GPU evidence nonce mismatch (possible replay)"),
        NrasOutcome.Unreachable(TransportStatus.Http(503)) to NrasVerification.Inconclusive("NVIDIA attestation service unreachable"),
        NrasOutcome.Response to NrasVerification.Failed("unrecognized NRAS response"),
        NrasOutcome.Token(NrasOutcome.TokenProblem.UNRECOGNIZED) to NrasVerification.Failed("unrecognized NRAS token"),
        NrasOutcome.Token(NrasOutcome.TokenProblem.NOT_ES384) to NrasVerification.Failed("NRAS token is not ES384-signed"),
        NrasOutcome.Token(NrasOutcome.TokenProblem.NO_KID) to NrasVerification.Failed("NRAS token names no signing key"),
        NrasOutcome.Token(NrasOutcome.TokenProblem.ISSUER) to NrasVerification.Failed("NRAS token issuer is not NVIDIA"),
        NrasOutcome.Token(NrasOutcome.TokenProblem.NONCE) to NrasVerification.Failed("NRAS token nonce mismatch (possible replay)"),
        NrasOutcome.Token(NrasOutcome.TokenProblem.NO_WINDOW) to NrasVerification.Failed("NRAS token has no validity window"),
        NrasOutcome.Token(NrasOutcome.TokenProblem.OUTSIDE_WINDOW) to NrasVerification.Failed(NrasVerification.CLOCK, couldntCheck = true),
        NrasOutcome.JwksUnreachable(TransportStatus.Transport("offline")) to NrasVerification.Inconclusive("NVIDIA signing keys unreachable"),
        NrasOutcome.JwksKeyMissing("k1") to NrasVerification.Inconclusive("NRAS signing key k1 not in NVIDIA's key set"),
        NrasOutcome.Signature to NrasVerification.Failed("NRAS token signature invalid"),
        NrasOutcome.VerdictFail to NrasVerification.Failed("NVIDIA attestation verdict: FAIL"),
    )

    val tls: List<Pair<TlsProbeOutcome, TlsAttestation>> = listOf(
        TlsProbeOutcome.Verified to TlsAttestation.Verified,
        TlsProbeOutcome.NotPerformed to TlsAttestation.NotPerformed,
        TlsProbeOutcome.TeemoonFault to TlsAttestation.Inconclusive("this check failed inside teemoon, so it proves nothing."),
        TlsProbeOutcome.RequestFailed to TlsAttestation.Inconclusive("TLS attestation request failed"),
        TlsProbeOutcome.NoCertCaptured to TlsAttestation.Inconclusive("no server certificate captured"),
        TlsProbeOutcome.MissingFields to TlsAttestation.Failed("attestation response missing TLS fields"),
        // row 62's apostrophe is U+2019, as it shipped
        TlsProbeOutcome.SpkiUnreadable to TlsAttestation.Failed("could not read the TLS certificate’s public key"),
        TlsProbeOutcome.LiveCertDiffers to TlsAttestation.Failed("live TLS certificate does not match the attested fingerprint"),
        TlsProbeOutcome.QuoteUnparseable to TlsAttestation.Failed("could not parse the attestation quote"),
        TlsProbeOutcome.ReportDataShort to TlsAttestation.Failed("unexpected report_data length"),
        TlsProbeOutcome.Encoding to TlsAttestation.Failed("bad signing address or fingerprint encoding"),
        TlsProbeOutcome.NotInReportData to TlsAttestation.Failed("report_data does not bind the signing key + TLS certificate"),
        TlsProbeOutcome.Nonce to TlsAttestation.Failed("report_data nonce mismatch (possible replay)"),
        TlsProbeOutcome.QuoteUnchecked("collateral: pcs unreachable") to
            TlsAttestation.Inconclusive("TLS attestation quote couldn't be checked (collateral: pcs unreachable)"),
        TlsProbeOutcome.QuoteFailed("signature invalid") to TlsAttestation.Failed("TLS attestation quote failed DCAP verification (signature invalid)"),
        TlsProbeOutcome.QuoteTCB(DcapTcbStatus.REVOKED) to TlsAttestation.Failed("TLS attestation quote TCB status revoked is not accepted"),
    )
}

/** Typed verifier outcomes keep today's verdicts and strings (iOS TypedOutcomeStringTests). */
class TypedOutcomeStringTest {
    @Test fun everyDcapCaseMapsToItsFrozenVerdict() {
        for ((outcome, frozen) in FrozenReasons.dcap) assertEquals("$outcome", frozen, outcome.verification)
        assertEquals("one per DCAP case", 9, FrozenReasons.dcap.size)
    }

    @Test fun everyNrasCaseMapsToItsFrozenVerdict() {
        for ((outcome, frozen) in FrozenReasons.nras) assertEquals("$outcome", frozen, outcome.verification)
        assertEquals("rows 47-56, row 54 twice", 10, FrozenReasons.nras.mapNotNull { it.first.row }.toSet().size)
    }

    @Test fun everyTlsCaseMapsToItsFrozenVerdict() {
        for ((outcome, frozen) in FrozenReasons.tls) assertEquals("$outcome", frozen, outcome.verification)
        assertEquals("rows 57-69", 13, FrozenReasons.tls.mapNotNull { it.first.row }.toSet().size)
    }

    /** The listed and record-level lines read the typed outcome's verdict, so they are today's too. */
    @Test fun recordLevelReasonsAreUnchanged() {
        var record = RecordDcapOutcome(model = DcapOutcome.Verified(DcapTcbStatus.REVOKED, "", ""))
        assertEquals("model quote — TCB revoked by Intel", record.verification.failureReason)
        record = record.copy(model = DcapOutcome.Verified(DcapTcbStatus.CONFIGURATION_NEEDED, "", ""))
        assertEquals("model quote — TCB status configurationNeeded is not accepted (only up to date or out of date)", record.verification.failureReason)
        record = RecordDcapOutcome(listed = listOf(DcapOutcome.Verified(DcapTcbStatus.UP_TO_DATE, "", ""), DcapOutcome.ListedNoQuote))
        assertEquals("listed enclave 2 quote — listed enclave carries no quote", record.verification.failureReason)
        assertEquals(VerifyLeg.Listed(2), record.failedLeg?.first)
        assertEquals(NrasVerification.ListedFailed("NRAS token signature invalid"), NrasVerification.listed(NrasOutcome.Signature.verification, readInstance = false))
    }

    /** Android's record carries the compose managers' quotes too: their slots map through, and like the verdict's they name no leg. */
    @Test fun theComposeManagerSlotsMapThroughAndAreNotALeg() {
        val record = RecordDcapOutcome(manager = DcapOutcome.DebugTD, listedManagers = listOf(null, DcapOutcome.CrossCheck))
        assertEquals(DcapVerification.Failed("Debug mode is enabled"), record.verification.manager)
        assertEquals(listOf(null, DcapVerification.Failed("measurement cross-check mismatch between verifiers")), record.verification.listedManagers)
        assertNull("not among failureReason's quotes", record.verification.failureReason)
        assertNull(record.failedLeg)
    }

    @Test fun rowsAreTheCatalogueIds() {
        assertEquals("dcap.debugTD", DcapOutcome.DebugTD.row)
        assertNull(DcapOutcome.Verified(DcapTcbStatus.UP_TO_DATE, "", "").row)
        assertNull(DcapOutcome.Verified(DcapTcbStatus.OUT_OF_DATE, "", "").row)
        assertEquals("dcap.tcbNotAccepted", DcapOutcome.Verified(DcapTcbStatus.REVOKED, "", "").row)
        assertEquals("dcap.collateral.outage", DcapOutcome.CollateralOutage(PcsStatus(), "").row)
        assertEquals("dcap.listed.noQuote", DcapOutcome.ListedNoQuote.row)
        assertEquals("nras.jwks", NrasOutcome.JwksKeyMissing("k").row)
        assertEquals("tls.quoteDcap", TlsProbeOutcome.QuoteTCB(DcapTcbStatus.REVOKED).row)
    }
}

// MARK: - DCAP, rows 31-39

/** DCAP rows 31-39 through the real verifier and the real engine (near.ai's dcap.wasm through the SDK, #137; as DcapServiceTest). */
class DcapRowTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private fun record(quoteHex: String = KitFixtures.quoteHex, parse: TdxVerificationResult? = null, advertised: String? = null) = AttestationRecord(
        composeHash = "", mrtd = "", osImageHash = "", intelQuote = quoteHex, composeManifest = null, gpuArch = null, gpuNodeComposeHash = null,
        modelFileHash = null, signingAddress = null, gpuSigningAddress = null, modelEd25519PubKey = null,
        quoteVerification = parse, gpuQuoteVerification = null, modelQuoteVerification = null,
        fetchedAt = Instant.ofEpochSecond(KitFixtures.nowSecs), providerID = "p", gatewayAdvertisedReportData = advertised)

    private fun service() = DcapService(kitQuotes())

    /** The kit's endpoints, as the URLs the snapshot answers name them (SendGateRuleTest.endpointOf). */
    private fun endpointOf(url: String) = when {
        "/tcb?" in url -> "tcb"; "/pckcrl" in url -> "pckcrl"; "/qe/identity" in url -> "qeIdentity"; "RootCA" in url || "rootcacrl" in url -> "rootCrl"; else -> "?"
    }

    /** The snapshot answers every PCS request except [endpoint]'s, which gets [status] (-1: a timeout, as iOS's OneFails throws URLError.timedOut). */
    internal fun oneFails(endpoint: String, status: Int): DcapVerifier {
        val snapshot = KitFixtures.StubHttp()
        val http = CollateralHttpClient { url ->
            if (endpointOf(url) == endpoint) {
                if (status < 0) throw java.net.SocketTimeoutException("timeout")
                val u = URI(url); throw CollateralHttpException(status, u.host, u.path)
            }
            snapshot.get(url)
        }
        return DcapVerifier(kitQuotes(http))
    }

    @Test fun row31_aDebugTdIsTyped() = runBlocking {
        val record = record(quoteHex = LiveGlm53Reports.withDebugBit(KitFixtures.quoteHex))
        val outcome = service().check(record)
        assertEquals(DcapOutcome.DebugTD, outcome.gateway)
        assertEquals("dcap.debugTD", outcome.gateway?.row)
        assertEquals(VerifyLeg.Gateway, outcome.failedLeg?.first)
        assertEquals("gateway quote — Debug mode is enabled", service().verify(record).failureReason)
    }

    @Test fun row32_anAdvertisedReportDataIsTypedApartFromRow38() = runBlocking {
        val parse = TdxQuoteVerifier.verify(KitFixtures.quoteHex)
        val outcome = service().check(record(parse = parse, advertised = LiveGlm53Reports.flipped(parse.measurements.reportData.toHex())))
        assertEquals(DcapOutcome.AdvertisedReportData, outcome.gateway)
        assertEquals("dcap.advertisedReportData", outcome.gateway?.row)
        assertEquals(DcapVerification.Failed(QuoteChecks.REPORT_DATA_DISAGREES), outcome.verification.gateway)
    }

    @Test fun row33_undecodableHexIsTyped() = runBlocking {
        val outcome = DcapVerifier(intelDown()).check("zz")
        assertEquals(DcapOutcome.QuoteHex, outcome)
        assertEquals("dcap.quoteHex", outcome.row)
    }

    /** Rows 34 and 35 over sendgate.json's pcsStatus table: the PCS answer is a value, not a string to parse. */
    @Test fun rows34and35_everyPcsStatusIsAStructuredValue() = runBlocking {
        val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/sendgate.json")!!.reader().readText()).jsonObject
        val rows = kit.getValue("pcsStatus").jsonArray.map { it.jsonObject }
        assertTrue(rows.isNotEmpty())
        for (row in rows) {
            val endpoint = row.getValue("endpoint").jsonPrimitive.content; val status = row.getValue("status").jsonPrimitive.content.toInt()
            val outcome = oneFails(endpoint, status).check(KitFixtures.quoteHex)
            val pcs = outcome.pcsStatus
            assertNotNull("$endpoint $status: $outcome", pcs)
            val unchecked = row.getValue("class").jsonPrimitive.content == "unchecked"
            assertEquals("$endpoint $status", if (unchecked) "dcap.collateral.outage" else "dcap.collateral.evidence", outcome.row)
            assertEquals("$endpoint $status", "b0c06f000000", pcs!!.fmspc?.lowercase())
            // the SDK says no more than that nothing came back; the app's own client said the same for every failure of the network
            if (status < 0) assertEquals(TransportStatus.Transport("noResponse"), pcs.status)
            else {
                assertEquals("$endpoint $status", TransportStatus.Http(status), pcs.status)
                assertEquals("$endpoint $status", endpoint, pcs.endpoint)
            }
        }
    }

    @Test fun row34_theReasonIsTheOneThatShippedForA404() = runBlocking {
        val outcome = oneFails("tcb", 404).check(KitFixtures.quoteHex)
        assertEquals(DcapVerification.Failed("collateral: HTTP 404 from api.trustedservices.intel.com (tcb)"), outcome.verification)
        assertEquals("tcb", outcome.pcsStatus?.endpoint)
    }

    /** quotes.json's second negative: one byte of MRTD flipped inside the signed TD report, judged at its own time. */
    @Test fun row36_aDcapQvlRejectionIsTyped() = runBlocking {
        val tampered = KitFixtures.quoteNegatives[1]
        val outcome = DcapVerifier(kitQuotes(at = tampered["nowSecs"]!!.jsonPrimitive.long)).check(tampered["quoteHex"]!!.jsonPrimitive.content)
        assertTrue("got $outcome", outcome is DcapOutcome.VerifyFailed)
        assertEquals("dcap.verifyFailed", outcome.row)
        assertEquals(DcapVerification.Failed((outcome as DcapOutcome.VerifyFailed).dcapError), outcome.verification)
    }

    /**
     * quotes.json's first negative: the real quote two years after its collateral. dcap.wasm refuses it for the PCK CRL's window
     * (CrlExpired): revocation couldn't be checked, its own row (security review of, 2026-12-19), still a failed DCAP outcome,
     * which is what the kit pins ("dcapOutcome": "failed").
     */
    @Test fun row36_anExpiredIntelListIsRevocationUnchecked() = runBlocking {
        val outcome = DcapVerifier(kitQuotes(at = 1_846_886_400)).check(KitFixtures.quoteHex)
        assertTrue("got $outcome", outcome is DcapOutcome.RevocationUnchecked)
        assertEquals("dcap.crl.stale", outcome.row)
        val v = outcome.verification as DcapVerification.Failed
        assertTrue(v.isHardFailure)
        assertEquals(DcapVerification.CouldntCheck.INTEL_REVOCATION, v.couldntCheck)
    }

    @Test fun row37_aTcbOutsideTheAllowListIsTyped() = runBlocking {
        val outcome = DcapVerifier(kitQuotes()).check(KitFixtures.quoteHex)
        val tcb = outcome.tcbStatus
        assertNotNull(tcb)
        assertEquals(if (tcb!!.isAccepted) null else "dcap.tcbNotAccepted", outcome.row)
        assertEquals("dcap.tcbNotAccepted", DcapOutcome.Verified(DcapTcbStatus.REVOKED, "", "").row)
    }

    @Test fun row38_aParserDisagreementIsTyped() = runBlocking {
        val real = TdxQuoteVerifier.verify(KitFixtures.quoteHex); val m = real.measurements
        val mismatch = TdxVerificationResult(TdxMeasurements(m.mrtd, m.mrSeam, ByteArray(48), m.mrOwner, m.rtmr0, m.rtmr1, m.rtmr2, m.rtmr3, m.reportData), true, true, null)
        val outcome = service().check(record(parse = mismatch))
        assertEquals(DcapOutcome.CrossCheck, outcome.gateway)
        assertEquals("dcap.crossCheck", outcome.gateway?.row)
    }

    @Test fun row39_aListedEnclaveWithNoQuoteIsTyped() {
        assertEquals(DcapVerification.Failed("listed enclave carries no quote"), DcapOutcome.ListedNoQuote.verification)
        assertEquals("dcap.listed.noQuote", DcapOutcome.ListedNoQuote.row)
    }

    /** The legacy single-quote path answers the same verdict as the typed one. */
    @Test fun theLegacyPathAnswersTheSameVerdict() = runBlocking {
        val r = record(parse = TdxQuoteVerifier.verify(KitFixtures.quoteHex))
        assertEquals(service().verify(r), service().check(r).verification)
        val verifier = DcapVerifier(kitQuotes())
        assertEquals(verifier.verify(KitFixtures.quoteHex), verifier.check(KitFixtures.quoteHex).verification)
    }
}

// MARK: - NVIDIA NRAS, rows 47-56

/** NRAS rows 47-56 through the real verifier, over the captured evidence (NrasKit). */
class NrasRowTest {
    private fun stub(response: String?) = NrasHttpClient { _, _ -> response?.toByteArray() ?: throw IOException("unreachable") }
    private fun keys(data: String?) = NrasKeySource { data?.toByteArray() ?: throw IOException("keys unreachable") }
    private fun service(response: String?, jwks: NrasKeySource = keys(NrasKit.jwks), at: Double = NrasKit.verifiedAt) = NrasService(stub(response), jwks, now = { at })

    @Test fun theCapturedEvidenceVerifies() = runBlocking {
        assertEquals(NrasOutcome.Verified, service(NrasKit.nrasResponse).check(NrasKit.nvidiaPayload, NrasKit.requestNonce))
    }

    @Test fun rows48to50_payloadAndNonce() = runBlocking {
        val s = service(NrasKit.nrasResponse)
        assertEquals(NrasOutcome.PayloadUnparseable, s.check("not json", NrasKit.requestNonce))
        // protects: the nonce teemoon checks is the one near.ai's SDK holds NVIDIA's answer to, which takes the last name whatever its capitals
        for ((a, b) in listOf("nonce" to "NONCE", "Nonce" to "nonce", "nonce" to "nonce", "nonce" to "n\\u006fnce"))
            assertEquals("$a $b", NrasOutcome.PayloadUnparseable, s.check("""{"$a":"${NrasKit.requestNonce}","$b":"${NrasKit.requestNonce}","evidence_list":[]}""", NrasKit.requestNonce))
        assertEquals(NrasOutcome.NonceNotRecorded, s.check(NrasKit.nvidiaPayload, null))
        assertEquals(NrasOutcome.PayloadNonce, s.check(NrasKit.nvidiaPayload, "00".repeat(32)))
    }

    @Test fun row51_unreachableKeepsNvidiasStatus() = runBlocking {
        assertEquals(NrasOutcome.Unreachable(TransportStatus.Transport("other")), service(null).check(NrasKit.nvidiaPayload, NrasKit.requestNonce))
        val status = NrasService({ _, _ -> throw HttpStatusException(503, "HTTP 503 from NRAS") }, keys(NrasKit.jwks), now = { NrasKit.verifiedAt })
            .check(NrasKit.nvidiaPayload, NrasKit.requestNonce)
        assertEquals(NrasOutcome.Unreachable(TransportStatus.Http(503)), status)
        assertEquals(TransportStatus.Http(503), status.nrasStatus)
        assertEquals(NrasVerification.Inconclusive("NVIDIA attestation service unreachable"), status.verification)
    }

    @Test fun rows52and53_responseAndToken() = runBlocking {
        assertEquals(NrasOutcome.Response, service("{}").check(NrasKit.nvidiaPayload, NrasKit.requestNonce))
        // since the SDK of 2026-12-24 a token that can't be read is "invalid_signature", in near.ai's JavaScript spelling: row 55's words; it blocks as before
        assertEquals(NrasOutcome.Signature, service("""[["JWT","not-a-token"],{}]""").check(NrasKit.nvidiaPayload, NrasKit.requestNonce))
        for (reason in listOf("invalid_claims", "nonce_mismatch", "unsupported_algorithm")) assertEquals(NrasOutcome.Token(NrasOutcome.TokenProblem.UNRECOGNIZED),
            NearSdkNvidia.refused(ai.teemoon.nearai.NearAIException.detail(ai.teemoon.nearai.ErrorCode.GPU_JWT_VERIFICATION_FAILED, "reason", reason)))
        // The captured token checked 10 minutes after its window closed.
        val token = Json.parseToJsonElement(NrasKit.nrasResponse).jsonArray[0].jsonArray[1].jsonPrimitive.content
        val exp = Json.parseToJsonElement(String(java.util.Base64.getUrlDecoder().decode(token.split('.')[1]))).jsonObject["exp"]!!.jsonPrimitive.content.toDouble()
        assertEquals(NrasOutcome.Token(NrasOutcome.TokenProblem.OUTSIDE_WINDOW),
            service(NrasKit.nrasResponse, at = exp + 600).check(NrasKit.nvidiaPayload, NrasKit.requestNonce))
    }

    @Test fun row54_nvidiasKeySet() = runBlocking {
        assertEquals(NrasOutcome.JwksUnreachable(TransportStatus.Transport("other")),
            service(NrasKit.nrasResponse, keys(null)).check(NrasKit.nvidiaPayload, NrasKit.requestNonce))
        val refused = service(NrasKit.nrasResponse, NrasKeySource { throw HttpStatusException(502, "HTTP 502 from NRAS JWKS") })
            .check(NrasKit.nvidiaPayload, NrasKit.requestNonce)
        assertEquals(TransportStatus.Http(502), refused.nrasStatus)
        val unknown = service(NrasKit.nrasResponse, keys("""{"keys":[]}""")).check(NrasKit.nvidiaPayload, NrasKit.requestNonce)
        assertTrue("got $unknown", unknown is NrasOutcome.JwksKeyMissing && unknown.kid.isNotEmpty())
        assertEquals("nras.jwks", unknown.row)
    }

    /** nras.json's tampered case: the verdict claim flipped, NVIDIA's signature untouched. */
    @Test fun row55_aBrokenSignatureIsTyped() = runBlocking {
        val tampered = NrasKit.cases.first { it.reasonContains == "signature" }
        assertEquals(NrasOutcome.Signature, service(tampered.response).check(NrasKit.nvidiaPayload, tampered.expectedNonceHex))
    }

    @Test fun row56_nvidiasFailIsTyped() {
        assertEquals("nras.verdictFail", NrasOutcome.VerdictFail.row)
        assertTrue(NrasOutcome.VerdictFail.verification.isHardFailure)
    }

    /** A non-2xx is kept as its status and still reads and logs exactly as the plain IOException did. */
    @Test fun aKeptStatusChangesNoMessage() {
        val e: Exception = HttpStatusException(503, "HTTP 503 from NRAS")
        assertTrue("caught by every existing IOException handler", e is IOException)
        assertEquals("HTTP 503 from NRAS", e.message)
        assertEquals(IOException("HTTP 503 from NRAS").toString(), e.toString())
    }
}

// MARK: - Model-node TLS probe, rows 57-69

/** TLS probe rows 57-69 through the real verifier, over the captured exchange (TlsKit). */
class TlsProbeRowTest {
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    private fun bindings(quote: String = TlsKit.intelQuote, address: String = TlsKit.signingAddress, fp: String = TlsKit.tlsCertFingerprint,
                         cert: ByteArray = TlsKit.certDer, nonce: String = TlsKit.nonce) =
        TlsAttestationVerifier.bindingOutcome(quote, address, TlsKit.signingAlgo, fp, cert, nonce)

    private fun body() = """{"intel_quote":"${TlsKit.intelQuote}","signing_address":"${TlsKit.signingAddress}","signing_algo":"${TlsKit.signingAlgo}","tls_cert_fingerprint":"${TlsKit.tlsCertFingerprint}"}""".toByteArray()

    /**
     * Another certificate the probe connection could have seen: the captured one with a byte of its EC public key changed, so the DER
     * still walks and only the SPKI hash differs. (iOS uses its own throwaway certificate; tls.json's throwaway case doesn't walk on
     * Android, which is that case's own "failed".)
     */
    private val otherCert: ByteArray get() {
        val der = TlsKit.certDer.copyOf()
        val point = (0 until der.size - 4).first { der[it] == 0x03.toByte() && der[it + 1] == 0x42.toByte() && der[it + 2] == 0.toByte() && der[it + 3] == 0x04.toByte() }
        der[point + 10] = (der[point + 10].toInt() xor 0x01).toByte()
        return der
    }

    @Test fun theCapturedExchangeVerifiesAndRecordsBothKeys() {
        val read = TlsAttestationVerifier.readResponse(body(), TlsKit.certDer, TlsKit.nonce)
        assertEquals(TlsProbeOutcome.Verified, read.outcome)
        assertEquals(TlsKit.tlsCertFingerprint, read.fingerprint)
        assertEquals(TlsKit.tlsCertFingerprint.lowercase(), read.liveSPKI?.lowercase())
    }

    @Test fun rows60and61_captureAndFields() {
        assertEquals(TlsProbeOutcome.NoCertCaptured, TlsAttestationVerifier.readResponse("{}".toByteArray(), null, TlsKit.nonce).outcome)
        val missing = TlsAttestationVerifier.readResponse("""{"signing_address":"0x00"}""".toByteArray(), TlsKit.certDer, TlsKit.nonce)
        assertEquals(TlsProbeOutcome.MissingFields, missing.outcome)
        assertNotNull("the live key is recorded even when the report is short", missing.liveSPKI)
    }

    @Test fun row62_anUnreadableCertificate() {
        assertEquals(TlsProbeOutcome.SpkiUnreadable, bindings(cert = byteArrayOf(0x30, 0x03, 0x02)))
    }

    /** Row 63: both keys the comparison read are kept (catalogue `probeFingerprint`, `probeLiveSPKI`). */
    @Test fun row63_aDifferentLiveCertificateKeepsBothKeys() {
        val other = otherCert
        val read = TlsAttestationVerifier.readResponse(body(), other, TlsKit.nonce)
        assertEquals(TlsProbeOutcome.LiveCertDiffers, read.outcome)
        assertEquals(TlsKit.tlsCertFingerprint, read.fingerprint)
        assertEquals(TlsAttestationVerifier.spkiSha256(other), read.liveSPKI)
        assertNotEquals(TlsKit.tlsCertFingerprint.lowercase(), read.liveSPKI?.lowercase())
    }

    @Test fun rows64to68_theBindings() {
        assertEquals(TlsProbeOutcome.Verified, bindings())
        assertEquals(TlsProbeOutcome.QuoteUnparseable, bindings(quote = "00"))
        assertEquals(TlsProbeOutcome.Encoding, bindings(address = "0xzz"))
        assertEquals(TlsProbeOutcome.NotInReportData, bindings(address = "0x" + "0".repeat(40)))
        assertEquals(TlsProbeOutcome.Nonce, bindings(nonce = "00".repeat(32)))
        assertEquals("tls.reportDataShort", TlsProbeOutcome.ReportDataShort.row)
    }

    @Test fun row69_theProbeQuotesDcap() {
        assertEquals(TlsProbeOutcome.QuoteUnchecked("collateral: pcs unreachable"),
            TlsAttestationVerifier.withQuoteCheck(TlsProbeOutcome.Verified, DcapVerification.Unchecked("collateral: pcs unreachable")))
        assertEquals(TlsProbeOutcome.QuoteFailed("signature invalid"), TlsAttestationVerifier.withQuoteCheck(TlsProbeOutcome.Verified, DcapVerification.Failed("signature invalid")))
        assertEquals(TlsProbeOutcome.QuoteTCB(DcapTcbStatus.REVOKED),
            TlsAttestationVerifier.withQuoteCheck(TlsProbeOutcome.Verified, DcapVerification.Verified(DcapTcbStatus.REVOKED, "", "")))
        assertEquals(TlsProbeOutcome.Verified, TlsAttestationVerifier.withQuoteCheck(TlsProbeOutcome.Verified, DcapVerification.Verified(DcapTcbStatus.OUT_OF_DATE, "", "")))
        assertEquals(TlsProbeOutcome.Nonce, TlsAttestationVerifier.withQuoteCheck(TlsProbeOutcome.Nonce, DcapVerification.Failed("x")))
    }

    /** Rows 58, 59 and the probe's values through the whole check: its status, host, both keys and the quote's own DCAP outcome. */
    @Test fun theProbeKeepsItsValuesBesideTheVerdict() = runBlocking {
        val down = TlsAttestationVerifier(TlsProbe { throw java.net.SocketTimeoutException("timeout") }).check("https://glm-5-1.completions.near.ai/v1")
        assertEquals(TlsProbeOutcome.RequestFailed, down.outcome)
        assertEquals(TransportStatus.Transport("timedOut"), down.status)
        assertEquals("glm-5-1.completions.near.ai", down.host)
        val refused = TlsAttestationVerifier(TlsProbe { TlsProbeResult(502, ByteArray(0), null) }).check("https://x/v1")
        assertEquals(TlsProbeCheck(TlsProbeOutcome.RequestFailed, status = TransportStatus.Http(502), host = "x"), refused)
        assertEquals(TlsProbeOutcome.TeemoonFault, TlsAttestationVerifier(TlsProbe { error("never probed") }).check("not a url").outcome)
        val unchecked = DcapOutcome.CollateralOutage(PcsStatus(endpoint = "tcb", status = TransportStatus.Http(503)), "HTTP 503 from api.trustedservices.intel.com (tcb)")
        val probe = TlsAttestationVerifier(TlsProbe { TlsProbeResult(200, body(), TlsKit.certDer) }, quoteCheck = { unchecked })
        // the probe's nonce is its own: the captured quote echoes the capture's, so the bindings stop at row 68 before DCAP
        val run = probe.check("https://x/v1")
        assertEquals(TlsProbeOutcome.Nonce, run.outcome)
        assertEquals(TlsKit.tlsCertFingerprint, run.fingerprint)
        assertEquals(TlsKit.tlsCertFingerprint.lowercase(), run.liveSPKI?.lowercase())
        assertEquals(TransportStatus.Http(200), run.status)
        assertNull("DCAP never ran", run.quoteDCAP)
        assertEquals(probe.verify("https://x/v1"), run.verification)
    }

    /** Row 57 through the session: no direct host is recorded as not performed, beside the unchanged verdict. */
    @Test fun row57_noDirectHost() {
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { Provider.nearAI },
            services = ConfidentialSession.Services(skipLiveAttestation = true, directBase = { null }, checkTls = { error("no host, no probe") }),
            sealedModels = SealedModels(InMemorySealedModelStore()))
        s.verifyTls(Provider.nearAI)
        assertEquals(TlsAttestation.NotPerformed, s.tlsAttestation)
        assertEquals(TlsProbeOutcome.NotPerformed, s.verifyValues.tlsProbe?.outcome)
    }
}
