// ports: teemoon/Confidential/TrustPageErrors.swift (1.2.2, 2026-12-25)
//
// Every error behind the checks of the record in hand, under the expert row it belongs to, and the everyday sentence for the one that holds a
// send. Display only: the send gate reads none of it (VerifyValuesGateGuardTest).
package ai.teemoon.confidential

import kotlinx.serialization.json.JsonPrimitive

/** What one section of the expert view says in place of its general text: a sentence, the check's own line where that is another one, and the errors. */
data class SectionError(val state: StepState, val sentence: String, val line: String? = null, val entries: List<NearFailureEntry> = emptyList(),
                        /** Asking again may still end it. */ val mayResolve: Boolean = false)

/** How a hardware row of the expert view ended, for the copied report. [depends]: another check of the report ended first, and the row says which. */
data class RowEnd(val state: StepState, val depends: Boolean) {
    companion object { /** The word for a row whose own check found nothing against it and didn't end. */ const val NOT_CONFIRMED = "not confirmed" }
}

/** The mark at the top of an enclave's card. */
enum class CardMark {
    PASSED, PENDING,
    /** Its own quote was refused: the red mark with the words for it. */
    QUOTE_FAILED,
    /** Something else of its own report was refused: its error says what. */
    FAILED, UNCHECKED,
    /** No quote to speak of. */
    NONE;

    /** Nothing may call this enclave's code the published one. */
    val isDoubted: Boolean get() = this == QUOTE_FAILED || this == FAILED || this == UNCHECKED

    companion object {
        /**
         * The worst of everything that was said about the enclave's own report, wherever its words are shown: red for evidence, else orange, and green
         * only when nothing was. [quote]: the phone's own reading of the quote; [slots]: the hardware's verdict on it; [own]: the errors about the report
         * ([TrustPageErrors.about]); [error]: what the card itself shows; [scope]: what its boot and action logs say.
         */
        fun of(quote: Boolean?, isPending: Boolean, slots: List<DcapVerification>, own: List<NearFailureEntry>, error: SectionError?, scope: StepState? = null): CardMark {
            val refused = own.filter { !it.failure.isUnfinished }
            return when {
                refused.any { it.home == NearHome.INTEL || it.home == NearHome.AMD } -> QUOTE_FAILED
                refused.isNotEmpty() || error?.state == StepState.STUCK || scope == StepState.STUCK -> FAILED
                quote == false || slots.any { it.isHardFailure && (it as? DcapVerification.Failed)?.couldntCheck == null } -> QUOTE_FAILED
                own.isNotEmpty() || error != null || scope == StepState.UNCHECKED || slots.any { !it.isVerified } -> UNCHECKED
                isPending -> PENDING
                else -> if (quote == true) PASSED else NONE
            }
        }
    }
}

/**
 * What an enclave's card may still call proven. [quote]: nothing was said against the enclave's own quote, and its check ended; [actionLog]: nor of the
 * compose manager's quote, which signs the log inside that same enclave. What rests on a quote without it is told in the same words, grey and with no tick.
 */
data class CardProof(val quote: Boolean = true, val actionLog: Boolean = true,
                     /** teemoon's own replay of the boot log stands alone: the quote does, and no error in the card says a boot log doesn't match. */ val bootLog: Boolean = quote) {
    companion object {
        private val BOOT_LOG = setOf("measurement.event_log_invalid", "measurement.rtmr3_mismatch")

        /** [quote], [slots] and [own] as [CardMark.of] takes them. A quote whose verdict is still out is neither refused nor unchecked. [error]: what the card shows. */
        fun of(quote: Boolean?, slots: List<DcapVerification>, own: List<NearFailureEntry>, error: SectionError? = null): CardProof {
            val (managers, enclaves) = own.partition { it.at == NearReportPlace.NodeManager }
            val stands = quote != false && enclaves.isEmpty() && slots.all { it.isVerified && !it.isHardFailure }
            return CardProof(stands, stands && managers.isEmpty(), stands && error?.entries.orEmpty().none { it.failure.code in BOOT_LOG })
        }
    }
}

