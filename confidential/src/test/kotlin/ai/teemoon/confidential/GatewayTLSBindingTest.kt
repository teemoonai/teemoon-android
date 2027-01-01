// ports: teemoonTests/GatewayTLSBindingTests.swift (iOS v1.3.2; SDK track C1a/C2, docs/NEARAI_SDK_C.md)
//        teemoonTests/GatewayTLSBindingTests.swift, ConformanceVectorsAttestation.swift (iOS v1.3.2; iOS release/1.1.2, the 1.2.0 gateway pin;
//        first at d8fab4f8 / 6a87b724 on release/1.1.1): tls.json 0.7.2's `gateway` block, every case yields exactly its outcome
//
// The gateway's attested TLS key and boot log, against a live capture of cloud-api.near.ai on 2026-11-19
// (include_tls_fingerprint=true; the peer leaf was captured on the same connection). Fixture vendored byte-identical from
// teemoon-ios 4f3e576e: fixtures/nearai-trust/nearai_live_gateway_tls_20261119.json.
package ai.teemoon.confidential

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

internal object LiveGatewayTLS {
    class Capture(val leg: JsonObject, val nonce: String, val peerSPKI: String, val peerLeafDER: ByteArray, val body: ByteArray)

    fun load(): Capture {
        val root = Json.parseToJsonElement(LiveGatewayTLS::class.java.getResource("/fixtures/nearai-trust/nearai_live_gateway_tls_20261119.json")!!.readText()).jsonObject
        val report = root.getValue("report").jsonObject
        return Capture(report.getValue("gateway_attestation").jsonObject, root.getValue("nonce").jsonPrimitive.content,
            root.getValue("peerSPKISHA256").jsonPrimitive.content, Base64.getDecoder().decode(root.getValue("peerLeafDERBase64").jsonPrimitive.content),
            report.toString().toByteArray())
    }

    fun reportData(c: Capture): ByteArray = TdxQuoteVerifier.verify(c.leg.getValue("intel_quote").jsonPrimitive.content).measurements.reportData

    /** [fingerprint] and [peer]: the argument's default is the capture's own; an explicit null means "absent". */
    fun check(c: Capture, reportData: ByteArray = reportData(c), fingerprint: Any? = KEEP, peer: Any? = KEEP): GatewayTLSBinding =
        GatewayTLSBinding.check(reportData, c.leg["signing_address"]?.jsonPrimitive?.content,
            (if (fingerprint === KEEP) c.leg["tls_cert_fingerprint"]?.jsonPrimitive?.content else fingerprint as String?),
            (if (peer === KEEP) c.peerSPKI else peer as String?))

    val KEEP = Any()
    const val BASE = "https://cloud-api.near.ai/v1"
}

class GatewayTLSBindingTest {
    @Test fun theLiveGatewayBindsItsCertificateToItsQuote() {
        val c = LiveGatewayTLS.load()
        assertEquals(c.peerSPKI, TlsAttestationVerifier.spkiSha256(c.peerLeafDER))
        assertEquals(GatewayTLSBinding.Bound, LiveGatewayTLS.check(c))
    }

    /** The five outcomes tls.json's `gateway` cases name (kit 0.7.2), 1:1: "bound" or "mismatch:<why>". */
    @Test fun theOutcomesAreNamedAsTheKitNamesThem() {
        assertEquals("bound", GatewayTLSBinding.Bound.outcome)
        assertEquals(setOf("mismatch:peerDiffers", "mismatch:fingerprintAbsent", "mismatch:fingerprintMalformed", "mismatch:notInReportData"),
            GatewayTLSBinding.Why.entries.map { GatewayTLSBinding.Mismatch(it).outcome }.toSet())
    }

    @Test fun anotherPeerKeyIsAMismatch() {
        val c = LiveGatewayTLS.load()
        assertEquals(GatewayTLSBinding.Mismatch(GatewayTLSBinding.Why.PEER_DIFFERS), LiveGatewayTLS.check(c, peer = "ab".repeat(32)))
    }

