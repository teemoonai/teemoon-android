// ports: teemoonTests/SendChoicesTests.swift (iOS v1.3.0; 1.1.2: no provenance choices, questions or pending kind; thePendingAndListAsks)
// ports: teemoonTests/SendChoicesTests.swift (iOS v1.3.0)
//
// The E2EE send confirmation and the mobile-data question are action sheets (2026-10-25: HIG puts choices in an
// action sheet, not an alert; Android draws them as bottom sheets). Same order on both platforms, the way out last; a
// hard break never offers send. 2026-10-30 (the maintainer, via review): on iOS 26.5 the E2EE sheet is a popover and iOS hid its
// role-.cancel button, leaving an unlabelled tap outside as the only safe exit. It now ends in a plain "don't send"
// that keeps the draft, "send without encryption" is red, and the soft-degrade body is the maintainer's text, exact.
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendChoicesTest {
    @Test fun theE2EEQuestionKeepsItsOrderAndNeverOffersSendOnAHardBreak() {
        val hard = E2EEAsk.make(hardFailure = true, pendingAsk = null, softButSealed = false, cause = "x")
        assertEquals(listOf("retry check", "don't send"), hard.choices.map { it.label })
    }

    /**
     * The maintainer, 2026-12-04 ("Remove it"; iOS theNoKeyAskOffersNoPlainSend): an attested near.ai model with no verified enclave key can never
     * send (mustRefuseUnsealedSend), so its ask offers retry check or don't send, like the list-failed ask. Its title and body are unchanged.
     */
    @Test fun theNoKeyAskOffersNoPlainSend() {
        val ask = E2EEAsk.make(hardFailure = false, pendingAsk = null, softButSealed = false, cause = "couldn't reach the attestation server.")
        assertEquals("couldn't lock this message", ask.title)
        assertEquals("teemoon couldn't lock this message to the model's key. nothing was sent.", ask.message)
        assertEquals(listOf(E2EESendChoice.RetryVerification, E2EESendChoice.DontSend), ask.choices)
        assertEquals(listOf("retry check", "don't send"), ask.choices.map { it.label })
    }

    /** Only "send without encryption" is red; the tier-downgrade ask is the one that still offers it. */
    @Test fun onlySendingUnsealedIsRed() {
        assertTrue(E2EESendChoice.SendAnyway(stillEncrypted = false).isDestructive)
        val others = listOf(E2EESendChoice.RetryVerification, E2EESendChoice.DontSend, E2EESendChoice.SendSealedUnconfirmed, E2EESendChoice.Wait, E2EESendChoice.FixKey)
        assertTrue(others.none { it.isDestructive })
    }

    @Test fun theE2EEQuestionSaysNothingWasSent() {
        assertEquals("teemoon couldn't lock this message to the model's key. nothing was sent.",
            E2EESendChoice.message(hardFailure = false, cause = "couldn't reach the attestation server."))
        assertTrue(E2EESendChoice.message(hardFailure = true, cause = "the hardware quote failed Intel DCAP verification.")
            .startsWith("the hardware quote failed Intel DCAP verification. the secure enclave may have been tampered with"))
    }

    @Test fun theMobileDataQuestionKeepsItsOrder() {
        assertEquals(listOf("download now", "wait for wi-fi", "not now"), CellularDownloadChoice.entries.map { it.label })
    }

    /** 1.1.2 (iOS thePendingAndListAsks): only the hardware kind is pending; a failed list outranks every soft ask and never offers a send. */
    @Test fun thePendingAndListAsks() {
        fun ask(pending: ai.teemoon.confidential.ConfidentialSession.PendingKind? = null, soft: Boolean = true, hard: Boolean = false, list: Boolean = false) =
            E2EEAsk.make(hardFailure = hard, pendingAsk = pending, softButSealed = soft, cause = null, enclaveListFailed = list)
        val hw = ai.teemoon.confidential.ConfidentialSession.PendingKind.HARDWARE
        org.junit.Assert.assertEquals("still checking near.ai's hardware", ask(pending = hw).title)
        org.junit.Assert.assertEquals(listOf("send anyway", "wait"), ask(pending = hw).choices.map { it.label })
        org.junit.Assert.assertEquals("a soft seal-holding state keeps its question", "still checking near.ai's hardware", ask().title)
        org.junit.Assert.assertEquals("check failed, sending blocked", ask(pending = hw, hard = true).title)
        org.junit.Assert.assertEquals(listOf(E2EESendChoice.RetryVerification, E2EESendChoice.DontSend), ask(pending = hw, list = true).choices)
        org.junit.Assert.assertEquals(E2EESendChoice.LIST_FAILED_TITLE, ask(list = true).title)
    }
}

