package ai.teemoon.confidential

import ai.teemoon.providers.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * 1.2.0 final wording: approved by the maintainer 2026-12-02 (pm, "Recommended"; "In 1.2.0 (Recommended)"), recorded in
 * private notes under "WORDING GO 2026-12-02". Both apps; iOS ships the same.
 *  1. The trust hero's meta line reads "checked just now" / "checked N min ago" / "checked <time>" in every state; it
 *     said "verified …" in every state. Hardening: in the Intel outage the session pauses the send, so the hero showed
 *     "could not verify" there, not the stamp (audit correction, pm 2026-12-02).
 *  2. The copied report's label is "(VERIFIED)" only when every check passed, otherwise "(NOT FULLY VERIFIED)". It was
 *     keyed on the gateway quote alone.
 */
class ApprovedAttestationClaims120Test {

    @org.junit.After fun forgetTier() = ai.teemoon.providers.NearAIModelCatalog.resetTierCache()

    private fun summary(
        fetchedAt: Instant = Instant.now(),
        attestationFetchFailed: Boolean = false,
    ) = AttestationSummary(
        attestation = AttestationFixtures.clone(AttestationRecord.preview, fetchedAt = fetchedAt), state = AttestationState.OK, timedOut = false,
        provider = Provider.nearAI, lastRequestUsedE2EE = null, lastE2EEFailReason = null,
        verifiedResponseCount = 2, mismatchedResponseCount = 0, attestationFetchFailed = attestationFetchFailed,
    )

    @Test fun theMetaLineSaysCheckedInEveryState() {
        val now = Instant.parse("2026-12-02T10:00:00Z")
        // timestampText reads the fetch time only, so no attestation state changes the verb
        fun at(secondsAgo: Long) = summary(fetchedAt = now.minusSeconds(secondsAgo)).timestampText(now)
        assertEquals("checked just now", at(5))
        assertEquals("checked 1 min ago", at(60))
        assertEquals("checked 5 mins ago", at(330))
        assertTrue(at(7200), at(7200).startsWith("checked ") && !at(7200).contains("ago"))
        assertEquals("checked just now (refresh failed)", summary(attestationFetchFailed = true).timestampText())
    }

    /** Each state is the send-gate kit's baseline session with one change, as the app produces it (pm 2026-12-02). */
    @Test fun theReportSaysVerifiedOnlyWhenEveryCheckPassed() {
        val gate = SendGateRuleTest().also { it.offline(); AttestationFixtures.knownTier() }
        fun label(vararg change: Pair<String, String>, then: (ConfidentialSession) -> Unit = {}): String {
            val s = gate.sessionWith(mapOf(*change)).also(then)
            return AttestationSummary.of(s, Provider.nearAI).shareText(0, 0, 0).lineSequence().first()
        }
        // every check answered and passed: the kit's baseline, with the model recipe checked and a signed reply
        val passed: (ConfidentialSession) -> Unit = { it.modelLayerVerification = ModelLayerVerification.VERIFIED; it.verifiedResponseCount = 2 }
        val all = AttestationSummary.of(gate.sessionWith(emptyMap()).also(passed), Provider.nearAI)
        assertTrue("every check passed: severity ${all.headerSeverity}, run ${all.runResult} (${all.verificationRun.map { "${it.id}=${it.result}" }}), " +
            "checks ${all.checksPassed}/${all.checksTotal} ${all.allChecks}, provenanceUnchecked ${all.provenanceUnchecked}", all.everyCheckPassed)
        assertEquals("near.ai TEE Attestation (VERIFIED)", label(then = passed))
        // the Intel PCS outage (the real verifier, no response from Intel): the gateway quote still verifies, which is what the label used to read
        assertEquals("near.ai TEE Attestation (NOT FULLY VERIFIED)", label("pcs" to "tcb:-1", then = passed))
        assertEquals("near.ai TEE Attestation (NOT FULLY VERIFIED)", label("nras" to "inconclusive", then = passed))
        assertEquals("near.ai TEE Attestation (NOT FULLY VERIFIED)", label("tls" to "inconclusive", then = passed))
        assertEquals("near.ai TEE Attestation (NOT FULLY VERIFIED)", label("image" to "inconclusive", then = passed))
        assertEquals("still checking is not every check passed", "near.ai TEE Attestation (NOT FULLY VERIFIED)",
            label(then = { passed(it); it.dcapVerification = null }))
    }
}
