// Audit LOW (iOS audit, relayed by release 2026-12-09): the expert "known code" caption ("… pinned, published build —
// its operator can't swap in a version that logs your chats.") is a claim. It shows ONLY when image provenance is done
// AND the review doesn't warn (TrustVerdict.reviewWarns: LEAKS or COMPROMISABLE). Otherwise the heading shows alone.
// No iOS fix sha on release/1.1.2 at the time of writing (TrustLadderView+Sections.swift draws the caption unconditionally).
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.AttestationSummary
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.EverydayAuditState
import ai.teemoon.confidential.ImageProvenance
import ai.teemoon.confidential.ImageRef
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.ProvenanceFailure
import ai.teemoon.confidential.StepState
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test

class KnownCodeCaptionTest {
    private val record = AttestationRecord.preview.copy(nvidiaPayload = "{}")
    private val ref = ImageRef("nearaidev/cloud-api", "a".repeat(64))

    private fun session(): ConfidentialSession {
        val p = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
        return ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p }, services = ConfidentialSession.Services(skipLiveAttestation = true, now = { record.fetchedAt }), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
            .also { it.attestation = record }
    }

    private fun summary(provenance: ManifestProvenance?, audit: EverydayAuditState?) = AttestationSummary(
        attestation = record, state = AttestationState.OK, timedOut = false, provider = Provider.nearAI, lastRequestUsedE2EE = true,
        lastE2EEFailReason = null, verifiedResponseCount = 0, mismatchedResponseCount = 0, gatewayTrustResponseCount = 0,
        attestationFetchFailed = false, imageProvenance = provenance, auditState = audit)

    private val provenances: List<Triple<String, ManifestProvenance?, StepState>> = listOf(
        Triple("pending", null, StepState.PENDING),
        Triple("failed", ManifestProvenance.Incomplete(emptyList(), listOf(ProvenanceFailure(ref, ImageProvenance.Unverified(ImageProvenance.Reason.FetchFailed("HTTP 404")))), emptyList()), StepState.STUCK),
        Triple("done", ManifestProvenance.AllVerified(listOf(ref), emptyList()), StepState.DONE))

    private val reviews: List<Pair<String, EverydayAuditState?>> = listOf(
        "ok" to EverydayAuditState.REVIEWED, "leaks" to EverydayAuditState.LEAKS, "compromisable" to EverydayAuditState.REVIEWED_WITH_CAVEAT)

    @Test fun theCaptionShowsOnlyForDoneProvenanceAndAReviewThatDoesNotWarn() {
        for ((pName, provenance, expectedState) in provenances) for ((rName, audit) in reviews) {
            val s = session(); s.imageProvenance = provenance
            val sum = summary(provenance, audit)
            assertEquals("$pName: the row's provenance state", expectedState, sum.provenanceState)
            val caption = ExpertSections.make(s, sum, "glm", "near.ai").knownCodeIntro
            val shows = pName == "done" && rName == "ok"
            assertEquals("provenance $pName × review $rName: caption=$caption", shows, !caption.isNullOrEmpty())
            if (shows) assertEquals("running glm's pinned, published build — its operator can't swap in a version that logs your chats.", caption)
        }
    }
}