/**
 * near.ai's tier list never came within the deadline (iOS verify-deadline, 2026-11-14, DRAFT words): the send asks
 * "couldn't check near.ai's hardware", the body is the tier reason, and the way out is "don't send" — no "wait",
 * since nothing reloads the list. "still checking" stays only while a check is pending.
 */
class TierGaveUpAskTest {
    @Test fun aGivenUpTierAsksItsOwnQuestionWithoutWait() {
        val ask = E2EEAsk.make(hardFailure = false, pendingAsk = null, softButSealed = true,
            cause = ai.teemoon.confidential.ConfidentialSession.TIER_REASON, tierGaveUp = true)
        org.junit.Assert.assertEquals("couldn't check near.ai's hardware", ask.title)
        org.junit.Assert.assertEquals("near.ai's model list didn't load, so teemoon couldn't confirm this model runs on its own hardware.", ask.message)
        org.junit.Assert.assertEquals(listOf("send anyway", "don't send"), ask.choices.map { it.label })
    }

    /**
     * 1.1.1 audit integ read, item 6 (iOS SendChoices.swift (iOS v1.3.0) E2EEAsk.make), as 1.1.2 orders it (iOS): the gate test that pins
     * which ask wins when several conditions hold at once. The failed list FIRST (nothing may send), THEN tier-unchecked (needs softButSealed and
     * no pending ask), THEN still-checking, else the hard/unavailable sheet. tierGaveUp is Android's deadlinePassed.
     */
    @Test fun theAskChosenWhenSeveralConditionsHoldAtOnce() {
        fun ask(softButSealed: Boolean = false, tier: Boolean = false, listFailed: Boolean = false, pending: ai.teemoon.confidential.ConfidentialSession.PendingKind? = null) =
            E2EEAsk.make(hardFailure = false, pendingAsk = pending, softButSealed = softButSealed, cause = null, tierGaveUp = tier, enclaveListFailed = listFailed).title
        val tierTitle = E2EEAsk.TIER_GAVE_UP_TITLE
        // the failed list outranks the tier ask
        org.junit.Assert.assertEquals(E2EESendChoice.LIST_FAILED_TITLE, ask(softButSealed = true, tier = true, listFailed = true))
        org.junit.Assert.assertEquals(tierTitle, ask(softButSealed = true, tier = true))
        // it needs softButSealed: without it the sheet is the unavailable one
        org.junit.Assert.assertEquals(E2EESendChoice.LIST_FAILED_TITLE, ask(tier = true, listFailed = true))
        org.junit.Assert.assertEquals("couldn't lock this message", ask(tier = true))
        // a pending hardware check outranks the tier ask
        org.junit.Assert.assertEquals(E2EESendChoice.STILL_CHECKING_TITLE, ask(softButSealed = true, tier = true,
            pending = ai.teemoon.confidential.ConfidentialSession.PendingKind.HARDWARE))
    }

    @Test fun aGenuinelyPendingCheckStillAsksStillChecking() {
        val ask = E2EEAsk.make(hardFailure = false, pendingAsk = ai.teemoon.confidential.ConfidentialSession.PendingKind.HARDWARE,
            softButSealed = true, cause = null, tierGaveUp = true)
        org.junit.Assert.assertEquals(E2EESendChoice.STILL_CHECKING_TITLE, ask.title)
    }

    @Test fun aHardBreakStillWinsOverTheTier() {
        val ask = E2EEAsk.make(hardFailure = true, pendingAsk = null, softButSealed = false,
            cause = "the model's hardware attestation failed verification.", tierGaveUp = true)
        org.junit.Assert.assertEquals("check failed, sending blocked", ask.title)
    }

    /** Rule 7 (1.2.0; approved 2026-11-18, card gateway-no-evidence-ask v2): the sheet is [send anyway | don't send], never "send unencrypted". */
    @Test fun theNoGatewayEvidenceSheetIsSendAnywayThenDontSend() {
        val ask = E2EEAsk.gatewayUnchecked(ai.teemoon.confidential.TierDowngradeAsk(
            ai.teemoon.confidential.GatewayNoEvidence.TITLE, ai.teemoon.confidential.GatewayNoEvidence.MESSAGE))
        assertEquals("couldn't check near.ai's gateway", ask.title)
        assertEquals(listOf("send anyway", "don't send"), ask.choices.map { it.label })
        assertEquals(listOf(false, false), ask.choices.map { it.isDestructive })
    }

