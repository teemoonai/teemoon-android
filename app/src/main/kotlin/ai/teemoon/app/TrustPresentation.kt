// ports: teemoon/Presentation/TrustPresentation.swift (iOS port pending (1.2.2); cause 3: TrustSnapshot.reverifying, display only; the iOS file name is assumed)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; iOS: comment only here, listedState's off-path page; the rule is ModelNodeAuditPath.onPath's)
// ports: teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; part 2: the verdict is remembered as passing when it is ok; LastPassingRule.isOk)
// ports: teemoon/Confidential/TrustHero.swift, teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; one hero severity, read by the trust page and the title lock; unchecked provenance demotes it)
// ports: teemoon/Views/Chat/TrustLadderView.swift (iOS v1.3.2; the summary takes deadlinePassed = session.tierGaveUp)
// ports: teemoon/Views/Chat/ChatView.swift, E2EETitleBlock.swift, TrustLadderView.swift (iOS v1.3.2; 1.1.2: no unpublishedButSealed, no provenance ask inputs)
// ports: teemoon/Chat/ChatViewModel.swift (iOS v1.3.2; e2eeAsk passes session.readNodeUnreachedAsks to E2EEAsk.make)
// ports: teemoon/Views/Chat/ChatView.swift (iOS v1.3.2; the ask is built with session.enclaveListFailedAsks)
// ports: teemoon/Views/Chat/TrustLadderView+Hero.swift (iOS v1.3.2; the LEAKS-demotion comment shrinks)
// ports: teemoon/Views/Chat/TrustLadderView+None.swift (iOS v1.3.2; the no-encryption row)
// ports: teemoon/Views/Chat/TrustLadderView.swift (iOS v1.3.2; summary / verdict / modelName / quant / isPaused derivations),
//        teemoon/Views/Chat/TrustLadderView+Hero.swift (iOS v1.3.2; heroColor, metaLine), (modelNodeAudit), (modelNodeAudit over the listed enclaves),
//        teemoon/Confidential/TrustVerdict.swift (iOS v1.3.2; ModelNodeAudit.rollup, listedState, worst), (rollup: a path not traced yet makes a path-scoped page a gap),
//        teemoon/Confidential/TrustVerdict.swift, TrustHero.swift (iOS v1.3.2; 1.2.1 audit FIX 2: ModelNodeAudit.state / listedState / rollup take a PathTrace and the host; only .pending makes the gap),
//        teemoon/Views/Chat/TrustLadderView+None.swift (iOS v1.3.2; the three not-attestable screens' copy),
//        teemoon/Views/Chat/E2EETitleBlock.swift (iOS v1.3.2; the chip: TrustVerdict.chipMode + chipCaption),
//        teemoon/Views/Chat/ChatView.swift (iOS v1.3.2; e2eeAlertTitle; the message and buttons are SendChoices.kt (iOS v1.3.2)),
//        teemoon/Views/PlatformChrome.swift (iOS v1.3.2; DeviceNoun)
//
// SendPrep / prepareSend used to be duplicated here as well as in
// chat/SendPrep.kt. The app called THIS copy, so chat's — the mapped one, the
// one with the tests — was dead, and two wiring bugs lived undetected behind a
// green suite (found in port review). iOS keeps exactly one
// (ChatViewModel.swift:32-34 says so). This copy is gone; use ai.teemoon.chat.SendPrep.
//
// The state holder behind the trust chip, the send gate and the trust screen.
// Pure Kotlin, no Android imports: it reads the session and the provider and
// yields plain values the composables render. It authors NO trust language —
// every sentence is a TrustVerdict / AttestationSummary value, or the
// not-attestable copy ported verbatim from the iOS screens.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.checkFailure
import ai.teemoon.confidential.gatewayUncheckedAsk
import ai.teemoon.confidential.tierDowngradeAsk
import ai.teemoon.confidential.AttestationSummary
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.MeasuredConfig
import ai.teemoon.confidential.NearFailureCopy
import ai.teemoon.confidential.NearFailureEntry
import ai.teemoon.confidential.NearHome
import ai.teemoon.confidential.SectionError
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustPageErrors
import ai.teemoon.confidential.StepState
import ai.teemoon.confidential.AuditIndexStamp
import ai.teemoon.confidential.EnclaveGroup
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.EnclaveGrouping
import ai.teemoon.confidential.EverydayAuditState
import ai.teemoon.confidential.ImageEntry
import ai.teemoon.confidential.TrustChipMode
import ai.teemoon.confidential.TrustVerdict
import ai.teemoon.confidential.VerificationSection
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.confidential.selfVerifyScript
import ai.teemoon.confidential.verificationRun
import ai.teemoon.confidential.everydayAuditState
import ai.teemoon.confidential.incidentNotices
import ai.teemoon.providers.LocalModelCatalog
import ai.teemoon.providers.Provider

/** The machine, named — for boundary claims about what leaves it, and possessive ("your phone couldn't confirm…"). */
object DeviceNoun {
    const val BOUNDARY = "your phone"
    const val SUBJECT = "your phone"
}

/** The hero of a blocked chat. */
private const val BLOCKED_SHIELD = "xmark.shield.fill"

/** Tint semantics only — the composable maps these to colours. */
enum class TrustTone { OK, VERIFYING, ADVISORY, FAILED, NEUTRAL }

/**
 * THE CHIP CARRIES A WORD, NOT ONLY A COLOUR. Colour alone fails for roughly
 * a tenth of users and for every screenshot pasted into a bug report, so the
 * state is always legible as text — the caption is TrustVerdict's.
 */
/** [sealed]: a soft state in which the send stays sealed — the caption's lock is closed (orange), not open (trust-caption-sealed). */
data class TrustChipModel(val label: String, val tone: TrustTone, val mode: TrustChipMode, val sealed: Boolean = false) {
    companion object {
        /** [framing]: ConfidentialSession.blockFraming, the hard block's wording (the chip read "verification failed" on an unconfirmed block). */
        fun from(mode: TrustChipMode, state: AttestationState, softButSealed: Boolean = false, framing: ai.teemoon.confidential.BlockFraming? = null,
                 /** The place is held for a wrong reply signature. */ held: Boolean = false): TrustChipModel {
            if (held) return TrustChipModel(ai.teemoon.confidential.SignatureHoldCopy.LOCK, TrustTone.FAILED, TrustChipMode.HARD_BLOCK, false)
            val tone = when (mode) {
                TrustChipMode.VERIFIED -> TrustTone.OK
                TrustChipMode.VERIFYING -> TrustTone.VERIFYING
                // Amber, not red: something is weaker than promised, nothing is broken.
                TrustChipMode.SOFT_DEGRADE -> TrustTone.ADVISORY
                // a block over a check that couldn't be done found nothing broken either: the couldn't-check colour, and its own words
                TrustChipMode.HARD_BLOCK -> if (framing == ai.teemoon.confidential.BlockFraming.COULDNT_CHECK) TrustTone.ADVISORY else TrustTone.FAILED
                TrustChipMode.MISMATCH -> TrustTone.FAILED
                // NONE means the provider cannot be attested at all — an absence, not a failure; it must not borrow failure's red.
                TrustChipMode.ON_DEVICE, TrustChipMode.SELF_HOSTED, TrustChipMode.NONE -> TrustTone.NEUTRAL
            }
            val sealed = mode == TrustChipMode.SOFT_DEGRADE && softButSealed
            return TrustChipModel(TrustVerdict.chipCaption(mode, state, sealed, framing), tone, mode, sealed)
        }
    }
}

/** One row of a not-attestable screen: a check or a minus, and its sentence. */
data class NoneRow(val positive: Boolean, val title: String, val detail: String)

