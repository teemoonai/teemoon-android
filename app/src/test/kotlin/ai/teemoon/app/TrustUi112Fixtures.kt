package ai.teemoon.app

import ai.teemoon.chat.ExposureFilter
import ai.teemoon.chat.MessageEntity
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.BootLogReplay
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.DeployLogBinding
import ai.teemoon.confidential.EnclaveGroup
import ai.teemoon.confidential.EverydayAuditState
import ai.teemoon.confidential.ImageEntry
import ai.teemoon.confidential.ImageRef
import ai.teemoon.confidential.LauncherIndex
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.NearTrustScope
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.PlaintextExposure
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustVerdict
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import java.time.Instant

internal object TrustUi112Fixtures {
    val NOW: Instant = Instant.parse("2026-11-26T12:00:00Z")
    /** After the everyday warning ends (window.to + 30 days, the device having first loaded it during the window): Q1. */
    val AFTER: Instant = Instant.parse("2026-12-12T12:00:00Z")
    /** This device first loaded the record during its window (kit 0.4.0's "seen during"): the month is the window's own. */
    val firstSeen: (AuditIndex.Incident) -> Long? = { Instant.parse("2026-11-07T00:00:00Z").toEpochMilli() }
    const val PAGE = "incidents/2026-11-06-nearai-sglang.md"
    const val LEAKS_EXPOSURE = "every prompt is written to the container log and shipped to the operator's telemetry."

    /** The audits index at teemoonai/audits 39eed56: the live incident record, and a review class per fixture reader page. */
    /** index.json's incident record at teemoonai/audits 39eed56, verbatim (the summary is wording, typed in ios). */
    val incident = AuditIndex.Incident("closed",
        "Between 6 and 8 November 2026, an attacker ran code inside one near.ai server through a flaw in its SGLang engine and could see requests in progress there, encrypted ones included; near.ai says it is fixed.",
        listOf(AuditIndex.Incident.Scope("provider", "nearai")), AuditIndex.Incident.Window("2026-11-06", "2026-11-08"), null)

    /** FIXTURE ONLY, not a real record: the same incident still open (no end), for the open-incident looks. */
    val openIncident = incident.copy(status = "open", window = AuditIndex.Incident.Window("2026-11-06", null))

    fun audit(open: Boolean = false): AuditIndex {
        val base = AuditIndex.Index(schema = 1, images = emptyMap(), manifests = emptyMap(), measured = emptyList(), incidents = AuditIndex.Incidents(mapOf(PAGE to if (open) openIncident else incident)))
        return AuditIndex(fixedIndex = base.copy(verdictClass = mapOf(
            "images/nearaidev/vllm-proxy-rs/sha256-11.md" to "qualified-pass", "images/lmsysorg/sglang/sha256-22.md" to "private",
            "images/lmsysorg/sglang/sha256-33.md" to "leaks", "images/nearaidev/compose-manager/sha256-44.md" to "private")))
    }

    private fun img(name: String, page: String?, role: PlaintextExposure.Role? = null, cap: PlaintextExposure.Capability? = null) =
        ImageEntry(id = name, name = name, kind = ImageEntry.Kind.REGISTRY, plaintextRole = role, capability = cap, auditURL = page?.let { "${AuditIndex.WEB_BASE}/$it" })

    /** The model enclave's readers: the proxy, the engine (private, or LEAKS), the compose manager, and an unreviewed log tail. */
    fun group(leak: Boolean) = EnclaveGroup(id = "model", role = "model", primary = true, binding = "", mrConfig = null, quoteVerified = true, images = listOf(
        img("nearaidev/vllm-proxy-rs", "images/nearaidev/vllm-proxy-rs/sha256-11.md", role = PlaintextExposure.Role.E2EE_TERMINATOR),
        img("lmsysorg/sglang", if (leak) "images/lmsysorg/sglang/sha256-33.md" else "images/lmsysorg/sglang/sha256-22.md", role = PlaintextExposure.Role.MODEL_SERVER),
        img("nearaidev/compose-manager", "images/nearaidev/compose-manager/sha256-44.md", cap = PlaintextExposure.Capability.PROCESS_ACCESS),
        img("otel/opentelemetry-collector-contrib", null, cap = PlaintextExposure.Capability.LOG_ACCESS)))

    val scope = NearTrustScope(deployLogBinding = DeployLogBinding.Bound, bootLogReplay = BootLogReplay.Matches, composeManager = null,
        runningServices = emptyList(), launcherIndex = LauncherIndex.NotChecked)

    private val bg = CoroutineScope(Dispatchers.Unconfined)
    /** A settled near.ai session on the preview record, its clock at [now]; the GPU node's quote checked so the model rows show. */
    fun settled(now: Instant = NOW): Pair<ConfidentialSession, Provider> {
        val record = AttestationRecord.preview.copy(nvidiaPayload = "{}", fetchedAt = Instant.now())
        val p = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
        val s = ConfidentialSession(bg, { p }, services = ConfidentialSession.Services(skipLiveAttestation = true, now = { now }),
            sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        s.attestation = record; s.lastRequestUsedE2EE = true
        val ok = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", "")
        s.dcapVerification = RecordDcapVerification(gateway = ok, model = ok)
        s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
        s.imageProvenance = ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList())
        return s to p
    }

