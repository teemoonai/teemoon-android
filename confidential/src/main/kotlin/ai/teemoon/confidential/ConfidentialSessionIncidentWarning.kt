// ports: teemoon/Confidential/ConfidentialSession+Verdict.swift (iOS v1.2.0; incidentWarning, incidentKnownImages)
//
// An extension in its own file, as iOS has it in +Verdict: SendGateTimeoutTest.theGateNeverReadsTheAuditsIndex (iOS's tripwire, "the audits
// can't block a send") keeps ConfidentialSession.kt itself free of the audits index.
package ai.teemoon.confidential

/**
 * The provider-incident warning for this chat, from the audits index the app loads ([audit]; iOS defaults to AuditIndex.shared): the trust
 * screen will switch on its level and show each incident's summary verbatim. COMPUTED, NOT RENDERED, and never read by the send gate.
 * The clock is the session's.
 */
fun ConfidentialSession.incidentWarning(audit: AuditIndex, firstSeen: (AuditIndex.Incident) -> Long? = IncidentFirstSeen.device): IncidentWarning.Result =
    IncidentWarning.evaluate(audit, activeProvider, nearScope?.chatPath, incidentKnownImages, clockNow().toEpochMilli(), firstSeen)

/** The images an unresolved chat path could reach; null while any part can't be told. */
val ConfidentialSession.incidentKnownImages: IncidentWarning.KnownImages?
    get() = IncidentWarning.knownImages(
        provenance = imageProvenance, recordNamesModelLayer = attestation?.modelComposePath != null,
        modelLayer = modelLayerVerification, modelLayerManifest = modelLayerManifest,
        readRunning = nearScope?.runningImages, listed = attestation?.modelCandidates,
        listFailed = attestation?.modelCandidatesListFailed == true, listedScopes = listedNearScopes)

/**
 * What the screens show of [incidentWarning] (1.1.2 trust UI, android leads): every matched incident, open ones included (the maintainer's
 * rule: an open incident warns everyday), strongest first, on the session's clock. Every view reads this, never [incidentWarning].
 */
fun ConfidentialSession.incidentNotices(audit: AuditIndex, firstSeen: (AuditIndex.Incident) -> Long? = IncidentFirstSeen.device): List<IncidentNotice.Notice> {
    val now = clockNow().toEpochMilli()
    // A CHAT WITH NOTHING TO ATTEST IS STILL ON ITS PROVIDER (the maintainer 2026-11-27: "it doesn't appear when model is near kimi k3").
    // A plain near.ai model (attested 3p, no confidential endpoint: Kimi K3) has AttestationState.NONE, and the screens dropped
    // every incident for it, but a provider:nearai record covers it as much as a sealed chat. Matched on the provider and model
    // alone: its path and images are not read for this chat, so the session's (possibly an earlier sealed model's) are not used,
    // and an image-scoped record falls toward the warning as on any unresolved path. Another provider still matches nothing.
    if (attestationState == AttestationState.NONE)
        return IncidentNotice.shown(IncidentWarning.evaluate(audit, activeProvider, chatPath = null, knownImages = null, nowMs = now, firstSeen = firstSeen), now, firstSeen)
    return IncidentNotice.shown(incidentWarning(audit, firstSeen), now, firstSeen)
}
