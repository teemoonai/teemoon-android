package ai.teemoon.nearai.verifier

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.*
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

class SnpTdxVerifierTest {
    private companion object {
        const val ONE_ZERO_BYTE_CRL = "unknown/unsupported ASN.1 DER tag: 0x00 at DER byte 1"
        const val VCEK_WITHOUT_CHAIN = "ASN.1 DER message is incomplete: expected 1, actual 0 at DER byte 0"
    }

    private val detached = Repo.bytes(Fixture.TURIN_DETACHED)
    private fun le(value: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
    private val detachedReport = detached.copyOfRange(4, 4 + 1184)
    private fun with(report: ByteArray, edit: (ByteArray) -> Unit) = SnpReport(report.copyOf().also(edit))

    @Test fun preparesTurinToItsReportWithNoEmbeddedCertificates() {
        val prepared = Fixture.snpVerifier().prepare(hex(detached))
        assertEquals("sev-snp", prepared.kind)
        assertNull(prepared.quote)
        assertEquals(SnpReport(detachedReport), prepared.snpReport)
        assertTrue(prepared.snpReport!!.certChain.isEmpty())
    }

    @Test fun turinCollateralPathsComeFromTheSignedFieldLayout() {
        val verifier = Fixture.snpVerifier()
        val paths = verifier.snpCollateralPaths(verifier.report(hex(detached)))
        val chip = hex(detachedReport.copyOfRange(0x1a0, 0x1a8))
        assertEquals(
            SnpCollateralPaths("/vcek/v1/Turin/crl", "/vcek/v1/Turin/$chip?fmcSPL=1&blSPL=3&teeSPL=3&snpSPL=8&ucodeSPL=118", "/vcek/v1/Turin/cert_chain"),
            paths,
        )
    }

    @Test fun collateralPathsRefuseFirmwareBelowTheMinimumTcbAndAnUnsupportedStepping() {
        val verifier = Fixture.snpVerifier()
        for (offset in listOf(0x180, 0x1e0, 0x1f0)) {
            for (component in listOf(0, 1, 2, 3, 7)) {
                val below = with(detachedReport) { it[offset + component]-- }
                assertEquals("SNP firmware below minimum TCB", rejectionMessage(failure { verifier.snpCollateralPaths(below) }), "$offset+$component")
            }
        }
        val stepping = with(detachedReport) { it[0x18a] = 2 }
        assertEquals("unsupported SNP CPU stepping", rejectionMessage(failure { verifier.snpCollateralPaths(stepping) }))
    }

    @Test fun anEmbeddedChainNeedsTheCrlOnly() {
        val verifier = Fixture.snpVerifier()
        val prepared = verifier.prepare(Repo.hexFile(Fixture.TURIN_EMBEDDED))
        assertEquals("sev-snp", prepared.kind)
        val report = prepared.snpReport!!
        assertEquals(2, report.certChain.size)
        assertEquals(SnpCollateralPaths("/vcek/v1/Turin/crl", null, null), verifier.snpCollateralPaths(report))
    }

    @Test fun preparesTdxEnvelopeToTheSignedQuote() {
        val prepared = Fixture.snpVerifier().prepare(Repo.hexFile(Fixture.TDX_ENVELOPE))
        assertEquals("tdx", prepared.kind)
        assertEquals(Repo.hexFile(Fixture.TDX_QUOTE), prepared.quote)
        assertNull(prepared.snpReport)
    }

    @Test fun preparesTheCustomSnpEnvelopeToItsBytes() {
        val prepared = Fixture.snpVerifier().prepare(Repo.hexFile(Fixture.CUSTOM_SNP))
        assertEquals("sev-snp", prepared.kind)
        assertEquals(SnpReport(byteArrayOf(1, 2, 3), listOf(byteArrayOf(0xaa.toByte(), 0xbb.toByte()), byteArrayOf(0xcc.toByte()))), prepared.snpReport)
    }

    @Test fun extractsMilanVersion3AndThenRefusesIt() {
        val verifier = Fixture.snpVerifier()
        val milan = Repo.bytes(Fixture.MILAN)
        val report = verifier.report(hex(milan))
        assertContentEquals(milan.copyOfRange(4, 4 + 1184), report.report)
        assertTrue(report.certChain.isNotEmpty())
        assertEquals("expected SNP report v5", rejectionMessage(failure { verifier.snpCollateralPaths(report) }))
        assertEquals("expected SNP report v5", rejectionMessage(failure { verifier.verifySnpReport(report, SnpCollateral(Repo.bytes(Fixture.TURIN_CRL)), Fixture.TURIN_NOW) }))
    }

    @Test fun admitsOnlyVersionFiveAtTheSnpHeader() {
        val verifier = Fixture.snpVerifier()
        for (version in listOf(0L, 1, 2, 3, 4, 6, 0x105, 0xffff_ffffL)) {
            val relabelled = with(detachedReport) { le(version.toInt()).copyInto(it, 0) }
            assertEquals("expected SNP report v5", rejectionMessage(failure { verifier.snpCollateralPaths(relabelled) }), "$version")
        }
        verifier.snpCollateralPaths(with(detachedReport) { le(5).copyInto(it, 0) })
    }

    @Test fun rejectsMilanRelabelledAsVersion5() {
        val verifier = Fixture.snpVerifier()
        val envelope = Repo.bytes(Fixture.MILAN)
        le(5).copyInto(envelope, 4)
        val report = verifier.report(hex(envelope))
        assertIs<VerifierException.Rejected>(failure { verifier.snpCollateralPaths(report) })
        assertIs<VerifierException.Rejected>(failure { verifier.verifySnpReport(report, SnpCollateral(Repo.bytes(Fixture.TURIN_CRL)), Fixture.TURIN_NOW) })
    }

    @Test fun aDetachedReportWithoutCertificatesIsRefused() {
        val verifier = Fixture.snpVerifier()
        val error = failure { verifier.verifySnpReport(verifier.report(hex(detached)), SnpCollateral(Repo.bytes(Fixture.TURIN_CRL)), Fixture.TURIN_NOW) }
        assertEquals("missing AMD signing chain", rejectionMessage(error))
    }

    @Test fun anSnpReportKeepsItsOwnCopies() {
        val bytes = byteArrayOf(1, 2, 3)
        val cert = byteArrayOf(4)
        val report = SnpReport(bytes, listOf(cert))
        bytes[0] = 9; cert[0] = 9
        report.report[1] = 9; report.certChain[0][0] = 9
        assertEquals(SnpReport(byteArrayOf(1, 2, 3), listOf(byteArrayOf(4))), report)
    }

    @Test fun rejectsTrailingAndUnknownEnvelopes() {
        val verifier = Fixture.snpVerifier()
        for (raw in listOf(Repo.bytes(Fixture.MILAN) + 0, byteArrayOf(0, 2), byteArrayOf(-1))) {
            failure { verifier.prepare(hex(raw)) }
        }
    }

    @Test fun verifiesDetachedTurinReport() {
        val claims = Fixture.snpVerifier().verifyAttestation(hex(detached), Fixture.detachedCollateral(), Fixture.TURIN_NOW)
        assertSignedFields(claims)
    }

    private fun assertSignedFields(claims: HardwareClaims) {
        assertEquals("sev-snp", claims.kind)
        assertEquals(hex(detached.copyOfRange(4 + 0x50, 4 + 0x90)), claims.reportData)
        assertEquals(hex(detached.copyOfRange(4 + 0x90, 4 + 0xC0)), claims.measurement)
        assertEquals(hex(detached.copyOfRange(4 + 0xC0, 4 + 0xE0)), claims.hostData)
        assertNull(claims.rtmr3)
        assertNull(claims.mrConfigId)
        assertNull(claims.bootMeasurements)
    }

    @Test fun verifiesEmbeddedChainTurinReport() {
        val claims = Fixture.snpVerifier().verifyAttestation(
            Repo.hexFile(Fixture.TURIN_EMBEDDED), SnpCollateral(Repo.bytes(Fixture.TURIN_CRL)), Fixture.TURIN_NOW)
        assertSignedFields(claims)
    }

    @Test fun rejectsExpiredCrl() {
        val verifier = Fixture.snpVerifier()
        val expired = "AMD CRL outside validity period"
        assertEquals(expired, rejectionMessage(failure {
            verifier.verifyAttestation(
                Repo.hexFile(Fixture.TURIN_EMBEDDED), SnpCollateral(Repo.bytes(Fixture.TURIN_CRL)),
                Fixture.TURIN_CRL_NEXT_UPDATE)
        }))
        verifier.verifyAttestation(hex(detached), Fixture.detachedCollateral(), Fixture.TURIN_CRL_NEXT_UPDATE - 1)
        assertEquals(expired, rejectionMessage(failure {
            verifier.verifyAttestation(hex(detached), Fixture.detachedCollateral(), Fixture.TURIN_CRL_NEXT_UPDATE)
        }))
        assertEquals(expired, rejectionMessage(failure {
            verifier.verifyAttestation(hex(detached), Fixture.detachedCollateral(), Fixture.TURIN_NOW + 90 * 86_400)
        }))
    }

    @Test fun rejectsDetachedReportWithoutCertificates() {
        val verifier = Fixture.snpVerifier()
        val crl = Repo.bytes(Fixture.TURIN_CRL)
        assertEquals("missing AMD signing chain", rejectionMessage(failure {
            verifier.verifyAttestation(hex(detached), SnpCollateral(crl), Fixture.TURIN_NOW)
        }))
        assertEquals(VCEK_WITHOUT_CHAIN, rejectionMessage(failure {
            verifier.verifyAttestation(hex(detached), SnpCollateral(crl, Repo.bytes(Fixture.TURIN_VCEK)), Fixture.TURIN_NOW)
        }))
    }

    @Test fun rejectsWrongCollateral() {
        val verifier = Fixture.snpVerifier()
        val ask = Repo.bytes(Fixture.TURIN_ASK)
        val badCrl = Repo.bytes(Fixture.TURIN_CRL).also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        for ((collateral, reason) in listOf(
            SnpCollateral(Repo.bytes(Fixture.TURIN_CRL), ask, ask) to "unexpected AMD certificate subject",
            SnpCollateral(badCrl, Repo.bytes(Fixture.TURIN_VCEK), ask) to "invalid AMD signature",
        )) {
            val message = rejectionMessage(failure { verifier.verifyAttestation(hex(detached), collateral, Fixture.TURIN_NOW) })
            assertTrue(message.startsWith(reason), message)
        }
        assertEquals(ONE_ZERO_BYTE_CRL, rejectionMessage(failure {
            verifier.verifyAttestation(hex(detached), SnpCollateral(byteArrayOf(0), Repo.bytes(Fixture.TURIN_VCEK), ask), Fixture.TURIN_NOW)
        }))
    }

    @Test fun appliesTheTcbPolicyToSevSnp() {
        val verifier = Fixture.snpVerifier()
        val notAllowed = VerifierException.Check("policy.tcb_status_not_allowed", null, mapOf("actual" to "UpToDate"))
        for (policy in listOf(TcbPolicy(TcbStatus.listOf("OutOfDate")), TcbPolicy(emptyList()))) {
            assertEquals(notAllowed, failure { verifier.verifyAttestation(hex(detached), Fixture.detachedCollateral(), Fixture.TURIN_NOW, policy) })
            assertEquals(notAllowed, failure { verifier.verifyAttestation(hex(detached), SnpCollateral(byteArrayOf(0)), Fixture.TURIN_NOW, policy) })
        }
        val expected = verifier.verifyAttestation(hex(detached), Fixture.detachedCollateral(), Fixture.TURIN_NOW)
        for (policy in listOf(TcbPolicy(), TcbPolicy(TcbStatus.listOf("UpToDate")))) {
            assertEquals(expected, verifier.verifyAttestation(hex(detached), Fixture.detachedCollateral(), Fixture.TURIN_NOW, policy))
        }
    }

    @Test fun rejectsTamperedReport() {
        val tampered = detached.copyOf()
        tampered[4 + 0x2a0] = (tampered[4 + 0x2a0].toInt() xor 1).toByte()
        val message = rejectionMessage(failure {
            Fixture.snpVerifier().verifyAttestation(hex(tampered), Fixture.detachedCollateral(), Fixture.TURIN_NOW)
        })
        assertTrue(message.startsWith("invalid SNP report signature"), message)
    }

    @Test fun verifiesDeploymentFromVerifiedClaims() {
        val vector = DeploymentVector.load()
        val verifier = Fixture.snpVerifier()
        val measured = verifier.verifyDeployment(vector.valid.attestation, vector.appCompose, vector.claims)
        assertEquals(RuntimeMeasurements(appId = null, mrKms = null, instanceId = null, snpLaunchMeasurement = null, osImageHash = null, composeHash = null), measured)
        failure { verifier.verifyDeployment(vector.tamperedPreimage.attestation, vector.appCompose, vector.claims) }
        for (incomplete in listOf(vector.withoutSystemReady, vector.withoutEvents)) {
            assertEquals(
                VerifierException.Check("measurement.rtmr3_mismatch", incomplete.expect),
                failure { verifier.verifyDeployment(incomplete.attestation, vector.appCompose, vector.claims) },
            )
        }
    }

    @Test fun reportsCheckFailuresWithTheirCode() {
        val vector = DeploymentVector.load()
        val claims = claims(
            mapOf(
                "kind" to "tdx", "report_data" to "12" + vector.claims.reportData.drop(2), "rtmr3" to vector.claims.rtmr3,
                "mr_config_id" to vector.claims.mrConfigId,
            ),
        )
        assertNotEquals(vector.claims, claims)
        val error = failure { Fixture.snpVerifier().verifyDeployment(vector.valid.attestation, vector.appCompose, claims) }
        assertEquals(VerifierException.Check("binding.report_data_mismatch", "stack_report_data"), error)
    }
}

class DeploymentVector(
    val appCompose: String, val claims: HardwareClaims, val valid: Case, val tamperedPreimage: Case, val withoutSystemReady: Case, val withoutEvents: Case,
) {
    @Serializable data class Case(val attestation: String, val expect: String)

    @Serializable
    private class Wire(
        @SerialName("app_compose") val appCompose: String,
        val claims: Map<String, String>,
        val valid: Case,
        @SerialName("tampered_preimage") val tamperedPreimage: Case,
        @SerialName("without_system_ready") val withoutSystemReady: Case,
        @SerialName("without_events") val withoutEvents: Case,
    )

    companion object {
        fun load(): DeploymentVector {
            val wire = Fixture.json.decodeFromString(Wire.serializer(), Repo.text(Fixture.DEPLOYMENT_VECTOR))
            return DeploymentVector(wire.appCompose, claims(wire.claims), wire.valid, wire.tamperedPreimage, wire.withoutSystemReady, wire.withoutEvents)
        }
    }
}