    /** The trust snapshot shows rule 7's sheet, in the session's words, when the gateway gave no evidence. */
    @Test fun theSnapshotAsksRuleSevenWhenTheGatewayGaveNoEvidence() {
        val t = SendGateFixtures.snapshot(SendGateFixtures.gatewayNone)
        assertEquals(ai.teemoon.confidential.GatewayNoEvidence.TITLE, t.alertTitle)
        assertEquals(ai.teemoon.confidential.GatewayNoEvidence.MESSAGE, t.alertMessage)
        assertEquals(listOf("send anyway", "don't send"), t.sendChoices.map { it.label })
    }

    /** Item 1 (iOS TierDowngradeTests (iOS v1.3.0)): the downgrade sheet is [send without encryption (red) | don't send], in the approved words. */
    @Test fun theTierDowngradeSheetIsSendWithoutEncryptionThenDontSend() {
        val ask = E2EEAsk.tierDowngrade(ai.teemoon.confidential.TierDowngradeAsk(
            ai.teemoon.confidential.TierDowngrade.title("glm 5.3"), ai.teemoon.confidential.TierDowngrade.message("glm 5.3")))
        assertEquals("glm 5.3 isn't end-to-end encrypted anymore", ask.title)
        assertEquals(listOf("send without encryption", "don't send"), ask.choices.map { it.label })
        assertEquals(listOf(true, false), ask.choices.map { it.isDestructive })
    }

    /** protects: once no check is out, the question says how they ended and offers what the gate allows there, with nothing left to wait for (2026-12-24, kit 0.9.14 endedAskRule). */
    @Test fun aQuestionPastItsChecksSaysTheirEnd() {
        val hw = ai.teemoon.confidential.ConfidentialSession.PendingKind.HARDWARE
        fun ask(pending: ai.teemoon.confidential.ConfidentialSession.PendingKind?, ended: Boolean) =
            E2EEAsk.make(hardFailure = false, pendingAsk = pending, softButSealed = true, cause = "teemoon couldn't finish NVIDIA's GPU check.", checksEnded = ended)
        assertEquals(E2EESendChoice.STILL_CHECKING_TITLE, ask(hw, false).title); assertEquals(E2EESendChoice.STILL_CHECKING_TITLE, ask(null, false).title)
        val ask = ask(null, true)
        assertEquals(ask, E2EEAsk.ended("teemoon couldn't finish NVIDIA's GPU check."))
        assertEquals("couldn't check near.ai's hardware", ask.title)
        assertEquals("teemoon couldn't finish NVIDIA's GPU check. if you send now, your message is locked to the model's key, but the hardware behind that key isn't confirmed.", ask.message)
        assertEquals(listOf("send anyway", "don't send"), ask.choices.map { it.label })
    }

