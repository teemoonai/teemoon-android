// ports: teemoon/Confidential/KeyCustodyCopy.swift (iOS v1.3.2; no read report beside a loaded list is UNFINISHED, never CHECKED)
// ports: teemoon/Confidential/KeyCustodyCopy.swift (iOS v1.3.2; 1.1.2: the sealed step names the version sent, "using near.ai's encryption (v<N>)", no "latest")
// ports: teemoon/Confidential/KeyCustodyCopy.swift (iOS v1.3.2; 1.1.2: an unlisted or unnamed read enclave is FAILED, never CHECKED)
// ports: teemoon/Confidential/KeyCustodyCopy.swift (iOS v1.3.2; 1.1.2: listed() drops its own boot-absent clause: the scope's hard break counts it)
// ports: teemoon/Confidential/KeyCustodyCopy.swift (iOS v1.3.2; 1.1.2: listed() from the hardware and key checks only: boot absent is FAILED, no compose manager and every running outcome leave CHECKED)
// ports: teemoon/Confidential/KeyCustodyCopy.swift (iOS v1.3.2; an uncompared listed running file reads unfinished); (iOS v1.3.2; listed(deadlinePassed): a missing input reads unfinished past the deadline)
// ports: teemoon/Confidential/KeyCustodyCopy.swift (iOS v1.3.2; the expert tail is "the gateway doesn't hold the key.")
// ports: teemoon/Confidential/KeyCustodyCopy.swift (iOS v1.3.2; listed() reads the trust scopes); (iOS v1.3.2; listed() reads the GPU verdict); (iOS v1.3.2; five listed states, "secure enclaves"); before that
package ai.teemoon.confidential

/**
 * What the trust screens say about the model key. near.ai's key service derives it from the app id and decides which
 * sealed chips get it (dstack kms derive_k256_key); one listed holder serves other models too. Never say the key
 * "never leaves" a chip or that only one chip holds it (KeyCustodyCopyTest).
 */
object KeyCustodyCopy {
    /** The sealed step whose check failed or couldn't finish, under the header's own sentence. */
    const val LOCK_FAILED = "couldn't lock this chat"

    /**
     * What teemoon knows about the enclaves near.ai lists for the model (audit 1.1.1 A7, 1.1.2): CHECKED only when the
     * list was read and every entry passed the hardware and key checks: its own checks, its DCAP verdict, the GPU verdict
     * (A3) and trust scope (a)(b) (A4). Never read a running row's outage, cap or budget here (sendgate.json listedStates).
     */
    enum class Listed { CHECKED, LIST_FAILED, CHECKING, UNFINISHED, FAILED }

    fun listed(record: AttestationRecord?, dcap: RecordDcapVerification?, gpu: NrasVerification?, scopes: List<NearTrustScope>?, deadlinePassed: Boolean = false): Listed {
        // Past the verdict deadline the send ask says the checks didn't finish: a missing input never reads "checking" (iOS).
        val waiting = if (deadlinePassed) Listed.UNFINISHED else Listed.CHECKING
        if (record == null) return waiting
        if (record.modelCandidatesListFailed) return Listed.LIST_FAILED
        // Evidence alone is FAILED (2026-12-25): an entry AMD was too busy for, or Intel couldn't be asked about, blocks the send as before and is a
        // check that didn't finish, as on the iPhone, whose record never counts one as refused. Display only: no gate reads this.
        val quotes = dcap?.listed.orEmpty(); val entries = record.modelCandidates?.enclaves.orEmpty()
        if (record.enclaveEvidence || quotes.any { it.isHardFailure && (it as? DcapVerification.Failed)?.couldntCheck == null } || gpu?.let { it.isHardFailure && !it.blocksUnchecked } == true
            || scopes.orEmpty().withIndex().any { (i, scope) -> scope.failed(amdUnchecked = entries.getOrNull(i)?.let { it.snp != null && it.unfinished } == true) }) return Listed.FAILED
        if (record.candidatesBroken || record.readInstanceBroken || record.snpLegBroken || quotes.any { it.isHardFailure }) return Listed.UNFINISHED
        // The read node never answered: it can't be matched to a listed entry, so never "checked" (iOS).
        if (record.readReportUnreached) return Listed.UNFINISHED
        val enclaves = record.modelCandidates?.enclaves
        if (enclaves == null || dcap == null || dcap.listed.size != enclaves.size || gpu == null || scopes == null || scopes.size != enclaves.size) return waiting
        // a manager quote Intel didn't answer for, or that couldn't be checked on this phone: unfinished, never failed
        val scopeUnfinished = scopes.any { it.deployLogBinding == DeployLogBinding.Unchecked || it.deployLogBinding is DeployLogBinding.CouldntCheck }
        return if (dcap.listed.any { it.isUnchecked } || !gpu.isVerified || scopeUnfinished) Listed.UNFINISHED else Listed.CHECKED
    }