/** The not-attestable screens' content, as data — the iOS copy, verbatim. */
/** [heroSymbol] is the SF Symbol name TrustLadderView+None draws at 40pt: lock.iphone / lock.laptopcomputer in teeVerified, lock.open in secondary. */
data class NoneScreen(val heroTitle: String, val heroLead: String, val rows: List<NoneRow>, val footnote: String? = null, val offersEncryptedModels: Boolean = false, val heroSymbol: String = "lock.open",
    /** The expert rung's "why there's nothing to attest" ([NoneReasons]); empty on the user's own phone and computer, where iOS has no such card. */
    val technicalReasons: List<Pair<String, String>> = emptyList())

/** Everything the chip, the gate and the trust screen render, read once from the session. */
data class TrustSnapshot(
    val state: AttestationState,
    val summary: AttestationSummary,
    val verdict: TrustVerdict,
    val chip: TrustChipModel,
    /** Whether sending is actually blocked pending re-verification — the REAL gate, nothing else. */
    val isPaused: Boolean,
    val modelName: String,
    val providerDisplayName: String,
    val heroTone: TrustTone,
    val metaLine: String,
    /** Non-null for the on-device / self-hosted / not-attestable screens. */
    val none: NoneScreen?,
    val alertTitle: String,
    val alertMessage: String,
    /** The send option appears ONLY for soft degrades, with an honest label per mode. */
    val bypassLabel: String?,
    val e2eeDegradedReason: String?,
    /** The send question's actions in order, the way out last (E2EESendChoice.choices). */
    val sendChoices: List<E2EESendChoice> = emptyList(),
    /**
     * A user re-verify whose fetch has not ended (ConfidentialSession.reverifying): the trust page's re-verify shows the
     * small progress indicator and is disabled, the title lock breathes. Display only: the gate reads nothing of it.
     */
    val reverifying: Boolean = false,
    /**
     * The check that failed, one per snapshot (#131; ConfidentialSession.checkFailure): the paused header and the "sealed" step show its
     * one sentence through the verdict, the expert view shows the verifier's own line under it. null when the gate names nothing. Display only.
     */
    val failure: ai.teemoon.confidential.CheckFailure? = null,
    /**
     * What the status line beside re-verify shows instead of the stamp: "checking again…" while a re-verify runs, then the attempt
     * and its time while a check still fails. null: the ordinary [metaLine]. Display only: the gate reads nothing of it.
     */
    val reverifyStatus: ai.teemoon.confidential.ReverifyStatus? = null,
    /** The proof rung: near.ai's documented checks over this session, plus teemoon's own — VerificationRun.kt, as data. */
    val proof: List<VerificationSection> = emptyList(),
    /** The expert chain (TrustChain.expert); the everyday chain is derived from the verdict's claims. */
    val expertNodes: List<ChainNode> = emptyList(),
    /** The exportable attestation report (AttestationSummary.shareText). */
    val reportText: String = "",
    /** The self-verify python script embedding this session's attested values, or null when there is no record. */
    val selfVerifyScript: String? = null,
    /** The expert rung's evidence sections (TrustLadderView+Sections), as data. */
    val expert: ExpertSections = ExpertSections(),
    /** What the composer asks with: a confirm already given for this record and reason doesn't ask again (near-send-gate-rule). */
    val composerPolicy: TrustSendPolicy = verdict.sendPolicy,
    /** The open place is held for a wrong reply signature: its question stays up when a check ends clean. */
    val signatureHeld: Boolean = false,
    /** The paragraph above [alertMessage] ([AlertSpec.lead]). */
    val alertLead: String? = null,
    /** The trust page hero's shape ([AttestationSummary.headerIcon]); a held place takes the blocked shield, whatever the record says. */
    val heroIcon: String = summary.headerIcon,
    /** A check a send waits for is still running (ConfidentialSession.sendPending): the question then says "still checking", else what the check ended on. */
    val sendPending: Boolean = false,
    /** The record and reason these words are about (ConfidentialSession.confirmationKey): what a "send anyway" under them answers. */
    val askKey: String? = null,
    /** ConfidentialSession.checkedClean: the check ended green, so no trust question stands over it. */
    val checkedClean: Boolean = false,
    /** Sending is blocked, or the record is stale and unconfirmed: the everyday chain shows nothing green (TrustChain.everyday). */
    val chainHalted: Boolean = false,
    /** The ask this snapshot shows is the tier-downgrade ask: the only ask whose "send anyway" is the downgrade consent (1.1.1 cut review item 1). */
    val askIsTierDowngrade: Boolean = false,
    /**
     * Provider incidents on this chat, held ones already dropped (1.1.2: [ai.teemoon.confidential.incidentNotices]). The everyday
     * ones are the trust screen's orange card (3A) and the chat's one-time sheet (B); every one is a row in the expert rung's incidents card (ExpertIncidentsCard).
     */
    val incidents: List<ai.teemoon.confidential.IncidentNotice.Notice> = emptyList(),
    /** The one-time sheet to show over this chat ([IncidentSheetRule.sheet]): the everyday incident this device hasn't seen, or none. */
    val incidentSheet: ai.teemoon.confidential.IncidentNotice.Notice? = null,
    // No incidentLockOrange (the notice is informational and shouldn't turn anything orange; the
    // attestation lock and the title lock have the same colour): the incident tints neither the title lock nor the hero, nor hides the stamp.
) {
    /** The incident the everyday screen warns about: the strongest everyday one, or none. */
    val everydayIncident: ai.teemoon.confidential.IncidentNotice.Notice? get() = incidents.firstOrNull { it.everyday }
}

/** One evidence row: "intel tdx quote · done · detail". */
data class EvidenceItem(val label: String, val state: StepState, val detail: String,
    /** The errors behind the row, each its code in the value pill over its details. Their words may be a server's: drawn as they are, never as markdown. */
    val errors: List<NearFailureEntry> = emptyList(),
    /** Intel's notices on the machines that passed. */
    val notices: List<ai.teemoon.confidential.IntelNotice> = emptyList(),
    /** Under [detail]: the check's own line. */
    val line: String? = null,
    /** The section whose check this row waits for, or that failed first. */
    val jump: NearHome? = null)

/**
 * TrustLadderView+Sections, as data: known code (the enclave groups and the
 * audit-index stamp), genuine hardware, sealed transport, disclosed limits,
 * and what you still trust at each rung. The views only lay these out.
 */
