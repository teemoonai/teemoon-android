// ports: teemoonTests/TrustVerdictTests.swift (iOS v1.3.0; theQuantFollowsTheModelsEnclaveKey)
// ports: teemoonTests/TrustVerdictTests.swift (iOS v1.3.0), (trust-leaks-wording: leaksReviewQualifiesTheHero,
//        theReadingClaimNeedsAReviewedBuild, aReviewedLeakOutranksAnUnpublishedImage)
//        teemoonTests/AuditIndexTests.swift (iOS v1.3.0; everydayRollupWorstClassWins only)
package ai.teemoon.confidential

import ai.teemoon.confidential.AuditVerdictClass.COMPROMISABLE
import ai.teemoon.confidential.AuditVerdictClass.INCONCLUSIVE
import ai.teemoon.confidential.AuditVerdictClass.LEAKS
import ai.teemoon.confidential.AuditVerdictClass.PRIVATE_REVIEW
import ai.teemoon.confidential.AuditVerdictClass.QUALIFIED_PASS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sentences a reviewer will quote. Authored by TrustVerdict, not a View. */
class TrustVerdictTest {

    private fun input(mutate: TrustVerdict.Input.() -> TrustVerdict.Input = { this }): TrustVerdict.Input =
        TrustVerdict.Input(
            attestationState = AttestationState.OK,
            modelName = "glm-5.2",
            providerDisplayName = "near.ai",
            e2eeKeyBound = true,
            provenanceState = StepState.DONE,
            hasSigningAddress = true,
            auditState = EverydayAuditState.REVIEWED,
            deviceBoundary = "your phone",
            deviceSubject = "your phone",
        ).mutate()

    @Test fun verifiedHeroIsTheSealClaim() {
        val v = TrustVerdict.make(input())
        assertEquals("encrypted to glm-5.2's enclave key", v.heroTitle)
        assertEquals(TrustSendPolicy.ALLOW, v.sendPolicy)
        assertEquals("end-to-end encrypted", v.chipCaption)
    }

    /** trust-leaks-wording (the maintainer 2026-11-06), row 3: the reviewer's own sentence, never a fixed one. */
    @Test fun leaksReviewQualifiesTheHero() {
        val found = "every prompt is written to the container log and shipped to telemetry."
        val v = TrustVerdict.make(input { copy(auditState = EverydayAuditState.LEAKS, leaksExposure = found) })
        assertEquals("encrypted to glm-5.2", v.heroTitle)
        assertEquals("sealed to the model's hardware on the way in. teemoon's AI-assisted fable miniaudit of this exact build found: $found", v.heroSubtitle)
        assertTrue(v.everydayClaims.any { it.id == "audit" && it.status == TrustClaim.Status.ALERT && it.title == found })
        assertFalse("the fixed sentence is gone", v.everydayClaims.any { it.title.contains("copies what you type") })
        // nor the blanket claim in its detail: untrue where chat never passes the leaking service (review, FLUX-only pages)
        assertEquals("The seal still protects your message on the way in; this is about what happens after it's unlocked.",
            v.everydayClaims.first { it.id == "audit" }.detail)
        val bare = TrustVerdict.make(input { copy(auditState = EverydayAuditState.LEAKS) })
        assertEquals("no exposure recorded: line A", AuditedSealText.NOT_REVIEWED, bare.heroSubtitle)
        assertEquals("audits never gate", TrustSendPolicy.ALLOW, bare.sendPolicy)
    }

