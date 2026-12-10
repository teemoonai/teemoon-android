// ports: teemoonTests/AttestationHeroCopyTests.swift (iOS v1.2.0), (okState_claimsReadingOnlyOverAReviewedBuild)
//        1.2.0 (pm 2026-12-02): headerTitle/headerSubtitle deleted on Android, so their assertions are gone; severity and glyph stay.
//        The no-claim rule they were held to is DegradedClaimsTest; the hero words are TrustVerdictTest's.
package ai.teemoon.confidential

import ai.teemoon.providers.Provider
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The hero's severity and glyph, which TrustScreen still reads (the hero's words come from TrustVerdict). The glyph never
 * pictures a guarantee that wasn't established, and a hard break is never softened to an advisory.
 */
class AttestationHeroCopyTest {

    private fun summary(
        attestation: AttestationRecord? = AttestationRecord.preview,
        state: AttestationState = AttestationState.OK,
        attestationFetchFailed: Boolean = false,
        imageProvenance: ManifestProvenance? = null,
        degradeIsHardFailure: Boolean = false,
        e2eeIntact: Boolean = false,
        auditState: EverydayAuditState? = EverydayAuditState.REVIEWED,
        leaksExposure: String? = null,
    ) = AttestationSummary(
        attestation = attestation, state = state, timedOut = false, provider = Provider.nearAI,
        lastRequestUsedE2EE = null, lastE2EEFailReason = null,
        verifiedResponseCount = 0, mismatchedResponseCount = 0,
        attestationFetchFailed = attestationFetchFailed, imageProvenance = imageProvenance,
        dcapVerification = null, nrasVerification = null, tlsAttestation = null,
        modelLayerVerification = null,
        degradeIsHardFailure = degradeIsHardFailure,
        e2eeIntact = e2eeIntact,
        auditState = auditState, leaksExposure = leaksExposure,
    )

    // MARK: - Nothing was verified

    @Test fun fetchFailedDegrade_claimsNoVerification() {
        // The attestation request failed: there is no record, so no hardware,
        // no code identity and no key was ever checked.
        val s = summary(attestation = null, state = AttestationState.DEGRADED, attestationFetchFailed = true)
        // Still an advisory, not a red security break — nothing attacked us.
        assertEquals(AttestationSummary.HeaderSeverity.ADVISORY, s.headerSeverity)
        // And no lock glyph picturing a guarantee that was never established.
        assertEquals("exclamationmark.triangle.fill", s.headerIcon)
    }

    // MARK: - Degraded, but the send is still sealed

    @Test fun unpublishedImageDegrade_doesNotRetractE2EE() {
        // A clean GitHub 404 on an image digest. The key is still bound to a
        // verified model TEE, so the bytes on the wire are still encrypted.
        val s = summary(state = AttestationState.DEGRADED, e2eeIntact = true)
        assertEquals(AttestationSummary.HeaderSeverity.ADVISORY, s.headerSeverity)
        assertEquals("lock.trianglebadge.exclamationmark.fill", s.headerIcon)
    }

    // MARK: - Degraded because E2EE really is off

    @Test fun e2eeOffDegrade_saysSo() {
        val s = summary(state = AttestationState.DEGRADED, e2eeIntact = false)
        assertEquals(AttestationSummary.HeaderSeverity.ADVISORY, s.headerSeverity)
    }

    // MARK: - Hard break and the healthy case are unchanged

    @Test fun hardFailureDegrade_staysRed() {
        val s = summary(state = AttestationState.DEGRADED, degradeIsHardFailure = true, e2eeIntact = false)
        assertEquals("xmark.shield.fill", s.headerIcon)
        assertEquals(AttestationSummary.HeaderSeverity.FAILED, s.headerSeverity)
    }

    /** A hard break wins over e2eeIntact — the flag must never be able to soften a tamper/replay/MITM verdict. */
    @Test fun hardFailureDegrade_isNotSoftenedByE2EEIntact() {
        val s = summary(state = AttestationState.DEGRADED, degradeIsHardFailure = true, e2eeIntact = true)
        assertEquals(AttestationSummary.HeaderSeverity.FAILED, s.headerSeverity)
    }

    @Test fun okState_isUnchanged() {
        val s = summary(state = AttestationState.OK)
        assertEquals("checkmark.shield.fill", s.headerIcon)
        assertEquals(AttestationSummary.HeaderSeverity.OK, s.headerSeverity)
    }

    // MARK: Android-only — the run-result demotion and the remaining header branches

    /** The hero is never greener than the worst check below it: a flagged run demotes ok to advisory, a failed one to failed. */
    @Test fun runResultDemotesTheHero() {
        // Provenance and the engine resolved, so no pending step outranks the flag (running beats flagged in the rollup).
        val resolved = summary(imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList()))
            .copy(modelLayerVerification = ModelLayerVerification.VERIFIED,
                dcapVerification = RecordDcapVerification(gateway = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", "")))
        val flagged = resolved.copy(tlsAttestation = TlsAttestation.Inconclusive("verifier unreachable"))
        assertEquals(SectionResult.FLAGGED, flagged.runResult)
        assertEquals(AttestationSummary.HeaderSeverity.ADVISORY, flagged.headerSeverity)
        assertEquals("exclamationmark.shield.fill", flagged.headerIcon)
        val failed = resolved.copy(tlsAttestation = TlsAttestation.Failed("live TLS certificate does not match the attested fingerprint"))
        assertEquals(SectionResult.FAILED, failed.runResult)
        assertEquals(AttestationSummary.HeaderSeverity.FAILED, failed.headerSeverity)
        assertEquals("xmark.shield.fill", failed.headerIcon)
    }

    @Test fun verifyingTimedOutNoneAndVerifyingHeaders() {
        val timedOut = summary(state = AttestationState.VERIFYING).copy(timedOut = true)
        assertEquals(AttestationSummary.HeaderSeverity.ADVISORY, timedOut.headerSeverity)
        assertEquals("exclamationmark.triangle.fill", timedOut.headerIcon)
        val verifying = summary(state = AttestationState.VERIFYING)
        assertEquals("lock.fill", verifying.headerIcon)
        assertEquals(AttestationSummary.HeaderSeverity.NEUTRAL, verifying.headerSeverity)
        val none = summary(state = AttestationState.NONE)
        assertEquals("globe", none.headerIcon)
    }

    /** 1.1.1 audit A9 (iOS): the private pillar says what the quote holds and what the messages are sealed to,
     *  never that the key was made in or lives in an enclave, or that only it can read them. */
    @Test fun privacyPillar_saysTheKeyIsInTheQuote() {
        val p = summary(state = AttestationState.OK).pillars.first { it.id == "private" }
        assertEquals("Messages are end-to-end encrypted to this enclave's key. near.ai's key service can give that key to other enclaves; teemoon checks the ones near.ai lists.", p.summaryLine)
        assertEquals("The key is in that enclave's hardware quote", p.checks.first { it.label == "Encryption key bound to TEE" }.detail)
        assertEquals("The response-signing key is in that enclave's hardware quote", p.checks.first { it.label == "Signing key bound to hardware" }.detail)
    }
}
