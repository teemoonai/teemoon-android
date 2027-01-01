// ports: teemoon/Confidential/AttestationSummary.swift (iOS v1.3.2; deadlinePassed threads into listedEnclaves (Android: session.tierGaveUp))
// ports: teemoon/Confidential/AttestationSummary.swift (iOS v1.3.2; listedInconclusive: nrasState, nrasDetail, the expert row)
// ports: teemoon/Confidential/AttestationSummary.swift (iOS v1.3.2; gpuRowDetail keeps NVIDIA's reason beside a listed enclave's line)
// ports: teemoon/Confidential/AttestationSummary.swift (iOS v1.3.2; headerSubtitle, the key rows and the private pillar line)
// ports: teemoon/Confidential/AttestationSummary.swift (iOS v1.3.2; listedEnclaves), then teemoon/Confidential/AttestationSummary.swift (iOS v1.3.2), the code pillar's verified line (iOS v1.3.2; everything but StepState, its own file;
//        runResult / verificationRun are the VerificationRun.swift extension, in VerificationRun.kt)
// 1.2.0, Android ahead of iOS: headerTitle, headerSubtitle and dcapEvidence deleted (unrendered, claimed while
//        degraded); timestampText says "checked", shareText says "(VERIFIED)" only on everyCheckPassed (approved wording). iOS is making the same change.
package ai.teemoon.confidential

import ai.teemoon.providers.Provider
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Roll-up state of one attestation pillar. */
enum class PillarState {
    /** every relevant check passed */
    VERIFIED,
    /** a check failed (degrades the badge) */
    ATTENTION,
    /** still verifying */
    CHECKING,
}

/** One technical check inside a pillar's expanded detail. */
data class PillarCheck(val label: String, val state: StepState, val detail: String) {
    val id: String get() = label
}

/**
 * A user-facing pillar: a plain-language claim, its status, and the exact
 * technical checks that back it. The attestation sheet groups every check
 * under one of three of these (genuine hardware / published code / private
 * to you) so the meaning leads and the jargon is one tap down.
 */
data class AttestationPillar(
    val id: String,
    val title: String,
    val systemImage: String,
    val state: PillarState,
    val summaryLine: String,
    val chipLabel: String,
    val checks: List<PillarCheck>,
)

/**
 * Pass/fail interpretation of attestation data for the attestation sheet.
 *
 * Construct one per render from the current attestation record and the
 * session state values the checks read (passed in as plain values — never
 * referencing the session directly). Pure logic — no UI, no app state — so
 * it's testable.
 */