    /**
     * (iOS, TrustVerdictTests.theAmbiguousCopyIsNotIntroducedAsAFinding, its three checks plus the exact hero): AmbiguousPathCopy is no reviewer's finding, so the
     * hero never puts it after "a review of this exact build found:"; the audit row carries it as its title, still an alert.
     */
    @Test fun theAmbiguousCopyIsNotIntroducedAsAFinding() {
        val v = TrustVerdict.make(input { copy(auditState = EverydayAuditState.LEAKS, leaksExposure = AmbiguousPathCopy.FINDING) })
        assertEquals("sealed to the model's hardware on the way in. couldn't trace which services handle this chat on this node; a finding elsewhere on it may apply.",
            v.heroSubtitle)
        assertFalse(v.heroSubtitle.contains(AuditedSealText.LEAKS_LEAD))
        assertTrue(v.everydayClaims.any { it.id == "audit" && it.status == TrustClaim.Status.ALERT && it.title == AmbiguousPathCopy.FINDING })
        assertEquals("sealed to the model's hardware on the way in.", AuditedSealText.SEALED_ON_THE_WAY_IN)
    }

    /**
     * 1.1.2 (iOS, TrustVerdictTests.theHeadlineReadsOnlyAWarningReview): the headline speaks for hardware and key only. A
     * COMPROMISABLE review keeps today's warning (owner, 2026-11-24); a missing or incomplete review and an unchecked code check no
     * longer change the headline.
     */
    @Test fun theHeadlineReadsOnlyAWarningReview() {
        val caveat = TrustVerdict.make(input { copy(auditState = EverydayAuditState.REVIEWED_WITH_CAVEAT) })
        assertEquals("encrypted to glm-5.2", caveat.heroTitle)
        // COMPROMISABLE (iOS reviewedWithCaveat) names the review's finding, not "not everything … reviewed"; approved by the maintainer 2026-11-26 ("All ok", android session)
        assertEquals("sealed to the model's hardware on the way in. teemoon's AI-assisted fable miniaudit found code inside that could expose it — see below.", caveat.heroSubtitle)
        assertEquals("row 5: the chip is unchanged", "end-to-end encrypted", caveat.chipCaption)
        val reviewed = TrustVerdict.make(input())
        for (v in listOf(reviewed, TrustVerdict.make(input { copy(auditState = null) }), TrustVerdict.make(input { copy(auditState = EverydayAuditState.INCOMPLETE) }),
                TrustVerdict.make(input { copy(provenanceUnchecked = true) }))) {
            assertEquals(reviewed.heroTitle, v.heroTitle)
            assertEquals("locked to glm-5.2's key. near.ai's key service picks which secure enclaves get it.", v.heroSubtitle)
        }
    }

    @Test fun hardFailureBlocksSending() {
        val v = TrustVerdict.make(input {
            copy(attestationState = AttestationState.DEGRADED, requiresConfirmation = true, degradeIsHardFailure = true)
        })
        assertEquals("sending blocked", v.heroTitle)
        assertEquals(TrustSendPolicy.BLOCK, v.sendPolicy)
        assertEquals("check failed, sending blocked", v.chipCaption)
    }

    @Test fun softDegradeAsksBeforeSending() {
        val v = TrustVerdict.make(input {
            copy(attestationState = AttestationState.DEGRADED, requiresConfirmation = true, degradeIsHardFailure = false)
        })
        assertEquals("sending paused", v.heroTitle)
        assertEquals(TrustSendPolicy.CONFIRM, v.sendPolicy)
        assertEquals("not end-to-end encrypted", v.chipCaption)
    }

    /** 4b9d154: since 1102bc8 a sealed session re-sweeping provenance reads VERIFYING; a failed reply stays on the chip through it. */
    @Test fun aMismatchStaysOnTheChipThroughAProvenanceSweep() {
        val v = TrustVerdict.make(input { copy(attestationState = AttestationState.VERIFYING, mismatchedResponseCount = 1) })
        assertEquals(TrustChipMode.MISMATCH, v.chipMode)
    }

    @Test fun mismatchCaptionNamesTheFailedReply() {
        val v = TrustVerdict.make(input { copy(attestationState = AttestationState.OK, mismatchedResponseCount = 1) })
        assertEquals(TrustChipMode.MISMATCH, v.chipMode)
        assertEquals("a reply didn’t check out", v.chipCaption)
        assertEquals(TrustSendPolicy.ALLOW, v.sendPolicy)
        assertEquals("one reply didn't check out", v.heroTitle)
    }