/** One expert row's errors each, in near.ai's list order. */
data class TrustPageErrors(
    val intel: List<NearFailureEntry> = emptyList(),
    val amd: List<NearFailureEntry> = emptyList(),
    val gpu: List<NearFailureEntry> = emptyList(),
    val probe: List<NearFailureEntry> = emptyList(),
    /** What no row shows: near.ai gave no report of its gateway's, or no list. */
    val fetch: List<NearFailureEntry> = emptyList(),
    /** Intel's notices for the machines that passed. */
    val notices: List<IntelNotice> = emptyList(),
) {
    /**
     * The everyday sentence where the SDK's error says more than [failure]'s kind does; null keeps the words it has. A sentence is taken only
     * when every error that could be behind [failure] says the same.
     */
    fun said(failure: CheckFailure): String? {
        fun agreed(entries: List<NearFailureEntry>, unfinished: Boolean, vararg allowed: NearFailure.Sentence): String? =
            entries.map { it.failure }.filter { it.isUnfinished == unfinished }.map { it.sentence }.distinct().singleOrNull()?.takeIf { it in allowed }?.text
        return when (failure.check) {
            FailedCheck.READ_QUOTE -> if (failure.line != ReadEnclaveReason.DCAP) null else agreed(intel, false, NearFailure.Sentence.GATEWAY_QUOTE,
                NearFailure.Sentence.GATEWAY_CERTIFICATE, NearFailure.Sentence.GATEWAY_BOOT_LOG, NearFailure.Sentence.CODE, NearFailure.Sentence.NONCE)
            FailedCheck.LISTED_QUOTE -> agreed(intel + amd, false, NearFailure.Sentence.LISTED_FAILED, NearFailure.Sentence.LISTED_BOOT_LOG)
            // the probe refused the node's quote, code or nonce: its certificate is not what failed. A key its report doesn't hold is the node's own, never the chat's
            FailedCheck.NODE_CERTIFICATE -> agreed(probe, false, NearFailure.Sentence.READ_QUOTE, NearFailure.Sentence.CODE, NearFailure.Sentence.CODE_MISMATCH, NearFailure.Sentence.NONCE)
            FailedCheck.GPU_EVIDENCE -> agreed(gpu, false, NearFailure.Sentence.NVIDIA_ANSWER)
            // a listed machine's GPU evidence NVIDIA refused: the iPhone's kind there is gpuEvidence, Android's the list's. Never where another check refused a machine
            FailedCheck.LISTED_ENCLAVE -> if (failure.line != ListedEnclaveReason.ENCLAVE_FAILED || (intel + amd).any { !it.failure.isUnfinished }) null
                else agreed(gpu, false, NearFailure.Sentence.GPU_REFUSED, NearFailure.Sentence.NVIDIA_ANSWER)
            FailedCheck.CHECK_UNFINISHED -> when (failure.line) {
                ConfidentialSession.INTEL_UNREACHABLE -> agreed(intel, true, NearFailure.Sentence.INTEL_BUSY)
                ConfidentialSession.DCAP_LOCAL_FAULT -> agreed(intel, true, NearFailure.Sentence.GATEWAY_UNREAD, NearFailure.Sentence.UNFINISHED)
                NearFailureCopy.NVIDIA_UNREACHABLE -> agreed(gpu, true, NearFailure.Sentence.NVIDIA_BUSY, NearFailure.Sentence.NVIDIA_UNUSABLE)
                else -> null
            }
            else -> null
        }
    }

    /** The errors about the report the card of [home] stands on, whichever section has their words: the gateway's own, or the read enclave's. */
    fun about(home: NearHome, record: AttestationRecord?): List<NearFailureEntry> = (intel + amd).filter { e -> when (e.at) {
        NearReportPlace.Gateway -> home == NearHome.GATEWAY_ENCLAVE
        NearReportPlace.Node, NearReportPlace.NodeManager -> home == NearHome.MODEL_ENCLAVE
        is NearReportPlace.Machine -> home == NearHome.MODEL_ENCLAVE && record?.modelCandidates?.enclaves.orEmpty().withIndex().any { (i, enclave) -> i + 1 in e.machines && record!!.isReadEntry(enclave) }
        NearReportPlace.List, NearReportPlace.Probe -> false
    } }

    private val all: List<NearFailureEntry> get() = intel + amd + gpu + probe + fetch

    /**
     * Each section's errors, and the check that holds the send where no error is behind it: every one in exactly one section. [evidence]: what holds
     * the send is evidence. [quiet]: the hardware and tls rows that passed or aren't drawn; every other row says its own state. [scopeSays]: the model enclave's own
     * lines (its boot log, its action log, its recipe) already say what is wrong there.
     */
    fun sections(record: AttestationRecord?, failure: CheckFailure?, evidence: Boolean, quiet: Set<NearHome>, scopeSays: Boolean): Map<NearHome, SectionError> {
        fun NearHome.drawn() = drawn(record)
        val own = home(failure, evidence, record, quiet)
        val out = all.groupBy { it.home.drawn() }.mapValuesTo(LinkedHashMap()) { (home, entries) ->
            val deciding = NearFailureEntry.deciding(entries)!!
            // the header's sentence where this is the check it names; elsewhere the machine may be that very one, and is never called "another"
            // but the probe's row says its own: the header's kind there is the certificate, whatever the probe refused
            val sentence = if (failure != null && own == home && failure.check != FailedCheck.NODE_CERTIFICATE && deciding.isUnfinished != evidence) failure.plain
                else when (deciding.sentence) {
                    NearFailure.Sentence.LISTED_BOOT_LOG -> NearFailure.Sentence.LISTED_FAILED
                    NearFailure.Sentence.KEY_NOT_BOUND -> if (home == NearHome.TLS) NearFailure.Sentence.NODE_CERTIFICATE else deciding.sentence
                    else -> deciding.sentence
                }.text
            SectionError(if (deciding.isUnfinished) StepState.UNCHECKED else StepState.STUCK, sentence, null, entries, deciding.isUnfinished && entries.any { it.failure.mayResolve })
        }
        if (failure == null || own == null || own in out) return out
        // "an enclave near.ai lists failed" names no check: the error behind it is in its own section
        if (failure.line == ListedEnclaveReason.ENCLAVE_FAILED && all.any { !it.failure.isUnfinished }) return out
        val said = when (own) {
            NearHome.INTEL, NearHome.AMD, NearHome.GPU, NearHome.TLS -> own !in quiet
            NearHome.MODEL_ENCLAVE -> scopeSays
            // the step has its own words for a key that isn't in the report, or whose quote didn't verify
            NearHome.KEY -> record?.e2eeKeyBoundToModelTEE == false || record?.modelQuoteAbsent == true
            NearHome.TARGET, NearHome.GATEWAY_ENCLAVE -> false
        }
        if (said) return out
        val isRule = failure.check in OWN_RULES || failure.line in OWN_UNCONFIRMED
        out[own] = SectionError(if (evidence) StepState.STUCK else StepState.UNCHECKED, failure.plain, failure.line.takeIf { !isRule && it != failure.plain },
            if (isRule) listOf(NearFailureEntry(NearFailure.teemoons(failure.line, NearFailure.Sentence.UNFINISHED, isUnfinished = !evidence, home = own), "")) else emptyList(),
            mayResolve = !evidence && NearFailure.isOutage(failure))
        return out
    }

    /** With no record there is no enclave to speak of: what near.ai didn't answer is why there is no key. */
    private fun NearHome.drawn(record: AttestationRecord?) = if (record == null && this == NearHome.GATEWAY_ENCLAVE) NearHome.TARGET else this

    /** The section of the check a held send names: the one whose error says the same, else by what the check is. */
    fun home(failure: CheckFailure?, evidence: Boolean, record: AttestationRecord?, quiet: Set<NearHome>): NearHome? = failure?.let { f ->
        (all.firstOrNull { it.failure.isUnfinished != evidence && it.failure.sentence.text in setOf(f.plain, f.line) }?.home ?: ownHome(f, record, quiet)).drawn(record)
    }

    /** The section of the check a held send names, where no error says it. */
    private fun ownHome(failure: CheckFailure, record: AttestationRecord?, quiet: Set<NearHome>): NearHome {
        /** The first row that isn't fine; the enclave's own lines where every row is. */
        fun row(vararg homes: NearHome) = homes.firstOrNull { it !in quiet } ?: NearHome.MODEL_ENCLAVE
        val line = failure.line
        return when (failure.check) {
            FailedCheck.NEAR_UNREACHABLE, FailedCheck.NODE_REFUSED, FailedCheck.NODE_MISROUTED -> if (record?.readReportUnreached == true && record.modelEd25519PubKey != null) NearHome.KEY else NearHome.TARGET
            FailedCheck.NO_HOST, FailedCheck.KEY_REJECTED, FailedCheck.LIST_NOT_LOADED, FailedCheck.KEY_UNAVAILABLE, FailedCheck.NOT_LISTED, FailedCheck.SEND_FAILED -> NearHome.TARGET
            FailedCheck.LISTED_QUOTE -> row(NearHome.INTEL, NearHome.AMD)
            FailedCheck.READ_QUOTE -> if (line == ReadEnclaveReason.QUOTE_FAILED) NearHome.KEY else row(NearHome.AMD.takeIf { line == ListedEnclaveReason.AMD_REPORT_FAILED } ?: NearHome.INTEL, NearHome.TLS)
            FailedCheck.LISTED_ENCLAVE -> when (line) {
                ListedEnclaveReason.OTHER_KEY, ListedEnclaveReason.OTHER_KEY_SERVICE, ListedEnclaveReason.KEY_SERVICE_REPORTS_DISAGREE -> NearHome.KEY
                ListedEnclaveReason.NO_TDX_QUOTE -> row(NearHome.INTEL)
                ListedEnclaveReason.BOOT_LOG -> NearHome.MODEL_ENCLAVE
                else -> row(NearHome.GPU)
            }
            FailedCheck.CODE_MISMATCH -> if (line == ReadEnclaveReason.CODE && record?.modelNodesBootedTheirCompose != false) NearHome.GATEWAY_ENCLAVE else NearHome.MODEL_ENCLAVE
            FailedCheck.GPU_EVIDENCE -> NearHome.GPU
            FailedCheck.GATEWAY_CERTIFICATE -> NearHome.GATEWAY_ENCLAVE
            FailedCheck.NODE_CERTIFICATE -> NearHome.TLS
            FailedCheck.NONCE, FailedCheck.KEY_NOT_BOUND -> NearHome.KEY
            FailedCheck.CHECK_UNFINISHED -> when (line) {
                GatewayNoEvidence.REASON_LINE -> NearHome.GATEWAY_ENCLAVE
                ConfidentialSession.TIER_REASON -> NearHome.TARGET
                in OWN_UNCONFIRMED, TrustScopeText.BOOT_RECORD_MISSING_BANNER -> NearHome.MODEL_ENCLAVE
                else -> if (record == null) NearHome.TARGET else row(NearHome.INTEL, NearHome.AMD, NearHome.GPU, NearHome.TLS)
            }
        }
    }

    companion object {
        /** Why the probe's certificate couldn't be checked, where its verdict blocks all the same: the line the card has for that cause. Null: it was refused. */
        fun probeUnchecked(tls: TlsAttestation.Failed, record: AttestationRecord?): String? {
            if (record == null || !tls.unfinished(record)) return null
            return tls.couldntCheck?.let { RecordDcapVerification(gpu = DcapVerification.Failed(tls.reason, it)).couldntCheckLine }
                ?: if (record.modelCandidatesListFailed) ListedEnclaveReason.LIST_FAILED else ReadEnclaveReason.tlsSnpFailure(tls)?.line
        }

        /** What teemoon found by a rule of its own: marked so. */
        private val OWN_RULES = setOf(FailedCheck.NOT_LISTED, FailedCheck.NO_HOST, FailedCheck.LISTED_ENCLAVE, FailedCheck.CODE_MISMATCH, FailedCheck.NONCE, FailedCheck.KEY_NOT_BOUND, FailedCheck.GATEWAY_CERTIFICATE)
        private val OWN_UNCONFIRMED = setOf(TrustScopeText.UnboundRunning.REASON, TrustScopeText.UnboundRunning.CHECKING_REASON, TrustScopeText.UnboundRunning.CANNOT_RECHECK_REASON)

        /** The reasons teemoon's own reading of a quote gives ([QuoteChecks], [DcapService]): no error of the SDK's is behind them. */
        private val QUOTE_RULES = setOf(QuoteChecks.DEBUG_TD, QuoteChecks.REPORT_DATA_DISAGREES, "measurement cross-check mismatch between verifiers", "quote hex undecodable", "listed enclave carries no quote")

        /** NVIDIA's rows teemoon decides before NVIDIA is asked. */
        private val GPU_RULES = setOf("GPU evidence payload unparseable", "GPU evidence nonce mismatch (possible replay)")

        fun of(session: ConfidentialSession): TrustPageErrors = of(session.attestation, session.dcapVerification, session.gpuAttestation, session.tlsAttestation,
            managerUnchecked = session.nearScope?.deployLogBinding.let { it is DeployLogBinding.Mismatch || it is DeployLogBinding.CouldntCheck || it == DeployLogBinding.Unchecked },
            fetchFailed = session.attestationFetchFailed, base = session.activeProvider?.openAIBaseUrl, model = session.activeProvider?.model.orEmpty(), log = session.nearFailures)

        fun of(record: AttestationRecord?, dcap: RecordDcapVerification?, gpu: NrasVerification?, tls: TlsAttestation?, managerUnchecked: Boolean,
               fetchFailed: Boolean, base: String?, model: String, log: NearFailureLog): TrustPageErrors {
            val fetch = ArrayList<Pair<NearReportPlace, NearFailure>>()
            if (base != null && (fetchFailed || record != null)) {
                if (record?.gatewayCheck == null) log.failures(NearFailureLog.Subject.Gateway(base)).mapTo(fetch) { NearReportPlace.Gateway to it }
                if (record?.modelCandidatesListFailed != false) log.failures(NearFailureLog.Subject.ListOf(base, model)).mapTo(fetch) { NearReportPlace.List to it }
            }
            val missing = NearFailureEntry.entries(fetch, 0, null)
            if (record == null) return TrustPageErrors(fetch = missing)
            val enclaves = record.modelCandidates?.enclaves.orEmpty()
            val intel = ArrayList<Pair<NearReportPlace, NearFailure>>(); val amd = ArrayList<Pair<NearReportPlace, NearFailure>>()
            found(record.gatewayCheck?.failures.orEmpty(), dcap?.gateway, NearFailure.Sentence.GATEWAY_QUOTE).mapTo(intel) { NearReportPlace.Gateway to it }
            enclaves.forEachIndexed { i, enclave ->
                val place = NearReportPlace.Machine(i + 1); val said = enclave.check?.failures.orEmpty()
                if (enclave.snp == null) found(said, dcap?.listed?.takeIf { it.size == enclaves.size }?.get(i), NearFailure.Sentence.LISTED_QUOTE).mapTo(intel) { place to it }
                else said.ifEmpty { listRule(enclave) }.mapTo(amd) { place to it }
            }
            // the node's quote is often a listed machine's own: that one's check spoke for it, and nothing is noted twice
            val node = record.gpuIntelQuote?.takeIf { it.isNotEmpty() }?.let(NearFailureLog::evidence)
            found(node?.let(log::failures).orEmpty(), dcap?.gpu, NearFailure.Sentence.READ_QUOTE).mapTo(intel) { NearReportPlace.Node to it }
            if (managerUnchecked) record.managerQuote?.let { log.failures(NearFailureLog.evidence(it)) }.orEmpty().mapTo(intel) { NearReportPlace.NodeManager to it }
            if (record.gpuSnp != null) (record.gpuNodeReport?.get("dstack_attestation") as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.let { log.failures(NearFailureLog.evidence(it)) }.orEmpty().mapTo(amd) { NearReportPlace.Node to it }
            val passed = enclaves.count { it.check?.verified != null && it.result == ModelCandidates.Result.Clean }

            val probed = record.gpuNodeHost?.let { log.failures(NearFailureLog.Subject.Probe(it)) }.orEmpty()
            val probe = when {
                tls is TlsAttestation.Failed -> probed.ifEmpty { if (probeUnchecked(tls, record) != null) emptyList() else listOf(NearFailure.teemoons(tls.reason, NearFailure.Sentence.NODE_CERTIFICATE)) }
                tls?.isUnverified == true -> probed
                else -> emptyList()
            }
            return TrustPageErrors(
                intel = NearFailureEntry.entries(intel, enclaves.size, passed), amd = NearFailureEntry.entries(amd, enclaves.size, passed),
                gpu = if (gpu == null || gpu.isVerified) emptyList() else gpu(record, gpu, log),
                probe = NearFailureEntry.entries(probe.map { NearReportPlace.Probe to it }, 0, null), fetch = missing,
                notices = IntelNotice.notices(record.gatewayCheck?.notices.orEmpty() + enclaves.flatMap { it.check?.notices.orEmpty() } + node?.let(log::notices).orEmpty()))
        }

        private fun found(said: List<NearFailure>, slot: DcapVerification?, sentence: NearFailure.Sentence): List<NearFailure> {
            val why = (slot as? DcapVerification.Failed)?.reason
            return if (said.isNotEmpty() || why == null || why !in QUOTE_RULES) said else listOf(NearFailure.teemoons(why, sentence, NearFailure.Maker.INTEL))
        }

        /** The list's own rule on an AMD entry whose report passed: its launch, its key and one key service for the list ([ModelCandidates.checkSnp]). */
        private fun listRule(enclave: ModelCandidates.Enclave): List<NearFailure> = (enclave.result as? ModelCandidates.Result.Mismatch)
            ?.let { listOf(NearFailure.teemoons("amd sev-snp: ${it.why.name.lowercase().replace('_', ' ')}", NearFailure.Sentence.AMD_REFUSED, NearFailure.Maker.AMD, home = when (it.why) {
                ModelCandidates.Why.KEY_DIFFERS, ModelCandidates.Why.KEY_NOT_IN_QUOTE, ModelCandidates.Why.NONCE, ModelCandidates.Why.KEY_PROVIDER_DIFFERS -> NearHome.KEY
                ModelCandidates.Why.MR_CONFIG, ModelCandidates.Why.BOOT_LOG -> NearHome.MODEL_ENCLAVE
                else -> null
            })) }.orEmpty()

        private fun gpu(record: AttestationRecord, verdict: NrasVerification, log: NearFailureLog): List<NearFailureEntry> {
            // teemoon compared the nonce itself, before NVIDIA was asked
            val own = ((verdict as? NrasVerification.Failed)?.reason ?: (verdict as? NrasVerification.ListedFailed)?.nvidia)?.takeIf { it in GPU_RULES }
            fun said(payload: String, nonce: String?): List<NearFailure> {
                val theirs = log.failures(NearFailureLog.Subject.Gpu(payload))
                if (theirs.isNotEmpty() || own == null || nonce == null || GpuBeside.sameHex(GpuBeside.nonce(payload), nonce)) return theirs
                return listOf(NearFailure.teemoons(own, NearFailure.Sentence.GPU_REFUSED, NearFailure.Maker.NVIDIA))
            }
            val enclaves = record.modelCandidates?.enclaves.orEmpty()
            if (enclaves.isEmpty()) return NearFailureEntry.entries(record.nvidiaPayload?.let { said(it, record.modelNonce) }.orEmpty().map { NearReportPlace.Node to it }, 0, null)
            val found = ArrayList<Pair<NearReportPlace, NearFailure>>(); var unpassed = 0
            enclaves.forEachIndexed { i, enclave ->
                val payload = enclave.nvidiaPayload?.takeIf { it.isNotEmpty() } ?: run { unpassed++; return@forEachIndexed }
                val failures = said(payload, record.modelCandidates?.nonce)
                if (failures.isNotEmpty()) unpassed++
                failures.mapTo(found) { NearReportPlace.Machine(i + 1) to it }
            }
            return NearFailureEntry.entries(found, enclaves.size, enclaves.size - unpassed)
        }
    }
}
