// ports: teemoonTests/AttestationEvidenceTests.swift (iOS v1.3.2; dcapEvidenceReflectsTcbStatus dropped in 1.2.0 with dcapEvidence: unrendered,
//        it read "verified · TCB up to date" over a quote Intel couldn't check; DegradedClaimsTest)
package ai.teemoon.confidential

import ai.teemoon.confidential.AttestationFixtures.ref
import ai.teemoon.providers.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The raw-evidence strings the advanced section shows. */
class AttestationEvidenceTest {

    private fun summary(
        dcap: RecordDcapVerification? = null,
        nras: NrasVerification? = null,
        imageProvenance: ManifestProvenance? = null,
        verified: Int = 0, mismatched: Int = 0, gatewayTrust: Int = 0,
        attestation: AttestationRecord? = AttestationRecord.preview,
    ) = AttestationSummary(
        attestation = attestation, state = AttestationState.OK, timedOut = false, provider = Provider.nearAI,
        lastRequestUsedE2EE = null, lastE2EEFailReason = null,
        verifiedResponseCount = verified, mismatchedResponseCount = mismatched,
        gatewayTrustResponseCount = gatewayTrust,
        attestationFetchFailed = false, imageProvenance = imageProvenance,
        dcapVerification = dcap, nrasVerification = nras,
    )

    private fun verified(tcb: DcapTcbStatus) = DcapVerification.Verified(tcb, "01", "")

    @Test fun dcapFailureReasonTagsWhichQuote() {
        val rec = RecordDcapVerification(
            gateway = verified(DcapTcbStatus.OUT_OF_DATE),
            model = DcapVerification.Failed("collateral: HTTP 429 from api.trustedservices.intel.com (tcb)"))
        assertEquals("model quote — collateral: HTTP 429 from api.trustedservices.intel.com (tcb)", rec.failureReason)
        assertEquals("gpu quote — TCB revoked by Intel", RecordDcapVerification(gpu = verified(DcapTcbStatus.REVOKED)).failureReason)
        assertNull(RecordDcapVerification(gateway = verified(DcapTcbStatus.UP_TO_DATE)).failureReason)
    }

    @Test fun nrasEvidence() {
        assertTrue(summary(nras = NrasVerification.Verified).nrasEvidence!!.contains("PASS"))
        assertTrue(summary(nras = NrasVerification.Failed("unreachable")).nrasEvidence!!.contains("unreachable"))
        assertNull(summary(nras = null).nrasEvidence)
    }

    @Test fun provenanceEvidenceNamesTheOrg() {
        val ref = ref("nearaidev/cloud-api")
        val s = summary(imageProvenance = ManifestProvenance.AllVerified(verified = listOf(ref), thirdParty = listOf(ref)))
        assertTrue(s.provenanceEvidence!!.contains("github.com/nearai"))
        assertTrue(s.provenanceEvidence!!.contains("sidecar"))
    }

    @Test fun responseSigEvidenceDescribesEcrecover() {
        assertTrue(summary(verified = 3).responseSigEvidence!!.contains("ecrecover"))
        assertTrue(summary(mismatched = 1).responseSigEvidence!!.contains("mismatch"))
        assertTrue(summary(gatewayTrust = 2).responseSigEvidence!!.contains("gateway trust"))
        assertNull(summary().responseSigEvidence)  // no responses yet
    }

    // protects: the suite named for a chat is the one its key is of
    @Test fun cipherSuiteMatchesNearAIProtocol() {
        assertEquals("X25519 ECDH · HKDF-SHA256 · XChaCha20-Poly1305 (Ed25519→X25519)", AttestationSummary.cipherSuite(NearEncryption.TODAY))
        assertEquals("X-Wing (ML-KEM-768 + X25519) · HKDF-SHA256 · AES-256-GCM", AttestationSummary.cipherSuite(NearEncryption.POST_QUANTUM))
    }

    @Test fun nonceEvidenceReflectsFreshness() {
        // preview record has no recorded nonces → null (not checkable)
        assertNull(summary().nonceEvidence)
    }

    // MARK: Android-only — the sourced-repo form and gateway-trust indeterminacy

    @Test fun provenanceEvidenceNamesTheSourceRepos() {
        val a = ref("nearaidev/cloud-api").copy(sourceRepo = "https://github.com/nearai/private-ml-sdk")
        val b = ref("nearaidev/mesh", 'b').copy(sourceRepo = "https://github.com/nearai/dstack")
        val s = summary(imageProvenance = ManifestProvenance.AllVerified(listOf(a, b), emptyList()))
        assertEquals("2 images → nearai/dstack, nearai/private-ml-sdk", s.provenanceEvidence)
        // one is "1 image", never "image(s)"
        assertEquals("1 image", counted(1, "image")); assertEquals("3 third-party sidecars", counted(3, "third-party sidecar"))
    }

    @Test fun gatewayTrustAloneIsIndeterminateNotGreen() {
        val s = summary(gatewayTrust = 2)
        assertEquals(StepState.PENDING, s.responseSigState)
        assertNull(s.responseSigValid)
        assertEquals("2 via gateway trust (not individually verified)", s.responseSigDetail)
        assertEquals("1 mismatch of 4", summary(verified = 1, mismatched = 1, gatewayTrust = 2).responseSigDetail)
        assertEquals("no signed responses yet", s.copy(gatewayTrustResponseCount = 0).responseSigDetail)
    }
}
