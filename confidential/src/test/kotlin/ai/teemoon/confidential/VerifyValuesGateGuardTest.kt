// ports: teemoonTests/VerifyValuesGateGuardTests.swift (iOS, not in its public tree; part 2's trust rule: typed outcomes and recorded values are
//        display only)
//
// Every sendgate.json vector gives the same gate, ask inputs and reason strings with every value recorded (all failing, or
// all passing) as with none, and still the one the kit names. The pcsStatus and nrasTlsCases tables land in their class
// through the typed path. The exposurescope vectors don't touch the verifiers; ExposureScopeKitTest runs them in this suite.
//
// Android: the ask itself (E2EEAsk, SendChoices.kt) is the app module's. It is a pure function of the session values
// compared here (degradeIsHardFailure, softButSealed, e2eeDegradedReason, tierGaveUp, enclaveListFailedAsks, keyRejectedAsks,
// readNodeUnreachedAsks, tierDowngradeAsk, gatewayUncheckedAsk); the app's VerifyValuesAskGuardTest compares the ask's title,
// message and choices on the sessions it can build, and scans the app's gate files.
package ai.teemoon.confidential

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException

class VerifyValuesGateGuardTest {
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    private val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/sendgate.json")!!.reader().readText()).jsonObject

    /** Everything a send or a trust screen reads off the session for its gate and its words. */
    data class Gate(
        val policy: TrustSendPolicy, val alert: String, val state: AttestationState, val pending: Boolean, val reason: String?,
        val afterConfirmations: TrustSendPolicy, val requiresConfirmation: Boolean, val chipState: AttestationState,
        // the ask's inputs (E2EEAsk.make, tierDowngrade, gatewayUnchecked)
        val hard: Boolean, val softButSealed: Boolean, val tierGaveUp: Boolean, val listFailed: Boolean, val keyRejected: Boolean,
        val readNodeUnreached: Boolean, val tierDowngradeAsk: String?, val gatewayUncheckedAsk: String?,
        val dcapReason: String?, val nrasReason: String?, val tlsReason: String?,
    )

    private fun gate(s: ConfidentialSession) = Gate(
        policy = s.sendPolicy,
        alert = when (s.sendPolicy) {
            TrustSendPolicy.ALLOW -> "none"
            TrustSendPolicy.BLOCK -> if (s.keyRejectedAsks || s.degradeIsHardFailure) "blocked" else if (s.enclaveListFailedAsks) "listFailed" else "unavailable"
            TrustSendPolicy.CONFIRM -> if (s.softButSealed) "stillChecking" else "unavailable"
        },
        state = s.attestationState, pending = s.sendPending, reason = s.e2eeDegradedReason,
        afterConfirmations = s.sendPolicyAfterConfirmations, requiresConfirmation = s.requiresE2EEConfirmation, chipState = s.chipState,
        hard = s.degradeIsHardFailure, softButSealed = s.softButSealed, tierGaveUp = s.tierGaveUp, listFailed = s.enclaveListFailedAsks,
        keyRejected = s.keyRejectedAsks, readNodeUnreached = s.readNodeUnreachedAsks,
        tierDowngradeAsk = s.tierDowngradeAsk?.toString(), gatewayUncheckedAsk = s.gatewayUncheckedAsk?.toString(),
        dcapReason = s.dcapVerification?.failureReason, nrasReason = s.gpuAttestation?.reason, tlsReason = s.tlsAttestation?.reason)