data class ExpertSections(
    /**
     * The "pinned, published build" caption under "known code": a claim, so shown ONLY when image provenance is done and the
     * review doesn't warn (TrustVerdict.reviewWarns: LEAKS or COMPROMISABLE); null otherwise, and the heading shows alone
     * (audit LOW, iOS audit relayed by release 2026-12-09; no wording change).
     */
    val knownCodeIntro: String? = null,
    val enclaveGroups: List<EnclaveGroup> = emptyList(),
    /** Shown in place of groups while provenance resolves, or when none exists. */
    val knownCodeEmpty: String? = null,
    val auditStamp: AuditIndexStamp.Stamp? = null,
    val hardware: List<EvidenceItem> = emptyList(),
    val hardwareSubtitle: String = "",
    val transport: EvidenceItem? = null,
    val limits: List<Pair<String, String>> = emptyList(),
    val residualEveryday: String = "",
    /** TrustLadderView+Sections.trustRow(icon, text): the SF symbol name beside each residual-trust line. */
    val residualExpert: List<Pair<String, String>> = emptyList(),
    /** Every error, in the one section whose check raised it ([ai.teemoon.confidential.TrustPageErrors.sections]). */
    val errors: Map<NearHome, SectionError> = emptyMap(),
    /** The checks that failed or didn't finish, for the key's step, which depends on them. */
    val raised: Map<NearHome, StepState> = emptyMap(),
    /** The checks that run now, or that asking again may still end: only for one of these does another row wait. */
    val resolving: Set<NearHome> = emptySet(),
    /** How the hardware rows ended, for the copied report. */
    val rowEnds: Map<NearHome, ai.teemoon.confidential.RowEnd> = emptyMap(),
    /** What each enclave's card, and the copied report's lines about it, may still call proven. */
    val proofs: Map<NearHome, ai.teemoon.confidential.CardProof> = emptyMap(),
    /** The mark of each enclave's card, the model's and the gateway's. */
    val cards: Map<NearHome, ai.teemoon.confidential.CardMark> = emptyMap(),
    /** Trust scope for the model enclave's record (near-trust-scope's rows); null when the record has none. */
    val scope: ai.teemoon.confidential.NearTrustScope? = null,
) {
    companion object {
        /**
         * As iOS: the TLS card is teemoon's separate probe
         * of the model node's host. The chat goes through near.ai's gateway, pinned to the key the gateway's attestation binds only
         * when that binding holds (TeeContext.pinnedFingerprint): the probe row says "pinned" only then (in release).
         */
        const val GATEWAY_LIMIT_TITLE = "pinned only after attestation"
        const val GATEWAY_LIMIT_BODY = "chats pin to the gateway's attested key. attestation calls, model and enclave lists, key checks, and \"send anyway\" messages use standard WebPKI."
        const val PROBE_GATEWAY_PINNED = "it uses near.ai's gateway, pinned to its attested key."
        const val PROBE_GATEWAY_UNPINNED = "it uses near.ai's gateway, which isn't pinned."
        const val TRANSPORT_TITLE = "model node's tls key"
        const val TRANSPORT_SUBTITLE = "this is teemoon's own probe, not your chat. your chat goes to near.ai's gateway over standard TLS, and is encrypted end to end to the model's key."
        const val TRANSPORT_LABEL = "model node's certificate"
        /** How many times the expert sections were built: the send-glide tests read it (TrustSnapshotAnalysisTest). */
        @Volatile var made: Int = 0; private set

        /** "Intel and NVIDIA", or with an AMD report "Intel, AMD and NVIDIA"; [possessive] ("'s") goes on each maker. */
        internal fun chipMakers(amd: Boolean, possessive: String = ""): String =
            if (amd) "Intel$possessive, AMD$possessive and NVIDIA$possessive" else "Intel$possessive and NVIDIA$possessive"

        fun make(session: ConfidentialSession, summary: AttestationSummary, modelName: String, providerName: String, audit: AuditIndex = AuditIndex.shared, nowMs: Long = System.currentTimeMillis(),
                 errors: TrustPageErrors = TrustPageErrors.of(session), failure: ai.teemoon.confidential.CheckFailure? = session.checkFailure()): ExpertSections {
            made++
            /** A reason that may carry a verifier's or a server's words, safe to draw: [ProofText] reads backticks. */
            fun served(why: String) = ai.teemoon.confidential.NearFailureText.clean(why).replace('`', '\'')
            // until (a) binds the action log, nothing on the screen calls it signed (near-trust-scope)
            val groups = EnclaveGrouping(session.attestation, session.imageProvenance, session.modelLayerManifest, session.modelLayerVerification, audit,
                actionLogBound = session.nearScope?.deployLogBinding == ai.teemoon.confidential.DeployLogBinding.Bound,
                hardwarePending = session.dcapPending,
                modelLayerIsCut = session.modelLayerIsCut,
                // The recipe card's mismatch row reads the same value as the ask, the chip and the hero
                recipeRow = session.recipeRow).groups()
            // each row's own state and words, before its errors
            val rows = LinkedHashMap<NearHome, EvidenceItem>()
            if (session.attestation != null) {
                fun has(home: NearHome) = when (home) { NearHome.INTEL -> errors.intel; NearHome.AMD -> errors.amd; else -> errors.gpu }.any { it.home == home }
                (summary.dcapState ?: StepState.PENDING.takeIf { has(NearHome.INTEL) })?.let {
                    rows[NearHome.INTEL] = EvidenceItem("intel tdx quote", it, if (it == StepState.STUCK || it == StepState.UNCHECKED) served(summary.dcapDetail) else summary.dcapDetail, notices = errors.notices) }
                // the model's AMD guests: their own row, never Intel's (1.2.2; label approved 2026-12-17; iOS port pending (1.2.2))
                (summary.snpState ?: StepState.PENDING.takeIf { has(NearHome.AMD) })?.let { rows[NearHome.AMD] = EvidenceItem("amd hardware report", it, summary.snpDetail) }
                if (summary.showGPURow || has(NearHome.GPU)) rows[NearHome.GPU] = EvidenceItem((session.attestation?.gpuModelName ?: "nvidia gpu").lowercase(), summary.nrasState ?: StepState.PENDING, served(summary.gpuRowDetail))
            }
            val probe = when (val tls = session.tlsAttestation) {
                // asked and not answered: shown as checking (trust-pending-state Q2), words already shipped
                null -> if (session.tlsPending) EvidenceItem(TRANSPORT_LABEL, StepState.PENDING, "checking the model node's certificate…") else null
                TlsAttestation.NotPerformed -> null   // no direct host — not applicable
                TlsAttestation.Verified -> EvidenceItem(TRANSPORT_LABEL, StepState.DONE, "your chat doesn't use this link. " +
                    (if (session.attestation?.gatewayTLSBinding == ai.teemoon.confidential.GatewayTLSBinding.Bound) PROBE_GATEWAY_PINNED else PROBE_GATEWAY_UNPINNED) +
                    " teemoon's probe confirmed the model node's certificate key in `report_data`.")
                // it blocks either way; what couldn't be checked is orange and says so, as the card does (2026-12-25)
                is TlsAttestation.Failed -> TrustPageErrors.probeUnchecked(tls, session.attestation)?.let { EvidenceItem(TRANSPORT_LABEL, StepState.UNCHECKED, it) }
                    ?: EvidenceItem(TRANSPORT_LABEL, StepState.STUCK, "probe of the model node: ${served(tls.reason)}")
                // couldn't complete is the orange "couldn't check"; only a mismatch is red (trust-unchecked-glyph)
                // teemoon's own fault reads the approved line alone (trust-verifier-error: nothing added), as the NVIDIA row does
                is TlsAttestation.Inconclusive -> EvidenceItem(TRANSPORT_LABEL, StepState.UNCHECKED,
                    if (tls.reason == ai.teemoon.confidential.NrasVerification.TEEMOON_FAULT) tls.reason else "probe of the model node: ${served(tls.reason)} — could not complete")
            }
            probe?.let { rows[NearHome.TLS] = it }
            val fine = setOf(StepState.DONE, StepState.PENDING, StepState.LIVE); val hardwareHomes = setOf(NearHome.INTEL, NearHome.AMD, NearHome.GPU)
            // what the model enclave's group says of itself: its boot log, its action log and its recipe
            val scopeSays = groups.any { it.primary } && (session.nearScope?.let { it.severity == ai.teemoon.confidential.NearTrustScope.Severity.HARD || it.deployLogBinding == ai.teemoon.confidential.DeployLogBinding.Unchecked } == true ||
                session.modelComposeIntegrityFailed || session.recipeMismatchCarried)
            val evidence = summary.degradeIsHardFailure && !summary.couldntCheck
            val quiet = NearHome.entries.filter { rows[it]?.state?.let(fine::contains) != false }.toSet()
            val said = errors.sections(session.attestation, failure, evidence, quiet, scopeSays); val held = errors.home(failure, evidence, session.attestation, quiet)
            val raised = LinkedHashMap<NearHome, StepState>()
            val resolving = NearHome.entries.filter { home -> session.attestationState == AttestationState.VERIFYING || session.reverifying || said[home]?.mayResolve == true ||
                home == held && failure != null && !evidence && ai.teemoon.confidential.NearFailure.isOutage(failure) }.toSet()
            for ((home, row) in rows.toMap()) {
                val error = said[home]
                // Nothing was decided about this maker's report, because another check of it failed or broke off first: that one has the error
                val nodes = said.any { (at, other) -> at !in hardwareHomes && other.entries.any { it.at == ai.teemoon.confidential.NearReportPlace.Node } }
                val first = if (error != null || home !in hardwareHomes || row.state in fine || (home == NearHome.INTEL && row.state == StepState.STUCK && !nodes)) null
                    else said.entries.firstOrNull { (at, other) -> at !in hardwareHomes && other.entries.any { it.failure.maker == (if (home == NearHome.AMD) ai.teemoon.confidential.NearFailure.Maker.AMD else ai.teemoon.confidential.NearFailure.Maker.INTEL) } }
                rows[home] = when {
                    error != null -> row.copy(state = error.state, detail = served(error.sentence), errors = error.entries, line = error.line)
                    first != null -> row.copy(state = StepState.UNCHECKED, detail = NearFailureCopy.depends(first.key, first.key in resolving, first.value.state == StepState.STUCK), jump = first.key)
                    // no error behind it: the header's sentence, over the row's own words; teemoon's own fault reads its approved line alone
                    row.state !in fine && home == held && failure != null && row.detail != ai.teemoon.confidential.NrasVerification.TEEMOON_FAULT -> row.copy(detail = served(failure.plain), line = row.detail.takeIf { it != served(failure.plain) && it != served(failure.line) })
                    else -> row
                }
                if (first == null) rows.getValue(home).state.takeIf { it !in fine }?.let { raised[home] = it }
            }
            said.forEach { (home, error) -> raised.putIfAbsent(home, error.state) }
            if (scopeSays && failure != null) raised.putIfAbsent(NearHome.MODEL_ENCLAVE, if (evidence) StepState.STUCK else StepState.UNCHECKED)
            val hardware = rows.filterKeys { it in hardwareHomes }.values.toList(); val transport = rows[NearHome.TLS]
            val scopeState = session.nearScope?.let { s -> when {
                s.severity(countUnconfirmedRunning = true, countCouldntCheck = false) == ai.teemoon.confidential.NearTrustScope.Severity.HARD -> StepState.STUCK
                s.severity == ai.teemoon.confidential.NearTrustScope.Severity.HARD || s.deployLogBinding == ai.teemoon.confidential.DeployLogBinding.Unchecked -> StepState.UNCHECKED
                else -> null
            } }
            val dcap = session.dcapVerification
            fun slots(primary: Boolean) = if (primary) listOfNotNull(dcap?.model, dcap?.gpu) else listOfNotNull(dcap?.gateway)
            val proofs = mapOf(NearHome.MODEL_ENCLAVE to true, NearHome.GATEWAY_ENCLAVE to false).mapValues { (home, primary) ->
                ai.teemoon.confidential.CardProof.of(groups.firstOrNull { it.primary == primary }?.quoteVerified, slots(primary),
                    // a report near.ai didn't give proves nothing either
                    errors.about(home, session.attestation) + if (primary) emptyList() else said[home]?.entries.orEmpty(), said[home]) }
            val cards = groups.associate { g ->
                val home = if (g.primary) NearHome.MODEL_ENCLAVE else NearHome.GATEWAY_ENCLAVE
                home to ai.teemoon.confidential.CardMark.of(g.quoteVerified, g.quotePending, slots(g.primary),
                    errors.about(home, session.attestation), said[home], if (g.primary) scopeState else null)
            }
            // AMD is named only when the model's evidence includes an AMD hardware report; an Intel-only model reads as it did
            // before 1.2.2 (parity round; iOS port pending (1.2.2)).
            val amd = summary.hasAmdReport
            val limits = arrayListOf(
                GATEWAY_LIMIT_TITLE to GATEWAY_LIMIT_BODY,
                "no OHTTP relay" to "$providerName's gateway can link requests to your IP address, because there is no OHTTP relay.",
                "metadata visible" to "$providerName sees when and how much you chat, not what you say.")
            session.modelLayerManifest?.takeIf { MeasuredConfig.lacksEgressConfinement(it) }?.let {
                limits += "no network egress limit" to "containers can connect out. the attested compose sets no internal-only network and no egress allowlist. only the code's own behavior keeps your words inside."
            }
            return ExpertSections(
                // beside a start script teemoon doesn't check, only the build is claimed (1.2.2, DRAFT 2026-12-23)
                knownCodeIntro = (if (session.attestation?.modelStartScript == true) "the listed images are $modelName's pinned, published build."
                    else ai.teemoon.confidential.RunningCodeDraftCopy.caption(modelName))
                    .takeIf { summary.provenanceState == StepState.DONE && !ai.teemoon.confidential.TrustVerdict.reviewWarns(summary.auditState) &&
                        // an enclave whose report was refused or couldn't be checked isn't called the published build
                        NearHome.MODEL_ENCLAVE !in said && cards[NearHome.MODEL_ENCLAVE]?.isDoubted != true },
                enclaveGroups = groups,
                knownCodeEmpty = if (groups.isNotEmpty()) null else if (session.attestationState == AttestationState.VERIFYING) "resolving image provenance…" else "no verified image set available.",
                scope = session.nearScope,
                auditStamp = AuditIndexStamp.make(hasIndex = audit.index != null, updated = audit.index?.updated, loadedAtMs = audit.loadedAtMs, nowMs = nowMs),
                hardware = hardware,
                errors = said, raised = raised, resolving = resolving, cards = cards, proofs = proofs, rowEnds = rows.filterKeys { it in hardwareHomes }.mapValues { (_, row) -> ai.teemoon.confidential.RowEnd(row.state, row.jump != null) },
                // "real, tamper-resistant chips" is said of chips that passed
                hardwareSubtitle = if (hardware.any { it.state !in fine }) "" else "real, tamper-resistant chips — vouched for by ${chipMakers(amd)} themselves, not by $providerName.",
                transport = transport, limits = limits,
                residualEveryday = "you still trust that the public code is honest. you also trust ${chipMakers(amd)} chips to protect your data.",
                residualExpert = listOf(
                    "eye" to RESIDUAL_PLAINTEXT,
                    "chevron.left.forwardslash.chevron.right" to residualCode(providerName),
                    "cpu" to residualRoots(amd)))
        }
    }
}

