// ports: teemoon/Confidential/DCAPVerifier.swift (iOS v1.3.0; DCAPVerification, DCAPTcbStatus — value types only)
//        teemoon/Confidential/DCAPService.swift (iOS v1.3.0; RecordDCAPVerification and its rollups, with `listed`; the
//        service that runs dcap-qvl over a record is DcapService.kt)
package ai.teemoon.confidential

import ai.teemoon.nearai.ErrorCode

/** One quote's DCAP outcome. */
sealed interface DcapVerification {
    /** Quote verified; [tcbStatus] is Intel's TCB verdict ("UpToDate", "OutOfDate", …). */
    data class Verified(val tcbStatus: DcapTcbStatus, val mrConfigIdHex: String, val reportDataHex: String) : DcapVerification
    /**
     * Evidence against the quote: it is malformed, unsigned, chained wrong, or rejected by dcap-qvl. [localFault]: not evidence but the
     * verifier failing on this phone (near.ai's module did not load, ran out of time or memory, trapped; #137 round 2). It blocks all
     * the same, under its own line ([ConfidentialSession.DCAP_LOCAL_FAULT]), never as failed hardware.
     */
    data class Failed(val reason: String, val couldntCheck: CouldntCheck? = null) : DcapVerification {
        /** The verifier failing on this phone, Intel's or AMD's slot. */
        val localFault: Boolean get() = couldntCheck == CouldntCheck.INTEL_LOCAL_FAULT || couldntCheck == CouldntCheck.AMD_LOCAL_FAULT ||
            couldntCheck == CouldntCheck.ENGINE_UNAVAILABLE
    }

    /**
     * Why a [Failed] quote is not evidence (security review of #137, 2026-12-19; iOS is changing to match): nothing about the enclave
     * was established, so it blocks, but its line says what couldn't be checked and never blames the hardware. Null: evidence.
     */
    enum class CouldntCheck {
        /** near.ai's verifier could not run on this phone for an Intel quote. */
        INTEL_LOCAL_FAULT,
        /** near.ai's verifier could not run on this phone for an AMD report. */
        AMD_LOCAL_FAULT,
        /**
         * near.ai's verifier cannot run on this phone at all (#137, design §11): no WebView, no JavaScript sandbox, a WebView too old,
         * or WebAssembly off. About the phone, not Intel or AMD: one kind for both. A self-test mismatch or other fault stays a
         * per-vendor local fault.
         */
        ENGINE_UNAVAILABLE,
        /** Intel's revocation list (in the collateral this phone fetched) was outside its window: CrlExpired. */
        INTEL_REVOCATION,
        /** AMD's revocation list was outside its window even after a fresh fetch. */
        AMD_REVOCATION,
        /** AMD's revocation list, or a certificate this phone fetched from AMD, could not be used (unreadable, or failed its own check). */
        AMD_COLLATERAL,
        /** AMD's key server answered HTTP 429 for the chip's certificate after one quiet retry (#155): reached, but busy. */
        AMD_BUSY,
        /** Intel didn't answer and nothing usable was kept, for a report teemoon seals by: the gateway's or a listed enclave's (2026-12-22). */
        INTEL_UNREACHABLE,
    }
    /**
     * Couldn't check: Intel's collateral didn't arrive or couldn't be read, or our verifier broke. Not evidence;
     * soft — the send asks (near-send-gate-rule, the maintainer 2026-11-06; iOS DCAPVerification.unchecked). Never a pass.
     */
    data class Unchecked(val reason: String) : DcapVerification

    val isVerified: Boolean get() = this is Verified

    /**
     * The quote passed, or near.ai's SDK refused the report for its files, boot log or compose manager, which it reads only once the quote passed.
     * That the key is in it: [AttestationSummary.keyProven]. Display only: the gate reads [isHardFailure] and the entry's own reason.
     */
    val keyStands: Boolean get() = if (this is Unchecked) reason in PAST_THE_KEY else isVerified && !isHardFailure

    companion object {
        /** [DcapOutcome.OtherCheckFailed]'s reasons for the codes the SDK gives a report only after its quote passed and the key was found in it. */
        private val PAST_THE_KEY = listOf(ErrorCode.MEASUREMENT_APP_COMPOSE_MRCONFIGID_MISMATCH, ErrorCode.MEASUREMENT_EVENT_LOG_INVALID, ErrorCode.MEASUREMENT_RTMR3_MISMATCH,
            ErrorCode.BINDING_COMPOSE_MANAGER_ACTIONS_MISMATCH, ErrorCode.BINDING_COMPOSE_MANAGER_BOOT_MISMATCH).map { "not checked: ${it.value}" }.toSet()
    }
    val isUnchecked: Boolean get() = this is Unchecked