    companion object {
        /** Every row failing at once: if any gate read a value, this would move it. */
        fun everyValueFailing() = VerifyValues(
            fetch = FetchValues(listOf(
                LegRecord(VerifyLeg.Gateway, "cloud-api.near.ai", "203.0.113.7", TransportStatus.Http(503)),
                LegRecord(VerifyLeg.Model, "glm-5-3-flash.completions.near.ai", status = TransportStatus.Transport("offline")),
                LegRecord(VerifyLeg.GpuNode, "glm-5-3-flash.completions.near.ai", status = TransportStatus.Http(404)),
                LegRecord(VerifyLeg.EnclaveList, "cloud-api.near.ai", status = TransportStatus.Transport("tooLarge")),
            ), listFailure = ListFailure.OVER8),
            dcap = RecordDcapOutcome(
                gateway = DcapOutcome.DebugTD,
                model = DcapOutcome.CollateralEvidence(PcsStatus("tcb", TransportStatus.Http(404), "b0c06f000000"), "x"),
                gpu = DcapOutcome.CrossCheck,
                listed = listOf(DcapOutcome.ListedNoQuote, DcapOutcome.VerifyFailed("x"), DcapOutcome.Verified(DcapTcbStatus.REVOKED, "", "")),
                manager = DcapOutcome.QuoteHex, listedManagers = listOf(DcapOutcome.CollateralOutage(PcsStatus(), "x"))),
            nras = mapOf(VerifyLeg.Model to NrasOutcome.VerdictFail, VerifyLeg.Listed(1) to NrasOutcome.Signature,
                VerifyLeg.Listed(2) to NrasOutcome.Unreachable(TransportStatus.Http(503))),
            tlsProbe = TlsProbeCheck(TlsProbeOutcome.LiveCertDiffers, fingerprint = "aa", liveSPKI = "bb", status = TransportStatus.Http(200),
                host = "glm-5-3-flash.completions.near.ai", remoteAddress = "198.51.100.9", quoteDCAP = DcapOutcome.DebugTD),
            recipe = RecipeDigests("0".repeat(64), "1".repeat(64), "c", "p"),
        )

        /** Every row passing at once: a value can't unblock either. */
        fun everyValuePassing(): VerifyValues {
            val ok = DcapOutcome.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
            return VerifyValues(
                fetch = FetchValues(listOf(LegRecord(VerifyLeg.Gateway, "cloud-api.near.ai", status = TransportStatus.Http(200)))),
                dcap = RecordDcapOutcome(gateway = ok, model = ok, gpu = ok, listed = listOf(ok, ok, ok), manager = ok),
                nras = mapOf(VerifyLeg.Model to NrasOutcome.Verified, VerifyLeg.Listed(1) to NrasOutcome.Verified),
                tlsProbe = TlsProbeCheck(TlsProbeOutcome.Verified, fingerprint = "aa", liveSPKI = "aa", status = TransportStatus.Http(200)),
                recipe = RecipeDigests("aa", "aa", "c", "p"),
            )
        }

        fun plant(values: VerifyValues, s: ConfidentialSession) {
            s.verifyValues = values
            s.attestation?.let { s.attestation = it.copy(fetchValues = values.fetch) }
        }
    }