/** The model's evidence includes an AMD hardware report (listed or read): the only case the trust copy names AMD (parity round). */
internal val AttestationSummary.hasAmdReport: Boolean get() = snpState != null

// "what you still trust": the trust the proofs cannot remove, one text wherever it is shown. Approved wording.
private const val RESIDUAL_PLAINTEXT = "the model reads your plaintext in the enclave. you trust hardware to block outside access."
private fun residualCode(provider: String) = "you trust $provider's open-source code to be safe. anyone can audit it."
private fun residualRoots(amd: Boolean) = "you trust ${ExpertSections.chipMakers(amd, "'s")} hardware roots and attestation services."

/** For the re-check's page. An Intel-only model; [residualTrust] names AMD's root too. */
val RESIDUAL_TRUST: List<String> = residualTrust(amd = false)

/** [RESIDUAL_TRUST] for [summary]'s model: AMD is named only when the model's evidence includes an AMD report. */
fun residualTrust(summary: AttestationSummary): List<String> = residualTrust(summary.hasAmdReport)

private fun residualTrust(amd: Boolean): List<String> = listOf(RESIDUAL_PLAINTEXT, residualCode("near.ai"), residualRoots(amd))

/**
 * The plain-language primer, reached from a banner above the verification run.
 *
 * DATA, not composed language (CONTRIBUTING.md: trust copy is data). It makes no claim about THIS session — the run below it does that,
 * and every sentence there traces to a check. This says how the mechanism works in general, which is why it is a
 * constant and why its [url] is the vendor's own documentation rather than anything this app derives.
 *
 * Three short beats with bolded key phrases, not one paragraph. From the iOS design review: the sheet is aimed at
 * the most anxious, least expert reader, and the first version handed exactly that reader a dense wall of text at
 * exactly their moment of anxiety. Keep the beats separate and keep them short.
 */
data class GlossaryEntry(val id: String, val title: String, val definition: String, val url: String) {
    /** The paragraphs, as the sheet renders them — one beat per block, `**…**` spans bold. */
    val beats: List<String> get() = definition.split("\n\n").map { it.trim() }.filter { it.isNotEmpty() }

