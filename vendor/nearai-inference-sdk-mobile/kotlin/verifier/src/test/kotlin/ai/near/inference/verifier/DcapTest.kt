package ai.near.inference.verifier

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class DcapVerifierTest {
    private val quote = Repo.bytes(Fixture.TDX_QUOTE)

    @Test fun verifiesSignedQuoteToTheNativeBaseline() {
        val report = Fixture.dcapVerifier().verify(quote, Fixture.tdxCollateral(), Fixture.TDX_NOW)
        val baseline = verifiedReport(Repo.text(Fixture.TDX_BASELINE))
        assertEquals(baseline, report)
        assertEquals(TcbStatus.UP_TO_DATE, report.status)
        assertEquals("TD10", report.report.type)
        assertEquals(128, report.report.reportData?.length)
    }

    @Test fun verifiesAtIssuance() {
        assertEquals(TcbStatus.UP_TO_DATE, Fixture.dcapVerifier().verify(quote, Fixture.tdxCollateral(), Fixture.TDX_ISSUED).status)
    }

    @Test fun rejectsExpiredCollateral() {
        val verifier = Fixture.dcapVerifier()
        for (now in listOf(Fixture.TDX_NOW + 2, Fixture.TDX_LATE)) {
            val message = rejectionMessage(failure { verifier.verify(quote, Fixture.tdxCollateral(), now) })
            assertTrue("CrlExpired" in message, message)
        }
    }

    @Test fun rejectsTamperedQuote() {
        val tampered = quote.copyOf().also { it[100] = (it[100].toInt() xor 1).toByte() }
        val message = rejectionMessage(failure { Fixture.dcapVerifier().verify(tampered, Fixture.tdxCollateral(), Fixture.TDX_NOW) })
        assertEquals("ISV enclave report signature is invalid", message)
    }

    @Test fun rejectsUntrustedRoot() {
        val message = rejectionMessage(failure {
            Fixture.dcapVerifier().verify(quote, Fixture.tdxCollateral(), Fixture.TDX_NOW, "untrusted root".toByteArray())
        })
        assertEquals("Failed to load root ca: TrailingData(SignedData)", message)
    }

    @Test fun rejectsARevokedCertificate() {
        val folder = "test-fixtures/mobile/derived/intel-revoked/"
        val root = Repo.bytes(folder + "root.der")
        for ((crl, message) in listOf(
            "nothing-revoked" to "Failed to verify certificate chain: UnknownIssuer",
            "tcb-signer-revoked" to "Failed to verify certificate chain: CertRevoked",
            "root-revoked" to "CertRevoked",
        )) {
            val collateral = Fixture.json.decodeFromString(QuoteCollateralV3.serializer(), Repo.text(folder + "collateral.$crl.json"))
            assertEquals(message, rejectionMessage(failure { Fixture.dcapVerifier().verify(quote, collateral, Fixture.TDX_ISSUED, root) }), crl)
        }
    }

    @Test fun aSelfMadeRootIsNotTrustedUnlessItIsHandedIn() {
        val folder = "test-fixtures/mobile/derived/intel-revoked/"
        val collateral = Fixture.json.decodeFromString(QuoteCollateralV3.serializer(), Repo.text(folder + "collateral.nothing-revoked.json"))
        val message = rejectionMessage(failure { Fixture.dcapVerifier().verify(quote, collateral, Fixture.TDX_ISSUED) })
        assertTrue(message.startsWith("Failed to parse root CA CRL"), message)
    }

    @Test fun rejectsCollateralSignerNotIssuedByRoot() {
        val verifier = Fixture.dcapVerifier()
        val chain = assertNotNull(verifier.parseQuote(quote).certChainPem)
        for (signer in listOf("TCB Info", "QE Identity")) {
            val forged = if (signer == "TCB Info") {
                Fixture.tdxCollateral().copy(tcbInfoIssuerChain = chain)
            } else {
                Fixture.tdxCollateral().copy(qeIdentityIssuerChain = chain)
            }
            val message = rejectionMessage(failure { verifier.verify(quote, forged, Fixture.TDX_NOW) })
            assertTrue(message.contains("$signer signer must be issued directly by the root CA"), message)
        }
    }

    @Test fun rejectsMalformedQuote() {
        rejectionMessage(failure { Fixture.dcapVerifier().parseQuote(byteArrayOf(-1)) })
    }

    @Test fun parsesCollateralLookupFromQuote() {
        val parsed = Fixture.dcapVerifier().parseQuote(quote)
        assertTrue(!parsed.fmspc.isNullOrEmpty())
        assertTrue(!parsed.ca.isNullOrEmpty())
    }

    @Test fun encryptedPpidQuoteHasNoCollateralLookup() {
        val parsed = try {
            Fixture.dcapVerifier().parseQuote(Repo.bytes(Fixture.ENCRYPTED_PPID_QUOTE))
        } catch (e: VerifierException.Rejected) {
            return
        }
        assertTrue(parsed.fmspc.isNullOrEmpty() || parsed.ca.isNullOrEmpty())
    }

    @Test fun parsesPckExtensionOfTheEmbeddedChain() {
        val verifier = Fixture.dcapVerifier()
        val parsed = verifier.parseQuote(quote)
        val pck = verifier.parsePckExtension(assertNotNull(parsed.certChainPem).toByteArray())
        assertEquals(parsed.fmspc?.lowercase(), pck.fmspc.lowercase())
    }

    @Test fun concurrentVerificationsAgree() {
        val verifier = Fixture.dcapVerifier()
        val collateral = Fixture.tdxCollateral()
        val first = verifier.verify(quote, collateral, Fixture.TDX_NOW)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val results = pool.invokeAll(List(4) { Callable { verifier.verify(quote, collateral, Fixture.TDX_NOW) } })
            for (result in results) assertEquals(first, result.get())
        } finally {
            pool.shutdown()
        }
    }
}

