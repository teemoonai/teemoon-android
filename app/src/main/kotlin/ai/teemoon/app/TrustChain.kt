// ports: teemoon/Views/Chat/TrustLadderView+Hero.swift (iOS v1.3.2; design review: the expert bound node takes TrustVerdict.sealedStatus)
// ports: teemoon/Views/Chat/TrustLadderView+Hero.swift (iOS v1.3.2; the ladder step 'sealed to <model>'s enclave key')
// ports: teemoon/Views/Chat/TrustLadder.swift (iOS v1.3.2; ChainNode, TrustRung), teemoon/Views/Chat/TrustLadderView+Hero.swift (iOS v1.3.2)
//        (everydayChain, expertChain, dimDownstream, metaLine) — the ladder's chain as data, pure over the session's record.
// ports: teemoon/Views/Chat/TrustLadderView+Hero.swift (iOS v1.3.2; the bound node reads summary.listedEnclaves); TrustLadder.swift, TrustLadderView+Hero.swift (iOS v1.3.2; key-custody copy: KeyCustodyCopy.kt)
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.AttestationSummary
import ai.teemoon.confidential.NearEncryption
import ai.teemoon.confidential.E2EEVersionCopy
import ai.teemoon.confidential.KeyCustodyCopy
import ai.teemoon.confidential.NearFailure
import ai.teemoon.confidential.NearFailureCopy
import ai.teemoon.confidential.NearFailureEntry
import ai.teemoon.confidential.NearHome
import ai.teemoon.confidential.NearReportPlace
import ai.teemoon.confidential.ModelArtifact
import ai.teemoon.confidential.RunLink
import ai.teemoon.confidential.StepState
import ai.teemoon.confidential.PROVENANCE_UNCHECKED_STEP
import ai.teemoon.confidential.TrustClaim
import ai.teemoon.confidential.TrustPart
import ai.teemoon.confidential.TrustVerdict
import ai.teemoon.confidential.toHex

/** One node of the chain rail. Everyday copy is optional; the expert copy is the node's own. */
data class ChainNode(
    val id: String,
    val status: Status,
    val title: String,
    val detail: String,
    val value: String? = null,
    val copyValue: String? = null,
    val links: List<RunLink> = emptyList(),
    val jumpTitle: String? = null,
    val jumpTarget: String? = null,
    val jumpAtEveryday: Boolean = false,
    val dimmed: Boolean = false,
    val everydayTitle: String? = null,
    val everydayDetail: String? = null,
    /** A second short part inside this step: a small title and its text, under the same mark. */
    val part: TrustPart? = null,
    /** In place of the step's general text when its own check failed or didn't finish: the check's own line, and each error. */
    val line: String? = null,
    val errors: List<NearFailureEntry> = emptyList(),
    /** [jumpTarget] is above this step. */
    val jumpUp: Boolean = false,
) {
    enum class Status { ORIGIN, OK, ALERT, INFO, FAIL, PENDING, NOT_CHECKED }
}

object TrustChain {
    /** DRAFT (2026-12-25): the code step with no machine to read the code of. */
    const val SOURCE_WAITS = "the running code wasn't checked"
    /** The key step while an AMD model's report is checked: the iPhone's words (SNPReason.keyBoundChecking). */
    const val KEY_BOUND_CHECKING_AMD = "checking the model's AMD hardware report…"

    /** The everyday chain: the verdict's claims, one node each. */
    fun everyday(claims: List<TrustClaim>, halted: Boolean = false): List<ChainNode> {
        val nodes = dimDownstream(claims.map { c ->
            ChainNode(id = c.id, status = status(c.status), title = c.title, detail = c.detail, jumpTitle = c.jumpTitle, jumpTarget = c.jumpTarget, jumpAtEveryday = c.jumpAtEveryday, part = c.part)
        })
        // trust-blocked-chain-and-gateway-row: nothing green under a block or a stale record, nor a pause. A
        // failing step already greys what follows it; a hold whose cause isn't on this chain greys everything after
        // the message.
        if (!halted || nodes.any { it.status == ChainNode.Status.FAIL }) return nodes
        // a check that couldn't finish keeps its own mark under the block, as on the iPhone (TrustVerdict.settleChain)
        return nodes.mapIndexed { i, n -> if (i > 0 && n.status != ChainNode.Status.ALERT) n.copy(dimmed = true) else n }
    }