    @Test fun onDeviceChipIsNotSilent() {
        val v = TrustVerdict.make(input { copy(attestationState = AttestationState.NONE, isLocal = true) })
        assertEquals(TrustChipMode.ON_DEVICE, v.chipMode)
        assertEquals("on this device", v.chipCaption)
    }

    // MARK: everydayAuditState (AuditIndexTests.everydayRollupWorstClassWins)

    @Test fun everydayRollupWorstClassWins() {
        // Any leaks → alert, regardless of coverage.
        assertEquals(EverydayAuditState.LEAKS, everydayAuditState(listOf(PRIVATE_REVIEW, LEAKS), allTouchersCovered = true))
        assertEquals(EverydayAuditState.LEAKS, everydayAuditState(listOf(LEAKS), allTouchersCovered = false))
        // Full coverage, every class private or a qualified pass → reviewed.
        assertEquals(EverydayAuditState.REVIEWED, everydayAuditState(listOf(PRIVATE_REVIEW, QUALIFIED_PASS), allTouchersCovered = true))
        // trust-audit-claim (the maintainer 2026-11-06): a compromisable page is the caveat, not green — the old rule let it pass…
        assertEquals(EverydayAuditState.REVIEWED_WITH_CAVEAT,
            everydayAuditState(listOf(PRIVATE_REVIEW, QUALIFIED_PASS, COMPROMISABLE), allTouchersCovered = true))
        // …and a page with no class, or one this build doesn't know, is a gap — it used to be dropped.
        assertEquals(EverydayAuditState.INCOMPLETE, everydayAuditState(listOf(PRIVATE_REVIEW, null), allTouchersCovered = true))
        // A coverage gap can never read as an all-clear…
        assertEquals(EverydayAuditState.INCOMPLETE, everydayAuditState(listOf(PRIVATE_REVIEW), allTouchersCovered = false))
        // …nor can an empty class set (offline, no index)…
        assertEquals(EverydayAuditState.INCOMPLETE, everydayAuditState(emptyList(), allTouchersCovered = true))
        // …nor a review that made no claim.
        assertEquals(EverydayAuditState.INCOMPLETE, everydayAuditState(listOf(PRIVATE_REVIEW, INCONCLUSIVE), allTouchersCovered = true))
    }

    // MARK: Android-only — the branches the Swift suite leaves to the views

    @Test fun verifyingHeroAndPendingClaims() {
        val v = TrustVerdict.make(input {
            copy(attestationState = AttestationState.VERIFYING, e2eeKeyBound = null, provenanceState = null, hasSigningAddress = false)
        })
        assertEquals("verifying…", v.heroTitle)
        assertEquals("confirming this conversation runs inside glm-5.2's sealed hardware.", v.heroSubtitle)
        assertEquals(TrustChipMode.VERIFYING, v.chipMode)
        assertEquals("verifying…", v.chipCaption)
        assertEquals(listOf("msg", "sealed", "identity", "audit", "signed"), v.everydayClaims.map { it.id })
        assertEquals(TrustClaim.Status.PENDING, v.everydayClaims.first { it.id == "sealed" }.status)
        assertEquals(TrustClaim.Status.PENDING, v.everydayClaims.first { it.id == "identity" }.status)
        // While verifying, the signature node is present even with no signing address, and not yet green.
        val signed = v.everydayClaims.first { it.id == "signed" }
        assertEquals(TrustClaim.Status.PENDING, signed.status)
        assertEquals("checking each reply's signature", signed.title)
    }