class VerifiedValueHandOffTest {
    @Test fun preparedQuoteIsTheSignedQuote() {
        val prepared = Fixture.snpVerifier().prepare(Repo.hexFile(Fixture.TDX_ENVELOPE))
        val quote = assertNotNull(prepared.quoteBytes())
        val dcap = Fixture.dcapVerifier()
        val fromEnvelope = dcap.parseQuote(quote)
        val direct = dcap.parseQuote(Repo.bytes(Fixture.TDX_QUOTE))
        assertEquals(direct.fmspc?.lowercase(), fromEnvelope.fmspc?.lowercase())
        assertEquals(direct.ca, fromEnvelope.ca)
        assertEquals(TcbStatus.UP_TO_DATE, dcap.verify(quote, Fixture.tdxCollateral(), Fixture.TDX_NOW).status)
    }

    @Test fun claimsFromVerifiedReportCarryTheSignedFields() {
        val report = Fixture.dcapVerifier().verify(Repo.bytes(Fixture.TDX_QUOTE), Fixture.tdxCollateral(), Fixture.TDX_NOW)
        val claims = HardwareClaims.fromVerifiedTdx(report)
        assertEquals("tdx", claims.kind)
        assertEquals(report.report.reportData, claims.reportData)
        assertEquals(report.report.rtMr3, claims.rtmr3)
        assertEquals(report.report.mrConfigId, claims.mrConfigId)
    }

    @Test fun claimsFromVerifiedReportCarryTheBootRegisters() {
        val report = Fixture.dcapVerifier().verify(Repo.bytes(Fixture.TDX_QUOTE), Fixture.tdxCollateral(), Fixture.TDX_NOW)
        val boot = kotlin.test.assertNotNull(HardwareClaims.fromVerifiedTdx(report).bootMeasurements)
        val baseline = Fixture.json.parseToJsonElement(Repo.text(Fixture.TDX_BASELINE)) as kotlinx.serialization.json.JsonObject
        val expected = (baseline["report"] as kotlinx.serialization.json.JsonObject).let { r -> listOf("mr_td", "rt_mr0", "rt_mr1", "rt_mr2").map { text(r[it]) } }
        assertEquals(expected, listOf(boot.mrTd, boot.rtmr0, boot.rtmr1, boot.rtmr2))
        for (register in expected) assertEquals(96, register.length)
        assertEquals(4, expected.toSet().size, "the fixture's registers differ, so a swapped field would show")
    }

