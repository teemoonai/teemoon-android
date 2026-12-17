// ports: teemoon/Confidential/KeyCustodyCopy.swift (iOS v1.2.1; backlog #11: no read report beside a loaded list is UNFINISHED, never CHECKED)
// ports: teemoon/Confidential/KeyCustodyCopy.swift (iOS v1.2.1; 1.1.2: the sealed step names the version sent, "using near.ai's encryption (v<N>)", no "latest")
// ports: teemoon/Confidential/KeyCustodyCopy.swift (iOS v1.2.1; 1.1.2: an unlisted or unnamed read enclave is FAILED, never CHECKED)
// ports: teemoon/Confidential/KeyCustodyCopy.swift (iOS v1.2.1; 1.1.2: listed() drops its own boot-absent clause: the scope's hard break counts it)
// ports: teemoon/Confidential/KeyCustodyCopy.swift (iOS v1.2.1; 1.1.2: listed() from the hardware and key checks only: boot absent is FAILED, no compose manager and every running outcome leave CHECKED)
// ports: teemoon/Confidential/KeyCustodyCopy.swift (iOS v1.2.1; audit 1.1.1: an uncompared listed running file reads unfinished); (iOS v1.2.1; A7 read: listed(deadlinePassed): a missing input reads unfinished past the deadline)
// ports: teemoon/Confidential/KeyCustodyCopy.swift (iOS v1.2.1; 1.1.1 audit A9-6: the expert tail is "the gateway doesn't hold the key.")
// ports: teemoon/Confidential/KeyCustodyCopy.swift (iOS v1.2.1; 1.1.1 audit A4: listed() reads the trust scopes); (iOS v1.2.1; 1.1.1 audit A7, read of 6acca8f3: listed() reads the GPU verdict); (iOS v1.2.1; five listed states, "secure enclaves"); before that
package ai.teemoon.confidential

/**
 * What the trust screens say about the model key. near.ai's key service derives it from the app id and decides which
 * sealed chips get it (dstack kms derive_k256_key); one listed holder serves other models too. Never say the key
 * "never leaves" a chip or that only one chip holds it (KeyCustodyCopyTest).
 */
object KeyCustodyCopy {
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
        if (record.candidatesBroken || record.readInstanceBroken || dcap?.listed?.any { it.isHardFailure } == true || gpu?.isHardFailure == true
            || scopes?.any { it.severity == NearTrustScope.Severity.HARD } == true) return Listed.FAILED
        // The read node never answered: it can't be matched to a listed entry, so never "checked" (backlog #11, iOS).
        if (record.readReportUnreached) return Listed.UNFINISHED
        val enclaves = record.modelCandidates?.enclaves
        if (enclaves == null || dcap == null || dcap.listed.size != enclaves.size || gpu == null || scopes == null || scopes.size != enclaves.size) return waiting
        val scopeUnfinished = scopes.any { it.deployLogBinding == DeployLogBinding.Unchecked }
        return if (dcap.listed.any { it.isUnchecked } || !gpu.isVerified || scopeUnfinished) Listed.UNFINISHED else Listed.CHECKED
    }

    // Approved 2026-11-19 (card key-custody-listed-states v2): everyday = expert.
    fun listedSentence(state: Listed): String = when (state) {
        Listed.CHECKED -> "teemoon checked the hardware and key of every enclave near.ai listed."  // Approved by the maintainer 2026-11-26 ("All ok", android session)
        Listed.LIST_FAILED -> "teemoon couldn't load near.ai's list of enclaves, so it couldn't check them."
        Listed.CHECKING -> "teemoon is checking the enclaves near.ai listed…"
        Listed.UNFINISHED -> "teemoon couldn't finish checking the enclaves near.ai listed."
        Listed.FAILED -> "one of the enclaves near.ai listed failed teemoon's check."
    }

    fun listedTail(state: Listed): String = when (state) {
        Listed.CHECKED -> "teemoon checked the hardware and key of each one near.ai listed."  // Approved by the maintainer 2026-11-26 ("All ok", android session)
        Listed.LIST_FAILED -> "teemoon couldn't load near.ai's list, so it couldn't check them."
        Listed.CHECKING -> "teemoon is checking each one near.ai listed…"
        Listed.UNFINISHED -> "teemoon couldn't finish checking the ones near.ai listed."
        Listed.FAILED -> "one near.ai listed failed teemoon's check."
    }

    /**
     * Wording go (the maintainer in pm, 2026-12-06, private notes): the version actually sent, never "latest";
     * nothing when the send named no version (null, empty or non-numeric).
     */
    fun encryptionVersion(v: String?): String =
        if (v.isNullOrEmpty() || !v.all { it.isDigit() }) "" else " using near.ai's encryption (v$v)"

    fun sealedDetail(device: String, model: String, listed: Listed, e2eeVersion: String? = null): String =
        "before anything leaves $device it's locked to $model's enclave key${encryptionVersion(e2eeVersion)}. near.ai's key service decides which secure enclaves get that key; the network and near.ai's gateway don't have it. ${listedSentence(listed)}"
    fun sealingPending(model: String): String = "locking it to $model's enclave key…"
    fun replySigned(model: String): String =
        "each answer carries a signature from $model's enclave key, so you know it came from near.ai's enclaves for the model."
    fun replySignatureFailed(model: String): String =
        "one answer didn't carry a valid signature from $model's enclave key."
    fun keyInQuoteExpert(model: String, listed: Listed): String =
        "that public key sits in `report_data` of $model's hardware quote. near.ai's key service derives it for this app and decides which enclaves get it; teemoon can't check that decision. ${listedSentence(listed)} the gateway doesn't hold the key."
    fun keyHeldEveryday(listed: Listed): String =
        "the key to open your chat is held in near.ai's secure enclaves — near.ai's key service decides which ones — not by the network or near.ai's gateway. ${listedTail(listed)}"
    const val replySignedExpert = "each reply is signed by the enclave's key — recover any message to check it yourself."

    // Approved 2026-11-19 (card key-custody-copy-2).
    const val keyHeldEverydayTitle = "near.ai's secure enclaves hold the key"
    // Approved 2026-11-19 (card key-custody-copy-2). iOS shows it on the ladder's sample chain
    // (ChainNode.sample, Xcode previews); Android has no sample chain, so nothing renders it yet.
    const val keyNotHeldRow = "the network and gateway don't hold the key"
}