    /** protects: a new install whose ask for near.ai's list of addresses got no answer says so, on the title, the question and the lock page, and offers no send (2026-12-24). */
    @Test fun aSilentAddressListSaysSo() = kotlinx.coroutines.test.runTest {
        val near = ai.teemoon.providers.Provider(id = "p-near", name = "near.ai", endpoint = "https://completions.near.ai/v1", model = "zai-org/GLM-5.1-FP8")
        val s = ai.teemoon.confidential.ConfidentialSession(backgroundScope, { near }, credentialFor = { "" }, services = ai.teemoon.confidential.ConfidentialSession.Services(
            directBase = { null }, directoryUnreached = { true }, tierDeadlineMs = null, fetchRecord = { _, _, _, _, _ -> kotlinx.coroutines.awaitCancellation() }),
            sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        s.refreshAttestation(); testScheduler.runCurrent()
        val page = trustSnapshot(s, near)
        assertEquals("couldn't finish the check", page.alertTitle); assertEquals(page.alertTitle, page.chip.label)
        assertEquals("near.ai's address list didn't answer, so teemoon couldn't reach this model's secure enclave. nothing is sent until the check finishes. retry to check again.", page.alertMessage)
        assertEquals(listOf("retry check", "don't send"), page.sendChoices.map { it.label })
        assertTrue(page.verdict.heroSubtitle, page.verdict.heroSubtitle.startsWith("nothing is sent yet. near.ai's address list didn't answer"))
        s.clearDerivedState(resetCounts = true)
    }

    /**
     * protects: the address list's question is up and the list is asked for again, by a return to the app or by the question's own retry (2026-12-24; the shared row): with no
     * record yet it says "still checking" and offers no send. It said "end-to-end encryption unavailable" until the answer came. Once the ask fails, the failure's words are back.
     */
    @Test fun theQuestionSaysStillCheckingWhileThereIsNoRecordYet() = kotlinx.coroutines.test.runTest {
        val near = ai.teemoon.providers.Provider(id = "p-near", name = "near.ai", endpoint = "https://completions.near.ai/v1", model = "zai-org/GLM-5.1-FP8")
        for (by in listOf("a return to the app", "retry check")) {
            var open = kotlinx.coroutines.CompletableDeferred(Unit); var asked = 0
            val s = ai.teemoon.confidential.ConfidentialSession(backgroundScope, { near }, credentialFor = { "" }, services = ai.teemoon.confidential.ConfidentialSession.Services(
                directBase = { null }, directoryUnreached = { true }, askDirectoryNow = { asked++; open.await() }, tierDeadlineMs = null, fetchRecord = { _, _, _, _, _ -> kotlinx.coroutines.awaitCancellation() }),
                sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
            s.refreshAttestation(); testScheduler.runCurrent()
            assertEquals("precondition", "couldn't finish the check", trustSnapshot(s, near).alertTitle)
            open = kotlinx.coroutines.CompletableDeferred(); val before = asked
            fun again() { if (by == "retry check") s.retryVerification() else s.refreshOnReturn(); testScheduler.runCurrent() }
            again()
            assertEquals("$by: asked again", before + 1, asked); assertTrue(by, s.attestation == null && s.noRecordYet)
            val page = trustSnapshot(s, near)
            assertEquals(by, ai.teemoon.confidential.SendGateLegs.noRecordYet, Triple(page.alertTitle, page.alertMessage, page.sendChoices.map { it.label }))
            assertFalse("$by: nothing sends, and nothing closes the question", page.checkedClean || page.sendChoices.any { it == E2EESendChoice.SendSealedUnconfirmed || it is E2EESendChoice.SendAnyway })
            s.retryVerification(); testScheduler.runCurrent()
            assertEquals("$by: the question's retry joins the check that runs", before + 1, asked)
            open.complete(Unit); testScheduler.runCurrent()
            assertEquals(by, "couldn't finish the check", trustSnapshot(s, near).alertTitle)
            s.clearDerivedState(resetCounts = true)
        }
    }

    /**
     * protects: a question over a chat whose check has ended green is taken down, whichever question it is (a block's stayed, 2026-12-24), and nothing else takes it down: one
     * raised as a check failed went with the next check's start, when the policy reads "allow" too, and a tap on send showed nothing.
     */
    @Test fun aQuestionGoesDownOnlyWhenItsCheckEndedGreen() {
        val asks = setOf(ai.teemoon.chat.SendPrep.CONFIRM_E2EE, ai.teemoon.chat.SendPrep.BLOCKED_E2EE)
        for (gate in ai.teemoon.chat.SendPrep.entries) for (clean in listOf(true, false)) for (askUp in listOf(true, false))
            assertEquals("$gate clean=$clean askUp=$askUp", gate in asks && clean && !askUp, questionIsOver(gate, clean, askUp))
        val preview = ai.teemoon.confidential.AttestationRecord.preview
        val near = ai.teemoon.providers.Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: ai.teemoon.providers.Provider.nearAI.model)
        val s = ai.teemoon.confidential.SendGateLegs.session()
        // a known tier: an unknown one is itself still being checked, and whether another test had told it decided this one
        ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf(near.model to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_OWN))
        assertTrue("green", trustSnapshot(s, near).checkedClean)
        s.gpuAttestation = ai.teemoon.confidential.NrasVerification.Inconclusive("unreachable")
        assertFalse("ended without confirming", trustSnapshot(s, near).checkedClean)
        s.attestation = null
        assertEquals("checking again", ai.teemoon.confidential.TrustSendPolicy.ALLOW, trustSnapshot(s, near).composerPolicy); assertFalse(trustSnapshot(s, near).checkedClean)
    }
}