    @Test fun theBootRegistersAreNotSentToTheModule() {
        val report = Fixture.dcapVerifier().verify(Repo.bytes(Fixture.TDX_QUOTE), Fixture.tdxCollateral(), Fixture.TDX_NOW)
        val wire = HardwareClaims.fromVerifiedTdx(report).toModuleJson() as kotlinx.serialization.json.JsonObject
        assertEquals(setOf("kind", "report_data", "rtmr3", "mr_config_id"), wire.keys)
    }
}

class TcbPolicyTest {
    private fun report(status: String? = null, tdAttributes: String? = null, type: String? = null): VerifiedReport {
        val json = Fixture.json.parseToJsonElement(Repo.text(Fixture.TDX_BASELINE)) as JsonObject
        var report = json.getValue("report") as JsonObject
        tdAttributes?.let { report = JsonObject(report + ("td_attributes" to JsonPrimitive(it))) }
        type?.let { report = JsonObject(report + ("type" to JsonPrimitive(it))) }
        var top = JsonObject(json + ("report" to report))
        status?.let { top = JsonObject(top + ("status" to JsonPrimitive(it))) }
        return verifiedReport(top.toString())
    }

    private fun check(body: () -> Any?): VerifierException.Check = assertIs<VerifierException.Check>(failure(body))

    @Test fun acceptedByDefault() {
        for (status in listOf("UpToDate", "OutOfDate", "TDRelaunchAdvised")) {
            assertEquals("tdx", HardwareClaims.fromVerifiedTdx(report(status)).kind)
        }
    }

    @Test fun rejectedByDefault() {
        for (status in listOf("TDRelaunchAdvisedConfigurationNeeded", "Unknown", "Revoked", "OutOfDateConfigurationNeeded")) {
            val report = report(status)
            assertEquals(
                VerifierException.Check("policy.tcb_status_not_allowed", null, mapOf("actual" to status)),
                check { HardwareClaims.fromVerifiedTdx(report) },
            )
            HardwareClaims.fromVerifiedTdx(report, TcbPolicy(listOf(TcbStatus(status))))
            assertEquals("policy.tcb_status_not_allowed", check { HardwareClaims.fromVerifiedTdx(report, TcbPolicy(TcbStatus.listOf("UpToDate"))) }.code)
        }
    }

    @Test fun aNarrowPolicyRejectsOutOfDate() {
        assertEquals(
            "policy.tcb_status_not_allowed",
            check { HardwareClaims.fromVerifiedTdx(report("OutOfDate"), TcbPolicy(TcbStatus.listOf("UpToDate"))) }.code,
        )
    }

    @Test fun unknownStatusIsAnInvalidResult() {
        assertEquals(
            VerifierException.Check("quote.invalid_result"),
            check { HardwareClaims.fromVerifiedTdx(report("Bogus"), TcbPolicy(TcbStatus.listOf("Bogus"))) },
        )
    }

    @Test fun debugTdIsRejected() {
        assertEquals(VerifierException.Check("policy.debug_enabled"), check { HardwareClaims.fromVerifiedTdx(report(tdAttributes = "0100001000000000")) })
    }

    @Test fun nonTdxReportIsUnsupported() {
        assertEquals(VerifierException.Check("quote.unsupported_report_type"), check { HardwareClaims.fromVerifiedTdx(report(type = "SgxEnclave")) })
        assertEquals(VerifierException.Check("quote.unsupported_report_type"), check { HardwareClaims.fromVerifiedTdx(report(tdAttributes = "00")) })
    }