    @Test fun anAbsentFingerprintIsAMismatch() {
        val c = LiveGatewayTLS.load()
        assertEquals(GatewayTLSBinding.Mismatch(GatewayTLSBinding.Why.FINGERPRINT_ABSENT), LiveGatewayTLS.check(c, fingerprint = null))
        assertEquals(GatewayTLSBinding.Mismatch(GatewayTLSBinding.Why.FINGERPRINT_MALFORMED), LiveGatewayTLS.check(c, fingerprint = "zz"))
    }

    @Test fun aFingerprintTheQuoteDoesNotCommitToIsAMismatch() {
        val c = LiveGatewayTLS.load()
        val rd = LiveGatewayTLS.reportData(c).also { it[5] = (it[5].toInt() xor 1).toByte() }
        assertEquals(GatewayTLSBinding.Mismatch(GatewayTLSBinding.Why.NOT_IN_REPORT_DATA), LiveGatewayTLS.check(c, reportData = rd))
        // A fingerprint that is the peer's but not the quote's: the peer check alone must never pass it.
        val other = "cd".repeat(32)
        assertEquals(GatewayTLSBinding.Mismatch(GatewayTLSBinding.Why.NOT_IN_REPORT_DATA), LiveGatewayTLS.check(c, fingerprint = other, peer = other))
    }

    @Test fun aPeerNotCapturedStillNeedsTheQuoteBinding() {
        val c = LiveGatewayTLS.load()
        assertEquals(GatewayTLSBinding.Bound, LiveGatewayTLS.check(c, peer = null))
        val rd = LiveGatewayTLS.reportData(c).also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertEquals(GatewayTLSBinding.Mismatch(GatewayTLSBinding.Why.NOT_IN_REPORT_DATA), LiveGatewayTLS.check(c, reportData = rd, peer = null))
    }

    @Test fun theGatewayLegAsksForItsTLSFingerprint() {
        assertTrue("include_tls_fingerprint=true" in AttestationService.attestationUrl(LiveGatewayTLS.BASE, "n", includeTlsFingerprint = true))
        assertTrue("include_tls_fingerprint" !in AttestationService.attestationUrl(LiveGatewayTLS.BASE, "n"))
    }

    /** The gateway leg's request, through fetch, carries the ask; the other legs' do not. */
    @Test fun fetchAsksTheGatewayLegForItsTLSFingerprint() = runBlocking {
        val c = LiveGatewayTLS.load()
        val asked = mutableListOf<String>()
        AttestationService.fetch(LiveGatewayTLS.BASE, "", providerID = "p", http = { url, _ -> asked += url; 200 to c.body })
        assertTrue(asked.toString(), asked.isNotEmpty() && asked.all { "include_tls_fingerprint=true" in it })
    }

    /**
     * The live leg through fetch: the record keeps the fingerprint, and the signer stays bound under the TLS layout
     * (report_data[0:32] = SHA256(signer ‖ fingerprint)), so reply signatures still verify against the gateway key.
     */
    @Test fun aFetchedTLSLegKeepsItsFingerprintAndItsSigner() = runBlocking {
        val c = LiveGatewayTLS.load()
        val record = AttestationService.fetch(LiveGatewayTLS.BASE, "", providerID = "p", http = { _, _ -> 200 to c.body }, gatewayHttp = { _, _ -> Triple(200, c.body, c.peerSPKI) }, reports = NearKit.reports())
        assertEquals(c.leg["tls_cert_fingerprint"]?.jsonPrimitive?.content, record.gatewayTLS?.fingerprint)
        assertEquals(GatewayTLSBinding.Bound, record.gatewayTLSBinding)
        assertEquals(true, record.signingKeyBoundToHardware)
    }