    companion object {
        val primer = GlossaryEntry(
            id = "primer",
            title = "how teemoon proves your privacy",
            definition =
                "the model reads your messages inside a secure enclave, **a sealed part of the chip**. the machine’s " +
                "operator can’t read enclave memory from outside. teemoon’s AI-assisted fable miniaudits check what the code " +
                "inside does with your messages." +
                "\n\n" +
                "before each chat, teemoon checks **proofs signed by the chip makers**. they show the hardware is genuine and that " +
                "the model’s key belongs to it. teemoon also checks that the images named at launch match near.ai’s published " +
                "source. then it locks your messages to the model’s key." +
                "\n\n" +
                "teemoon runs near.ai’s documented checks automatically on live data, and **shows the signed values** so you can " +
                "check them yourself.",
            url = "https://docs.near.ai/cloud/verification/",
        )
    }
}

/**
 * The expert card on a not-attestable screen: WHY there is nothing to attest, in the vocabulary someone would use
 * to check it. TrustLadderView+None, verbatim.
 *
 * Three absences, each naming the thing that is missing rather than the consequence — the everyday rows above
 * already say what it means for the reader. Data, not composed: this is the same fact the send gate reaches its
 * verdict from, spelled out.
 */
object NoneReasons {
    /** [onTheWay]: the page's own row about the way there. Where that says it isn't encrypted, its words, never TLS (iOS PlainPageCopy.transportOnly). */
    fun rows(onTheWay: NoneRow): List<Pair<String, String>> = listOf(
        "network" to "no confidential endpoint — this model has no entry in near.ai's `/endpoints` directory, so there's no sealed host to reach.",
        "cpu" to "no enclave quote — without a direct host there's no Intel TDX / NVIDIA GPU quote to verify.",
        "transport" to if (onTheWay.positive) "transport only — the connection is TLS to the gateway/proxy, not end-to-end encrypted to a model key." else onTheWay.detail,
    )
}

/**
 * Screen-reader names for controls whose visible label is too short to identify them.
 *
 * iOS sets these with `.accessibilityLabel`, which REPLACES the visible text for VoiceOver. Compose's default is the
 * visible text, which is right almost everywhere and wrong exactly here: a screen with three buttons all reading
 * "copy" announces "copy, copy, copy", and "cancel" beside a progress number announces as a dialog's cancel. The
 * visible text stays short because the layout needs it to; the announced name says which one it is.
 *
 * Data rather than literals at the call sites so the copy audit can trace them to iOS, and so the same phrase is
 * not re-typed differently on the second screen that needs it.
 */
object A11yLabels {
    const val RE_RUN_VERIFICATION = "re-run verification"
    /** The same control while its fetch runs: it is disabled, and says why. Draft. */
    const val RE_RUN_VERIFICATION_RUNNING = "re-running verification"
    const val CANCEL_DOWNLOAD = "cancel download"
    const val CLOSE_SETTINGS = "close settings"
    /** The dimmed area behind a sheet — VoiceOver's name for UIKit's dimming view. Unlabelled, TalkBack read a full-screen "button" on every sheet (I7, 2026-10-04). */
    const val DISMISS_SHEET = "dismiss"
    const val COPY_KEY = "copy key"
    const val SHOW_KEY = "show key"
    const val HIDE_KEY = "hide key"
    const val COPY_DEBUG_INFO = "copy debug info"
    const val COPY_MODEL_ID = "copy model id"
}