    @Test fun everySendGateVectorKeepsItsGateWithEveryValueRecorded() {
        val harness = SendGateRuleTest()
        val vectors = kit.getValue("vectors").jsonArray.map { it.jsonObject }
        assertTrue(vectors.size >= 113)
        val wrong = mutableListOf<String>()
        for (v in vectors) {
            val name = v.getValue("name").jsonPrimitive.content
            val change = v.getValue("change").jsonObject.mapValues { it.value.jsonPrimitive.content }
            val before = gate(harness.sessionWith(change))
            val wantPolicy = v.getValue("policy").jsonPrimitive.content
            val gotPolicy = when (before.policy) { TrustSendPolicy.ALLOW -> "allow"; TrustSendPolicy.CONFIRM -> "confirm"; TrustSendPolicy.BLOCK -> "block" }
            if (gotPolicy != wantPolicy || before.alert != v.getValue("alert").jsonPrimitive.content) wrong += "$name: $before"
            v["reasonLine"]?.jsonPrimitive?.content?.let { if (it != before.reason) wrong += "$name reason: ${before.reason}" }
            for ((label, values) in listOf("failing" to everyValueFailing(), "passing" to everyValuePassing())) {
                val s = harness.sessionWith(change)
                plant(values, s)
                val after = gate(s)
                if (after != before) wrong += "$name: every value $label moved the gate\n  before $before\n  after  $after"
            }
        }
        assertTrue("${wrong.size} vectors moved:\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** A last passing entry on disk moves nothing either: the session never reads the store. */
    @Test fun aStoredLastPassingEntryMovesNothing() {
        val file = File.createTempFile("last-passing-", ".json").also { it.deleteOnExit() }
        val store = LastPassingStore(LastPassingFile.OnDisk(file), recording = true)
        val before = gate(SendGateRuleTest().sessionWith(emptyMap()))
        store.record(LastPassing.of(AttestationRecord.preview, everyValueFailing(), null, System.currentTimeMillis() / 1000.0), "cloud-api.near.ai", AttestationRecord.preview.model ?: "")
        assertEquals(before, gate(SendGateRuleTest().baselineSessionWithStore(store)))
        file.delete()
    }

    /** pcsStatus (rows 34/35): the typed path lands every row in the class the kit names, as `verify` does. */
    @Test fun everyPcsStatusKeepsItsClassThroughTheTypedPath() = runBlocking {
        val rows = kit.getValue("pcsStatus").jsonArray.map { it.jsonObject }
        assertEquals(52, rows.size)
        val dcap = DcapRowTest()
        for (row in rows) {
            val endpoint = row.getValue("endpoint").jsonPrimitive.content; val status = row.getValue("status").jsonPrimitive.content.toInt()
            val typed = dcap.oneFails(endpoint, status).check(KitFixtures.quoteHex).verification
            val got = when { typed.isUnchecked -> "unchecked"; typed.isHardFailure -> "hard"; else -> "$typed" }
            assertEquals("$endpoint $status", row.getValue("class").jsonPrimitive.content, got)
        }
    }

    /** nrasTlsCases: each case through the typed API keeps the class and the reason `verify` gives. */
    @Test fun everyNvidiaAndTlsCaseKeepsItsClassThroughTheTypedPath() = runBlocking {
        fun stub(response: String?) = NrasHttpClient { _, _ -> response?.toByteArray() ?: throw IOException("unreachable") }
        fun keys(data: String?) = NrasKeySource { data?.toByteArray() ?: throw IOException("keys unreachable") }
        fun nras(response: String?, keySource: NrasKeySource = keys(NrasKit.jwks)) = NrasService(stub(response), keySource, now = { NrasKit.verifiedAt })
        suspend fun nrasOutcome(name: String): NrasOutcome? = when (name) {
            "nras-unreachable" -> nras(null).check(NrasKit.nvidiaPayload, NrasKit.requestNonce)
            "jwks-unreachable" -> nras(NrasKit.nrasResponse, keys(null)).check(NrasKit.nvidiaPayload, NrasKit.requestNonce)
            "payload-unparseable" -> nras(NrasKit.nrasResponse).check("not json", NrasKit.requestNonce)
            "response-unrecognised" -> nras("{}").check(NrasKit.nvidiaPayload, NrasKit.requestNonce)
            "token-unrecognised" -> nras("""[["JWT","not-a-token"],{}]""").check(NrasKit.nvidiaPayload, NrasKit.requestNonce)
            "signing-key-unknown-after-refetch" -> nras(NrasKit.nrasResponse, keys("""{"keys":[]}""")).check(NrasKit.nvidiaPayload, NrasKit.requestNonce)
            "nonce-not-recorded" -> nras(NrasKit.nrasResponse).check(NrasKit.nvidiaPayload, null)
            "payload-absent" -> NrasOutcome.EvidenceAbsent
            else -> null
        }
        fun tlsOutcome(name: String): TlsProbeOutcome? = when (name) {
            "response-missing-fields" -> TlsAttestationVerifier.readResponse("""{"signing_address":"0x00"}""".toByteArray(), TlsKit.certDer, TlsKit.nonce).outcome
            "quote-unparseable" -> TlsAttestationVerifier.bindingOutcome("00", TlsKit.signingAddress, TlsKit.signingAlgo, TlsKit.tlsCertFingerprint, TlsKit.certDer, TlsKit.nonce)
            "address-or-fingerprint-encoding" -> TlsAttestationVerifier.bindingOutcome(TlsKit.intelQuote, "0xzz", TlsKit.signingAlgo, TlsKit.tlsCertFingerprint, TlsKit.certDer, TlsKit.nonce)
            "certificate-not-captured" -> TlsAttestationVerifier.readResponse("{}".toByteArray(), null, TlsKit.nonce).outcome
            "certificate-malformed" -> TlsAttestationVerifier.bindingOutcome(TlsKit.intelQuote, TlsKit.signingAddress, TlsKit.signingAlgo, TlsKit.tlsCertFingerprint,
                byteArrayOf(0x30, 0x03, 0x02), TlsKit.nonce)
            "quote-unchecked" -> TlsAttestationVerifier.withQuoteCheck(TlsProbeOutcome.Verified, DcapVerification.Unchecked("collateral: pcs unreachable"))
            else -> null
        }
        fun klass(hard: Boolean, reason: String?) = if (hard) "evidence" else if (reason == NrasVerification.TEEMOON_FAULT) "teemoon" else "outage"
        fun reason(v: NrasVerification) = (v as? NrasVerification.Failed)?.reason ?: (v as? NrasVerification.Inconclusive)?.reason
        val rows = kit.getValue("nrasTlsCases").jsonArray.map { it.jsonObject }
        assertTrue(rows.size >= 13)
        for (row in rows) {
            val check = row.getValue("check").jsonPrimitive.content; val case = row.getValue("case").jsonPrimitive.content
            val want = row.getValue("class").jsonPrimitive.content
            when (check) {
                "nras" -> {
                    val o = nrasOutcome(case) ?: throw AssertionError("no driver for nras/$case")
                    assertNotNull(case, o.row)
                    assertEquals(case, want, klass(o.verification.isHardFailure, reason(o.verification)))
                }
                "tls" -> {
                    val o = tlsOutcome(case) ?: throw AssertionError("no driver for tls/$case")
                    assertNotNull(case, o.row)
                    assertEquals(case, want, klass(o.verification.isHardFailure, o.verification.reason))
                }
                else -> throw AssertionError("no driver for $check/$case")
            }
        }
    }

    /**
     * The gate, the verdict deadline, the policy, the state and the summary never name a typed outcome or a recorded value.
     * On Android the gate ladders share ConfidentialSession.kt with the verifiers that record the values, so the scan reads the
     * file's verdict sections (the verdict deadline, and "What the session means" to its end), and the whole of the other files.
     */
    @Test fun theGateNeverReadsTheRecordedValues() {
        val names = listOf("verifyValues", "fetchValues", "VerifyValues", "FetchValues", "FetchLegLog", "LegRecord", "LastPassing", "lastPassing",
            "rememberIfPassing", "DcapOutcome", "NrasOutcome", "TlsProbeOutcome", "TlsProbeCheck", "RecipeDigests", "PcsStatus", "TransportStatus",
            // the SDK's errors as the trust page shows them (2026-12-25)
            "NearFailure", "nearFailures", "TrustPageErrors", "IntelNotice")
        val dir = File("src/main/kotlin/ai/teemoon/confidential").also { assertTrue("run from the module dir", it.isDirectory) }
        val session = File(dir, "ConfidentialSession.kt").readText()
        fun section(fromMark: String, toMark: String?): String {
            val from = session.indexOf(fromMark).also { assertTrue("no section '$fromMark'", it >= 0) }
            val to = toMark?.let { session.indexOf(it, from).also { i -> assertTrue("no section '$toMark'", i > from) } } ?: session.length
            return session.substring(from, to)
        }
        val sources = mapOf(
            "ConfidentialSession.kt (verdict deadline)" to section("// MARK: Verdict deadline", "// MARK: Request lifecycle"),
            "ConfidentialSession.kt (verdict)" to section("// MARK: What the session means", null),
            "NearSdk.kt (outcome)" to File(dir, "NearSdk.kt").readText().let { it.substring(it.indexOf("    fun outcome(e: NearAIException"), it.indexOf("    val failures = NearFailureLog()")) },
        ) + listOf("TrustSendPolicy.kt", "AttestationState.kt", "AttestationSummary.kt", "TrustVerdict.kt", "KeyCustodyCopy.kt", "TierDowngrade.kt", "GatewayTLS.kt")
            .associateWith { File(dir, it).readText() }
        // `gatewayCheck?.failures`, `enclave.check!!.failures`: what the trust page lists, by the field it hangs on
        val checksFailures = Regex("[cC]heck(\\?|!!)?\\s*\\.failures(?![A-Za-z])")
        for ((path, source) in sources) {
            for (name in names) assertFalse("$path reads $name", source.contains(name))
            assertFalse("$path reads a check's failures", checksFailures.containsMatchIn(source))
            // CheckFailure.plain is `said` first: the header's sentence (TrustVerdict) is the one place it is read here
            for (words in listOf(".said") + if (path == "TrustVerdict.kt") emptyList() else listOf(".plain")) assertFalse("$path reads the words of a failure ($words)", source.contains(words))
        }
    }
}
