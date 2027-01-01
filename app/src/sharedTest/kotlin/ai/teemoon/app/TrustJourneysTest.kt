package ai.teemoon.app

import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrustJourneysTest : Journey() {
    /** An attesting place whose attestation is degraded: the first send ASKS, says nothing was sent, and "don't send" keeps the draft (iOS). */
    @Test fun theSendGateAsksWhenAttestationIsDegraded() {
        keyFile(".NEAR_AI_API_KEY", "uitest-near-key")
        launch(UiTestSeeding.EXTRA_PRESETS to "nearai", UiTestSeeding.EXTRA_ATTESTATION to "degraded")
        tapTag("chat.composer"); field(0).performTextInput("hello"); settle(300); tapTag("chat.send")
        waitUntil(15_000) { exists("retry check") }; golden("gate.ask")
        assertTrue("the question does not say nothing was sent", exists(E2EESendChoice.UNAVAILABLE_MESSAGE))
        assertTrue("the gate offers no way out", exists("don't send"))
        tap("don't send")
        waitUntil(5_000) { !exists("retry check") }
        assertTrue("don't send sent", !tagExists("chat.stop"))
        assertTrue("don't send lost the draft", compose.onAllNodes(hasText("hello")).fetchSemanticsNodes().isNotEmpty())
    }
    /**
     * Re-verify on the send question (iOS retryE2EEAndGenerate, fb0fff68):
     * the check runs again and, still degraded, the question comes back — the message is not dropped by a re-verify, and
     * "don't send" then keeps the draft. It used to close the alert and leave nothing to answer.
     */
    @Test fun reverifyBringsTheSendQuestionBack() {
        keyFile(".NEAR_AI_API_KEY", "uitest-near-key")
        launch(UiTestSeeding.EXTRA_PRESETS to "nearai", UiTestSeeding.EXTRA_ATTESTATION to "degraded")
        tapTag("chat.composer"); field(0).performTextInput("hello"); settle(300); tapTag("chat.send")
        waitUntil(15_000) { exists("retry check") }
        tap("retry check")
        waitUntil(15_000) { exists("retry check") }
        assertTrue("the question came back without its words", exists(E2EESendChoice.UNAVAILABLE_MESSAGE))
        assertTrue("a re-verify sent", !tagExists("chat.stop"))
        tap("don't send")
        waitUntil(5_000) { !exists("retry check") }
        assertTrue("the draft was lost", compose.onAllNodes(hasText("hello")).fetchSemanticsNodes().isNotEmpty())
    }
    /**
     * b253688a: a near.ai chat whose audits index carries an everyday incident raises the one-time sheet over the chat; "got
     * it" drops it and it does not come back on the next launch. The index is the committed one with near.ai's open record.
     */
    @Test fun anIncidentInTheAuditsIndexRaisesItsSheetOnceAndGotItDropsIt() {
        AuditsFixture.forgetSeenSheets(ctx)
        keyFile(".NEAR_AI_API_KEY", "uitest-near-key")
        launch(UiTestSeeding.EXTRA_PRESETS to "nearai", UiTestSeeding.EXTRA_ATTESTATION to "e2eeUnavailable", AuditsFixture.withIncident())
        waitUntil(15_000) { tagExists("incidentSheet.gotIt") }
        assertTrue("the sheet has no title", tagExists("incidentSheet.title"))
        tapTag("incidentSheet.gotIt"); waitUntil(5_000) { !tagExists("incidentSheet.gotIt") }
        launch(UiTestSeeding.EXTRA_PRESETS to "nearai", UiTestSeeding.EXTRA_ATTESTATION to "e2eeUnavailable", AuditsFixture.withIncident())
        assertFalse("the sheet came back after got it", tagExists("incidentSheet.gotIt"))
        AuditsFixture.forgetSeenSheets(ctx)
    }
    // protects: a hard failure says "sending blocked", and a send is refused outright with no way round it.
    @Test fun aHardFailureBlocksTheSend() {
        nearAI("hardFailure")
        waitUntil(15_000) { exists("sending blocked") }
        send("should-not-leave")
        // The trust chip's caption already reads "check failed, sending blocked": the question is a SECOND match (its
        // title), or the refusal card's "verification failed while preparing".
        waitUntil(5_000) { countOf("check failed") > 1 || countOf("sending blocked") > 1 }
        assertFalse("the hard block offered a way to send anyway", exists("send anyway"))
        assertFalse("a send went out under a hard block", tagExists("chat.stop"))
        // iOS: the hard block names its way out, and taking it keeps the draft.
        if (countOf("check failed") > 1) {
            assertTrue("the hard block has no visible way out", exists("don't send"))
            tap("don't send")
            assertTrue("don't send lost the draft", compose.onAllNodes(hasText("should-not-leave")).fetchSemanticsNodes().isNotEmpty())
        }
    }
    /**
     * E3 (testE2EEUnavailableRefusalShowsRetryAffordance): the verdict ALLOWS the send but no E2EE key ever arrived —
     * the refusal is an error that says nothing was sent, never a plaintext send, and its retry refuses again.
     */
    @Test fun anUnavailableE2EEKeyRefusesTheSendAndSaysNothingWasSent() {
        nearAI("e2eeUnavailable")
        waitUntil(15_000) { tagExists("chat.titleBlock") || exists("near.ai") }
        assertFalse("the seeded verdict must allow the send: the title says blocked", exists("sending blocked"))
        send("seal-me-or-refuse")
        // the refusal comes when the app's own wait for the key runs out — 15 s (ConfidentialSession.e2eeKey) — so a
        // 15 s wait here left the test under a second; red now and then in long full runs (2026-10-13/14)
        waitUntil(25_000) { exists("nothing was sent") }
        assertFalse("a refused turn started generating", tagExists("chat.stop"))
        if (tagExists("chat.retry")) {
            tapTag("chat.retry")
            // the retry waits out the same 15 s for the key; should it still time out, the screen is the evidence
            // (pulled from files/e3-retry.png)
            runCatching { waitUntil(25_000) { exists("nothing was sent") } }.onFailure {
                InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { b ->
                    File(ctx.getExternalFilesDir(null), "e3-retry.png").outputStream().use { o -> b.compress(Bitmap.CompressFormat.PNG, 100, o) } }
                throw it
            }
            assertFalse("the retry sent in plaintext", tagExists("chat.stop"))
        }
    }
    /** E4 (testMismatchCaptionDoesNotBlockSend): one reply that didn't check out is said, and sending still works. */
    @Test fun aMismatchIsSaidAndSendingStillWorks() {
        launch(*local(UiTestSeeding.EXTRA_ATTESTATION to "mismatch"))
        waitUntil(15_000) { exists("check out") }
        send("still-send"); waitForReply()
    }
    /** E4 (testReplyDidntCheckOutOpensEverydaySheet): on near.ai the title's caption opens the sheet, which explains it. */
    @Test fun theMismatchCaptionOpensTheSheetThatExplainsIt() {
        nearAI("mismatch")
        waitUntil(15_000) { exists("check out") }
        tapTag("chat.titleBlock")
        waitUntil(10_000) { exists("who can read this?") }
        assertTrue("the sheet does not say a reply didn't check out", countOf("check out") >= 2)   // the title's caption, and the sheet's own
    }
    /**
     * E1: degraded — the first send asks, and the ask offers no send at all: an attested near.ai model with no verified
     * enclave key can never send (sendgate 0.9.3, a3dd736e), so the ask is retry
     * verification or don't send, never "send without encryption" (that stays only on the tier-downgrade ask). Until
     * 0.9.3 this journey pressed "send without encryption" and watched the turn leave.
     */
    @Test fun theDegradedGateOffersNoUnencryptedSend() {
        keyFile(".NEAR_AI_API_KEY", "uitest-near-key")
        launch(UiTestSeeding.EXTRA_PRESETS to "nearai", UiTestSeeding.EXTRA_ATTESTATION to "degraded")
        tapTag("chat.composer"); field(0).performTextInput("hello anyway"); settle(300); tapTag("chat.send")
        waitUntil(15_000) { exists(E2EESendChoice.RetryVerification.label) }
        assertTrue("the ask has no way out", exists(E2EESendChoice.DontSend.label))
        assertFalse("the degraded ask offers to send without encryption", exists(E2EESendChoice.SendAnyway(stillEncrypted = false).label))
        assertFalse("the degraded ask offers a send", exists(E2EESendChoice.SendSealedUnconfirmed.label))
        settle(1_000)
        assertTrue("a turn left while the question was up", !tagExists("chat.stop") && !tagExists("chat.error"))
    }
    /** E9: a self-hosted place's trust sheet is the honest "on your own machine" view — no everyday/expert rung picker. */
    @Test fun aHomeServersSheetSaysOnYourOwnMachineWithNoRungs() {
        launch(*local())
        tapTag("chat.titleBlock")
        waitUntil(10_000) { countOf("on your own machine") >= 2 }
        assertFalse("a self-hosted sheet offers the expert rung", exists("expert"))
    }
    /**
     * E8 (testAddingAKeyFlipsTheEncryptedModelCTAWithoutReopeningTheSheet): a near.ai setup with no key stored and
     * nothing to attest draws the sheet's none branch, whose last button offers the key form. The form opens OVER the
     * sheet; once the key is saved the sheet is still there and the button says "switch" — no reopening.
     */
    @Test fun theEncryptedModelOfferBecomesASwitchOnceANearAIKeyIsAdded() {
        File(File(ctx.filesDir, UiTestSeeding.KEY_DIR).apply { mkdirs() }, ".NEAR_AI_API_KEY").let { f -> if (f !in replacedKeys) replacedKeys[f] = f.takeIf { it.isFile }?.readText(); f.delete() }
        launch(UiTestSeeding.EXTRA_PRESETS to "nearai", UiTestSeeding.EXTRA_ATTESTATION to "none", UiTestSeeding.EXTRA_NEAR_KEY_CHECK to 200)
        tapTag("chat.titleBlock")
        waitUntil(10_000) { tagExists("trust.encryptedModelCTA") }
        assertTrue("a keyless near.ai setup should be offered the key form", exists("end-to-end encryption is available on near.ai"))
        compose.onAllNodesWithTag("trust.encryptedModelCTA")[0].let { runCatching { it.performScrollTo() }; it.performClick() }; settle(600)
        waitUntil(10_000) { tagExists("provider.save") && compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size >= 3 }
        sheetField(0).performTextInput("uitest-near-key"); settle(400)
        // by tag: a sheet page's body precedes its pinned bar in the tree (SheetHeaderScaffold, 1f849b08), and with a key
        // typed the edit form's footer "clears the key and keeps the setup — save to apply." was the first "save"
        tapTag("provider.save")
        waitUntil(15_000) { exists("switch to an end-to-end encrypted model on near.ai") }
        assertTrue("the sheet did not stay up under the form", exists("who can read this?"))
        assertFalse("the key form is still offered after a key was saved", exists("end-to-end encryption is available on near.ai"))
    }
    /**
     * iOS (ProductE2ETests.testSwitchingFromAVerifyingAttestedSessionToALocalProviderSends). NVIDIA on the dev
     * build, 2026-09-12: after a near.ai session whose verifier was still running, every send on a plain-TLS provider
     * was refused with "Verification is still running, so nothing was sent". The provider smokes never see this — they
     * bypass the gate. This is the sequence a user does constantly: verify on near.ai, switch, send. Offline: the near.ai
     * session is seeded verifying with a TLS verifier that never answers, and the local setup is the fake server.
     */
    @Test fun switchingFromAVerifyingAttestedSessionToALocalProviderSends() {
        keyFile(".NEAR_AI_API_KEY", "uitest-near-key")
        launch(UiTestSeeding.EXTRA_PRESETS to "nearai", UiTestSeeding.EXTRA_ATTESTATION to "verifyingPending",
            UiTestSeeding.EXTRA_ALSO_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model")
        // Still VERIFYING either way: with no first record, the 8 s verifier timer (VerifierTimeout, TrustLadderView)
        // turns the label to "can't reach verifier" — a slower launch on the Pixel crossed it before this line.
        val onScreen = compose.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes()
            .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString { t -> t.text } }.joinToString(" | ").take(600)
        assertTrue("precondition: the near.ai session is verifying — on screen: $onScreen", exists("verifying") || exists("can\u2019t reach verifier"))
        // Switch to the local setup through the Where sheet.
        tapTag("chat.whereChip"); tap("fake-model")
        waitUntil(10_000) { tagExists("chat.composer") && exists("fake-model") }
        send("after-switch"); waitForReply()
        assertFalse("a plain-TLS send after an attested session must not raise the error surface", tagExists("chat.error"))
        assertFalse("no refusal on a plain-TLS send", exists("Verification is still running"))
    }
    /**
     * E5: in every trust state the title opens the sheet; where it has rungs, everyday and expert each scroll to their
     * LAST line — nothing stranded under the bottom edge (a sheet whose end sat under the home bar shipped once).
     */
    @Test fun theTitleOpensTheLadderInEveryStateAndEachRungScrollsToItsEnd() {
        val dm = ctx.resources.displayMetrics
        val bottomLimit = dm.heightPixels - homeBarDp * dm.density
        fun lastTextBottom(): Float = compose.onAllNodes(hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
            .filter { it.boundsInRoot.height > 0 && it.boundsInRoot.top < dm.heightPixels }.maxOfOrNull { it.boundsInRoot.bottom } ?: 0f
        // to the END: the expert rung carries the live audit findings and runs to many screens — swipe until the
        // bottom-most line stops changing (a fixed count stopped short on iOS)
        fun bottomLine(): String = compose.onAllNodes(hasText("", substring = true), useUnmergedTree = true).fetchSemanticsNodes()
            .filter { it.boundsInRoot.height > 0 && it.boundsInRoot.top < dm.heightPixels }.maxByOrNull { it.boundsInRoot.bottom }
            ?.let { n -> "${n.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.joinToString { it.text }}@${n.boundsInRoot.bottom}" } ?: ""
        // Swipes run down the sheet's left margin, outside the content's 20dp inset: from mid-screen they landed on the
        // expert rung's verify-script box, which scrolls on its own, so the SCRIPT scrolled and the page stopped with
        // the box running off the bottom — a red that came and went with a few pixels of layout (2026-10-13).
        val gutterX = 14 * dm.density
        fun scrollToEnd() {
            var previous = ""
            for (i in 0 until 40) {
                compose.onRoot().performTouchInput { swipe(start = androidx.compose.ui.geometry.Offset(gutterX, height * 0.85f),
                    end = androidx.compose.ui.geometry.Offset(gutterX, height * 0.25f), durationMillis = 200) }; settle(300)
                val now = bottomLine(); if (now == previous) break; previous = now
            }
            settle(600)
        }
        for (state in listOf("ok", "verifying", "hardFailure", "mismatch", "none", "degraded")) {
            nearAI(state)
            tapTag("chat.titleBlock")
            waitUntil(10_000) { exists("who can read this?") || exists("nothing leaves") || exists("not end-to-end") || exists("verif") }
            val rungs = if (exists("expert")) listOf("everyday", "expert") else listOf(null)
            for (rung in rungs) {
                rung?.let { tapLast(it) }
                scrollToEnd()
                val bottom = lastTextBottom()
                assertTrue("$state/${rung ?: "sheet"}: the last line ends at $bottom, under the bottom edge ($bottomLimit)", bottom <= bottomLimit)
            }
            tapClose()
        }
    }
}