/** [incidentSeen]: whether this device has seen an incident's one-time sheet ([IncidentSheetSeen.isSeen]); unseen by default. */
fun trustSnapshot(session: ConfidentialSession, provider: Provider?, timedOut: Boolean = false, audit: AuditIndex? = null,
                  incidentSeen: (ai.teemoon.confidential.IncidentNotice.Notice) -> Boolean = { false },
                  firstSeen: (ai.teemoon.confidential.AuditIndex.Incident) -> Long? = ai.teemoon.confidential.IncidentFirstSeen.device,
                  /** The chat on screen: the "signed" step is about its own replies. */
                  openChat: String? = null): TrustSnapshot {
    val state = session.attestationState
    val nodeAudit = modelNodeAudit(session, audit)
    // the incidents on this chat, a plain (NONE) near.ai chat's too: the scope is the provider's, not the seal's (incidentNotices)
    val incidents = if (audit == null) emptyList() else session.incidentNotices(audit, firstSeen)
    val summary = AttestationSummary.of(session, provider, timedOut, auditState = nodeAudit.state, leaksExposure = nodeAudit.leaksExposure, openChat = openChat)
    val modelName = modelDisplayName(session, provider)
    val providerName = provider?.name ?: "this provider"
    val isOnDevice = provider?.isLocal == true
    val isSelfHosted = provider?.isSelfHosted == true
    // As iOS (TrustVerdict input, TrustHero, ChatView: `|| standingBlock`): a known mismatch stands for this
    // provider and model. The send is blocked whatever the record says — there may be none, or the model may no longer be attested,
    // where the state alone reads as a plain model's — so the hero, the chip and the question are the block's.
    val standing = session.knownMismatchStands
    val isPaused = session.requiresE2EEConfirmation || standing
    val blocked = session.degradeIsHardFailure || standing
    val auditState = nodeAudit.state
    // Read once, so the header, the step and the status line speak of the same failure
    val errors = TrustPageErrors.of(session)
    val failure = session.checkFailure()?.let { it.copy(said = errors.said(it)) }
    // the question's own "hard": a key near.ai rejected keeps the fix-key question beside a standing block (nothing is sent there
    // either, and retry can't help; iOS ChatViewModel.e2eeAsk)
    val hard = session.degradeIsHardFailure || (standing && !session.keyRejectedAsks)
    // A soft state in which the send would still go out sealed asks "still checking near.ai's hardware", never
    // "couldn't lock this message · send without encryption" — with a peer present that sent sealed anyway
    // (near-send-gate-rule; the predicate is the send's own: ConfidentialSession.softButSealed).
    // The question is SendChoices.kt's E2EEAsk (1.1.2: image provenance never asks).
    // Item 1 (iOS): the tier-downgrade question comes first, before any other.
    // Rule 7 (1.2.0, iOS): then the no-gateway-evidence question, when it is the only reason the send asks.
    // a place held for a wrong reply signature: its own question comes before any other; the lock and the hero are red while it is held
    val held = session.signatureHold.takeIf { !session.degradeIsHardFailure }
    val ask = session.signatureCard?.let(E2EEAsk::signature) ?: session.tierDowngradeAsk?.let(E2EEAsk::tierDowngrade) ?: session.gatewayUncheckedAsk?.let(E2EEAsk::gatewayUnchecked) ?: E2EEAsk.make(hardFailure = hard, pendingAsk = null,
        softButSealed = session.softButSealed, cause = session.e2eeDegradedReason, tierGaveUp = session.tierGaveUp,
        enclaveListFailed = session.enclaveListFailedAsks, keyRejected = session.keyRejectedAsks, readNodeUnreached = session.readNodeUnreachedAsks,
        // A block whose only evidence is an unbound log's running mismatch says "can't confirm", never "verification failed";
        // The same value words the chip, the hero and the refusal after prepare
        // kit sendgate 0.9.13: CANNOT_RECHECK for a model demoted while a known mismatch stands, sent to sealed before or
        // not. The tier-downgrade ask is not offered (tierDowngradeAsk is null then); the question is don't send only
        framing = session.blockFraming, checksEnded = !session.sendPending, noRecordYet = session.noRecordYet)
    val verdict = TrustVerdict.make(TrustVerdict.Input(
        attestationState = state, requiresConfirmation = isPaused, degradeIsHardFailure = blocked,
        mismatchedResponseCount = session.effectiveMismatchCount, modelName = modelName, encryption = session.attestation?.encryption, quant = session.modelArtifact?.quant,
        providerDisplayName = providerName, isLocal = isOnDevice, isSelfHosted = isSelfHosted,
        e2eeKeyBound = summary.e2eeKeyBound, keyProven = summary.keyProven, keyUnfinished = summary.keyUnfinished, provenanceUnchecked = session.provenanceUnchecked, hardwareChecksPending = summary.hardwareChecksPending, listedEnclaves = summary.listedEnclaves, keyUnchecked = summary.keyUncheckedLine != null, provenanceState = summary.provenanceState, provenanceDetail = summary.provenanceDetail,
        responseSigState = summary.signedStep, hasSigningAddress = session.attestation?.signingAddress != null,
        quantDrift = session.modelArtifact?.quantDrift == true, auditState = auditState,
        deviceBoundary = DeviceNoun.BOUNDARY, deviceSubject = DeviceNoun.SUBJECT,
        e2eeDegradedReason = session.e2eeDegradedReason,
        leaksExposure = nodeAudit.leaksExposure, sealedE2EEVersion = session.lastSealedE2EEVersion, failure = failure,
        // The block's one wording, for the hero's last sentence and the chip
        blockFraming = session.blockFraming,
        // the header's last sentence follows the question drawn below it: no "without your confirmation" over a sheet that offers no send
        sendOffered = ask.offersSend, startScript = summary.hasStartScript, signatureHold = session.signatureHold?.phase,
        heldReplies = session.signatureHold?.replies ?: 0))
    // The chip reads chipState, the gate attestationState: once "send anyway" answered a pending ask a send may
    // leave while checks run, so the chip must not read verifying then (TLA+ ChipNeverVerifyingAtSend).
    val chipState = session.chipState
    val chipMode = if (chipState == state) verdict.chipMode else TrustVerdict.chipMode(TrustVerdict.Input(
        attestationState = chipState, requiresConfirmation = isPaused, degradeIsHardFailure = blocked,
        mismatchedResponseCount = session.effectiveMismatchCount, modelName = modelName, encryption = session.attestation?.encryption, quant = session.modelArtifact?.quant,
        providerDisplayName = providerName, isLocal = isOnDevice, isSelfHosted = isSelfHosted, signatureHold = session.signatureHold?.phase))
    val chip = TrustChipModel.from(chipMode, chipState, softButSealed = !blocked && session.softButSealed, framing = session.blockFraming, held = held != null)
    // A LEAKS review or unchecked code demotes green to orange, never red (the seal still passes); `incomplete` doesn't.
    // Computed once (iOS TrustHero.severity, b7eb3816): the trust page's hero AND the title lock (TitleLockTint) read this value.
    // A near.ai incident is not an input: it is informational (it was orange while open or unseen since
    // before). Its own surfaces — the one-time sheet, the trust card, the expert row, the capsule, the divider — carry it.
    val heroTone = if (held != null) TrustTone.FAILED else heroTone(summary.headerSeverity, auditState, provenanceUnchecked = summary.provenanceState == ai.teemoon.confidential.StepState.UNCHECKED)
    // Under "sending paused" a "checked just now" stamp (1.2.0; it said "verified" in every state) contradicts the verdict — the record was fetched, but verification did not pass.
    val metaLine = TrustChain.metaLine(state, isPaused, summary.timestampText(), session.attestation)
    // nothing green while sending is held, blocked or paused alike (2026-12-25)
    val chainHalted = verdict.sendPolicy != TrustSendPolicy.ALLOW || session.recordStaleUnconfirmed
    val expert = if (state == AttestationState.NONE) ExpertSections() else ExpertSections.make(session, summary, modelName, providerName, audit ?: AuditIndex.shared, errors = errors, failure = failure)
    val expertNodes = TrustChain.expert(session.attestation, state, summary, session.modelArtifact, modelName, sealedVersion = session.lastSealedE2EEVersion, halted = chainHalted, sections = expert, heldCause = verdict.heldCause, isHeld = verdict.sendPolicy != TrustSendPolicy.ALLOW,
        offersSend = verdict.sendPolicy == TrustSendPolicy.CONFIRM && ask.offersSend)
    val none = if (state != AttestationState.NONE) null else noneScreen(session, provider, modelName, providerName, isOnDevice, isSelfHosted)
    val alertTitle = ask.title
    val sendChoices = ask.choices
    val alertMessage = ask.message
    val alertLead = ask.lead
    val bypassLabel = sendChoices.firstOrNull { it is E2EESendChoice.SendAnyway }?.label
    // the re-verify card's last passing record (iOS ConfidentialSession.trustVerdict → rememberIfPassing, 684ef588): written once per
    // record when every check passed; it reads this verdict and changes nothing in it or in the gate
    session.rememberIfPassing(ai.teemoon.confidential.LastPassingRule.isOk(verdict, chainHalted || held != null, summary.everyCheckPassed), provider)
    return TrustSnapshot(state, summary, verdict, chip, isPaused, modelName, providerName, heroTone, metaLine, none, alertTitle, alertMessage, bypassLabel, session.e2eeDegradedReason, sendChoices,
        reverifying = session.reverifying,
        failure = failure,
        reverifyStatus = ai.teemoon.confidential.ReverifyStatus.of(session.reverifying, verifying = state == AttestationState.VERIFYING, attempt = session.lastReverify, now = failure),
        proof = if (state == AttestationState.NONE) emptyList() else summary.verificationRun, expertNodes = expertNodes,
        // the shared report counts every reply that failed for this provider and model, those a re-verified record took off the lock included
        reportText = summary.shareText(session.e2eeMessageCount, session.verifiedResponseCount, session.sessionMismatchTotal, session.gatewayTrustResponseCount, rows = expert.rowEnds, proofs = expert.proofs),
        selfVerifyScript = summary.selfVerifyScript,
        expert = expert,
        composerPolicy = session.composerPolicy, signatureHeld = session.signatureHold != null, alertLead = alertLead,
        heroIcon = if (held != null) BLOCKED_SHIELD else summary.headerIcon,
        sendPending = session.sendPending,
        askKey = session.confirmationKey(pending = session.sendPending),
        checkedClean = session.checkedClean,
        chainHalted = chainHalted,
        askIsTierDowngrade = session.tierDowngradeAsk != null,
        incidents = incidents,
        incidentSheet = IncidentSheetRule.sheet(incidents, incidentSeen))
}

/**
 * The hero shield's tint (iOS TrustVerdict.heroSeverity (iOS v1.3.2)). A review that warns (LEAKS or COMPROMISABLE, TrustVerdict.reviewWarns),
 * or unchecked code (the provenance step UNCHECKED) demotes green to orange, never red: the seal still passes and the title keeps the key sentence (3A).
 * A near.ai incident does not (the notice is informational). The title lock is this colour when verified (TitleLockTint), so it is never greener than the hero.
 */
fun heroTone(severity: AttestationSummary.HeaderSeverity, auditState: EverydayAuditState?, provenanceUnchecked: Boolean = false): TrustTone {
    if (severity == AttestationSummary.HeaderSeverity.OK && (TrustVerdict.reviewWarns(auditState) || provenanceUnchecked)) return TrustTone.ADVISORY
    return when (severity) {
        AttestationSummary.HeaderSeverity.OK -> TrustTone.OK
        AttestationSummary.HeaderSeverity.ADVISORY -> TrustTone.ADVISORY
        AttestationSummary.HeaderSeverity.FAILED -> TrustTone.FAILED
        AttestationSummary.HeaderSeverity.NEUTRAL -> TrustTone.NEUTRAL
    }
}

/**
 * Short display name for the model. Prefers the *pinned* artifact's clean name
 * (from the hash-verified model-layer YAML) over the provider's served alias,
 * which can misstate the model — and only while that record passes the read
 * gate. A downloaded model prints the catalog's own name, never its repo id.
 */
fun modelDisplayName(session: ConfidentialSession, provider: Provider?): String {
    if (session.attestation != null) session.modelArtifact?.baseModelName?.takeIf { it.isNotEmpty() }?.let { return it }
    provider?.localModelID?.let { id -> LocalModelCatalog.model(id)?.let { return it.displayName } }
    val raw = provider?.model ?: "the model"
    return raw.split('/').lastOrNull { it.isNotEmpty() } ?: raw
}