    /**
     * The production snapshot at [now], with the audits index above; the expert view's readers and trust scope from the fixtures
     * ([leak]: the engine's review LEAKS, and the verdict carries it as the rollup would).
     */
    fun snapshot(now: Instant = NOW, leak: Boolean = false, incidents: Boolean = true, open: Boolean = false, sheetSeen: Boolean = false,
                 sealedVersion: String? = null): TrustSnapshot {
        val (s, p) = settled(now)
        s.lastSealedE2EEVersion = sealedVersion
        val audit = if (incidents) audit(open) else AuditIndex(fixedIndex = audit().index!!.copy(incidents = null))
        var snap = trustSnapshot(s, p, audit = audit, incidentSeen = { sheetSeen }, firstSeen = firstSeen)
        // the restored 1.1.1 expert rung reads known code from ExpertSections: the fixture's enclave and trust scope go there
        snap = snap.copy(expert = snap.expert.copy(enclaveGroups = listOf(group(leak)), scope = scope))
        if (leak) {
            val v = TrustVerdict.make(TrustVerdict.Input(attestationState = snap.state, modelName = snap.modelName, e2eeKeyBound = true,
                listedEnclaves = ai.teemoon.confidential.KeyCustodyCopy.Listed.CHECKED, hardwareChecksPending = false, hasSigningAddress = true,
                auditState = EverydayAuditState.LEAKS, leaksExposure = LEAKS_EXPOSURE, deviceBoundary = DeviceNoun.BOUNDARY, deviceSubject = DeviceNoun.SUBJECT))
            snap = snap.copy(heroTone = TrustTone.ADVISORY, verdict = snap.verdict.copy(heroTitle = v.heroTitle, heroSubtitle = v.heroSubtitle, everydayFoot = v.everydayFoot))
        }
        return snap
    }

    val now = NOW.toEpochMilli()
    private const val DAY = 86_400_000L
    val threads = listOf(
        ThreadEntity("t1", "packing list for lisbon", now - 3_600_000),
        ThreadEntity("t2", "rewrite my cover letter", now - 2 * DAY),
        ThreadEntity("t3", "what is a trusted execution environment?", now - 18 * DAY),
        ThreadEntity("t4", "summarise the lease agreement", now - 19 * DAY),
        ThreadEntity("t5", "symptoms of iron deficiency", now - 19 * DAY - 7_200_000),
        ThreadEntity("t6", "explain zero-knowledge proofs simply", now - 30 * DAY),
    )
    val previews = mapOf("t1" to "Here's a list for five days in Lisbon.", "t2" to "A tighter opening paragraph, then…", "t3" to "A TEE is a secure area inside a processor.",
        "t4" to "The lease runs 12 months with a 60-day notice.", "t5" to "Common signs include tiredness and pale skin.", "t6" to "Imagine proving you know a password without saying it.")

    /** t3–t5 hold sealed turns inside the widened window; the filter state comes from the production rule over them. */
    fun exposure(at: Instant = NOW): ExposureFilter.State {
        val t = Instant.parse("2026-11-07T09:00:00Z").toEpochMilli()
        val rows = listOf("t3", "t4", "t5").associateWith { id -> listOf(MessageEntity("q-$id", id, "user", "q", t, isE2EE = true), MessageEntity("r-$id", id, "assistant", "r", t + 20_000, isE2EE = true)) }
        return ExposureFilter.state(ExposureFilter.incidents(audit()), rows, nearaiUser = true, at.toEpochMilli(), firstSeen)
    }

    /** The same filter with nothing marked: a near.ai user, a published incident, no chat in a window. */
    fun exposureNone(at: Instant = NOW): ExposureFilter.State = ExposureFilter.state(ExposureFilter.incidents(audit()), emptyMap(), nearaiUser = true, nowMs = at.toEpochMilli(), firstSeen = firstSeen)

    /** The lease chat: one sealed turn inside the window, one after it. */
    fun leaseChat(p: Provider, open: Boolean = false): Pair<ChatViewModel, ExposureFilter.Divider?> {
        val vm = ChatViewModel(provider = { p })
        val t = Instant.parse("2026-11-07T09:00:00Z").toEpochMilli()
        val rows = listOf(
            MessageEntity("m1", "t4", "user", "summarise the lease agreement I pasted", t, isE2EE = true),
            MessageEntity("m2", "t4", "assistant", "The lease runs 12 months from 1 December, rent is due on the 1st, and either side can end it with 60 days' notice.", t + 20_000, isE2EE = true),
            MessageEntity("m3", "t4", "user", "what does it say about pets?", now - 2 * DAY, isE2EE = true),
            MessageEntity("m4", "t4", "assistant", "Pets need written permission from the landlord; a deposit of one month's rent applies.", now - 2 * DAY + 15_000, isE2EE = true))
        vm.restore(rows)
        return vm to ExposureFilter.divider(rows, ExposureFilter.incidents(audit(open)), now)
    }
}