    /**
     * 1.1.2 device review (Pixel, 81c12253, shot 02): near.ai unreachable, no record. The sheet said "could not verify" while the
     * sealed step still spun "sealing this chat to … / locking it to …'s enclave key…". A fetch that ended has nothing in flight:
     * the step is the soft couldn't-check (ALERT), in the expert chain's own approved words for a missing key (TrustChain.expert).
     */
    @Test fun aFailedFetchNeverLeavesTheSealedStepSpinning() {
        val v = TrustVerdict.make(input {
            copy(attestationState = AttestationState.DEGRADED, requiresConfirmation = true, e2eeKeyBound = null, provenanceState = null,
                hasSigningAddress = false, auditState = null, e2eeDegradedReason = "couldn't reach the attestation server.")
        })
        val sealed = v.everydayLadder.first { it.id == "sealed" }
        assertEquals(TrustClaim.Status.ALERT, sealed.status)
        assertEquals("couldn't lock this chat", sealed.title)
        assertEquals("the header's own cause", "couldn't reach the attestation server.", sealed.detail)
        assertFalse("nothing in the ladder is still checking", v.everydayLadder.any { it.status == TrustClaim.Status.PENDING })
        // still verifying: the step is in progress, as before
        val verifying = TrustVerdict.make(input { copy(attestationState = AttestationState.VERIFYING, e2eeKeyBound = null) })
        assertEquals(TrustClaim.Status.PENDING, verifying.everydayClaims.first { it.id == "sealed" }.status)
    }

    @Test fun selfHostedAndPlainCloudChips() {
        val self = TrustVerdict.make(input { copy(attestationState = AttestationState.NONE, isSelfHosted = true) })
        assertEquals(TrustChipMode.SELF_HOSTED, self.chipMode)
        assertEquals("on your own machine", self.chipCaption)
        val none = TrustVerdict.make(input { copy(attestationState = AttestationState.NONE) })
        assertEquals(TrustChipMode.NONE, none.chipMode)
        assertEquals("", none.chipCaption)
    }

    @Test fun hardFailureWinsOverMismatchAndCarriesTheDegradeReason() {
        val v = TrustVerdict.make(input {
            copy(attestationState = AttestationState.OK, mismatchedResponseCount = 2, requiresConfirmation = true,
                degradeIsHardFailure = true, e2eeDegradedReason = "the enclave's key changed.")
        })
        assertEquals(TrustChipMode.HARD_BLOCK, v.chipMode)
        assertEquals("sending is blocked. the enclave's key changed.", v.heroSubtitle)
        val soft = TrustVerdict.make(input { copy(attestationState = AttestationState.DEGRADED, requiresConfirmation = true) })
        assertEquals("nothing is sent without your confirmation. end-to-end encryption isn't established.", soft.heroSubtitle)
    }

    // ---- the paused header's last sentence, per state (1.2.2) -----------------------------------------------------------------
    // The 1.2.2 device run: sending was paused because a check couldn't finish, the question offered only "retry check" and
    // "don't send", and the header still said "nothing is sent without your confirmation". There was nothing to confirm.

    private fun paused(check: FailedCheck?, line: String, sendOffered: Boolean, hard: Boolean = false, framing: BlockFraming? = null) = TrustVerdict.make(input {
        copy(attestationState = AttestationState.DEGRADED, requiresConfirmation = true, degradeIsHardFailure = hard, e2eeDegradedReason = line,
            failure = check?.let { CheckFailure(it, line) }, sendOffered = sendOffered, blockFraming = framing)
    })

    private val unfinished = setOf(FailedCheck.NEAR_UNREACHABLE, FailedCheck.NODE_REFUSED, FailedCheck.NODE_MISROUTED, FailedCheck.LIST_NOT_LOADED, FailedCheck.CHECK_UNFINISHED)

    /** Which checks count as never having come to an answer: these five, and no check that ran and found something. */
    @Test fun theUnfinishedChecksAreTheFiveThatNeverCameToAnAnswer() {
        assertEquals(unfinished, FailedCheck.entries.filter { it.unfinished }.toSet())
    }