/** The model enclave's everyday audit state, and the exposure summary of the first leaking page (iOS ModelNodeAudit, 8bfe33cb). */
data class ModelNodeAudit(val state: EverydayAuditState?, val leaksExposure: String?)

/**
 * The everyday audit rollup over the rows whose code can read the unlocked message: plaintext touchers, the in-enclave
 * engine, the guest OS. Never read by the send gate.
 */
fun modelNodeAudit(session: ConfidentialSession, audit: AuditIndex?): ModelNodeAudit {
    val none = ModelNodeAudit(null, null)
    if (session.attestation == null || audit == null) return none
    val group = EnclaveGrouping(session.attestation, session.imageProvenance, session.modelLayerManifest, session.modelLayerVerification, audit, modelLayerIsCut = session.modelLayerIsCut)
        .groups().firstOrNull { it.primary } ?: return none
    // the pages that judge THIS chat: its path's revisions and images, a sibling's recipe leak dropped (iOS)
    // runningSources: what the log names as up even when it isn't bound (iOS TrustHero.modelNodeAudit (iOS v1.3.2), `trustScope.running`, which an
    // unbound log still fills), so an untraceable path counts every running revision's page (audit of record M1)
    val scope = session.nearScope
    return modelNodeAuditOver(group, hasAttestation = true, trace = session.chatPathTrace,
        runningSources = scope?.runningSources.orEmpty(), composeManager = scope?.composeManager,
        unattributed = scope?.unattributedServices.orEmpty().isNotEmpty(),
        listed = session.attestation?.modelCandidates, listFailed = session.attestation?.modelCandidatesListFailed == true, listedScopes = session.listedNearScopes,
        host = session.attestation?.gpuNodeHost, walking = session.chatPathWalking, audit = audit)
}

/**
 * iOS ModelNodeAudit.state: the rollup over the model enclave [group], and the listed enclaves too (A5). Pure, so the rows can be tested on fixtures.
 * [trace]: the read enclave's chat-path trace. [host]: the record's GPU-node host, which every listed scope's walk starts from too; [walking]: the
 * session's fetches that could still trace a listed scope's path are in flight (android-only, NearTrustScope.pathTrace).
 */
internal fun modelNodeAuditOver(
    group: EnclaveGroup?, hasAttestation: Boolean, trace: ai.teemoon.confidential.PathTrace, runningSources: List<ai.teemoon.confidential.DeployLog.Source>,
    composeManager: ai.teemoon.confidential.ComposeManagerSeat?, listed: ai.teemoon.confidential.ModelCandidates.Listed? = null, listFailed: Boolean = false,
    listedScopes: List<ai.teemoon.confidential.NearTrustScope>? = null, host: String?, walking: Boolean, audit: AuditIndex,
    /**
     * The read enclave's log attributes no revision to some service its newest running file names (NearTrustScope.unattributedServices; the
     * audit round of 2026-12-22, iOS port pending (1.2.2)): the rows above come from that file's text, so they are not all covered.
     */
    unattributed: Boolean = false,
): ModelNodeAudit {
    val none = ModelNodeAudit(null, null)
    if (!hasAttestation || group == null) return none
    val relevant = group.images.filter { it.plaintextRole != null || it.kind == ImageEntry.Kind.LOCAL || it.kind == ImageEntry.Kind.GUEST_OS }
    if (relevant.isEmpty()) return none
    val all = mutableListOf(nodeAuditRollup(relevant.mapNotNull { it.auditURL } + listOfNotNull(group.configAuditURL, group.recipe?.auditURL),
        covered = relevant.all(::coversForEveryday) && !unattributed && group.seesAll, trace = trace, runningSources = runningSources, wholeHost = false, composeManager = composeManager, audit = audit))
    // A list that failed names no holder; a scope not in yet is not a review.
    if (listFailed) all += ModelNodeAudit(EverydayAuditState.INCOMPLETE, null)
    val enclaves = listed?.enclaves.orEmpty()
    if (enclaves.isNotEmpty()) {
        val scopes = listedScopes?.takeIf { it.size == enclaves.size }
        for ((i, enclave) in enclaves.withIndex()) all += listedAuditState(enclave, scopes?.get(i), host, walking, audit)
    }
    return worstAudit(all)
}

/** The read enclave's computation, on one enclave's pages (iOS ModelNodeAudit.rollup, extracted in A5 so each listed enclave runs the same code). */
internal fun nodeAuditRollup(
    base: List<String>, covered: Boolean, trace: ai.teemoon.confidential.PathTrace, runningSources: List<ai.teemoon.confidential.DeployLog.Source>,
    wholeHost: Boolean, composeManager: ai.teemoon.confidential.ComposeManagerSeat?, audit: AuditIndex,
): ModelNodeAudit {
    val chatPath = trace.path
    // Untraceable is judged as ambiguous (kit sendgate 0.9.7 lockScopeRule): every running revision's page counts, so a page anywhere on the
    // node colours. Pending adds none: this attempt's walk will say which pages are this chat's.
    val walked = if (trace == ai.teemoon.confidential.PathTrace.Untraceable) ai.teemoon.confidential.ChatPath.Result.Ambiguous("untraceable") else chatPath
    val urls = ai.teemoon.confidential.ModelNodeAuditPath.onPath(base, walked, runningSources, audit, wholeHost)
    // A week-old index is no index for the everyday claim; the expert stamp still shows its age (trust-audit-claim).
    if (!audit.isFreshForEveryday) return ModelNodeAudit(EverydayAuditState.INCOMPLETE, null)
    // a page with no class, or one this build doesn't know, stays in as a gap (null) — it used to be dropped
    // A path not traced yet (Pending: near.ai's checks still running) is no ambiguous path: a page whose reach depends on the path is a gap
    // (grey), not a finding, so a sibling service's recipe leak can't turn the lock orange before any trace ran. A page that doesn't
    // depend on the path still counts (iOS).
    // Only Pending makes that gap. A path this record can never be traced from (Untraceable: unbound log, no actions, no host, a listed enclave
    // with no report, a fetch that failed) counts the finding like an ambiguous one, never green: before, every null read as pending, and a
    // gap never demotes the hero or the lock, so a LEAKS page showed green with the not-reviewed text (1.2.1 audit FIX 2, iOS; 1.2.0 showed orange).
    val classes = urls.map { url ->
        val c = audit.verdictClass(url)
        if (trace == ai.teemoon.confidential.PathTrace.Pending && (c == ai.teemoon.confidential.AuditVerdictClass.LEAKS || c == ai.teemoon.confidential.AuditVerdictClass.COMPROMISABLE) &&
            ai.teemoon.confidential.ModelNodeAuditPath.pathScoped(audit.exposure(url))) null else c
    }
    val managerUnreviewed = ai.teemoon.confidential.TrustScopeText.runningManagerUnreviewed(composeManager) { audit.imageAuditURL("nearaidev/compose-manager", "sha256:$it") }
    val state = ai.teemoon.confidential.withRunningManager(everydayAuditState(classes, allTouchersCovered = covered), managerUnreviewed)!!
    // off a resolved path a path-scoped page's sentence is never quoted (kit exposurescope quoteRule, iOS)
    val exposure = if (state == EverydayAuditState.LEAKS) ai.teemoon.confidential.ModelNodeAuditPath.leaksQuote(urls, chatPath, audit) else null
    return ModelNodeAudit(state, exposure)
}

/**
 * One listed enclave, scoped by everything its host runs: its measured compose (only over a clean entry), its guest OS and every running revision must
 * have a review. An off-path page still drops out (onPath). A null scope is pending ((a)(b) not back yet): not a review.
 */