    /** Hard failure = evidence: the quote didn't verify, or its TCB is outside the allow-list. Unchecked is not. */
    val isHardFailure: Boolean
        get() = when (this) {
            is Verified -> !tcbStatus.isAccepted
            is Failed -> true
            is Unchecked -> false
        }
}

/**
 * Intel TCB status, mapped from dcap-qvl. Only [UP_TO_DATE] and [OUT_OF_DATE] are
 * accepted ([isAccepted]); `OutOfDateConfigurationNeeded` maps to
 * [CONFIGURATION_NEEDED] and fails with the rest.
 */
enum class DcapTcbStatus(val rawValue: String) {
    UP_TO_DATE("upToDate"),
    OUT_OF_DATE("outOfDate"),
    CONFIGURATION_NEEDED("configurationNeeded"),
    REVOKED("revoked"),
    OTHER("other");

    /** Whether this status should count as fully trusted (green) vs. degraded. */
    val isFullyTrusted: Boolean get() = this == UP_TO_DATE

    /** The SDK's default allow-list. Anything else fails the quote. */
    val isAccepted: Boolean get() = this == UP_TO_DATE || this == OUT_OF_DATE

    companion object {
        fun fromRaw(rawStatus: String): DcapTcbStatus {
            val s = rawStatus.lowercase().replace("_", "")
            return when {
                s == "uptodate" -> UP_TO_DATE
                s.contains("revoked") -> REVOKED
                s.contains("configuration") -> CONFIGURATION_NEEDED
                s.contains("outofdate") -> OUT_OF_DATE
                else -> OTHER
            }
        }
    }
}

/**
 * DCAP outcomes for each quote present in an attestation record.
 * null per slot = that quote wasn't in the record.
 *
 * TCB policy (near.ai inference-sdk's default allow-list): UpToDate and
 * OutOfDate pass; every other status, and a quote that fails DCAP, is a
 * hard failure. A quote whose collateral is unreachable is not: it is
 * [DcapVerification.Unchecked], soft, and the send asks. OutOfDate is genuine
 * hardware behind on Intel updates and is flagged in the sheet.
 */