    /** Paused because a check never came to an answer, with no send on offer: the send waits for the check, and the header says that. */
    @Test fun pausedOnAnUnfinishedCheckWithNoSendOfferedWaitsForTheCheck() {
        val v = paused(FailedCheck.CHECK_UNFINISHED, ListedEnclaveReason.AMD_UNREACHABLE, sendOffered = false)
        assertEquals("sending blocked", v.heroTitle)
        assertEquals("nothing is sent yet. ${ListedEnclaveReason.AMD_UNREACHABLE}", v.heroSubtitle)
        assertEquals("the gate itself is unchanged", TrustSendPolicy.CONFIRM, v.sendPolicy)
        // the read node that never answered (the kit's read-node-unreached rows): its everyday sentence, then the same wait
        assertEquals("nothing is sent yet. couldn't reach near.ai to check this model.",
            paused(FailedCheck.NEAR_UNREACHABLE, FailedCheck.UNREACHED_LINE, sendOffered = false).heroSubtitle)
        for (check in unfinished) {
            val line = "the gate's line for $check."
            assertEquals("$check", "${TrustVerdict.UNFINISHED_LEAD} ${CheckFailure(check, line).plain}", paused(check, line, sendOffered = false).heroSubtitle)
        }
    }

    /** The same kinds of check while the question does offer "send anyway": the confirmation is real, and the line stays. */
    @Test fun pausedOnAnUnfinishedCheckWithASendOfferedKeepsTheConfirmationLine() {
        val v = paused(FailedCheck.CHECK_UNFINISHED, ConfidentialSession.INTEL_UNREACHABLE, sendOffered = true)
        assertEquals("nothing is sent without your confirmation. ${ConfidentialSession.INTEL_UNREACHABLE}", v.heroSubtitle)
        for (check in unfinished) {
            val line = "the gate's line for $check."
            assertEquals("$check", "${TrustVerdict.PAUSED_LEAD} ${CheckFailure(check, line).plain}", paused(check, line, sendOffered = true).heroSubtitle)
        }
    }

    /**
     * Paused with no send on offer, whatever the check (2026-12-17; DRAFT wording pending the maintainer): the header says the
     * send waits for the check. Every kind of check, and a paused state that names none. Rewritten: it was
     * pausedOnAnyOtherCheckKeepsTheConfirmationLine, which kept "without your confirmation" for every check outside the five unfinished
     * ones even where the question had no row that sends (key rejected, no host, no key).
     */
    @Test fun pausedWithNoSendOfferedWaitsForTheCheckWhateverTheCheck() {
        for (check in FailedCheck.entries) {
            val line = "the gate's line for $check."
            assertEquals("$check", "nothing is sent yet. ${CheckFailure(check, line).plain}", paused(check, line, sendOffered = false).heroSubtitle)
        }
        val none = TrustVerdict.make(input { copy(attestationState = AttestationState.DEGRADED, requiresConfirmation = true, sendOffered = false) })
        assertEquals("nothing is sent yet. end-to-end encryption isn't established.", none.heroSubtitle)
    }

    /** Paused with a send on offer, whatever the check: the confirmation is real, and the line stays. */
    @Test fun pausedWithASendOfferedKeepsTheConfirmationLineWhateverTheCheck() {
        for (check in FailedCheck.entries) {
            val line = "the gate's line for $check."
            assertEquals("$check", "nothing is sent without your confirmation. ${CheckFailure(check, line).plain}", paused(check, line, sendOffered = true).heroSubtitle)
        }
        val none = TrustVerdict.make(input { copy(attestationState = AttestationState.DEGRADED, requiresConfirmation = true, sendOffered = true) })
        assertEquals("nothing is sent without your confirmation. end-to-end encryption isn't established.", none.heroSubtitle)
    }