    @Test fun wrongLengthIsAnInvalidResult() {
        val json = Fixture.json.parseToJsonElement(Repo.text(Fixture.TDX_BASELINE)) as JsonObject
        val report = JsonObject(json.getValue("report") as JsonObject + ("rt_mr3" to JsonPrimitive("00")))
        val short = verifiedReport(JsonObject(json + ("report" to report)).toString())
        assertEquals(VerifierException.Check("quote.invalid_result"), check { HardwareClaims.fromVerifiedTdx(short) })
    }

    private fun reportWith(vararg fields: Pair<String, String>): VerifiedReport {
        val json = Fixture.json.parseToJsonElement(Repo.text(Fixture.TDX_BASELINE)) as JsonObject
        val report = JsonObject(json.getValue("report") as JsonObject + fields.map { (name, value) -> name to JsonPrimitive(value) })
        return verifiedReport(JsonObject(json + ("report" to report)).toString())
    }

    @Test fun eachOfTheThreeLengthsIsChecked() {
        val wrong = listOf(
            "report_data" to "ab".repeat(63), "report_data" to "ab".repeat(65), "report_data" to "",
            "mr_config_id" to "ab".repeat(47), "mr_config_id" to "ab".repeat(49), "mr_config_id" to "",
            "rt_mr3" to "ab".repeat(47), "rt_mr3" to "ab".repeat(49), "rt_mr3" to "",
        )
        for ((field, value) in wrong) {
            assertEquals(VerifierException.Check("quote.invalid_result"), check { HardwareClaims.fromVerifiedTdx(reportWith(field to value)) }, "$field of ${value.length / 2} bytes")
        }
        HardwareClaims.fromVerifiedTdx(reportWith("report_data" to "ab".repeat(64), "mr_config_id" to "ab".repeat(48), "rt_mr3" to "ab".repeat(48)))
    }

    @Test fun rtmr3AndMrConfigIdAreNotSwapped() {
        val (reportData, mrConfigId, rtmr3) = listOf("1d".repeat(64), "c0".repeat(48), "a3".repeat(48))
        val claims = HardwareClaims.fromVerifiedTdx(reportWith("report_data" to reportData, "mr_config_id" to mrConfigId, "rt_mr3" to rtmr3))
        assertEquals(listOf(reportData, mrConfigId, rtmr3), listOf(claims.reportData, claims.mrConfigId, claims.rtmr3))
        val wire = claims.toModuleJson() as JsonObject
        assertEquals(
            mapOf("kind" to "tdx", "report_data" to reportData, "mr_config_id" to mrConfigId, "rtmr3" to rtmr3),
            wire.mapValues { text(it.value) },
        )
    }