internal fun listedAuditState(enclave: ai.teemoon.confidential.ModelCandidates.Enclave, scope: ai.teemoon.confidential.NearTrustScope?, host: String?, walking: Boolean, audit: AuditIndex): ModelNodeAudit {
    if (scope == null) return ModelNodeAudit(EverydayAuditState.INCOMPLETE, null)
    val measured = if (enclave.result == ai.teemoon.confidential.ModelCandidates.Result.Clean) audit.measuredAuditURL(enclave.composeHash) else null
    val os = enclave.osImageHash?.let(audit::osAuditURL)
    val sources = scope.runningSources
    // a running row the log gave no commit or file for names no page that could review it: not covered
    // a service the newest running file names and no retained log entry attributes has no revision a page could review: not covered
    val covered = measured != null && os != null && !scope.listedEvidenceAbsent && scope.unattributedServices.isEmpty() &&
        scope.rollupRunning.all { r -> ai.teemoon.confidential.ChatPath.sourceOf(r)?.let { audit.manifestAuditURL(it.file, it.fileSha256) } != null }
    return nodeAuditRollup(listOfNotNull(measured, os), covered, scope.pathTrace(host, walking), sources, wholeHost = true, composeManager = scope.composeManager, audit = audit)
}

/** leaks > incomplete > reviewedWithCaveat > reviewed; the first leaking enclave's sentence. */
private fun worstAudit(all: List<ModelNodeAudit>): ModelNodeAudit {
    val order = listOf(EverydayAuditState.LEAKS, EverydayAuditState.INCOMPLETE, EverydayAuditState.REVIEWED_WITH_CAVEAT, EverydayAuditState.REVIEWED)
    val state = order.firstOrNull { s -> all.any { it.state == s } } ?: EverydayAuditState.INCOMPLETE
    return ModelNodeAudit(state, if (state == EverydayAuditState.LEAKS) all.firstNotNullOfOrNull { if (it.state == EverydayAuditState.LEAKS) it.leaksExposure else null } else null)
}

/**
 * Whether an image's review counts as coverage for the everyday claim. A tag-pinned image's tag page reviews whatever the
 * tag named then, not the bytes running: never coverage (trust-audit-tag-pages).
 */
internal fun coversForEveryday(entry: ImageEntry): Boolean = entry.auditURL != null && entry.kind != ImageEntry.Kind.TAG_PINNED

private fun noneScreen(session: ConfidentialSession, provider: Provider?, modelName: String, providerName: String, isOnDevice: Boolean, isSelfHosted: Boolean): NoneScreen {
    // On device FIRST, and it cannot be folded into the self-hosted branch: a local provider's endpoint has no host, so isSelfHosted is false for it.
    if (isOnDevice) return NoneScreen(heroSymbol = "lock.iphone", heroTitle = "nothing leaves this phone unless you turn on web search", heroLead =
        
        "$modelName runs on this device. your messages are answered here, so there is no server to trust and no network to protect them on. web search, if you turn it on, sends its queries to Brave.",
        rows = listOf(
            NoneRow(true, "the model runs on this phone", "teemoon runs the model directly on your phone. nothing leaves this device unless web search is on. with web search on, only search queries go to Brave."),
            NoneRow(true, "no company to trust", "no company answers this chat, so no company has your messages to hand over."),
            NoneRow(true, "works offline", "this chat works in airplane mode, because the model runs on your phone.")))
    if (isSelfHosted) {
        val tls = provider?.openAIBaseUrl?.lowercase()?.startsWith("https://") == true
        return NoneScreen(heroSymbol = "lock.laptopcomputer", heroTitle = "on your own machine", heroLead =
            "this model runs on hardware you control. teemoon talks to it directly — no company sits in the middle.",
            rows = listOf(
                NoneRow(true, "messages stay on your network", "teemoon sends messages straight to your server over your local network or tailnet. no third party gets them. " +
                    // DRAFT (2026-12-26): a web search leaves the network
                    "with web search on, search queries go to Brave."),
                NoneRow(true, "no operator to trust", "there is no provider here who could read your chats. the only party with access is you, on the machine serving the model."),
                if (tls) NoneRow(true, "encrypted in transit", "the connection to your server uses https, so the hop across your network is protected too.")
                // approved 2026-12-26: a tailnet address is one Tailscale encrypts
                else NoneRow(false, if (Provider.isTailnetHost(Provider.parsedHost(provider?.endpoint ?: "")?.lowercase() ?: "")) "plain HTTP" else "not encrypted on the network",
                    "this connection uses plain HTTP. unless a VPN such as Tailscale protects it, others on the network could read your messages."),
                NoneRow(false, "no hardware proof", "teemoon can't prove what software runs on your computer, unlike a secure enclave. you control the machine, though there's no proof to show others.")))
    }
    // near.ai's /v1/messages is plain TLS whatever model it names (TierDowngrade's route cause)
    val messagesAPI = provider?.isNearAI == true && provider.wireFormat == Provider.WireFormat.ANTHROPIC_MESSAGES
    // near.ai's own list, saved or live, has named this model's tier
    val listHasSaid = provider != null && ai.teemoon.providers.NearAIModelCatalog.knownTiers(listOf(provider.model)).isNotEmpty()
    val lead = when {
        // near.ai does offer hardware proof, so never the last line for it. Approved 2026-12-26
        messagesAPI -> "this setup uses near.ai's Messages API, which isn't end-to-end encrypted."
        // DRAFT (2026-12-26): by the model's id alone the app claims no encryption, and says nothing of what near.ai does
        provider?.isNearAI == true && !listHasSaid -> "near.ai's list doesn't say yet whether $modelName runs in a secure enclave, so teemoon can't lock this chat."
        provider?.isNearAI == true -> "near.ai doesn't run $modelName in a secure enclave, so teemoon can't lock this chat to one."
        else -> "$providerName doesn't offer hardware proof, so teemoon can't lock this chat to a secure enclave."
    }
    val plainHTTP = provider?.openAIBaseUrl?.lowercase()?.startsWith("http://") == true
    // approved 2026-12-26, as the iPhone's PlainPageCopy
    val onTheWay = if (plainHTTP) NoneRow(false, "not encrypted on the way", "this connection uses plain HTTP, so others along the way could read your messages.")
        else NoneRow(true, "encrypted on the way", "HTTPS protects your messages on the way to $providerName, like any secure site.")
    return NoneScreen("not end-to-end encrypted", lead,
        listOf(
            onTheWay,
            NoneRow(false, "$providerName can read your messages", "your messages aren't locked to an enclave, so $providerName can read what you send."),
            NoneRow(false, "no hardware proof to check", "without hardware proof, teemoon can't prove where this runs or who sees your messages.")),
        // never on the Messages API: near.ai may run that model in an enclave
        footnote = if (session.noConfidentialEndpoint && !messagesAPI && listHasSaid) "near.ai runs many models in secure enclaves, but not $modelName. $modelName runs as an ordinary model, so near.ai can read your messages." else null,
        technicalReasons = NoneReasons.rows(onTheWay),
        // ALWAYS on this screen, and only on this screen.
        //
        // This was `provider?.endpoint?.contains("near.ai") == true` until 2026-09-21, which is half of iOS's
        // `nearAIProvider` — the active provider when it is near.ai — with its `else providers.first { near.ai }`
        // dropped. The effect was to hide the way out from exactly the person it is for: on Fireworks, on NVIDIA,
        // on OpenRouter, the screen explained that nothing could be verified and then offered nothing. Found by
        // running the build on a phone; no test could see it, because the CTA had no renderer until today.
        //
        // Broader than iOS's condition on purpose. iOS hides the button when no near.ai provider is configured,
        // because its only action is a model picker and there would be nothing to pick with. EncryptedModelCTA
        // resolves to AddNearAIKey in that case, which IS actionable — so there is never nothing to offer here.
        //
        // The on-device and self-hosted screens return above and never reach this, which is the important half of
        // the scoping: offering to move the user off the most private option teemoon has would be the one place
        // this button is wrong.
        offersEncryptedModels = true)
}