    /** A block keeps its own line in every framing: an unfinished check under a hard block never reads as a wait. */
    @Test fun aBlockOnAnUnfinishedCheckKeepsTheBlocksLine() {
        val line = TrustScopeText.UnboundRunning.REASON; val said = "sending is blocked. ${line.removeSuffix(" sending is blocked.")}"
        assertEquals(said, paused(FailedCheck.CHECK_UNFINISHED, line, sendOffered = false, hard = true).heroSubtitle)
        assertEquals("$said ${TrustScopeText.UnboundRunning.HERO_TAIL}", paused(FailedCheck.CHECK_UNFINISHED, line, sendOffered = false, hard = true, framing = BlockFraming.UNCONFIRMED).heroSubtitle)
        assertEquals("$said ${TrustScopeText.UnboundRunning.CHECKING_HERO_TAIL}", paused(FailedCheck.CHECK_UNFINISHED, line, sendOffered = false, hard = true, framing = BlockFraming.CHECKING).heroSubtitle)
    }

    /**
     * iOS round 5 of (kit sendgate 0.9.13 `ask: cannotRecheck`; iOS TrustVerdict.heroSubtitle, E2EESendChoice.blockedCaption):
     * a known mismatch on a model near.ai no longer serves attested. The hero is the block's, its line is the kit's and nothing follows it
     * (the line already says sending is blocked and names the way out), and the chip carries the ask's title. Also with the state a
     * demoted model has: NONE.
     */
    @Test fun aBlockThatCannotBeCheckedAgainSaysItsLineAndNothingAfterIt() {
        val line = TrustScopeText.UnboundRunning.CANNOT_RECHECK_REASON
        val degraded = paused(FailedCheck.CHECK_UNFINISHED, line, sendOffered = false, hard = true, framing = BlockFraming.CANNOT_RECHECK)
        val demoted = TrustVerdict.make(input { copy(attestationState = AttestationState.NONE, requiresConfirmation = true, degradeIsHardFailure = true,
            e2eeDegradedReason = line, sendOffered = false, blockFraming = BlockFraming.CANNOT_RECHECK) })
        for (v in listOf(degraded, demoted)) {
            assertEquals("sending blocked", v.heroTitle)
            assertEquals("sending is blocked. ${line.replace(" sending is blocked.", "")}", v.heroSubtitle)
            assertTrue(v.heroSubtitle.endsWith("switch models to keep chatting."))
            assertEquals(TrustChipMode.HARD_BLOCK, v.chipMode)
            assertEquals("can't check this model again", v.chipCaption)
        }
    }

    @Test fun pluralMismatchAndQuantLabel() {
        val v = TrustVerdict.make(input { copy(mismatchedResponseCount = 3) })
        assertEquals("3 replies didn't check out", v.heroTitle)
        assertEquals("3 replies failed their signature check. your chat is still locked to glm-5.2.", v.heroSubtitle)
        assertEquals("one reply failed its signature check. your chat is still locked to glm-5.2.", TrustVerdict.make(input { copy(mismatchedResponseCount = 1) }).heroSubtitle)
        val q = TrustVerdict.make(input { copy(quant = "fp8") })
        assertEquals("encrypted to glm-5.2's enclave key · fp8", q.heroTitle)
    }