    /** [amdUnchecked]: nobody could check the entry's AMD report, so no boot record was read for it, and that absence is no evidence. */
    private fun NearTrustScope.failed(amdUnchecked: Boolean): Boolean =
        (if (amdUnchecked && bootLogReplay is BootLogReplay.Absent) copy(bootLogReplay = BootLogReplay.Matches) else this)
            .severity(countUnconfirmedRunning = true, countCouldntCheck = false) == NearTrustScope.Severity.HARD

    const val POST_QUANTUM = "messages are end-to-end encrypted to this machine's own key, with post-quantum encryption. teemoon checks every machine near.ai lists."
    const val POST_QUANTUM_KEY_ON_ONE_LINE = "X25519\u00A0+\u00A0ML\u2011KEM\u2011768"
    const val POST_QUANTUM_EXPERT = "messages are end-to-end encrypted to this machine's own key, with post-quantum encryption (X-Wing). teemoon checks every machine near.ai lists."
    const val NOT_POST_QUANTUM = "this chat uses today's encryption, not post-quantum. near.ai offered no post-quantum key for this model."
    fun postQuantum(listed: Listed): String = postQuantum(POST_QUANTUM, listed)
    fun postQuantumExpert(listed: Listed): String = postQuantum(POST_QUANTUM_EXPERT, listed)
    private fun postQuantum(text: String, listed: Listed): String = if (listed == Listed.CHECKED) text else "$text ${listedSentence(listed)}"

    fun listedSentence(state: Listed): String = when (state) {
        Listed.CHECKED -> "teemoon checked the hardware and key of each enclave near.ai listed."
        Listed.LIST_FAILED -> "teemoon couldn't load near.ai's list of enclaves, so it couldn't check them."
        Listed.CHECKING -> "teemoon is checking the enclaves near.ai listed…"
        Listed.UNFINISHED -> "teemoon couldn't finish checking the enclaves near.ai listed."
        Listed.FAILED -> "an enclave near.ai listed failed teemoon's check."
    }

    /**
     * [listedSentence] after the text it ends or stands in, but not "teemoon checked … each enclave" while sending is held ([held]): under a header that names
     * a check that failed or didn't finish, it reads as a contradiction.
     */
    private fun withListed(text: String, listed: Listed, held: Boolean, sentence: (Listed) -> String = ::listedSentence): String =
        if (held && listed == Listed.CHECKED) text else "$text ${sentence(listed)}"

    fun listedTail(state: Listed): String = when (state) {
        Listed.CHECKED -> "teemoon checked the hardware and key of each one near.ai listed."  // approved wording
        Listed.LIST_FAILED -> "teemoon couldn't load near.ai's list, so it couldn't check them."
        Listed.CHECKING -> "teemoon is checking each one near.ai listed…"
        Listed.UNFINISHED -> "teemoon couldn't finish checking the ones near.ai listed."
        Listed.FAILED -> "one near.ai listed failed teemoon's check."
    }

    /**
     * Wording go (private notes): the version actually sent, never "latest";
     * nothing when the send named no version (null, empty or non-numeric).
     */
    fun encryptionVersion(v: String?): String =
        if (v.isNullOrEmpty() || !v.all { it.isDigit() }) "" else " using near.ai's encryption (v$v)"

    /** The step before every reply of the open chat was verified: the expert page's title and the re-check run's words, no claim in them. */
    const val signedReplies = "signed replies"
    const val noSignedReplies = "no signed responses yet"
    const val waitingForSignedReply = "waiting for a signed response…"

    // Approved 2026-12-26, here to [replySigned].
    fun sealedTitle(model: String): String = "locked to $model's key"
    fun sealedDetail(device: String, model: String, e2eeVersion: String? = null): String =
        "$device locks each message to $model's key${encryptionVersion(e2eeVersion)} before sending it. the network and near.ai's gateway can't open it."
    fun sealedStep(encryption: NearEncryption?, device: String, model: String, e2eeVersion: String?, listed: Listed): String {
        val today = sealedDetail(device, model, e2eeVersion)
        return when (encryption) {
            NearEncryption.POST_QUANTUM -> postQuantum(listed)
            NearEncryption.TODAY -> "$today $NOT_POST_QUANTUM"
            null -> today
        }
    }

