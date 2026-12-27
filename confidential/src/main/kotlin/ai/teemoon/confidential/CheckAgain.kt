// android leads (2026-12-24, an emulator run on AMD's 429 and in airplane mode); iOS port pending (1.2.2).
//
// "Couldn't check" is never "failed". What of a finished check is evidence, what a service nobody reached or one that was busy, and how
// long until the check runs again by itself. Nothing here opens the gate: a check that couldn't be done blocks or asks exactly as
// [ConfidentialSession.sendPolicy] says; it is worded apart ([BlockFraming.COULDNT_CHECK]) and made again.
package ai.teemoon.confidential

/** Whether [ModelCandidates.Why] is a check that couldn't be done, as [FailedCheck.ofListed] names it, and not evidence. */
internal val ModelCandidates.Why.unfinished: Boolean get() = FailedCheck.ofListed(this, read = false) == FailedCheck.CHECK_UNFINISHED

/** An entry that couldn't be checked: by its reason, and the SDK found no evidence in it either. [servedUnusable] is no evidence, though the SDK calls its refusal one. */
internal val ModelCandidates.Enclave.unfinished: Boolean
    get() = (result as? ModelCandidates.Result.Mismatch)?.why?.unfinished == true && (check?.outcome != NearSdk.Outcome.HARD || servedUnusable) && snp !is SnpAuth.Failed

/** What AMD served this phone couldn't be used: a certificate or list of AMD's, not the enclave's. */
internal val ModelCandidates.Enclave.servedUnusable: Boolean get() = snp is SnpAuth.CollateralUnusable

/** An SEV-SNP leg that couldn't be checked. */
internal val SnpLeg.unfinished: Boolean get() = !clean && why?.unfinished == true && auth !is SnpAuth.Failed

/** The gateway's report is the only thing against it, and that couldn't be checked. */
internal val AttestationRecord.gatewayUnfinished: Boolean
    get() = gatewayTLSBinding !is GatewayTLSBinding.Mismatch && gatewayBootLog !is BootLogReplay.Mismatch && gatewayReportBroken && gatewayCheck?.outcome == NearSdk.Outcome.CANT

/** Evidence on the list or the read legs, as [AttestationRecord.candidatesBroken], [AttestationRecord.readInstanceBroken] and [AttestationRecord.snpLegBroken] count it, less what couldn't be checked. */
internal val AttestationRecord.enclaveEvidence: Boolean get() = evidence { _, _ -> false }

/** [enclaveEvidence], less the entries that [stands] excuses: for the key's step, which a boot log says nothing of (display only). */
internal fun AttestationRecord.evidence(stands: (Int, ModelCandidates.Enclave) -> Boolean): Boolean {
    // every copy, not [ModelCandidates.instances]: entries nothing verified have no id, and one that couldn't be checked would stand for one that failed
    if (modelCandidates?.enclaves.orEmpty().withIndex().any { (i, it) -> it.result != ModelCandidates.Result.Clean && !it.unfinished && !stands(i, it) }) return true
    if (readInstanceIDContradicted || snpLegKeyServiceDiffers) return true
    if (listOfNotNull(modelSnp, gpuSnp).any { !it.clean && !it.unfinished }) return true
    // answered by a guest no clean entry names: an entry that couldn't be checked has no id, and may be that guest; nor has a node leg that couldn't be
    return ((readInstanceUnlisted && gpuSnp?.unfinished != true) || snpModelLegUnlisted) && listUncheckedWhy == null
}

/** The probe's certificate check failed for want of AMD's answer, of the list its guest would be on, or of a verifier that runs here. */
internal fun TlsAttestation.unfinished(record: AttestationRecord): Boolean {
    if ((this as? TlsAttestation.Failed ?: return false).couldntCheck != null) return true
    if (reason == ReadEnclaveReason.TLS_SNP_UNLISTED) return record.modelCandidatesListFailed
    return ReadEnclaveReason.tlsSnpFailure(this)?.check == FailedCheck.CHECK_UNFINISHED
}

/**
 * What a check without evidence ended on because a service didn't answer ([busyMs] null) or was busy: it said when to come back, in ms, or
 * named no time (0). A cause no wait and no network cures (this phone's verifier or its clock, a processor teemoon has no floor for, evidence near.ai didn't send) is not one.
 */
internal data class Unreached(val busyMs: Long?) {
    companion object {
        private val OUT = setOf(ModelCandidates.Why.HARDWARE_UNREACHABLE, ModelCandidates.Why.HARDWARE_BUSY)
        private val NOT_AN_OUTAGE = setOf(NrasVerification.EVIDENCE_ABSENT, NrasVerification.TEEMOON_FAULT, ConfidentialSession.VERIFIER_ERROR)

        fun of(record: AttestationRecord, dcap: RecordDcapVerification?, gpu: NrasVerification?, tls: TlsAttestation?, noGateway: Boolean): Unreached? {
            val enclaves = record.modelCandidates?.enclaves.orEmpty()
            val tlsWhy = tls?.let { t -> OUT.firstOrNull { (t as? TlsAttestation.Failed)?.reason == ReadEnclaveReason.TLS_SNP_FAILED + it.name.lowercase() + ")" } }
            val whys = enclaves.mapNotNull { (it.result as? ModelCandidates.Result.Mismatch)?.why } + listOfNotNull(record.modelSnp?.why, record.gpuSnp?.why, tlsWhy)
            val quotes = dcap?.let { d -> listOfNotNull(d.gateway, d.model, d.gpu, d.manager) + d.listed + d.listedManagers.filterNotNull() }.orEmpty()
            val kinds = quotes.mapNotNull { (it as? DcapVerification.Failed)?.couldntCheck }
            val named = (listOfNotNull(record.gatewayCheck) + enclaves.mapNotNull { it.check }).mapNotNull { it.retryAfterMs }.maxOrNull()
            if (named != null || ModelCandidates.Why.HARDWARE_BUSY in whys || DcapVerification.CouldntCheck.AMD_BUSY in kinds) return Unreached(named ?: 0)
            val gpuReason = (gpu as? NrasVerification.Inconclusive)?.reason ?: (gpu as? NrasVerification.ListedInconclusive)?.nvidia
            val out = whys.any { it in OUT } || DcapVerification.CouldntCheck.INTEL_UNREACHABLE in kinds ||
                quotes.any { it is DcapVerification.Unchecked && it.reason.startsWith("collateral: ") } ||
                (gpuReason != null && gpuReason !in NOT_AN_OUTAGE) || (tls is TlsAttestation.Inconclusive && tls.reason !in NOT_AN_OUTAGE) ||
                record.modelCandidatesListFailed || record.readReportUnreached || noGateway
            return if (out) Unreached(null) else null
        }
    }
}

/**
 * When a check that ended on a busy service runs again by itself: after the wait it named, and never sooner than 10, 20, then 40 s; three
 * times, then not until the network or the app comes back or the person asks. A longer wait than [LONGEST_MS] is not waited out here.
 */
internal object CheckAgain {
    const val TRIES = 3
    const val FIRST_MS = 10_000L
    const val LONGEST_MS = 300_000L
    fun waitMs(unreached: Unreached, tried: Int): Long? =
        unreached.busyMs?.takeIf { tried < TRIES && it <= LONGEST_MS }?.let { maxOf(it, FIRST_MS shl tried) }
}