    /** iOS (the maintainer 2026-11-20): the quant follows the model's enclave key ("GLM-5.1 · AWQ's enclave key" read as the quant's key). */
    @Test fun theQuantFollowsTheModelsEnclaveKey() {
        fun make(mutate: TrustVerdict.Input.() -> TrustVerdict.Input) = TrustVerdict.make(input { copy(modelName = "GLM-5.1").mutate() })
        assertEquals("encrypted to GLM-5.1's enclave key · AWQ", make { copy(quant = "AWQ") }.heroTitle)
        assertEquals("encrypted to GLM-5.1's enclave key", make { this }.heroTitle)
        // Subtitle and sealed row name the model only, with or without a quant.
        for (quant in listOf(null, "AWQ")) {
            val v = make { copy(quant = quant) }
            assertEquals("locked to GLM-5.1's key. near.ai's key service picks which secure enclaves get it.", v.heroSubtitle)
            assertEquals("locked to GLM-5.1's key", v.everydayClaims.first { it.id == "sealed" }.title)
        }
        // 1.1.2: the headline speaks for hardware and key only, so an unreviewed build keeps the enclave-key title.
        assertEquals("encrypted to GLM-5.1's enclave key · AWQ", make { copy(quant = "AWQ", auditState = null) }.heroTitle)
        // A COMPROMISABLE review keeps today's warning: no enclave-key tail.
        assertEquals("encrypted to GLM-5.1 · AWQ", make { copy(quant = "AWQ", auditState = EverydayAuditState.REVIEWED_WITH_CAVEAT) }.heroTitle)
    }

    @Test fun failedClaimsCarryTheirDetail() {
        val v = TrustVerdict.make(input {
            copy(e2eeKeyBound = false, provenanceState = StepState.STUCK, provenanceDetail = "digest mismatch",
                responseSigState = StepState.STUCK, quantDrift = true, auditState = EverydayAuditState.INCOMPLETE)
        })
        val byId = v.everydayClaims.associateBy { it.id }
        assertEquals(TrustClaim.Status.FAIL, byId.getValue("sealed").status)
        assertEquals("nothing was sent. your phone couldn't confirm glm-5.2's key.", byId.getValue("sealed").detail)
        assertEquals(TrustClaim.Status.FAIL, byId.getValue("identity").status)
        //  (Android leads; iOS port pending (1.2.2)): the everyday step says the one not-traced sentence; the image and the reason stay in the expert chain
        assertEquals(FailedCheck.CODE_NOT_TRACED, byId.getValue("identity").detail)
        assertEquals(TrustClaim.Status.INFO, byId.getValue("audit").status)
        assertEquals(TrustClaim.Status.INFO, byId.getValue("drift").status)
        assertEquals(TrustClaim.Status.FAIL, byId.getValue("signed").status)
        assertEquals("a reply didn't come back signed", byId.getValue("signed").title)
        // The reviewed audit claim jumps to the proof; the incomplete one has nowhere to jump.
        assertNull(byId.getValue("audit").jumpTarget)
        assertEquals("known code", TrustVerdict.make(input()).everydayClaims.first { it.id == "audit" }.jumpTarget)
    }

    @Test fun noAuditStateMeansNoAuditClaimAndNoSignatureNodeWithoutAnAddress() {
        val v = TrustVerdict.make(input { copy(auditState = null, hasSigningAddress = false) })
        assertEquals(listOf("msg", "sealed", "identity"), v.everydayClaims.map { it.id })
    }

    @Test fun verdictClassRawValuesMatchTheIndex() {
        assertEquals(AuditVerdictClass.QUALIFIED_PASS, AuditVerdictClass.fromRaw("qualified-pass"))
        assertEquals(AuditVerdictClass.PRIVATE_REVIEW, AuditVerdictClass.fromRaw("private"))
        assertNull(AuditVerdictClass.fromRaw("catastrophic"))
        assertEquals("qualified pass", AuditVerdictClass.QUALIFIED_PASS.label)
    }

    /** trust-audit-claim: the caveat's words, approved 2026-11-06. */
    @Test fun theCaveatClaimSaysWhatTheCatchIs() {
        val v = TrustVerdict.make(TrustVerdict.Input(attestationState = AttestationState.OK, modelName = "m", auditState = EverydayAuditState.REVIEWED_WITH_CAVEAT))
        val c = v.everydayClaims.first { it.id == "audit" }
        assertEquals(TrustClaim.Status.INFO, c.status)
        assertEquals("fable miniaudit done, with a catch", c.title)
        assertEquals("teemoon's AI-assisted fable miniaudit found nothing copying messages here. near.ai operators could still change the setup.", c.detail)
    }
}