data class AttestationSummary(
    /** The attestation record to interpret (null when none has been fetched). */
    val attestation: AttestationRecord?,
    /** Combined security state driving header copy and progressive resolution. */
    val state: AttestationState,
    /** Whether the initial verification ended with no record (view-owned timer state, never set while the check still runs). */
    val timedOut: Boolean,
    /** The provider in use — determines whether a separate GPU node exists. */
    val provider: Provider?,
    /** Whether the last request actually used E2EE (null before any request, or when no live session data is available). */
    val lastRequestUsedE2EE: Boolean?,
    /** Brief reason when [lastRequestUsedE2EE] is false. */
    val lastE2EEFailReason: String?,
    /** Responses whose signatures verified this session. */
    val verifiedResponseCount: Int,
    /** Responses whose signatures mismatched this session. */
    val mismatchedResponseCount: Int,
    /** Whether the most recent attestation refresh failed. */
    val attestationFetchFailed: Boolean,
    /**
     * Responses accepted via gateway trust only this session — the signer was
     * not individually attested. Deliberately not counted as verified.
     */
    val gatewayTrustResponseCount: Int = 0,
    /** The open chat's own replies ([ConfidentialSession.replySignatures]); the counts above are the whole session's. */
    val openChatSignatures: StepState? = null,
    /** [SignatureHold.replies] while the open place is held, else 0: then the mismatches are these, whatever the record's count says. */
    val heldReplies: Int = 0,
    /** Image-provenance result for the manifest (null = pending / not checked). */
    val imageProvenance: ManifestProvenance? = null,
    /** Real DCAP verification result for the record's quotes (null = pending). */
    val dcapVerification: RecordDcapVerification? = null,
    /** NVIDIA NRAS outcome for the record's GPU evidence (null = pending). */
    val nrasVerification: NrasVerification? = null,
    /** Trust scope for each listed enclave (null = pending or no list). */
    val listedTrustScopes: List<NearTrustScope>? = null,
    /** TLS-attestation outcome — HTTPS terminates in the model TEE (null = pending). */
    val tlsAttestation: TlsAttestation? = null,
    /**
     * Verdict of the model-layer (inner) compose hash check (null = pending /
     * not attempted). HASH_MISMATCH is an adversarial integrity break;
     * FETCH_FAILED is transient/advisory.
     */
    val modelLayerVerification: ModelLayerVerification? = null,
    /**
     * Whether a DEGRADED state is a HARD adversarial integrity break (→ red)
     * rather than a transient/operational degrade (→ orange advisory). Supplied
     * by the session; defaults false so previews/tests read as advisory.
     */
    val degradeIsHardFailure: Boolean = false,
    /** The hard block found nothing against the enclaves ([BlockFraming.COULDNT_CHECK]): drawn as a check that couldn't be done, never as one that failed. */
    val couldntCheck: Boolean = false,
    /**
     * Whether the SEND PATH is still sealed while the session is degraded —
     * the model key is 32 bytes and bound to a verified model TEE, with no
     * GPU/TLS check in an unverified state.
     *
     * Not every degrade is an encryption failure. An unpublished image (a
     * clean GitHub 404) and an incomplete provenance trace both degrade the
     * verdict while the bytes on the wire stay end-to-end encrypted — telling
     * that user "E2EE is unavailable" is false, and false in the direction
     * that makes them stop using the encryption they still have. Defaults
     * false so a caller that does not supply it gets the cautious reading
     * rather than an unearned claim.
     */
    val e2eeIntact: Boolean = false,
    /** No image could be checked: the pass settled inconclusive with nothing kept (trust-provenance-unchecked). */
    val provenanceUnchecked: Boolean = false,
    /** [ConfidentialSession.tierGaveUp] (iOS deadlinePassed): a listed check still missing then reads "couldn't finish", never "checking" (iOS). */
    val deadlinePassed: Boolean = false,
    /** modelNodeAudit: "only you … can read" is said only over a reviewed build (trust-leaks-wording, iOS). */
    val auditState: EverydayAuditState? = null,
    val leaksExposure: String? = null,
) {

    // MARK: Header content

    /** Severity of the hero verdict, for tinting and glyph choice. */
    enum class HeaderSeverity { OK, ADVISORY, FAILED, NEUTRAL }

    /**
     * The hero verdict is never greener than the worst check below it (design
     * review: a flagged gateway under a green "end-to-end encrypted" shield is
     * exactly the moment a security-conscious user loses trust). A flagged run
     * demotes an otherwise-ok verdict to advisory; a failed check demotes it to
     * failed. [runResult] is computed from [verificationRun] (VerificationRun.kt).
     */
    val headerSeverity: HeaderSeverity
        get() {
            if (state == AttestationState.VERIFYING && timedOut) return HeaderSeverity.ADVISORY
            return when (state) {
                // a known mismatch blocks a model near.ai no longer attests: never neutral (iOS headerSeverity)
                AttestationState.NONE -> if (degradeIsHardFailure) HeaderSeverity.FAILED else HeaderSeverity.NEUTRAL
                AttestationState.VERIFYING -> HeaderSeverity.NEUTRAL
                // A degrade is orange (advisory) only when it's operational/transient.
                // A HARD adversarial break — tamper, replay, MITM, an unbound key — is
                // red: it must never render as the same benign advisory as an
                // out-of-date TCB note.
                AttestationState.DEGRADED -> if (degradeIsHardFailure && !couldntCheck) HeaderSeverity.FAILED else HeaderSeverity.ADVISORY
                AttestationState.OK -> when (runResult) {
                    SectionResult.FAILED -> HeaderSeverity.FAILED
                    SectionResult.FLAGGED -> HeaderSeverity.ADVISORY
                    else -> HeaderSeverity.OK
                }
            }
        }

    // headerTitle / headerSubtitle are gone: unrendered on Android (the hero reads TrustVerdict), they
    // said "verified hardware" / "tamper-proof hardware verified, but E2EE is unavailable." while DEGRADED, including the
    // Intel PCS outage (DcapVerification.Unchecked). False-claim text waiting to be wired up. DegradedClaimsTest holds the rule.

    /**
     * Icon name for the hero header (SF Symbol names, kept as the shared
     * vocabulary; the Compose side maps them). One shield metaphor whose state
     * resolves — glyph changes with severity, not just hue.
     */
    val headerIcon: String
        get() {
            if (state == AttestationState.VERIFYING && timedOut) return "exclamationmark.triangle.fill"
            return when (state) {
                AttestationState.OK -> when (runResult) {
                    SectionResult.FAILED -> "xmark.shield.fill"
                    SectionResult.FLAGGED -> "exclamationmark.shield.fill"
                    else -> "checkmark.shield.fill"
                }
                AttestationState.DEGRADED -> {
                    if (degradeIsHardFailure) return if (couldntCheck) "exclamationmark.shield.fill" else "xmark.shield.fill"
                    // No record — the same situation as the timed-out hero above: the
                    // verifier is unreachable. A lock glyph would picture a guarantee
                    // that was never established.
                    if (attestation == null) return "exclamationmark.triangle.fill"
                    "lock.trianglebadge.exclamationmark.fill"
                }
                AttestationState.VERIFYING -> "lock.fill"
                AttestationState.NONE -> "globe"
            }
        }

    // MARK: Verification state

    /**
     * E2EE: true only if encryption is active AND the key is bound to an attested model TEE.
     * The model_attestations response includes the model TEE's own TDX quote with the
     * Ed25519 key in report_data — this proves the key belongs to genuine TEE hardware.
     */
    val e2eePassed: Boolean?
        get() {
            // Hide row entirely for non-attestation providers.
            if (state == AttestationState.NONE) return null
            // No Ed25519 key means E2EE is unavailable → show as failed.
            if (attestation?.sealedKey == null) {
                return if (state == AttestationState.VERIFYING) null else false
            }
            // After a request: reflect actual E2EE result.
            if (lastRequestUsedE2EE == false) return false
            // Model TEE attestation is the primary check — Ed25519 key bound to a verified TDX quote.
            val mqv = attestation.modelQuoteVerification
            if (mqv != null) {
                if (!mqv.isVerified) return false
                if (attestation.e2eeKeyBoundToModelTEE == false) return false
                return true
            }
            // No model attestation available — E2EE key is unverified.
            return false
        }

    private val keyName: String get() = keyName(attestation?.encryption)

    val e2eeFailDetail: String
        get() {
            if (attestation?.sealedKey == null) return "Ed25519 encryption key unavailable"
            if (lastRequestUsedE2EE == false) return lastE2EEFailReason ?: "Encryption failed on last request"
            val mqv = attestation.modelQuoteVerification
            if (mqv != null) {
                // an AMD guest's report is never called a TDX quote (1.2.2)
                if (attestation.modelSnp != null) {
                    if (!mqv.isVerified) return "Model SEV-SNP report verification failed"
                    if (attestation.e2eeKeyBoundToModelTEE == false) return "$keyName key not found in model SEV-SNP report_data"
                }
                if (!mqv.signatureValid) return "Model TDX signature verification failed"
                if (!mqv.certChainValid) return mqv.certChainError ?: "Model cert chain invalid"
                if (attestation.e2eeKeyBoundToModelTEE == false) return "$keyName key not found in model TDX report_data"
            }
            if (attestation.modelQuoteVerification == null) return "Model TEE attestation unavailable"
            return "Encryption target is unverified"
        }

    /** Gateway TDX quote ECDSA signature. */
    val gwTdxSignatureValid: Boolean? get() = attestation?.quoteVerification?.signatureValid

    /** Gateway TDX quote Intel certificate chain. */
    val gwCertChainValid: Boolean? get() = attestation?.quoteVerification?.certChainValid

    /** Gateway signing key is embedded in TDX report_data (binds key to hardware). */
    val keyBoundToHardware: Boolean? get() = attestation?.signingKeyBoundToHardware

    /** Model TEE TDX quote verified + Ed25519 key bound to it. */
    val modelTdxValid: Boolean? get() = attestation?.modelQuoteVerification?.isVerified

    /** E2EE key cryptographically bound to the model TEE's TDX quote report_data. */
    val e2eeKeyBound: Boolean? get() = attestation?.e2eeKeyBoundToModelTEE

    /**
     * The model leg was answered from an AMD SEV-SNP guest (1.2.2, android leads; iOS port pending (1.2.2)): the copy that names the
     * model's hardware reads this, so an AMD guest is never called Intel TDX. The gateway's own quote is still Intel's.
     */
    val modelOnSevSnp: Boolean get() = attestation?.modelSnp != null

    /**
     * Rule A's stated limit, or null: the model's AMD SEV-SNP enclaves passed every check
     * and their signed launch names no key service ([AttestationRecord.keyServiceUnnamed]). The expert view shows it as its own row;
     * the everyday view does not, and reads verified. Never set while the connection is degraded.
     */
    val keyServiceLimit: String? get() = if (state != AttestationState.DEGRADED && attestation?.keyServiceUnnamed == true && attestation.encryption != NearEncryption.POST_QUANTUM) KeyCustodyCopy.keyServiceLimit else null

    /**
     * The record's hardware verdicts with every AMD slot taken out (1.2.2): the Intel row, its count and its export line speak for
     * quotes Intel's collateral was asked about and nothing else. An AMD verdict has its own row ([snpState]); it never fills this one.
     * The gates are untouched: they read the whole record's verdicts, as before.
     */
    private val intelDcap: RecordDcapVerification?
        get() {
            val v = dcapVerification ?: return null
            val att = attestation ?: return v
            val enclaves = att.modelCandidates?.enclaves
            val listed = if (enclaves != null && enclaves.size == v.listed.size) v.listed.filterIndexed { i, _ -> enclaves[i].snp == null } else v.listed
            return RecordDcapVerification(v.gateway, v.model.takeIf { att.modelSnp == null }, v.gpu.takeIf { att.gpuSnp == null }, v.manager, listed, v.listedManagers)
        }

    /** What AMD's check established about each SEV-SNP report of the record: the read legs', then each listed enclave's. */
    private val snpAuths: List<SnpAuth>
        get() = listOfNotNull(attestation?.modelSnp?.auth, attestation?.gpuSnp?.auth) + attestation?.modelCandidates?.enclaves.orEmpty().mapNotNull { it.snp }

    /**
     * The AMD SEV-SNP row (1.2.2, android leads; iOS port pending (1.2.2)): null = hidden (no AMD report in the record), DONE = AMD's
     * pinned root vouches for every one, STUCK = one was refused, UNCHECKED = AMD's key server gave no answer for one (which blocks the
     * send all the same: the row says why). The verdict is the fetch's, so there is no pending state.
     */
    val snpState: StepState?
        get() {
            val auths = snpAuths
            return when {
                auths.isEmpty() -> null
                auths.any { it is SnpAuth.Failed } -> StepState.STUCK
                // a check that couldn't be done (AMD not answering, the verifier failing here, a stale list, AMD's collateral unusable):
                // the orange couldn't-check state, not a failure's red. It blocks all the same.
                auths.any { it is SnpAuth.Unreachable || it is SnpAuth.Busy || it is SnpAuth.Fault || it is SnpAuth.RevocationUnchecked || it is SnpAuth.CollateralUnusable } -> StepState.UNCHECKED
                else -> StepState.DONE
            }
        }

    /** [snpState]'s line. The failure lines are the shared ones ([ListedEnclaveReason]); all approved, final. */
    val snpDetail: String
        get() = when (snpState) {
            StepState.STUCK -> {
                val whys = listOfNotNull(attestation?.modelSnp?.why, attestation?.gpuSnp?.why) +
                    attestation?.modelCandidates?.enclaves.orEmpty().mapNotNull { (it.result as? ModelCandidates.Result.Mismatch)?.why }
                when {
                    ModelCandidates.Why.UNKNOWN_CPU in whys -> ListedEnclaveReason.AMD_UNKNOWN_CPU
                    else -> ListedEnclaveReason.AMD_REPORT_FAILED
                }
            }
            StepState.UNCHECKED -> when {
                // revocation unchecked first: it names what the user can act on (the date and time); then AMD's collateral, then a
                // fault here, then AMD not answering
                snpAuths.any { it is SnpAuth.RevocationUnchecked } -> ListedEnclaveReason.AMD_CRL_STALE
                snpAuths.any { it is SnpAuth.CollateralUnusable } -> ListedEnclaveReason.AMD_COLLATERAL_UNUSABLE
                snpAuths.any { it is SnpAuth.Fault && it.engineUnavailable } -> ListedEnclaveReason.ENGINE_UNAVAILABLE
                // AMD reached but busy: its own line, never "couldn't reach". After the engine that cannot run on this phone:
                // that one does not clear by waiting, so naming AMD's busy ahead of it would ask for a retry that cannot help.
                snpAuths.any { it is SnpAuth.Busy } -> ListedEnclaveReason.AMD_BUSY
                snpAuths.any { it is SnpAuth.Fault } -> ListedEnclaveReason.AMD_LOCAL_FAULT
                else -> ListedEnclaveReason.AMD_UNREACHABLE
            }
            else -> "AMD's root key verified this report: a genuine AMD chip, with firmware at or above teemoon's minimum."
        }

    /** The model's own AMD report that nobody could check, and why; null when it was, or its report speaks against the key. Display only. */
    val keyUncheckedLine: String?
        get() = attestation?.takeIf { it.modelSnp?.unfinished == true && it.e2eeKeyInModelReportData == true }?.snpLegReason

    /** The model's key came with no Intel TDX quote (1.2.2, [AttestationRecord.modelQuoteAbsent]): its step failed, it is not pending. */
    val modelQuoteAbsent: Boolean get() = attestation?.modelQuoteAbsent == true

    /** The key matches report_data but the quote's signature or chain failed: not bound, and said so. */
    val keyInUnverifiedQuote: Boolean
        get() = attestation?.e2eeKeyInModelReportData == true && attestation.modelQuoteVerification?.isVerified == false

    /** The enclaves near.ai lists for the model, as the key-custody lines word them (audit 1.1.1 A7). */
    val listedEnclaves: KeyCustodyCopy.Listed get() = KeyCustodyCopy.listed(attestation, dcapVerification, nrasVerification, listedTrustScopes, deadlinePassed)

    /**
     * The key sits in a quote the hardware's maker vouches for, on every enclave it opens at: what holds the send then is another check, a listed
     * enclave's boot log too, and no step says the key wasn't proven or the chat couldn't be locked. Display only.
     */
    val keyProven: Boolean
        get() {
            val record = attestation?.takeIf { e2eeKeyBound == true } ?: return false
            if (record.modelCandidatesListFailed || record.snpLegBroken || !record.readInstanceStands) return false
            if (record.modelCandidates?.enclaves.orEmpty().withIndex().any { (i, enclave) -> !keyStands(i, enclave) }) return false
            return keyQuotes.isNotEmpty() && keyQuotes.all { it.second.keyStands }
        }

    /** The entry holds the key in its own quote, whatever else was refused: its files and its boot log are read after the key. */
    private fun keyStands(at: Int, enclave: ModelCandidates.Enclave): Boolean = when ((enclave.result as? ModelCandidates.Result.Mismatch)?.why) {
        null -> true
        ModelCandidates.Why.MR_CONFIG, ModelCandidates.Why.BOOT_LOG -> dcapVerification?.listed?.getOrNull(at)?.keyStands == true
        else -> false
    }

    /**
     * The hardware's verdicts on the quotes that prove the key, each with its maker: each listed enclave's, and the one it was read with. The direct
     * host's own report proves nothing of it.
     */
    private val keyQuotes: List<Pair<NearHome, DcapVerification>>
        get() {
            val dcap = dcapVerification ?: return emptyList(); val enclaves = attestation?.modelCandidates?.enclaves.orEmpty()
            fun maker(amd: Boolean) = if (amd) NearHome.AMD else NearHome.INTEL
            return dcap.listed.mapIndexed { i, v -> maker(enclaves.getOrNull(i)?.snp != null) to v } + listOfNotNull(dcap.model?.let { maker(attestation?.modelSnp != null) to it })
        }
    private fun couldnt(v: DcapVerification) = v.isUnchecked || (v as? DcapVerification.Failed)?.couldntCheck != null

    /** A quote that proves the key was refused: the key's step is red, in both views. Display only. */
    val keyQuoteRefused: Boolean get() = e2eeKeyBound == true && keyQuotes.any { (_, v) -> v.isHardFailure && !couldnt(v) }

    /**
     * Whose check of a quote that proves the key hasn't ended, or couldn't, with none refused: the key isn't confirmed. The maker whose own check is
     * open: a listed AMD machine's is AMD's, whatever the model leg's is. Null: every one ended. Display only.
     */
    val keyUnfinished: NearHome?
        get() {
            if (keyUncheckedLine != null) return NearHome.AMD
            val record = attestation?.takeIf { e2eeKeyBound == true } ?: return null
            if (keyQuoteRefused || record.evidence { i, enclave -> keyStands(i, enclave) }) return null
            if (dcapVerification == null) return if (record.modelSnp != null) NearHome.AMD else NearHome.INTEL
            return keyQuotes.firstOrNull { (_, v) -> couldnt(v) && !v.keyStands }?.first
        }

    /** DCAP or NVIDIA hasn't answered: the seal can't be claimed yet, however the key binding reads (Q4, iOS). */
    val hardwareChecksPending: Boolean
        get() = listOf(dcapState, nrasState).any { it == StepState.LIVE || it == StepState.PENDING }

    /** Whether the provider routes through a separate GPU node. */
    val hasGPUNode: Boolean
        get() {
            val p = provider ?: return false
            val inference = p.inferenceBaseUrl ?: return false
            return inference != p.openAIBaseUrl
        }

    /**
     * GPU node TDX verification. Returns true/false only when the GPU actually
     * responded with a quote. Returns null (informational) when the GPU node is
     * unreachable — this is supplementary, not a security failure, since the
     * model TEE is verified via gateway.
     */

    /** Whether the GPU row should be shown at all. */
    val showGPURow: Boolean
        get() {
            // Show when we have GPU info from the gateway (gpuArch) or a GPU node exists.
            if (attestation == null) return false
            return hasGPUNode || attestation.gpuArch != null
        }

    /**
     * The expert card's GPU row is NVIDIA's result in every state; never the GPU node's Intel TDX line (iOS
     * 123d0b28). It said "TDX quote verified on device" once NVIDIA had passed.
     */
    val gpuRowDetail: String
        get() {
            // A listed enclave's rejection or couldn't-check keeps NVIDIA's own reason here, and only here (iOS)
            (nrasVerification as? NrasVerification.ListedFailed)?.let { return "$nrasDetail ${it.nvidia}" }
            (nrasVerification as? NrasVerification.ListedInconclusive)?.let { return "$nrasDetail ${if (it.nvidia == NrasVerification.EVIDENCE_ABSENT) NO_NVIDIA_EVIDENCE else it.nvidia}" }
            return nrasDetail
        }

    /**
     * Response ECDSA signature — true if all verified, false if any mismatch, null if no data yet.
     * Gateway-trust-only responses surface the row (data exists) but never turn it green
     * on their own: with zero individually verified responses the check stays indeterminate
     * rather than claiming per-response verification that didn't happen.
     */
    val responseSigValid: Boolean?
        get() = when (responseSigState) {
            StepState.DONE -> true
            StepState.STUCK -> false
            else -> null
        }

    /**
     * Row state for the response-signatures row: null = no data yet (row hidden),
     * DONE = all individually verified, STUCK = at least one mismatch,
     * PENDING = only gateway-trust responses so far (indeterminate, not green).
     */
    val responseSigState: StepState?
        get() {
            if (verifiedResponseCount <= 0 && mismatchedResponseCount <= 0 && gatewayTrustResponseCount <= 0) return null
            if (mismatchedResponseCount > 0) return StepState.STUCK
            return if (verifiedResponseCount > 0) StepState.DONE else StepState.PENDING
        }

    /**
     * What the page's last step ("replies are signed by …") shows: a mismatch anywhere in the session, else the open chat's own replies. Never the
     * session's counts: a new chat has no signed reply yet, and one with a missing signature isn't all signed.
     */
    val signedStep: StepState? get() = if (responseSigState == StepState.STUCK) StepState.STUCK else openChatSignatures

    /** Whether the hardware proof commits to the manifest we're showing (the "running code" binding). null when inputs are absent. */
    val codeIdentityValid: Boolean? get() = attestation?.codeIdentityVerified

    /** Detail line for the code-identity row. */
    val codeIdentityDetail: String
        get() = when (codeIdentityValid) {
            true -> RunningCodeDraftCopy.MANIFEST_COMMITTED
            false -> RunningCodeDraftCopy.MANIFEST_DIFFERS
            null -> "Manifest not available to verify"
        }

    /**
     * Image-provenance row state: null = hidden (no manifest to check),
     * DONE = every image traces to a pinned near.ai workflow, STUCK = at least
     * one image unverified, LIVE = still checking.
     */
    val provenanceState: StepState?
        get() {
            if (codeIdentityValid == null) return null  // only meaningful with a manifest
            return when (imageProvenance) {
                is ManifestProvenance.AllVerified -> StepState.DONE
                is ManifestProvenance.Incomplete -> if (imageProvenance.isOnlyUnread) StepState.UNCHECKED else StepState.STUCK
                null -> if (provenanceUnchecked) StepState.UNCHECKED else if (state == AttestationState.VERIFYING) StepState.LIVE else StepState.PENDING
            }
        }

    val provenanceDetail: String
        get() = when (val p = imageProvenance) {
            is ManifestProvenance.AllVerified -> {
                val sidecars = if (p.thirdParty.isEmpty()) "" else " · ${counted(p.thirdParty.size, "third-party sidecar")} pinned by manifest"
                "${p.verified.size} near.ai ${if (p.verified.size == 1) "image" else "images"} signed by its published workflow$sidecars"
            }
            is ManifestProvenance.Incomplete -> if (p.isOnlyUnread) PROVENANCE_UNREAD_STEP else {
                val total = p.verified.size + p.failures.size
                "${p.failures.size} of $total near.ai ${if (total == 1) "image" else "images"} unverified — ${namedFailures(p.failures)}"
            }
            null -> if (provenanceUnchecked) PROVENANCE_UNCHECKED_STEP else "Checking image provenance…"
        }

    /**
     * Nonce-echo (anti-replay) check: every fetched quote must echo the nonce
     * teemoon sent in report_data[32..64]. null = not checkable.
     */
    val nonceEchoed: Boolean? get() = attestation?.nonceEchoed

    val nonceDetail: String
        get() = when (nonceEchoed) {
            true -> "Quote was generated for this request, not replayed"
            false -> "Quote does not echo the request nonce — possible replay"
            null -> "Nonce not available to verify"
        }

    /**
     * Intel DCAP row state: null = hidden (no quote to verify), DONE = every
     * present quote verified via dcap-qvl (QE binding + TCB), STUCK = a hard
     * failure (unverified quote, no collateral, or revoked TCB), LIVE/PENDING =
     * still checking.
     */
    val dcapState: StepState?
        get() {
            if (attestation == null || attestation.intelQuote.isEmpty()) return null
            val v = intelDcap ?: return if (state == AttestationState.VERIFYING) StepState.LIVE else StepState.PENDING
            return when {
                // every hard failure a check that couldn't be done (the verifier on this phone, Intel's list outside its window): the orange
                // couldn't-check state, still blocking; any evidence among them is red
                v.hasHardFailure && v.couldntCheck != null -> StepState.UNCHECKED
                v.hasHardFailure -> StepState.STUCK
                // Intel couldn't be asked: the orange "couldn't check", not a failure's red (trust-unchecked-glyph)
                v.hasUnchecked -> StepState.UNCHECKED
                v.allPresentVerified -> StepState.DONE
                else -> StepState.STUCK
            }
        }

    val dcapDetail: String
        get() {
            val dcap = intelDcap ?: return "Checking quote with Intel PCS…"
            if (dcap.hasHardFailure) return dcap.failureReason ?: "Quote failed DCAP verification (or collateral unavailable)"
            // a quote Intel couldn't check never reads as the verified TCB of the others (near-send-gate-rule)
            dcap.uncheckedReason?.let { return it }
            return when (dcap.worstTcbStatus) {
                DcapTcbStatus.UP_TO_DATE -> "QE binding + TCB verified, up to date"
                DcapTcbStatus.OUT_OF_DATE -> "Genuine hardware — TCB behind on Intel platform updates"
                DcapTcbStatus.CONFIGURATION_NEEDED -> "Genuine hardware — platform configuration update needed"
                else -> "Quote verified via dcap-qvl"
            }
        }

    /**
     * NVIDIA NRAS row state: null = hidden (no GPU evidence in the record),
     * DONE = NVIDIA verdict PASS + evidence nonce matched, STUCK = failed (bad
     * verdict, nonce mismatch), UNCHECKED = NRAS unreachable, LIVE/PENDING =
     * still checking.
     */
    val nrasState: StepState?
        get() {
            // a verdict with no payload is the missing-evidence couldn't-check (S37 B4): the row must show it
            if (attestation?.nvidiaPayload == null && nrasVerification == null) return null
            return when (nrasVerification) {
                is NrasVerification.Verified -> StepState.DONE
                // Both are unverified (the session degrades either way), but only a rejection is red: NVIDIA
                // unreachable is the orange "couldn't check", as Intel's is (trust-unchecked-glyph).
                is NrasVerification.Failed -> if (nrasVerification.couldntCheck) StepState.UNCHECKED else StepState.STUCK
                is NrasVerification.ListedFailed -> StepState.STUCK
                is NrasVerification.Inconclusive, is NrasVerification.ListedInconclusive -> StepState.UNCHECKED
                null -> if (state == AttestationState.VERIFYING) StepState.LIVE else StepState.PENDING
            }
        }

    val nrasDetail: String
        get() = when (val n = nrasVerification) {
            is NrasVerification.Verified -> "NVIDIA confirmed genuine GPUs for this request."
            is NrasVerification.Failed -> n.reason
            is NrasVerification.ListedFailed -> ListedEnclaveReason.ENCLAVE_FAILED
            // A2: a node that sent no GPU evidence says exactly that; the banner keeps S37's reason line
            is NrasVerification.Inconclusive -> if (n.reason == NrasVerification.EVIDENCE_ABSENT) NO_NVIDIA_EVIDENCE else n.reason
            is NrasVerification.ListedInconclusive -> n.reason
            null -> "Checking GPU evidence with NVIDIA…"
        }

    /** Detail line for the response-signatures row, covering the gateway-trust case. */
    val responseSigDetail: String
        get() {
            if (mismatchedResponseCount > 0) {
                val total = verifiedResponseCount + mismatchedResponseCount + gatewayTrustResponseCount
                return "$mismatchedResponseCount mismatch of $total"
            }
            val parts = ArrayList<String>()
            if (verifiedResponseCount > 0) parts.add("$verifiedResponseCount verified this session")
            if (gatewayTrustResponseCount > 0) parts.add("$gatewayTrustResponseCount via gateway trust (not individually verified)")
            return if (parts.isEmpty()) KeyCustodyCopy.noSignedReplies else parts.joinToString(" · ")
        }

    val allChecks: List<Boolean>
        get() {
            val checks = ArrayList<Boolean>()
            e2eePassed?.let { checks.add(it) }
            gwTdxSignatureValid?.let { checks.add(it) }
            gwCertChainValid?.let { checks.add(it) }
            keyBoundToHardware?.let { checks.add(it) }
            modelTdxValid?.let { checks.add(it) }
            e2eeKeyBound?.let { checks.add(it) }
            codeIdentityValid?.let { checks.add(it) }
            // Provenance counts only once a definitive result exists (pending → excluded).
            when (imageProvenance) {
                is ManifestProvenance.AllVerified -> checks.add(true)
                is ManifestProvenance.Incomplete -> if (!imageProvenance.isOnlyUnread) checks.add(false)   // unread: not checked, and not counted as a failure
                null -> Unit
            }
            // DCAP counts only once a definitive result exists (pending → excluded).
            intelDcap?.let { checks.add(!it.hasHardFailure && it.allPresentVerified) }
            // AMD's verdict on the record's SEV-SNP reports is its own check, never counted as Intel's (1.2.2)
            snpState?.let { checks.add(it == StepState.DONE) }
            nonceEchoed?.let { checks.add(it) }
            // NRAS counts only once a definitive result exists (pending → excluded).
            nrasVerification?.let { checks.add(it.isVerified) }
            // GPU row is supplementary — excluded from the pass/fail banner.
            // It provides additional assurance but the model TEE via gateway
            // already proves the E2EE key belongs to genuine TEE hardware.
            responseSigValid?.let { checks.add(it) }
            return checks
        }

    val checksTotal: Int get() = allChecks.size
    val checksPassed: Int get() = allChecks.count { it }
    val allChecksPassed: Boolean get() = checksPassed == checksTotal

    /**
     * "checked just now" / "checked 3 mins ago" / "checked 14:02", with a stale note after a failed refresh. When the record
     * was FETCHED, never a verdict: it read "verified …" in every state, degraded included (WORDING GO).
     */
    fun timestampText(now: Instant = Instant.now()): String {
        val attestation = attestation ?: return "No attestation data"
        val elapsed = now.epochSecond - attestation.fetchedAt.epochSecond
        val staleNote = if (attestationFetchFailed) " (refresh failed)" else ""
        return when {
            elapsed < 60 -> "checked just now$staleNote"
            elapsed < 3600 -> {
                val mins = (elapsed / 60).toInt()
                "checked $mins min${if (mins == 1) "" else "s"} ago$staleNote"
            }
            else -> "checked ${shortTime.format(attestation.fetchedAt)}$staleNote"
        }
    }

    /**
     * Maps a check result to a step state during progressive verification.
     * [isLiveGroup] = this group of checks is the current frontier.
     * [isFirst] = this is the first row in the group (gets the spinner).
     */
    fun resolveState(result: Boolean?, ready: Boolean, isLiveGroup: Boolean = false, isFirst: Boolean = false): StepState {
        if (state == AttestationState.VERIFYING && !ready) {
            if (timedOut) return StepState.STUCK
            return if (isLiveGroup && isFirst) StepState.LIVE else StepState.PENDING
        }
        result ?: return StepState.PENDING
        return if (result) StepState.DONE else StepState.STUCK
    }

    // MARK: - Pillars (grouped, meaning-first view)

    /**
     * The three pillars, in trust order. Empty-check pillars are dropped by the
     * sheet. Each pillar's state is derived from its checks: any failed check ⇒
     * ATTENTION; otherwise CHECKING while still verifying, else VERIFIED.
     */
    val pillars: List<AttestationPillar>
        get() = listOf(hardwarePillar, codePillar, privacyPillar).filter { it.checks.isNotEmpty() }

    private fun pillarState(checks: List<PillarCheck>): PillarState {
        if (checks.any { it.state == StepState.STUCK || it.state == StepState.UNCHECKED }) return PillarState.ATTENTION
        // A row not yet answered keeps its pillar checking in every state (T1, iOS): "confirmed by Intel and
        // NVIDIA" waits for both.
        if (state == AttestationState.VERIFYING || checks.any { it.state == StepState.PENDING || it.state == StepState.LIVE }) return PillarState.CHECKING
        return PillarState.VERIFIED
    }

    /**
     * Maps a `Boolean?` check value to a row. null → a pending row only while
     * verifying (and only when [showWhilePending]), otherwise the row is omitted
     * so post-verification pillars don't carry blank rows.
     */
    private fun boolRow(label: String, value: Boolean?, detail: String, showWhilePending: Boolean = true): PillarCheck? =
        when (value) {
            true -> PillarCheck(label, StepState.DONE, detail)
            false -> PillarCheck(label, StepState.STUCK, detail)
            null -> if (state == AttestationState.VERIFYING && showWhilePending) PillarCheck(label, StepState.PENDING, detail) else null
        }

    /** Maps an already-resolved optional [StepState] (null = hidden) to a row. */
    private fun stepRow(label: String, stepState: StepState?, detail: String): PillarCheck? =
        stepState?.let { PillarCheck(label, it, detail) }

    private val hardwarePillar: AttestationPillar
        get() {
            val checks = listOfNotNull(
                stepRow("Intel DCAP verification", dcapState, dcapDetail),
                boolRow("TDX quote signature", gwTdxSignatureValid,
                    if (gwTdxSignatureValid == false) "ECDSA signature verification failed" else "Signed by TEE hardware, not fabricated"),
                boolRow("Intel certificate chain", gwCertChainValid,
                    if (gwCertChainValid == false) (attestation?.quoteVerification?.certChainError ?: "Chain invalid") else "Chains to Intel’s SGX Root CA"),
                // the model's AMD guests: their own row, never the Intel rows above (1.2.2; label approved 2026-12-17)
                stepRow("amd hardware report", snpState, snpDetail),
                boolRow("Attestation freshness", nonceEchoed, nonceDetail),
                stepRow("NVIDIA GPU attestation", nrasState, nrasDetail),
            )
            val st = pillarState(checks)
            val line = when (st) {
                PillarState.VERIFIED ->
                    // the two SEV-SNP lines name both chip makers as "Intel TDX and AMD SEV-SNP"
                    if (modelOnSevSnp && hasNVIDIA) "Genuine Intel TDX, AMD SEV-SNP + $gpuName secure hardware, confirmed by Intel, AMD and NVIDIA."
                    else if (modelOnSevSnp) "Genuine Intel TDX and AMD SEV-SNP secure hardware, confirmed against Intel and AMD."
                    else if (hasNVIDIA) "Genuine Intel TDX + $gpuName secure hardware, confirmed by Intel and NVIDIA."
                    else "Genuine Intel TDX secure hardware, confirmed against Intel."
                PillarState.ATTENTION -> "The hardware quote could not be fully verified."
                PillarState.CHECKING -> if (modelOnSevSnp) "Confirming this is genuine Intel TDX and AMD SEV-SNP hardware…" else "Confirming this is genuine Intel TDX hardware…"
            }
            return AttestationPillar("hardware", "genuine hardware", "cpu.fill", st, line, chip(st), checks)
        }

    private val codePillar: AttestationPillar
        get() {
            val checks = listOfNotNull(
                boolRow("Running code matches manifest", codeIdentityValid, codeIdentityDetail),
                stepRow("Images built from near.ai source", provenanceState, provenanceDetail),
            )
            val st = pillarState(checks)
            val line = when (st) {
                // Approved wording; iOS. Must not claim the running manager: the phone
                // checks the compose's default image, not the digest compose-manager logged starting (1.2).
                PillarState.VERIFIED -> "Every image the measured launch config names traces to near.ai’s published source."
                PillarState.ATTENTION -> "Some running code could not be traced to near.ai’s published source."
                PillarState.CHECKING -> "Tracing the running images to near.ai’s published source…"
            }
            return AttestationPillar("code", "published code", "chevron.left.forwardslash.chevron.right", st, line, chip(st), checks)
        }

    private val privacyPillar: AttestationPillar
        get() {
            val checks = listOfNotNull(
                boolRow("End-to-end encryption", e2eePassed,
                    if (e2eePassed == false) e2eeFailDetail else "Encrypted to the model enclave’s key on this device"),
                boolRow("Model TEE verified", modelTdxValid,
                    if (modelTdxValid == false) (if (modelOnSevSnp) "Model SEV-SNP report verification failed" else "Model TDX signature verification failed") else "The model runs inside its own attested enclave"),
                boolRow("Encryption key bound to TEE", e2eeKeyBound,
                    if (e2eeKeyBound == false) (if (modelOnSevSnp) "$keyName key not in model SEV-SNP report_data" else "$keyName key not in model TDX report_data") else "The key is in that enclave's hardware quote"),
                boolRow("Signing key bound to hardware", keyBoundToHardware,
                    if (keyBoundToHardware == false) (if (attestation?.gpuSnp != null) "Address not in SEV-SNP report_data" else "Address not in TDX report_data") else "The response-signing key is in that enclave's hardware quote"),
                stepRow("Response signatures", responseSigState, responseSigDetail),
            )
            val st = pillarState(checks)
            val line = when (st) {
                PillarState.VERIFIED -> if (attestation?.encryption == NearEncryption.POST_QUANTUM) KeyCustodyCopy.POST_QUANTUM else "Messages are end-to-end encrypted to this enclave's key. near.ai's key service can give that key to other enclaves; teemoon checks the ones near.ai lists."
                PillarState.ATTENTION -> privacyAttentionLine
                PillarState.CHECKING -> "Establishing the encrypted channel to the model enclave…"
            }
            return AttestationPillar("private", "private to you", "lock.fill", st, line, chip(st, verified = "encrypted"), checks)
        }

    private fun chip(st: PillarState, verified: String = "verified"): String = when (st) {
        PillarState.VERIFIED -> verified
        PillarState.ATTENTION -> "needs attention"
        PillarState.CHECKING -> "checking"
    }

    /** Human GPU name for the hardware line (from arch), defaulting generically. */
    private val gpuName: String get() = attestation?.gpuModelName ?: "NVIDIA GPU"
    private val hasNVIDIA: Boolean get() = attestation?.gpuArch != null || attestation?.nvidiaPayload != null

    /** Plain-language reason the privacy pillar is degraded, reusing the existing E2EE fail detail where it's meaningful. */
    private val privacyAttentionLine: String
        get() {
            if (attestation?.sealedKey == null) {
                return "Encryption to the model is unavailable right now — messages go to near.ai's gateway over ordinary TLS, not sealed to the model."
            }
            if (lastRequestUsedE2EE == false && lastE2EEFailReason != null) return lastE2EEFailReason
            return "The model’s encryption could not be fully verified."
        }

    // MARK: - Advanced evidence (raw technical detail for the advanced section)

    /** Anti-replay evidence — whether the quote echoed our request nonce. */
    val nonceEvidence: String?
        get() = nonceEchoed?.let { if (it) "echoed in report_data[32:64] — generated for this request" else "mismatch — possible replay" }

    /** NVIDIA NRAS GPU attestation verdict. */
    val nrasEvidence: String?
        get() = when (val n = nrasVerification) {
            is NrasVerification.Verified -> "NVIDIA verdict PASS · evidence nonce matched"
            is NrasVerification.Failed -> "${if (n.couldntCheck) "couldn't complete" else "failed"} — ${n.reason}"
            is NrasVerification.ListedFailed -> "failed — ${ListedEnclaveReason.ENCLAVE_FAILED}"
            is NrasVerification.Inconclusive -> "couldn't complete — ${n.reason}"
            is NrasVerification.ListedInconclusive -> "couldn't complete — ${n.reason}"
            null -> null
        }

    /** A machine whose images are listed also runs a start script ([StartScript]): a line about "the running code" speaks of the images only. */
    val hasStartScript: Boolean get() = attestation?.run { modelStartScript || gatewayStartScript } == true

    /** Image-provenance evidence — the specific source repos the images' Sigstore certificates name, falling back to the org when unknown. */
    val provenanceEvidence: String?
        get() = when (val p = imageProvenance) {
            is ManifestProvenance.AllVerified -> {
                val sidecars = if (p.thirdParty.isEmpty()) "" else " · ${counted(p.thirdParty.size, "third-party sidecar")} pinned"
                val repos = p.verified.mapNotNull { it.sourceRepo }.toSortedSet().map { it.replace("https://github.com/", "") }
                val source = if (repos.isEmpty()) "github.com/nearai" else repos.joinToString(", ")
                "${counted(p.verified.size, "image")} → $source$sidecars"
            }
            is ManifestProvenance.Incomplete ->
                "${p.failures.size} of ${p.verified.size + p.failures.size} unverified — ${namedFailures(p.failures)}"
            null -> null
        }

    /** Per-response signature verification mode this session. */
    val responseSigEvidence: String?
        get() {
            if (verifiedResponseCount <= 0 && mismatchedResponseCount <= 0 && gatewayTrustResponseCount <= 0) return null
            if (mismatchedResponseCount > 0) return "SHA-256 content binding + EIP-191 ecrecover — $mismatchedResponseCount mismatch"
            if (verifiedResponseCount > 0) return "SHA-256 content binding + EIP-191 ecrecover · $verifiedResponseCount verified this session"
            return "gateway trust only — signer not individually attested"
        }

    // MARK: Share report

    /** Every check passed and none is pending: the only state the report may label "(VERIFIED)". The review state is not a check. */
    val everyCheckPassed: Boolean
        get() = headerSeverity == HeaderSeverity.OK && runResult == SectionResult.PASSED && allChecksPassed && !provenanceUnchecked && imageProvenance?.isOnlyUnread != true

    /**
     * Plain-text attestation report for the "Copy Report" share action.
     *
     * The session counts are passed explicitly (rather than read from the
     * stored live counts) to preserve the sheet's original behavior of
     * reporting the counts it was initialized with.
     */
    fun shareText(e2eeMessageCount: Int, verifiedResponseCount: Int, mismatchedResponseCount: Int, gatewayTrustResponseCount: Int = 0,
                  /** The expert view's hardware rows, so that the report says what the page does. */ rows: Map<NearHome, RowEnd> = emptyMap(),
                  /** What each enclave's card may call proven: a line that rests on a quote without it isn't confirmed. */ proofs: Map<NearHome, CardProof> = emptyMap()): String {
        val gatewayStands = proofs[NearHome.GATEWAY_ENCLAVE]?.quote != false; val modelStands = proofs[NearHome.MODEL_ENCLAVE]?.quote != false
        fun said(passed: Boolean, stands: Boolean, yes: String, no: String) = if (!passed) no else if (stands) yes else RowEnd.NOT_CONFIRMED
        val attestation = attestation ?: return "near.ai TEE Attestation\nNo data available."
        val fetched = mediumDateShortTime.format(attestation.fetchedAt)
        // "(VERIFIED)" only when every check passed: the hero's own severity, a passed run, every counted check and the running
        // code checked. It was keyed on the gateway quote alone, so the Intel PCS outage copied "(VERIFIED)" (WORDING GO 2026-12-02).
        val verified = if (everyCheckPassed) "VERIFIED" else "NOT FULLY VERIFIED"
        val lines = arrayListOf("near.ai TEE Attestation ($verified)", "Fetched: $fetched", "")
        if (e2eeMessageCount > 0) lines.add("E2EE messages this session: $e2eeMessageCount")
        if (verifiedResponseCount > 0) lines.add("Signed responses this session: $verifiedResponseCount")
        if (mismatchedResponseCount > 0) lines.add("Signature mismatches this session: $mismatchedResponseCount")
        if (gatewayTrustResponseCount > 0) lines.add("Accepted via gateway trust (not individually verified): $gatewayTrustResponseCount")
        if (e2eeMessageCount > 0 || verifiedResponseCount > 0 || mismatchedResponseCount > 0 || gatewayTrustResponseCount > 0) lines.add("")
        attestation.quoteVerification?.let { v ->
            lines.add("Gateway TDX Signature: ${said(v.signatureValid, gatewayStands, "Valid", "Invalid")}")
            lines.add("Gateway Cert Chain: ${said(v.certChainValid, gatewayStands, "Valid", "Invalid")}")
        }
        attestation.gpuQuoteVerification?.let { v ->
            // an AMD guest's node report is not a TDX quote (1.2.2)
            if (attestation.gpuSnp != null) lines.add("GPU Node SEV-SNP Report: ${said(v.isVerified, modelStands, "Valid", if (attestation.gpuSnp.unfinished) "Incomplete" else "Invalid")}")
            else {
                lines.add("GPU Node TDX Signature: ${said(v.signatureValid, modelStands, "Valid", "Invalid")}")
                lines.add("GPU Node Cert Chain: ${said(v.certChainValid, modelStands, "Valid", "Invalid")}")
            }
        }
        // Intel's line speaks for the quotes Intel's collateral was asked about; AMD's reports have their own (1.2.2; wording approved 2026-12-17)
        intelDcap?.let { dcap ->
            // failed only for a quote that was refused; one nobody could finish checking is incomplete, and one whose report another check ended isn't confirmed (2026-12-25)
            val row = rows[NearHome.INTEL]
            val refused = if (row != null) row.state == StepState.STUCK else dcap.hasHardFailure && dcap.couldntCheck == null
            val passed = if (row != null) row.state == StepState.DONE else dcap.allPresentVerified
            val verdict = if (row?.depends == true) RowEnd.NOT_CONFIRMED else if (refused) "FAILED" else if (passed) "Verified" else "Incomplete"
            // the level of the quote the line is about, never another's
            val tcb = (if (row?.depends == true) null else if (refused) dcap.refusedTcbStatus else if (passed) dcap.worstTcbStatus else null)?.let { " (TCB: ${it.rawValue})" } ?: ""
            lines.add("Intel DCAP (dcap-qvl): $verdict$tcb")
        }
        snpState?.let { lines.add("amd hardware report (kdsintf.amd.com): ${rows[NearHome.AMD]?.takeIf { it.depends }?.let { RowEnd.NOT_CONFIRMED } ?: when (it) { StepState.DONE -> "verified"; StepState.UNCHECKED -> "incomplete"; else -> "failed" }}") }
        keyServiceLimit?.let { lines.add("Key service: $it") }
        codeIdentityValid?.let { lines.add("Code identity (manifest ↔ MRCONFIGID): ${said(it, gatewayStands && modelStands, "Verified", "FAILED")}") }
        when (val p = imageProvenance) {
            is ManifestProvenance.AllVerified -> {
                val sidecars = if (p.thirdParty.isEmpty()) "" else ", ${counted(p.thirdParty.size, "third-party sidecar")} digest-pinned"
                lines.add("Image provenance (Sigstore/Rekor): ${if (gatewayStands && modelStands) "Verified (${p.verified.size} near.ai ${if (p.verified.size == 1) "image" else "images"}$sidecars)" else RowEnd.NOT_CONFIRMED}")
            }
            is ManifestProvenance.Incomplete ->
                lines.add(if (p.isOnlyUnread) "Image provenance (Sigstore/Rekor): couldn't check (a compose file teemoon doesn't read)" else "Image provenance (Sigstore/Rekor): INCOMPLETE (${p.failures.size} of ${p.verified.size + p.failures.size} near.ai ${if (p.verified.size + p.failures.size == 1) "image" else "images"} unverified)")
            null -> Unit
        }
        StartScriptCopy.report(model = attestation.modelStartScript, gateway = attestation.gatewayStartScript)?.let { lines.add(it) }
        nonceEchoed?.let { lines.add("Attestation freshness (nonce echo): ${said(it, gatewayStands && modelStands, "Verified", "FAILED")}") }
        nrasVerification?.let { lines.add("NVIDIA GPU attestation (NRAS): ${if (it.isVerified) "PASS" else if (it.blocksUnchecked) "Not checked (this phone couldn't finish the check)" else if (it.isHardFailure) "FAILED" else "Incomplete"}") }
        responseSigValid?.let { lines.add("Response signatures (content binding + ecrecover): ${said(it, gatewayStands && modelStands, "Verified", "MISMATCH")}") }
        // nor is a check that rests on such a quote counted as passed
        val unconfirmed = (if (gatewayStands) emptyList() else listOf(gwTdxSignatureValid, gwCertChainValid, keyBoundToHardware)) + (if (modelStands) emptyList() else listOf(e2eePassed, modelTdxValid, e2eeKeyBound)) +
            (if (gatewayStands && modelStands) emptyList() else listOf(codeIdentityValid, nonceEchoed, imageProvenance is ManifestProvenance.AllVerified, responseSigValid))
        lines.add("Checks passed: ${checksPassed - unconfirmed.count { it == true }}/$checksTotal (pending checks excluded)")
        lines.add("")
        if (attestation.mrtd.isNotEmpty()) lines.add("MRTD (Intel TDX):         ${attestation.mrtd}")
        if (attestation.composeHash.isNotEmpty()) lines.add("Compose hash (mr_config): ${attestation.composeHash}")
        attestation.gpuNodeComposeHash?.takeIf { it.isNotEmpty() }?.let { lines.add("GPU TEE compose hash:     $it") }
        attestation.modelFileHash?.takeIf { it.isNotEmpty() }?.let { lines.add("Model YAML SHA256:        $it") }
        attestation.sealedKey?.let { lines.add(if (it.encryption == NearEncryption.POST_QUANTUM) "Model X-Wing key digest:  ${it.id}" else "Model Ed25519 pubkey:     ${it.id}") }
        attestation.signingAddress?.takeIf { it.isNotEmpty() }?.let { lines.add("Gateway signing address:  $it") }
        attestation.gpuSigningAddress?.takeIf { it.isNotEmpty() }?.let { lines.add("GPU signing address:      $it") }
        lines.add("")
        lines.add("Verify: https://cloud-api.near.ai/v1/attestation/report?nonce=manual&signing_algo=ecdsa")
        return lines.joinToString("\n")
    }

    companion object {
        /**
         * The summary of [session] as the trust screen builds it (trustSnapshot), in one place, so a test reaches the same
         * states the app can produce rather than a hand-set combination (audit correction).
         */
        fun of(session: ConfidentialSession, provider: Provider?, timedOut: Boolean = false,
               auditState: EverydayAuditState? = null, leaksExposure: String? = null, openChat: String? = null) = AttestationSummary(
            attestation = session.attestation, state = session.attestationState, timedOut = timedOut, provider = provider,
            lastRequestUsedE2EE = session.lastRequestUsedE2EE, lastE2EEFailReason = session.lastE2EEFailReason,
            verifiedResponseCount = session.verifiedResponseCount, mismatchedResponseCount = session.signatureHold?.replies ?: session.effectiveMismatchCount,
            heldReplies = session.signatureHold?.replies ?: 0,
            gatewayTrustResponseCount = session.gatewayTrustResponseCount, openChatSignatures = session.replySignatures(openChat), attestationFetchFailed = session.attestationFetchFailed,
            imageProvenance = session.imageProvenance, dcapVerification = session.dcapVerification, nrasVerification = session.gpuAttestation,
            listedTrustScopes = session.listedNearScopes, tlsAttestation = session.tlsAttestation, modelLayerVerification = session.modelLayerVerification,
            // `|| knownMismatchStands`: a standing block the record can't speak for is the hero's and the lock's too (iOS TrustHero)
            degradeIsHardFailure = session.degradeIsHardFailure || session.knownMismatchStands, couldntCheck = session.blockFraming == BlockFraming.COULDNT_CHECK, e2eeIntact = session.e2eeBindingIntact, provenanceUnchecked = session.provenanceUnchecked,
            deadlinePassed = session.tierGaveUp, auditState = auditState, leaksExposure = leaksExposure)

        /** The GPU row for a model node that sent no nvidia_payload (A2); the banner keeps [NrasVerification.EVIDENCE_ABSENT]. */
        const val NO_NVIDIA_EVIDENCE = "no NVIDIA evidence in this attestation"
        /**
         * Names the failing images and why, bounded so the line stays readable:
         * e.g. "`glm51-sgl-awq-tp4-patched` (no published attestation (GitHub
         * 404)); `mesh` (couldn't reach GitHub …) · +1 more".
         */
        fun namedFailures(failures: List<ProvenanceFailure>, limit: Int = 2): String {
            val shown = failures.take(limit).map { f ->
                val name = f.ref.image.split('/').lastOrNull { it.isNotEmpty() } ?: f.ref.image
                val why = f.reason.failureReason ?: "unverified"
                "$name ($why)"
            }
            val more = if (failures.size > limit) " · +${failures.size - limit} more" else ""
            return shown.joinToString("; ") + more
        }

        fun keyName(encryption: NearEncryption?): String = if (encryption == NearEncryption.POST_QUANTUM) "X-Wing" else "Ed25519"
        fun cipherSuite(encryption: NearEncryption?): String =
            if (encryption == NearEncryption.POST_QUANTUM) "X-Wing (ML-KEM-768 + X25519) · HKDF-SHA256 · AES-256-GCM" else "X25519 ECDH · HKDF-SHA256 · XChaCha20-Poly1305 (Ed25519→X25519)"

        /** `Date.formatted(date: .abbreviated, time: .shortened)` — the device's locale and zone. */
        val mediumDateShortTime: DateTimeFormatter
            get() = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(ZoneId.systemDefault())

        /** `Date.formatted(date: .omitted, time: .shortened)`. */
        val shortTime: DateTimeFormatter
            get() = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault())
    }
}

/** DRAFT words (2026-12-24): the same step when the reason is teemoon's reading of the file, which asking again doesn't change; iOS port pending (1.2.2). */
const val PROVENANCE_UNREAD_STEP = "couldn't check the running code — one of its launch files is written in a form teemoon doesn't read."
/** trust-provenance-unchecked: the step, in place of the spinner, when GitHub didn't answer. */
const val PROVENANCE_UNCHECKED_STEP = "couldn't check the running code right now — github didn't answer. teemoon will try again."
/** "1 image", "2 images": a count with its noun, never "image(s)". */
internal fun counted(n: Int, noun: String): String = "$n $noun${if (n == 1) "" else "s"}"
