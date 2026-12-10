// android leads (1.1.2 everyday rung, the maintainer's pick 1B, 2026-11-26): iOS ports these tests with TrustVerdict's everydayLadder / everydayFoot.
package ai.teemoon.confidential

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EverydayLadder112Test {
    private fun input(mutate: TrustVerdict.Input.() -> TrustVerdict.Input = { this }) = TrustVerdict.Input(
        attestationState = AttestationState.OK, modelName = "GLM-5.1", e2eeKeyBound = true, listedEnclaves = KeyCustodyCopy.Listed.CHECKED,
        provenanceState = StepState.DONE, hasSigningAddress = true, responseSigState = StepState.DONE, auditState = EverydayAuditState.REVIEWED,
        deviceBoundary = "your phone", deviceSubject = "your phone").mutate()

    /** The running-code comparison leaves the everyday chain: message → sealed → signed, and the pointer in the slot. */
    @Test fun theLadderIsMessageSealedSigned() {
        val v = TrustVerdict.make(input())
        assertEquals(listOf("msg", "sealed", "signed"), v.everydayLadder.map { it.id })
        val foot = v.everydayFoot!!
        assertEquals("pointer", foot.id)
        assertEquals(TrustClaim.Status.INFO, foot.status)
        assertEquals(EverydayPointerCopy.TITLE, foot.title)
        assertEquals("see the proof", foot.jumpTitle)
        // the full claim list (iOS's, unchanged) still carries both rows for the views that read it
        assertEquals(listOf("msg", "sealed", "identity", "audit", "signed"), v.everydayClaims.map { it.id })
    }

    /** Every review state but a warning is expert information; an unreviewed build no longer shows on the everyday rung. */
    @Test fun onlyAWarningReviewReachesTheEverydayRung() {
        for (state in listOf(EverydayAuditState.REVIEWED, EverydayAuditState.INCOMPLETE, null)) {
            val v = TrustVerdict.make(input { copy(auditState = state) })
            assertEquals("pointer", v.everydayFoot!!.id)
        }
        val leaks = TrustVerdict.make(input { copy(auditState = EverydayAuditState.LEAKS, leaksExposure = "every prompt is logged.") }).everydayFoot!!
        assertEquals("audit", leaks.id); assertEquals(TrustClaim.Status.ALERT, leaks.status); assertEquals("every prompt is logged.", leaks.title)
        val caveat = TrustVerdict.make(input { copy(auditState = EverydayAuditState.REVIEWED_WITH_CAVEAT) }).everydayFoot!!
        assertEquals("audit", caveat.id)
        assertEquals("COMPROMISABLE warns in the slot (the maintainer's 'Keep it', 2026-11-24)", TrustClaim.Status.ALERT, caveat.status)
    }

    /** A failed code check is never information: its red step stays on the everyday chain (fail loud). */
    @Test fun aFailedCodeCheckStays() {
        val v = TrustVerdict.make(input { copy(provenanceState = StepState.STUCK, provenanceDetail = "digest mismatch") })
        assertEquals(listOf("msg", "sealed", "identity", "signed"), v.everydayLadder.map { it.id })
        assertEquals(TrustClaim.Status.FAIL, v.everydayLadder.first { it.id == "identity" }.status)
        for (st in listOf(StepState.UNCHECKED, StepState.PENDING, StepState.DONE))
            assertEquals(listOf("msg", "sealed", "signed"), TrustVerdict.make(input { copy(provenanceState = st) }).everydayLadder.map { it.id })
    }

    /** The slot's order: a review warning, else the pointer. An incident is the card's alone (3A, shown once: audit 2026-11-26). */
    @Test fun theSlotsOrder() {
        assertEquals("pointer", TrustVerdict.make(input()).everydayFoot!!.id)
        assertEquals("audit", TrustVerdict.make(input { copy(auditState = EverydayAuditState.LEAKS) }).everydayFoot!!.id)
        assertEquals("audit", TrustVerdict.make(input { copy(auditState = EverydayAuditState.REVIEWED_WITH_CAVEAT) }).everydayFoot!!.id)
    }

    @Test fun nothingToAttestNoSlot() {
        assertNull(TrustVerdict.make(input { copy(attestationState = AttestationState.NONE) }).everydayFoot)
        assertNull(TrustVerdict.make(input { copy(attestationState = AttestationState.NONE, isLocal = true) }).everydayFoot)
    }

    /** iOS (wording go: the maintainer 2026-12-06 in pm, private notes): the step names the version sent, no "latest". */
    @Test fun theSealedStepNamesTheVersionSent() {
        val base = "before anything leaves your phone it's locked to GLM-5.1's enclave key."
        for (version in listOf("3", "4", "2")) {
            val step = TrustVerdict.make(input { copy(sealedE2EEVersion = version) }).everydayLadder.first { it.id == "sealed" }
            assertEquals("$version: ${step.detail}", true, step.detail.startsWith("before anything leaves your phone it's locked to GLM-5.1's enclave key using near.ai's encryption (v$version). near.ai's key service decides"))
            assertEquals(false, step.detail.contains("latest"))
        }
        for (version in listOf(null, "", "x")) {
            val other = TrustVerdict.make(input { copy(sealedE2EEVersion = version) }).everydayLadder.first { it.id == "sealed" }
            assertEquals("$version: ${other.detail}", true, other.detail.startsWith(base))
            assertEquals("$version: ${other.detail}", false, other.detail.contains("encryption ("))
        }
    }
}