    fun sealedPart(encryption: NearEncryption?, listed: Listed, held: Boolean): TrustPart? =
        if (encryption == NearEncryption.POST_QUANTUM) null else whoGetsTheKey(listed, held)

    /** The key step's second part, under its own small title: said only of a key that is proven. */
    fun whoGetsTheKey(listed: Listed, held: Boolean = false): TrustPart = TrustPart(WHO_TITLE,
        withListed("near.ai's key service picks which secure enclaves can open it. teemoon can't check that choice.", listed, held))
    fun whoGetsTheKeyExpert(listed: Listed, held: Boolean = false): TrustPart = TrustPart(WHO_TITLE,
        withListed("near.ai's key service picks which enclaves get the private key. teemoon can't check that choice.", listed, held) + " near.ai's gateway doesn't have the private key.")
    const val WHO_TITLE = "who gets the key"
    fun lockRefused(device: String, model: String): String = "nothing was sent. $device couldn't confirm $model's key."
    /** DRAFT (2026-12-26): the everyday step while the key's hardware check is out and the question still offers a send. */
    fun unconfirmedTitle(model: String): String = "$model's key isn't confirmed"
    fun sealingPending(model: String): String = "locking it to $model's key…"
    fun replySignedTitle(model: String): String = "replies are signed by $model"
    fun replySigned(model: String): String = "each reply carries $model's signature. that shows it came from near.ai's enclaves."
    /** [replies]: the wrong ones behind a hold; for more than one the line speaks of the last. */
    fun replySignatureFailed(model: String, replies: Int = 1): String =
        "${if (replies > 1) "the last" else "one"} answer didn't carry a valid signature from $model's enclave key."
    fun keyNotFoundTitle(amd: Boolean): String = if (amd) "key not found in the hardware report" else "key not found in the quote"
    fun quoteFailedTitle(amd: Boolean): String = if (amd) "key matched, hardware report failed" else "key matched, quote failed"
    /** [chain]: its signature or certificate chain is what failed; else only that its check did. */
    fun quoteFailed(amd: Boolean, chain: Boolean): String = "this key isn't proven to belong to an enclave. `report_data` matched, but the ${if (amd) "hardware report" else "quote"}" +
        if (chain) "'s signature or certificate chain failed." else " failed its hardware check."
    /** Only where the quote stands and the key is in it. [amd]: AMD's report carries the key, never a TDX quote. */
    fun keyInQuoteTitle(amd: Boolean): String = if (amd) "key in AMD's hardware report" else "key in the TDX quote"
    fun keyInQuoteExpert(model: String, amd: Boolean = false, encryption: NearEncryption? = null): String =
        "$model's public key belongs to a secure enclave on a genuine chip. the chip signed ${if (amd) "a hardware report" else "a TDX quote"} with " +
            "${if (encryption == NearEncryption.POST_QUANTUM) "a hash of the key" else "the key"} in `report_data`."
    fun keyHeldEveryday(listed: Listed, held: Boolean = false): String = withListed(
        "the key to open your chat is held in near.ai's secure enclaves — near.ai's key service decides which ones — not by the network or near.ai's gateway.", listed, held, ::listedTail)
    /**
     * The stated limit of rule A (1.2.2): an AMD SEV-SNP fleet that passed every check and whose signed launch names no key service.
     * Approved wording, final. Expert view only; iOS uses the same line (iOS port pending (1.2.2)).
     */
    const val keyServiceLimitTitle = "key service"
    const val keyServiceLimit = "near.ai's AMD hardware report doesn't name the key service, so teemoon can't confirm which one gave this enclave its key."

    const val replySignedExpert = "the enclave's key signs each reply. you can check any signature yourself."

    // Approved 2026-11-19 (card key-custody-copy-2).
    const val keyHeldEverydayTitle = "near.ai's secure enclaves hold the key"
    // Approved 2026-11-19 (card key-custody-copy-2). iOS shows it on the ladder's sample chain
    // (ChainNode.sample, Xcode previews); Android has no sample chain, so nothing renders it yet.
    const val keyNotHeldRow = "the network and gateway don't hold the key"
}

/** A step's second short part: a small title and its text inside the same step, with no mark of its own. */
data class TrustPart(val title: String, val detail: String)