    private fun status(s: TrustClaim.Status) = when (s) {
        TrustClaim.Status.ORIGIN -> ChainNode.Status.ORIGIN; TrustClaim.Status.OK -> ChainNode.Status.OK; TrustClaim.Status.ALERT -> ChainNode.Status.ALERT
        TrustClaim.Status.INFO -> ChainNode.Status.INFO; TrustClaim.Status.FAIL -> ChainNode.Status.FAIL; TrustClaim.Status.PENDING -> ChainNode.Status.PENDING
        TrustClaim.Status.NOT_CHECKED -> ChainNode.Status.NOT_CHECKED
    }

    /**
     * The expert chain (TrustLadderView+Hero.expertChain): message → encryption target → key bound in the quote →
     * model-layer YAML (+ drift) → provenance → response signatures. Each node carries its everyday copy too, so the
     * rail can switch rungs without re-deriving anything.
     */
    fun expert(
        attestation: AttestationRecord?, state: AttestationState, summary: AttestationSummary, artifact: ModelArtifact?,
        modelName: String, deviceBoundary: String = "your phone", deviceSubject: String = "your phone", sealedVersion: String? = null, halted: Boolean = false,
        /** The sections below the chain: their errors, and what each check raised. */
        sections: ExpertSections = ExpertSections(),
        /** The header's cause while a send is held. */
        heldCause: String? = null,
        /** Sending is blocked or paused. */
        isHeld: Boolean = false,
        /** The question over the hold still offers a send. */
        offersSend: Boolean = false,
    ): List<ChainNode> {
        val verifying = state == AttestationState.VERIFYING
        val nodes = ArrayList<ChainNode>()
        nodes += ChainNode("msg", ChainNode.Status.ORIGIN, "your message", "plaintext, on your device", everydayTitle = "your message", everydayDetail = "starts on $deviceBoundary.")
        fun text(s: String) = ai.teemoon.confidential.NearFailureText.clean(s).replace('`', '\'')
        fun mark(state: StepState) = if (state == StepState.STUCK) ChainNode.Status.FAIL else ChainNode.Status.ALERT
        /** A step that only depends on another check, never red: which one, and the way there. */
        fun ChainNode.dependsOn(home: NearHome, resolves: Boolean = home in sections.resolving, failed: Boolean = sections.raised[home] == StepState.STUCK, named: NearHome = home) = copy(status = ChainNode.Status.ALERT, detail = NearFailureCopy.depends(named, resolves, failed), line = null, errors = emptyList(), part = null,
            jumpTitle = home.title, jumpTarget = home.title, jumpUp = home == NearHome.TARGET || home == NearHome.KEY)
        val key = attestation?.sealedKey
        val keyName = AttestationSummary.keyName(key?.encryption)
        val isPostQuantum = key?.encryption == NearEncryption.POST_QUANTUM
        val keyTitle = when (key?.encryption) {
            NearEncryption.POST_QUANTUM -> "$modelName's key digest · ${KeyCustodyCopy.POST_QUANTUM_KEY_ON_ONE_LINE}"
            NearEncryption.TODAY -> "$modelName's public key · $keyName"
            null -> "$modelName's public key"
        }
        val target = sections.errors[NearHome.TARGET]
        if (target != null) {
            nodes += ChainNode("target", mark(target.state), keyTitle, text(target.sentence), line = target.line, errors = target.entries,
                everydayTitle = "couldn't lock this chat", everydayDetail = "$modelName's key wasn't available, so nothing was sealed to it.")
        } else if (key != null) {
            val hex = key.id
            // the seal is not proven until DCAP and NVIDIA answer (trust-pending-state Q4, iOS hardwareChecksPending)
            nodes += ChainNode("target", if (summary.hardwareChecksPending) ChainNode.Status.PENDING else ChainNode.Status.OK, keyTitle,
                "$deviceSubject encrypts this chat to $modelName's public key before sending." +
                    "\n" + (if (isPostQuantum) KeyCustodyCopy.postQuantumExpert(summary.listedEnclaves) else KeyCustodyCopy.NOT_POST_QUANTUM) +
                    (E2EEVersionCopy.expertLine(sealedVersion)?.let { "\n$it" } ?: ""),
                value = "${keyName.lowercase()}:${hex.take(12)}…", copyValue = hex,
                everydayTitle = "$deviceSubject locks this chat to $modelName", everydayDetail = "before anything leaves your device, it's sealed to $modelName's enclave key.")
        } else {
            // no key is what a check nobody could make leaves: red only where something was found (2026-12-25)
            nodes += ChainNode("target", if (verifying) ChainNode.Status.PENDING else if (summary.degradeIsHardFailure && !summary.couldntCheck) ChainNode.Status.FAIL else ChainNode.Status.ALERT, keyTitle,
                if (verifying) "fetching the model's public key…" else "no key — the model's public key is unavailable, so this chat can't be sealed to it.",
                everydayTitle = if (verifying) "locking this chat…" else "couldn't lock this chat",
                everydayDetail = if (verifying) "getting $modelName's key…" else "$modelName's key wasn't available, so nothing was sealed to it.")
        }
        // an AMD SEV-SNP guest's key is in AMD's report, never "the TDX quote" (1.2.2; wording approved, final; iOS port pending (1.2.2))
        val boundTitle = KeyCustodyCopy.keyInQuoteTitle(summary.modelOnSevSnp)
        val checkingQuote = if (summary.modelOnSevSnp) KEY_BOUND_CHECKING_AMD else "checking the model quote…"
        val bound = when (summary.e2eeKeyBound) {
            true -> status(TrustVerdict.sealedStatus(summary.hardwareChecksPending, summary.listedEnclaves)).let { mark ->
                // "a genuine chip" is said only once the quote stands: until its maker answers, the step says what is being checked
                val stands = summary.keyProven || mark == ChainNode.Status.OK
                ChainNode("bound", mark, boundTitle, if (stands) KeyCustodyCopy.keyInQuoteExpert(modelName, summary.modelOnSevSnp, key?.encryption) else checkingQuote,
                part = if (stands && !isPostQuantum) KeyCustodyCopy.whoGetsTheKeyExpert(summary.listedEnclaves, held = isHeld) else null,
                everydayTitle = KeyCustodyCopy.keyHeldEverydayTitle,
                everydayDetail = if (isPostQuantum) KeyCustodyCopy.postQuantum(summary.listedEnclaves) else KeyCustodyCopy.keyHeldEveryday(summary.listedEnclaves, held = isHeld)) }
            // AMD's report nobody could check: no evidence against the key, and no proof
            false -> if (summary.keyUncheckedLine != null) ChainNode("bound", ChainNode.Status.ALERT, NearFailureCopy.KEY_UNPROVEN, summary.keyUncheckedLine!!,
                everydayTitle = "couldn't lock this chat", everydayDetail = summary.keyUncheckedLine!!)
            // the key IS in report_data; the quote that carries it didn't verify (trust-quote-failed)
            else if (summary.keyInUnverifiedQuote) ChainNode("bound", ChainNode.Status.FAIL, KeyCustodyCopy.quoteFailedTitle(summary.modelOnSevSnp),
                KeyCustodyCopy.quoteFailed(summary.modelOnSevSnp, chain = true),
                everydayTitle = "couldn't lock this chat", everydayDetail = KeyCustodyCopy.lockRefused(deviceSubject, modelName))
            else ChainNode("bound", ChainNode.Status.FAIL, KeyCustodyCopy.keyNotFoundTitle(summary.modelOnSevSnp),
                "this chat isn't end-to-end encrypted. the encryption key wasn't in $modelName's `report_data`.",
                everydayTitle = "couldn't lock this chat", everydayDetail = KeyCustodyCopy.lockRefused(deviceSubject, modelName))
            // the key came with no TDX quote: nothing is being checked, so never a spinner (1.2.2, report; iOS port pending (1.2.2))
            null -> if (summary.modelQuoteAbsent) ChainNode("bound", ChainNode.Status.FAIL, NearFailureCopy.KEY_UNPROVEN,
                "$modelName's key isn't tied to hardware. near.ai sent no Intel TDX quote.",
                everydayTitle = "couldn't lock this chat", everydayDetail = KeyCustodyCopy.lockRefused(deviceSubject, modelName))
            else ChainNode("bound", ChainNode.Status.PENDING, boundTitle, checkingQuote,
                everydayTitle = "checking the lock…", everydayDetail = "confirming $modelName holds the key…")
        }
        nodes += bound.let { node ->
            val own = sections.errors[NearHome.KEY]
            val unproven = node.copy(title = NearFailureCopy.KEY_UNPROVEN, part = null)
            // which check the key waits for: near.ai's own machines before its gateway, which proves nothing of the key
            fun raised(state: StepState) = listOf(NearHome.MODEL_ENCLAVE, NearHome.AMD, NearHome.GPU, NearHome.INTEL, NearHome.TARGET, NearHome.TLS).firstOrNull { sections.raised[it] == state }
            fun refused(home: NearHome) = sections.errors[home]?.entries.orEmpty().filter { !it.failure.isUnfinished }
            /** The enclave a hardware row's evidence is all about: the step names it, and the link still goes to the row. */
            fun named(home: NearHome): NearHome = if (home != NearHome.INTEL && home != NearHome.AMD) home else refused(home).map { when (it.at) {
                NearReportPlace.Gateway -> NearHome.GATEWAY_ENCLAVE
                NearReportPlace.Node, NearReportPlace.NodeManager -> NearHome.MODEL_ENCLAVE
                else -> home
            } }.distinct().singleOrNull() ?: home
            // the check that holds a send to a key that is proven
            val holding = raised(StepState.STUCK) ?: NearHome.GATEWAY_ENCLAVE.takeIf { sections.raised[it] == StepState.STUCK } ?: raised(StepState.UNCHECKED) ?: NearHome.GATEWAY_ENCLAVE.takeIf { sections.raised[it] == StepState.UNCHECKED }
            // the row whose evidence is a quote that proves the key
            val refusedAt = listOf(NearHome.INTEL, NearHome.AMD).firstOrNull { sections.raised[it] == StepState.STUCK && (refused(it).isEmpty() || refused(it).any { e -> e.at is NearReportPlace.Machine }) }
            val waitsFor = summary.keyUnfinished
            // the title over a listed machine's quote or report (true: AMD's) that holds another key
            val notFound = refused(NearHome.KEY).firstOrNull { it.failure.code == "binding.report_data_mismatch" && it.at is NearReportPlace.Machine }?.let { it.failure.maker == NearFailure.Maker.AMD }
            fun holds(home: NearHome) = NearFailureCopy.holds(named(home), home in sections.resolving, sections.raised[home] == StepState.STUCK, offersSend,
                probe = sections.errors[NearHome.TLS]?.entries?.let { all -> (all.firstOrNull { !it.failure.isUnfinished } ?: all.firstOrNull())?.failure?.sentence })
            when {
                own != null -> (notFound?.let { unproven.copy(title = KeyCustodyCopy.keyNotFoundTitle(it)) } ?: unproven).copy(status = mark(own.state), detail = text(own.sentence), line = own.line, errors = own.entries)
                // the step's own words: the key isn't in the report, its quote didn't verify, or it came with none
                summary.keyUncheckedLine == null && (summary.e2eeKeyBound == false || summary.modelQuoteAbsent) -> node
                key == null && !verifying -> unproven.dependsOn(NearHome.TARGET)
                // a quote that proves the key was refused: red, as in the everyday view
                isHeld && summary.keyQuoteRefused && refusedAt != null -> node.dependsOn(refusedAt).copy(status = ChainNode.Status.FAIL, title = KeyCustodyCopy.quoteFailedTitle(refusedAt == NearHome.AMD),
                    detail = KeyCustodyCopy.quoteFailed(refusedAt == NearHome.AMD, chain = refused(refusedAt).let { all -> all.isNotEmpty() && all.all { it.failure.code == "quote.verification_failed" } }))
                // its hardware check is out, or couldn't end: nothing calls it bound, and nothing was found against it
                isHeld && waitsFor != null -> unproven.dependsOn(waitsFor, resolves = waitsFor in sections.resolving || sections.raised[waitsFor] != StepState.UNCHECKED, failed = false)
                // the key is proven and another check holds the send: the step's own title, never green, never grey, and never "failed" of a check that isn't its own
                summary.keyProven && (isHeld || node.status == ChainNode.Status.FAIL || node.status == ChainNode.Status.ALERT) -> holding?.let { node.dependsOn(it).copy(detail = holds(it)) }
                    ?: node.copy(status = ChainNode.Status.ALERT, detail = heldCause?.let(::text) ?: node.detail, part = node.part.takeIf { heldCause == null })
                node.status == ChainNode.Status.FAIL -> raised(StepState.STUCK)?.let { unproven.dependsOn(it) } ?: unproven.copy(detail = KeyCustodyCopy.listedSentence(summary.listedEnclaves))
                node.status == ChainNode.Status.ALERT -> raised(StepState.UNCHECKED)?.let { unproven.dependsOn(it) } ?: unproven.copy(detail = KeyCustodyCopy.listedSentence(summary.listedEnclaves))
                else -> node
            }
        }
        // Rule A's stated limit: the AMD guests passed every check and nothing signed names their
        // key service. Its own row, expert view only (the everyday chain is the verdict's claims, which read verified). iOS port pending (1.2.2).
        summary.keyServiceLimit?.let { limit ->
            nodes += ChainNode("keyservice", ChainNode.Status.INFO, KeyCustodyCopy.keyServiceLimitTitle, limit)
        }
        artifact?.let { art ->
            val rev = art.revision?.let { " @ ${it.take(7)}" } ?: ""
            nodes += ChainNode("yaml", ChainNode.Status.OK, "model-layer YAML pins the image",
                "the inner compose pins the weights to an immutable revision — the quant tag (${art.quant ?: "unspecified"}) is read from the model path, never the served alias.",
                value = "${art.modelPath}$rev", copyValue = art.revision?.let { "${art.modelPath}@$it" } ?: art.modelPath,
                everydayTitle = ai.teemoon.confidential.RunningCodeDraftCopy.recipeTitle(modelName), everydayDetail = ai.teemoon.confidential.RunningCodeDraftCopy.RECIPE_DETAIL)
            art.driftNote?.let { note ->
                nodes += ChainNode("drift", ChainNode.Status.INFO, "the served name differs from the pinned build", note,
                    everydayTitle = "it's more compressed than the name says", everydayDetail = "answers may be slightly lower quality than the full-size model — your privacy isn't affected.")
            }
        }
        /** The step's sentence, then what was verified: how many images, from which source, and the sidecars pinned by digest only. */
        fun traced(said: String) = listOfNotNull(said, summary.provenanceEvidence).joinToString("\n")
        nodes += when (summary.provenanceState) {
            // beside a start script the images are what was traced, not everything that runs (1.2.2, DRAFT words 2026-12-23; iOS port pending (1.2.2))
            StepState.DONE -> if (summary.hasStartScript) ChainNode("source", ChainNode.Status.OK, "near.ai's listed images match their public builds",
                traced("each near.ai image the launch files name matches its published build."), jumpTitle = "known code",
                everydayTitle = "the listed images are public and checked", everydayDetail = "every near.ai image listed for the model is built from open source, and teemoon checked it matches.")
            else ChainNode("source", ChainNode.Status.OK, "near.ai's code matches its public builds",
                traced("each near.ai image this model runs matches its published build."), jumpTitle = "known code",
                everydayTitle = "the code is public and checked", everydayDetail = "every piece of software running the model is open source, and teemoon checked it matches.")
            // GitHub didn't answer: said, not a spinner (trust-provenance-unchecked)
            StepState.UNCHECKED -> ChainNode("source", ChainNode.Status.ALERT, summary.provenanceDetail, "",
                everydayTitle = if (summary.imageProvenance?.isOnlyUnread == true) summary.provenanceDetail else PROVENANCE_UNCHECKED_STEP, everydayDetail = "")
            StepState.STUCK -> ChainNode("source", ChainNode.Status.FAIL, "image provenance · unverified", summary.provenanceDetail,
                everydayTitle = "couldn't confirm the code", everydayDetail = "teemoon couldn't confirm the running software matches the published code.")
            // no machine to read the code of, and nothing in flight
            else -> if (attestation == null && !verifying) ChainNode("source", ChainNode.Status.ALERT, SOURCE_WAITS, "", everydayTitle = SOURCE_WAITS, everydayDetail = "").dependsOn(NearHome.TARGET)
            else ChainNode("source", ChainNode.Status.PENDING, "checking the running code against public source", "checking Sigstore / public attestations…",
                everydayTitle = "checking the code against its published source", everydayDetail = "checking the software against its published source…")
        }
        val addr = attestation?.signingAddress
        val shown = addr?.let { "${it.take(6)}…${it.takeLast(4)}" }.orEmpty()
        if (summary.heldReplies > 0) {
            // held: the failed replies are the step, with or without a record in hand
            nodes += ChainNode("signed", ChainNode.Status.FAIL, ai.teemoon.confidential.TrustVerdict.repliesDidNotCheckOut(summary.heldReplies), KeyCustodyCopy.replySignatureFailed(modelName, summary.heldReplies),
                value = shown, copyValue = addr.orEmpty())
        } else if (addr != null) {
            nodes += if (summary.signedStep == StepState.STUCK) ChainNode("signed", ChainNode.Status.FAIL, "a reply's signature didn't match", summary.responseSigDetail,
                value = "${addr.take(6)}…${addr.takeLast(4)}", copyValue = addr)
            // passed only once the open chat's replies were all verified, as in the everyday view (2026-12-27)
            else ChainNode("signed", if (verifying) ChainNode.Status.PENDING else if (summary.signedStep == StepState.DONE) ChainNode.Status.OK else ChainNode.Status.NOT_CHECKED,
                if (verifying) "checking each reply's signature" else KeyCustodyCopy.signedReplies,
                if (verifying) "recovering each reply to the enclave signing key…" else if (summary.signedStep == StepState.DONE) KeyCustodyCopy.replySignedExpert
                    else if (summary.signedStep == null) KeyCustodyCopy.noSignedReplies else KeyCustodyCopy.waitingForSignedReply,
                value = "${addr.take(6)}…${addr.takeLast(4)}", copyValue = addr)
        } else if (verifying) {
            nodes += ChainNode("signed", ChainNode.Status.PENDING, "checking each reply's signature", "recovering each reply to the enclave signing key…")
        }
        // a step that failed or couldn't finish keeps its own mark; every other one after a failure proves nothing (TrustVerdict.settleChain)
        val breakAt = nodes.indexOfFirst { it.status == ChainNode.Status.FAIL }
        if (breakAt >= 0) return nodes.mapIndexed { i, n -> if (i > breakAt && n.status != ChainNode.Status.FAIL && n.status != ChainNode.Status.ALERT) n.copy(dimmed = true) else n }
        // with no key the steps after it prove nothing either, and none of them is in flight
        if (!halted && (key != null || verifying)) return nodes
        return nodes.map { if (it.status == ChainNode.Status.OK || it.status == ChainNode.Status.PENDING || it.status == ChainNode.Status.NOT_CHECKED) it.copy(dimmed = true) else it }
    }

    /** Everything after the first break is dimmed: a broken link makes the rest of the chain moot. */
    fun dimDownstream(nodes: List<ChainNode>): List<ChainNode> {
        val breakAt = nodes.indexOfFirst { it.status == ChainNode.Status.FAIL }
        if (breakAt < 0) return nodes
        return nodes.mapIndexed { i, n -> if (i > breakAt) n.copy(dimmed = true) else n }
    }

    /** TrustLadderView+Hero.metaLine: the stamp, then the nonce's ends. */
    fun metaLine(state: AttestationState, isPaused: Boolean, timestampText: String, attestation: AttestationRecord?): String {
        if (state == AttestationState.VERIFYING) return ""
        val parts = ArrayList<String>()
        parts += if (isPaused) "could not verify" else timestampText
        val nonce = attestation?.modelNonce ?: attestation?.gatewayNonce
        if (nonce != null && nonce.length >= 8) parts += "nonce ${nonce.take(4)}…${nonce.takeLast(4)}"
        return parts.filter { it.isNotEmpty() }.joinToString(" · ")
    }
}