    /** The connection that answered: its SPKI is the evidence's peer. */
    @Test fun aCapturingSeamGivesThePeerItsKey() = runBlocking {
        val c = LiveGatewayTLS.load()
        val record = AttestationService.fetch(LiveGatewayTLS.BASE, "", providerID = "p", http = { _, _ -> error("the gateway leg rides the capturing seam") },
            gatewayHttp = { _, _ -> Triple(200, c.body, c.peerSPKI) }, reports = NearKit.reports())
        assertEquals(c.peerSPKI, record.gatewayTLS?.peerSPKI)
        assertEquals(GatewayTLSBinding.Bound, record.gatewayTLSBinding)
        // …and another peer on the same bytes is the mismatch the gate blocks on.
        val other = AttestationService.fetch(LiveGatewayTLS.BASE, "", providerID = "p", http = { _, _ -> error("unused") },
            gatewayHttp = { _, _ -> Triple(200, c.body, "ab".repeat(32)) }, reports = NearKit.reports())
        assertEquals(GatewayTLSBinding.Mismatch(GatewayTLSBinding.Why.PEER_DIFFERS), other.gatewayTLSBinding)
        assertTrue(other.gatewayEvidenceBroken)
    }

    /**
     * tls.json 0.7.2 `gateway` (iOS, vendored from df34e700): the live leg and seven GatewayTLSBinding.check cases, each production's own
     * answer. Every case must produce exactly its outcome ("bound" or "mismatch:<kind>"), and the list is pinned as iOS pins it.
     */
    @Test fun theKitsGatewayCasesAreProductionsAnswers() {
        val g = Json.parseToJsonElement(GatewayTLSBindingTest::class.java.getResourceAsStream("/tls.json")!!.readBytes().decodeToString())
            .jsonObject.getValue("vectors").jsonObject.getValue("gateway").jsonObject
        fun str(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val cases = g.getValue("cases") as JsonArray
        assertEquals(listOf("bound", "mismatch:peerDiffers", "mismatch:fingerprintAbsent", "mismatch:fingerprintMalformed",
            "mismatch:notInReportData", "mismatch:notInReportData", "bound"), cases.map { str(it.jsonObject, "outcome") })
        for (c in cases.map { it.jsonObject }) {
            val got = GatewayTLSBinding.check(str(c, "reportDataHex")!!.hexToBytes(), str(g, "signingAddress"), str(c, "tlsCertFingerprintHex"), str(c, "peerSpkiSha256"))
            assertEquals(str(c, "note"), str(c, "outcome"), got.outcome)
        }
        // the capture's own parts agree with each other, and with the live fixture the rest of this class runs on
        val der = Base64.getDecoder().decode(str(g, "peerLeafDerB64")!!)
        assertEquals(str(g, "peerSpkiSha256"), TlsAttestationVerifier.spkiSha256(der))
        assertEquals(str(g, "tlsCertFingerprint")!!.lowercase(), str(g, "peerSpkiSha256"))
        val live = LiveGatewayTLS.load()
        assertEquals(live.peerSPKI, str(g, "peerSpkiSha256"))
        assertEquals(live.leg["intel_quote"]?.jsonPrimitive?.content, str(g, "intelQuote"))
        assertEquals(live.nonce, str(g, "nonce"))
    }

    // iOS: the preview carries a bound gateway, so "no evidence" is the record with its gatewayTLS removed
    @Test fun aRecordWithNoGatewayTLSEvidenceMakesNoBindingClaim() {
        val record = AttestationRecord.preview.copy(gatewayTLS = null)
        assertNull(record.gatewayTLSBinding)
        assertTrue(!record.gatewayEvidenceBroken)
        assertTrue(!AttestationRecord.preview.gatewayEvidenceBroken)
    }
}

class GatewayBootLogTest {
    private fun withTcb(leg: JsonObject, edit: (Map<String, kotlinx.serialization.json.JsonElement>) -> Map<String, kotlinx.serialization.json.JsonElement>): JsonObject {
        val info = leg.getValue("info").jsonObject; val tcb = info.getValue("tcb_info").jsonObject
        val edited = edit(tcb)
        // a log that is changed stands alone: beside the leg's own copy it would only be a second reading
        val whole = if (edited["event_log"] == tcb["event_log"]) leg else JsonObject(leg - "event_log")
        return JsonObject(whole + ("info" to JsonObject(info + ("tcb_info" to JsonObject(edited)))))
    }

    @Test fun theLiveGatewayBootLogReplaysToItsQuote() {
        assertEquals(BootLogReplay.Matches, GatewayBootLog.check(LiveGatewayTLS.load().leg))
    }