data class RecordDcapVerification(
    val gateway: DcapVerification? = null,
    val model: DcapVerification? = null,
    val gpu: DcapVerification? = null,
    /**
     * The GPU node's compose-manager quote (NearTrustScope (a)). Not among [present]: its failure is (a)'s mismatch,
     * reported there, not a second DCAP line.
     */
    val manager: DcapVerification? = null,
    /**
     * Every enclave near.ai listed for the model, in list order: each holds the sealed key, so each quote goes through the
     * same DCAP path as [model] and the same gates read it (iOS RecordDCAPVerification.listed, cf73c027; audit 1.1.1 A1).
     */
    val listed: List<DcapVerification> = emptyList(),
    /** Each listed enclave's compose-manager quote, in list order (null = the entry carries none): NearTrustScope (a) reads it as it reads [manager] (1.1.1 audit A4). Not among [present]. */
    val listedManagers: List<DcapVerification?> = emptyList(),
) {
    private val present: List<DcapVerification> get() = listOfNotNull(gateway, model, gpu) + listed

    /**
     * True when any present quote hard-fails DCAP — verification failure
     * (incl. unavailable collateral) or a TCB status outside the allow-list.
     */
    val hasHardFailure: Boolean get() = present.any { it.isHardFailure }
    /** Every hard failure among the present quotes is the verifier failing on this phone ([DcapVerification.Failed.localFault]). */
    val hardFailuresAreLocalFaults: Boolean
        get() = present.filter { it.isHardFailure }.let { hard -> hard.isNotEmpty() && hard.all { it is DcapVerification.Failed && it.localFault } }

    /** What couldn't be checked, per hard failure; null when any hard failure is evidence (or there is none). */
    val couldntCheck: Set<DcapVerification.CouldntCheck>?
        get() {
            val hard = present.filter { it.isHardFailure }
            if (hard.isEmpty()) return null
            return hard.map { (it as? DcapVerification.Failed)?.couldntCheck ?: return null }.toSet()
        }

    /**
     * The session's line when every hard failure is a check that couldn't be done (security review of #137, 2026-12-19): until then
     * only an all-local-fault record had its own line, and a stale AMD list on a listed enclave, or one mixed with a local fault, read
     * as an enclave that failed. A revocation list outside its window is named first (the phone's date and time is something the user
     * can fix), then AMD's collateral, then the verifier on this phone. Null when any hard failure is evidence: the evidence's line wins.
     */
    val couldntCheckLine: String?
        get() {
            val kinds = couldntCheck ?: return null
            return when {
                DcapVerification.CouldntCheck.INTEL_REVOCATION in kinds -> ConfidentialSession.INTEL_CRL_STALE
                DcapVerification.CouldntCheck.AMD_REVOCATION in kinds -> ListedEnclaveReason.AMD_CRL_STALE
                DcapVerification.CouldntCheck.AMD_COLLATERAL in kinds -> ListedEnclaveReason.AMD_COLLATERAL_UNUSABLE
                // the engine cannot run on this phone: ahead of the per-vendor local-fault lines (#137 §11), never ahead of evidence
                DcapVerification.CouldntCheck.ENGINE_UNAVAILABLE in kinds -> ListedEnclaveReason.ENGINE_UNAVAILABLE
                // AMD busy (#155): after what the user or AMD's data can explain, and after the engine that cannot run here (waiting
                // does not clear that one), before the verifier failing here
                DcapVerification.CouldntCheck.AMD_BUSY in kinds -> ListedEnclaveReason.AMD_BUSY
                DcapVerification.CouldntCheck.INTEL_UNREACHABLE in kinds -> ConfidentialSession.INTEL_UNREACHABLE
                kinds == setOf(DcapVerification.CouldntCheck.AMD_LOCAL_FAULT) -> ListedEnclaveReason.AMD_LOCAL_FAULT
                else -> ConfidentialSession.DCAP_LOCAL_FAULT
            }
        }

    /** Intel's level of the quote that was refused for it; null when a quote was refused for anything else, or none was. */
    val refusedTcbStatus: DcapTcbStatus? get() = present.filter { it.isHardFailure }.let { hard -> (hard.firstOrNull() as? DcapVerification.Verified)?.tcbStatus?.takeIf { hard.all { it is DcapVerification.Verified } } }

    /** Some quote couldn't be checked (Intel's collateral didn't arrive): soft, the send asks. */
    val hasUnchecked: Boolean get() = present.any { it.isUnchecked }
    /** The first quote that couldn't be checked, and why. */
    val uncheckedReason: String? get() = present.firstNotNullOfOrNull { (it as? DcapVerification.Unchecked)?.reason }

    /** The least-trusted TCB status among verified quotes (for the sheet row). */
    val worstTcbStatus: DcapTcbStatus?
        get() {
            val statuses = present.mapNotNull { (it as? DcapVerification.Verified)?.tcbStatus }
            return when {
                DcapTcbStatus.REVOKED in statuses -> DcapTcbStatus.REVOKED
                DcapTcbStatus.OTHER in statuses -> DcapTcbStatus.OTHER
                DcapTcbStatus.OUT_OF_DATE in statuses -> DcapTcbStatus.OUT_OF_DATE
                DcapTcbStatus.CONFIGURATION_NEEDED in statuses -> DcapTcbStatus.CONFIGURATION_NEEDED
                statuses.isEmpty() -> null
                else -> DcapTcbStatus.UP_TO_DATE
            }
        }

    /** All present quotes verified (regardless of TCB status). */
    val allPresentVerified: Boolean get() = present.isNotEmpty() && present.all { it.isVerified }

    /**
     * The first hard-failure reason, tagged with which quote failed — surfaced
     * verbatim in the sheet so a DCAP failure is diagnosable without logs.
     */
    val failureReason: String?
        get() {
            val listedLabels = listed.mapIndexed { i, o -> "listed enclave ${i + 1}" to o }
            for ((label, outcome) in listOf("gateway" to gateway, "model" to model, "gpu" to gpu) + listedLabels) {
                when (outcome) {
                    is DcapVerification.Failed -> return "$label quote — ${outcome.reason}"
                    is DcapVerification.Verified -> when {
                        outcome.tcbStatus == DcapTcbStatus.REVOKED -> return "$label quote — TCB revoked by Intel"
                        !outcome.tcbStatus.isAccepted ->
                            return "$label quote — TCB status ${outcome.tcbStatus.rawValue} is not accepted (only up to date or out of date)"
                    }
                    is DcapVerification.Unchecked, null -> Unit   // not a failure: see uncheckedReason
                }
            }
            return null
        }
}