    @Test fun claimsCarryTheTcbStatusAndTheAdvisories() {
        val json = Fixture.json.parseToJsonElement(Repo.text(Fixture.TDX_BASELINE)) as JsonObject
        val advisories = kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("INTEL-SA-00001"), JsonPrimitive("INTEL-SA-00002")))
        val report = verifiedReport(JsonObject(json + ("status" to JsonPrimitive("OutOfDate")) + ("advisory_ids" to advisories)).toString())
        val claims = HardwareClaims.fromVerifiedTdx(report)
        assertEquals(TcbStatus.OUT_OF_DATE, claims.tcbStatus)
        assertEquals(listOf("INTEL-SA-00001", "INTEL-SA-00002"), claims.advisoryIds)
        @Suppress("UNCHECKED_CAST")
        assertFailsWith<UnsupportedOperationException> { (claims.advisoryIds as MutableList<String>).add("x") }
        assertEquals(setOf("kind", "report_data", "mr_config_id", "rtmr3"), (claims.toModuleJson() as JsonObject).keys)
        val snp = HardwareClaims.fromModuleResult(
            SnpTdxVerifier.decodeReply("""{"result":{"kind":"sev-snp","report_data":"00","host_data":"00","measurement":"00"}}""".toByteArray()),
        )
        assertEquals(TcbStatus.UP_TO_DATE, snp.tcbStatus)
        assertEquals(emptyList(), snp.advisoryIds)
    }

    @Test fun aTcbStatusIsItsName() {
        val all = listOf(
            TcbStatus.UNKNOWN, TcbStatus.UP_TO_DATE, TcbStatus.OUT_OF_DATE, TcbStatus.REVOKED, TcbStatus.CONFIGURATION_NEEDED,
            TcbStatus.SW_HARDENING_NEEDED, TcbStatus.CONFIGURATION_AND_SW_HARDENING_NEEDED, TcbStatus.OUT_OF_DATE_CONFIGURATION_NEEDED,
            TcbStatus.TD_RELAUNCH_ADVISED, TcbStatus.TD_RELAUNCH_ADVISED_CONFIGURATION_NEEDED,
        )
        assertEquals(TcbPolicy.KNOWN_STATUSES, all.toSet())
        assertEquals(10, all.toSet().size)
        fun name(status: TcbStatus) = when (status) {
            TcbStatus.UP_TO_DATE -> "current"
            TcbStatus.REVOKED -> "revoked"
            else -> "other"
        }
        assertEquals(listOf("current", "revoked", "other"), listOf(TcbStatus("UpToDate"), TcbStatus.REVOKED, TcbStatus("Later")).map(::name))
        assertEquals("Later", TcbStatus("Later").toString())
        assertEquals(listOf(TcbStatus.UP_TO_DATE, TcbStatus("Later")), TcbStatus.listOf("UpToDate", "Later"))
        assertEquals(emptyList(), TcbStatus.listOf())
    }

    @Test fun defaultPolicyIsUpstreams() {
        assertEquals(TcbStatus.listOf("UpToDate", "OutOfDate", "TDRelaunchAdvised"), TcbPolicy().acceptedStatuses)
    }
}

class MalformedReplyTest {
    @Test fun snpReplyWithWrongFieldTypesIsInvalidOutput() {
        for (reply in listOf(
            """{"check":{"code":[1],"reason":"x"}}""",
            """{"check":"x"}""",
            """{"error":{"a":1}}""",
            """{"result":{"kind":"sev-snp","report_data":[]}}""",
            """[]""",
            """not json""",
        )) {
            assertIs<VerifierException.InvalidOutput>(
                failure { HardwareClaims.fromModuleResult(SnpTdxVerifier.decodeReply(reply.toByteArray())) },
                reply,
            )
        }
    }

    @Test fun dcapReplyWithWrongFieldTypesIsInvalidOutput() {
        for (reply in listOf("""{"error":[1]}""", """{"error":{"a":1}}""", """{"result":{"status":5}}""", """[]""")) {
            assertIs<VerifierException.InvalidOutput>(
                failure { VerifiedReport.fromModuleResult(DcapVerifier.decodeReply(reply.toByteArray())) },
                reply,
            )
        }
    }
}

class TcbPolicyConstantsTest {
    @Test fun knownStatusesAreReadOnly() {
        @Suppress("UNCHECKED_CAST")
        val known = TcbPolicy.known as MutableSet<String>
        assertIs<UnsupportedOperationException>(runCatching { known.add("Bogus") }.exceptionOrNull())
        assertEquals(10, TcbPolicy.known.size)
    }
}

class UnhexTest {
    @Test fun acceptsAsciiHexInEitherCase() {
        assertEquals(listOf(0x0a, 0xff, 0x09), unhex("0aFf09")!!.map { it.toInt() and 0xff })
        assertEquals(0, unhex("")!!.size)
    }

    @Test fun refusesNonAsciiDigits() {
        for (text in listOf("\u0660\u0660", "0\u0967", "\uff21\uff21", "\uff10a", "0g", "0")) {
            assertEquals(null, unhex(text), text)
        }
    }
}