    @Test fun aComposeTheLogDoesNotRecordIsAMismatch() {
        val leg = withTcb(LiveGatewayTLS.load().leg) { it + ("app_compose" to JsonPrimitive(it.getValue("app_compose").jsonPrimitive.content + " ")) }
        assertEquals(BootLogReplay.Mismatch(BootLogReplay.What.COMPOSE_HASH), GatewayBootLog.check(leg))
    }

    @Test fun aDroppedEventIsAMismatch() {
        val leg = withTcb(LiveGatewayTLS.load().leg) { tcb ->
            val log = tcb.getValue("event_log") as JsonArray
            val i = log.indexOfFirst { it.jsonObject["event"]?.jsonPrimitive?.content == "instance-id" }
            tcb + ("event_log" to JsonArray(log.filterIndexed { n, _ -> n != i }))
        }
        assertEquals(BootLogReplay.Mismatch(BootLogReplay.What.RTMR3), GatewayBootLog.check(leg))
    }

    /** An empty top-level `event_log` is no second copy: tcb_info's list is read. */
    @Test fun anEmptyTopListIsNotThere() {
        val leg = LiveGatewayTLS.load().leg
        assertEquals(BootLogReplay.Matches, GatewayBootLog.check(JsonObject(leg + ("event_log" to JsonPrimitive("[]")))))
    }

    /** protects: near.ai's SDK's verified reading counts. A report without the app's own list takes it, a list that says something else is refused, and one nobody verified has no claim. */
    @Test fun aVerifiedReportWithNoListOfItsOwnIsReadAsTheSdkMeasuredIt() {
        val leg = LiveGatewayTLS.load().leg; val info = leg.getValue("info").jsonObject
        val own = Rtmr3Replay.read(leg, leg.getValue("intel_quote").jsonPrimitive.content).measured!!
        fun said(os: String? = own.osImageHash, compose: String? = own.composeHash) = ReportCheck(verifiedReport(ai.near.inference.SigningIdentity(ai.near.inference.SigningAlgorithm.ECDSA, "0x" + "11".repeat(20)), gateway = true,
            measured = ai.near.inference.verifier.RuntimeMeasurements(osImageHash = os, composeHash = compose, instanceId = own.instanceId, mrKms = own.mrKms)), null, DcapOutcome.Verified(DcapTcbStatus.UP_TO_DATE, "", ""))
        for (none in listOf<(Map<String, kotlinx.serialization.json.JsonElement>) -> Map<String, kotlinx.serialization.json.JsonElement>>({ it - "event_log" }, { it + ("event_log" to kotlinx.serialization.json.JsonNull) }, { it + ("event_log" to JsonArray(emptyList())) })) {
            val bare = withTcb(leg) { none(it) }
            assertEquals(BootLogReplay.Matches, GatewayBootLog.check(bare, said()))
            assertEquals("the guest image it claims", BootLogReplay.Mismatch(BootLogReplay.What.OS_IMAGE_HASH), GatewayBootLog.check(bare, said(os = "ab".repeat(32))))
            assertEquals("no compose file measured", BootLogReplay.Absent, GatewayBootLog.check(bare, said(compose = null)))
            assertEquals("nobody verified it", BootLogReplay.Absent, GatewayBootLog.check(bare))
        }
        assertEquals(BootLogReplay.Matches, GatewayBootLog.check(leg, said()))
        assertTrue("its own list says something else", GatewayBootLog.check(leg, said(compose = "ab".repeat(32))) is BootLogReplay.Mismatch)
    }

    @Test fun aLegWithNoQuoteMakesNoClaim() {
        assertEquals(BootLogReplay.Absent, GatewayBootLog.check(buildJsonObject { put("signing_address", "0x") }))
    }

    @Test fun aFetchKeepsTheGatewayBootLogResult() = runBlocking {
        val c = LiveGatewayTLS.load()
        val record = AttestationService.fetch(LiveGatewayTLS.BASE, "", providerID = "p", http = { _, _ -> error("unused") }, gatewayHttp = { _, _ -> Triple(200, c.body, c.peerSPKI) }, reports = NearKit.reports())
        assertEquals(BootLogReplay.Matches, record.gatewayBootLog)
    }
}
