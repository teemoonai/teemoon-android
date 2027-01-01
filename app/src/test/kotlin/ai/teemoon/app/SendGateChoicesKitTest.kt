// ports: teemoonTests/SendGateRuleTests.swift (iOS v1.3.2; the vectors' `choices`, kit sendgate 0.9.3 askChoicesRule: checked against the ask the
// composer shows). iOS reads ChatViewModel.e2eeAsk; Android's is TrustSnapshot.sendChoices, which is E2EEAsk's choices (trustSnapshot).
// The two vectors that carry `choices` build the record fetch() leaves when the model leg gave no key (iOS keyAbsent).
// ports: teemoonTests/SendGateRuleTests.swift (iOS port pending (1.2.2); kit 0.9.9: the two unreached kinds' choices)
// ports: teemoonTests/SendGateRuleTests.swift (iOS v1.3.2; kit 0.9.5 outage/read-node-unreached: the direct GPU-node leg gave no report beside a
// loaded list; iOS ModelCandidatesTests.aReadNodeThatNeverAnsweredIsARetryNotUnlisted's ask lines, through the ask the composer shows)
// kit sendgate 0.9.10 (the iOS repo, an earlier commit): oneValueWordsABlockOnEverySurface, written from handoff/108/108-android.md (the Swift tests were not read here).
// kit sendgate 0.9.9 (the iOS repo, an earlier commit): the two unbound/ vectors that carry `choices` and `ask: unconfirmed`. Their session is the
// report and the fetcher's answers of UnboundRunningEvidence, read by the session through NearTrustScope.from(), never a scope set here.
// protects: one unbound-log rule on both platforms
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.NearSealedKey
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.ModelCandidates
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.UnboundRunningEvidence
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import ai.teemoon.confidential.SendGate
import org.junit.Test

class SendGateChoicesKitTest {
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    private val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/sendgate.json")!!.reader().readText()).jsonObject

    /** The kit's choice ids. */
    private fun id(c: E2EESendChoice) = when (c) {
        E2EESendChoice.RetryVerification -> "retryVerification"
        is E2EESendChoice.SendAnyway -> "sendAnyway"
        E2EESendChoice.DontSend -> "dontSend"
        E2EESendChoice.SendSealedUnconfirmed -> "sendSealedUnconfirmed"
        E2EESendChoice.Wait -> "wait"
        E2EESendChoice.FixKey -> "fixKey"
        // a held place's rows are signaturehold.json's, not this kit's
        E2EESendChoice.SignatureSend -> "signatureSend"
        E2EESendChoice.SignatureDontSend -> "signatureDontSend"
        E2EESendChoice.SignatureCheckAgain -> "signatureCheckAgain"
        E2EESendChoice.SignatureChangeModel -> "signatureChangeModel"
    }

    @Test fun everyVectorsChoicesAreTheAsksButtonsInOrder() {
        val withChoices = kit.getValue("vectors").jsonArray.map { it.jsonObject }.filter { "choices" in it }
        // kit 0.9.12: the two 0.9.3 vectors, 0.9.5's read-node-unreached, the stale-host cut's read-node-rejected-4xx and -misrouted (iOS port pending (1.2.2))
        // and the two unbound mismatches
        assertTrue("${withChoices.size} vectors with choices: the vendored kit is older than 0.9.14", withChoices.size >= 8)
        val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", "")
        for (v in withChoices) {
            val name = v.getValue("name").jsonPrimitive.content
            val change = v.getValue("change").jsonObject.mapValues { it.value.jsonPrimitive.content }
            // Unreached with its failure kind kept; the same record otherwise
            val failure = when (change["readInstance"]) {
                "unreached" -> ai.teemoon.confidential.GpuLegFailure.Unreachable; "unreachedRejected" -> ai.teemoon.confidential.GpuLegFailure.Rejected(403)
                "unreachedMisrouted" -> ai.teemoon.confidential.GpuLegFailure.Misrouted; else -> null }
            val unreached = change.size == 1 && failure != null
            // 0.9.14 endedAskRule: NVIDIA's check ended without an answer; the record itself is the verified one
            val ended = v["ask"]?.jsonPrimitive?.content == "notConfirmed"
            val evidence = UnboundRunningEvidence.of(change)
            check(ended && change == mapOf("nras" to "inconclusive") || evidence != null || unreached || change.keys.all { it == "modelKey" || it == "modelName" }) { "$name: change $change needs its builder here" }
            val p0 = AttestationRecord.preview
            // 0.9.5: the model key verified, near.ai's list loaded (every entry clean), and no report from the direct GPU-node leg
            val record = if (unreached) p0.copy(modelCandidates = ModelCandidates.Listed(List(3) { i ->
                    ModelCandidates.Enclave("i$i".toByteArray().joinToString("") { "%02x".format(it) }, "c$i", "a", null, null, ModelCandidates.Result.Clean) }),
                modelCandidatesListFailed = false, gpuNodeReport = null, gpuIntelQuote = null, gpuNodeFailure = failure, fetchedAt = java.time.Instant.now())
            else if (evidence != null || ended) p0.copy(fetchedAt = java.time.Instant.now())   // 0.9.9: the verified baseline; the report and the fetcher are the vector's
            else p0.copy(modelOSImageHash = null, sealedKey = null, modelQuoteVerification = null, modelIntelQuote = null,
                modelCandidates = null, modelCandidatesListFailed = false, fetchedAt = java.time.Instant.now())
            val p = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
            val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p }, services = ConfidentialSession.Services(skipLiveAttestation = true),
                sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
            s.attestation = record; s.lastRequestUsedE2EE = true
            val dcap = RecordDcapVerification(gateway = upToDate, model = upToDate, listed = if (unreached) List(3) { upToDate } else emptyList())
            s.gpuAttestation = if (ended) NrasVerification.Inconclusive("NVIDIA attestation service unreachable") else NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
            // plant, not run: this JVM may not be able to load ProvenanceService (see UnboundRunningEvidence.plant); the session's own fetch
            // pass over the same evidence is confidential UnboundRunningGateTest's
            if (evidence != null) evidence.plant(s, evidence.on(record), dcap) else s.dcapVerification = dcap
            val t = trustSnapshot(s, p)
            if (ended) {
                assertEquals("$name: the gate's class, not the words", "stillChecking" to TrustSendPolicy.CONFIRM, v.getValue("alert").jsonPrimitive.content to s.sendPolicy)
                assertEquals(name, "couldn't check near.ai's hardware", t.alertTitle)
                assertEquals(name, "${v.getValue("reasonLine").jsonPrimitive.content} if you send now, your message is locked to the model's key, but the hardware behind that key isn't confirmed.", t.alertMessage)
                assertEquals(name, v.getValue("choices").jsonArray.map { it.jsonPrimitive.content }, t.sendChoices.map(::id))
                continue
            }
            if (evidence != null) {
                // kit `ask: unconfirmed`: a blocked ask whose title and body never say "verification failed" or name tampering, with retry
                // verification and don't send only. The body opens with the vector's reason line.
                assertTrue("$name: the fetcher was asked", evidence.asked.isNotEmpty())
                assertEquals("$name: nothing is sent", TrustSendPolicy.BLOCK, s.sendPolicy)
                assertEquals("$name: the alert is the block's", "blocked", v.getValue("alert").jsonPrimitive.content)
                assertEquals("$name: a block, with no way to send anyway", true, s.degradeIsHardFailure)
                assertEquals("$name: the ask", "unconfirmed", v.getValue("ask").jsonPrimitive.content)
                for (text in listOf(t.alertTitle, t.alertMessage)) {
                    assertTrue("$name: the unconfirmed ask says verification failed: $text", !text.contains("verification failed", ignoreCase = true) && !text.contains("check failed"))
                    assertTrue("$name: the unconfirmed ask names tampering: $text", !text.contains("tamper", ignoreCase = true) && !text.contains("intercept", ignoreCase = true))
                }
                assertTrue("$name: the body opens with the reason line: ${t.alertMessage}", t.alertMessage.startsWith(v.getValue("reasonLine").jsonPrimitive.content))
                // the words are the session's, in one place (DRAFT until sets them): the title, and the reason line then the way to check again
                assertEquals(name, ai.teemoon.confidential.TrustScopeText.UnboundRunning.ASK_TITLE, t.alertTitle)
                assertEquals(name, ai.teemoon.confidential.TrustScopeText.UnboundRunning.ASK_MESSAGE, t.alertMessage)
                assertEquals(name, v.getValue("reasonLine").jsonPrimitive.content, t.e2eeDegradedReason)
                // round 3 (kit 0.9.10): the title chip and the hero read the same value as the ask, through the snapshot the screen draws
                assertEquals("$name: the title chip is the ask's title", t.alertTitle, t.chip.label)
                assertEquals("$name: the chip is still the block's", ai.teemoon.confidential.TrustChipMode.HARD_BLOCK, t.chip.mode)
                assertEquals("$name: the hero", "sending blocked", t.verdict.heroTitle)
                assertEquals("$name: the hero's line, what happens to the send first", "sending is blocked. ${t.alertMessage.replace(" sending is blocked.", "")}", t.verdict.heroSubtitle)
                assertEquals(name, v.getValue("choices").jsonArray.map { it.jsonPrimitive.content }, t.sendChoices.map(::id))
                continue
            }
            assertEquals("$name: the alert", v.getValue("alert").jsonPrimitive.content, "unavailable")
            assertEquals("couldn't lock this message", t.alertTitle)
            if (unreached) {
                assertEquals("$name: nothing is sent", TrustSendPolicy.BLOCK, s.sendPolicy)
                assertEquals("$name: never the tamper block", false, s.degradeIsHardFailure)
                assertEquals(name, E2EESendChoice.UNAVAILABLE_MESSAGE, t.alertMessage)
                assertEquals(name, v.getValue("reasonLine").jsonPrimitive.content, s.e2eeDegradedReason)
            }
            assertEquals(name, v.getValue("choices").jsonArray.map { it.jsonPrimitive.content }, t.sendChoices.map(::id))
        }
    }

    /**
     * protects: one unbound-log rule on both platforms: one value words a block on every surface (kit
     * sendgate 0.9.10 unboundCasesRule `ask`; the chip and the refusal after prepare said "verification failed" on an
     * unconfirmed block). For each `ask` the kit's unboundCases rows use: the ask's title is the title chip's caption, its body opens with
     * the kit's reason line, its buttons are retry check and don't send, and the hero's line, the refusal after prepare and the
     * trust sheet's recipe row agree with it. confidential SendGateRuleTest.everyUnboundCaseGivesItsPolicyAskTitleAndReason holds which
     * row gets which `ask`.
     */
    @Test fun oneValueWordsABlockOnEverySurface() {
        val lines = kit.getValue("unboundReasonLines").jsonObject.mapValues { it.value.jsonPrimitive.content }
        val asks = kit.getValue("unboundCases").jsonArray.map { it.jsonObject.getValue("ask").jsonPrimitive.content }.toSet() - "none"
        // kit 0.9.13: `cannotRecheck` is the tier rows' framing; its surfaces are aBlockThatCannotBeCheckedAgainIsWordedOnEverySurface's
        assertEquals(setOf("failed", "unconfirmed", "checking", "cannotRecheck"), asks)
        data class Words(val framing: ai.teemoon.confidential.BlockFraming, val title: String, val reason: String, val does: String, val refusal: String)
        val words = mapOf(
            "failed" to Words(ai.teemoon.confidential.BlockFraming.FAILED, "check failed, sending blocked", lines.getValue("tls"), "",
                "verification failed while preparing this message, so nothing was sent. re-verify from the lock icon."),
            "unconfirmed" to Words(ai.teemoon.confidential.BlockFraming.UNCONFIRMED, "can't confirm running code", lines.getValue("unconfirmed"), "retry to check again.",
                "teemoon couldn't confirm what's running while preparing this message, so nothing was sent. re-verify from the lock icon."),
            "checking" to Words(ai.teemoon.confidential.BlockFraming.CHECKING, "still checking near.ai's hardware", lines.getValue("checking"), "try again in a moment.",
                "verification is still running, so nothing was sent. try again in a moment."))
        for (name in asks - "cannotRecheck") {
            val w = words.getValue(name)
            val ask = E2EEAsk.make(hardFailure = true, pendingAsk = null, softButSealed = false, cause = w.reason, framing = w.framing)
            assertEquals("$name: the ask's title", w.title, ask.title)
            assertEquals("$name: the title chip", w.title, TrustChipModel.from(ai.teemoon.confidential.TrustChipMode.HARD_BLOCK, ai.teemoon.confidential.AttestationState.DEGRADED, framing = w.framing).label)
            assertEquals("$name: a block's buttons, never send anyway", listOf("retryVerification", "dontSend"), ask.choices.map(::id))
            assertTrue("$name: the body opens with the reason line: ${ask.message}", ask.message.startsWith(w.reason))
            val hero = ai.teemoon.confidential.TrustVerdict.make(ai.teemoon.confidential.TrustVerdict.Input(attestationState = ai.teemoon.confidential.AttestationState.DEGRADED,
                requiresConfirmation = true, degradeIsHardFailure = true, e2eeDegradedReason = w.reason, blockFraming = w.framing))
            assertEquals("$name: the hero", "sending blocked", hero.heroTitle)
            // what happens to the send first, once, then the reason and what to do
            assertEquals("$name: the hero's line", "sending is blocked. ${w.reason.removeSuffix(" sending is blocked.")} ${w.does}".trim(), hero.heroSubtitle)
            assertEquals("$name: the chip's caption on the verdict", w.title, hero.chipCaption)
            assertEquals("$name: the refusal after prepare", w.refusal, refusalAfterPrepare(TrustSendPolicy.BLOCK, acceptedDegrade = false, verdictsPending = false, framing = w.framing))
            assertTrue("$name: it refuses", gateReads(TrustSendPolicy.BLOCK, acceptedDegrade = true, verdictsPending = false, sealed = true, framing = w.framing) is SendGate.Reading.Refuse)
            if (name == "failed") continue
            // unconfirmed and checking: the ask's body is the reason line and what to do, and no surface says verification failed or names tampering
            assertEquals("$name: the ask's body", "${w.reason} ${w.does}", ask.message)
            for (text in listOf(ask.title, ask.message, hero.heroSubtitle, hero.chipCaption, w.refusal)) {
                assertTrue("$name says verification failed: $text", !text.contains("verification failed", ignoreCase = true) && !text.contains("check failed"))
                assertTrue("$name names tampering: $text", !text.contains("tamper", ignoreCase = true) && !text.contains("intercept", ignoreCase = true))
            }
        }
        // a checking block makes no claim about the log's binding either way
        val checking = words.getValue("checking")
        for (text in listOf(checking.title, checking.reason, checking.refusal)) assertTrue(text, !text.contains("isn't confirmed") && !text.contains("didn't confirm") && !text.contains("signed"))
        // Round 4 (kit 0.9.11; Android): the trust sheet's recipe row is worded by the SAME value. Round 3 chose it by the
        // log's binding, so a checking block's row said "that log isn't confirmed by hardware".
        fun row(framing: ai.teemoon.confidential.BlockFraming?, known: Boolean = false) =
            ImageRowPresentation.recipeVerdict(ai.teemoon.confidential.ModelLayerVerification.HASH_MISMATCH, 0, ai.teemoon.confidential.RecipeRow(framing, known))
        assertEquals("✗ does not match the action log — recipe unverified, do not trust", row(ai.teemoon.confidential.BlockFraming.FAILED))
        assertEquals("✗ does not match the action log, and that log isn't confirmed by hardware", row(ai.teemoon.confidential.BlockFraming.UNCONFIRMED))
        assertEquals("✗ does not match the action log", row(ai.teemoon.confidential.BlockFraming.CHECKING))
        // a mismatch known from before a refresh or a restart is its own row, whatever the framing
        for (f in ai.teemoon.confidential.BlockFraming.entries) assertEquals("$f", "✗ did not match the action log when last read — not re-read yet, sending stays blocked", row(f, known = true))
        // a recipe too large to read says so: reached, not transient (kit unboundReasonLines.recipeTooLarge)
        assertEquals(lines.getValue("recipeTooLarge"), ImageRowPresentation.recipeVerdict(ai.teemoon.confidential.ModelLayerVerification.TOO_LARGE, 0))
    }

    /** protects: "couldn't check" is never "failed" (2026-12-24): one wording on every surface, in the couldn't-check colour, and still no way to send. */
    @Test fun aCheckThatCouldntBeDoneIsWordedSoOnEverySurface() {
        val framing = ai.teemoon.confidential.BlockFraming.COULDNT_CHECK; val title = "couldn't finish the check"
        for (cause in listOf(ai.teemoon.confidential.ConfidentialSession.INTEL_UNREACHABLE, ai.teemoon.confidential.ListedEnclaveReason.AMD_UNREACHABLE, ai.teemoon.confidential.ListedEnclaveReason.AMD_BUSY)) {
            val ask = E2EEAsk.make(hardFailure = true, pendingAsk = null, softButSealed = true, cause = cause, framing = framing)
            assertEquals(title, ask.title); assertEquals(listOf("retryVerification", "dontSend"), ask.choices.map(::id)); assertTrue(!ask.offersSend)
            assertEquals("$cause nothing is sent until the check finishes. retry to check again.", ask.message)
            val chip = TrustChipModel.from(ai.teemoon.confidential.TrustChipMode.HARD_BLOCK, ai.teemoon.confidential.AttestationState.DEGRADED, framing = framing)
            assertEquals(title, chip.label); assertEquals(TrustTone.ADVISORY, chip.tone); assertTrue("a block is no sealed state", !chip.sealed)
            for (text in listOf(ask.title, ask.message, chip.label, SendRefusalCopy.COULDNT_CHECK)) for (word in listOf("failed", "tamper", "intercept")) assertTrue(text, word !in text)
        }
        assertEquals(SendRefusalCopy.COULDNT_CHECK, refusalAfterPrepare(TrustSendPolicy.BLOCK, acceptedDegrade = true, verdictsPending = false, framing = framing))
        assertTrue(gateReads(TrustSendPolicy.BLOCK, acceptedDegrade = true, verdictsPending = true, sealed = true, framing = framing) is SendGate.Reading.Refuse)
        // evidence keeps the red
        assertEquals(TrustTone.FAILED, TrustChipModel.from(ai.teemoon.confidential.TrustChipMode.HARD_BLOCK, ai.teemoon.confidential.AttestationState.DEGRADED, framing = ai.teemoon.confidential.BlockFraming.FAILED).tone)
    }

    /**
     * protects: one unbound-log rule on both platforms (kit sendgate 0.9.13
     * tier-downgrade/known-mismatch, tier-downgrade/never-sealed-known-mismatch, `ask: cannotRecheck`: "No comparison can run for a demoted
     * model, so the ask is cannotRecheck: no retryVerification (it would do nothing), dontSend only, and the line names the way out").
     * cannotRecheck is a framing like the other three (iOS BlockFraming.cannotRecheck), so one value words it on every surface: the
     * ask (iOS E2EEAsk.make), the title chip (E2EESendChoice.blockedCaption), the hero (TrustVerdict.heroSubtitle: the line, nothing
     * after it), the refusal after prepare (SendRefusalCopy.blocked) and the recipe row (TrustScopeText.recipeMismatch).
     */
    @Test fun aBlockThatCannotBeCheckedAgainIsWordedOnEverySurface() {
        val line = kit.getValue("unboundReasonLines").jsonObject.getValue("cannotRecheck").jsonPrimitive.content
        val framing = ai.teemoon.confidential.BlockFraming.CANNOT_RECHECK
        val title = "can't check this model again"
        val ask = E2EEAsk.make(hardFailure = true, pendingAsk = null, softButSealed = false, cause = line, framing = framing)
        assertEquals(title, ask.title)
        assertEquals(line, ask.message)
        assertEquals("don't send only, no retry", listOf("dontSend"), ask.choices.map(::id))
        assertTrue(!ask.offersSend)
        assertEquals("the title chip", title, TrustChipModel.from(ai.teemoon.confidential.TrustChipMode.HARD_BLOCK, ai.teemoon.confidential.AttestationState.NONE, framing = framing).label)
        assertEquals("the refusal after prepare", "$line nothing was sent.", refusalAfterPrepare(TrustSendPolicy.BLOCK, acceptedDegrade = false, verdictsPending = false, framing = framing))
        assertTrue(gateReads(TrustSendPolicy.BLOCK, acceptedDegrade = true, verdictsPending = false, sealed = false, framing = framing) is SendGate.Reading.Refuse)
        assertEquals("the recipe row makes no claim about the log", "✗ does not match the action log",
            ImageRowPresentation.recipeVerdict(ai.teemoon.confidential.ModelLayerVerification.HASH_MISMATCH, 0, ai.teemoon.confidential.RecipeRow(framing, false)))
        assertTrue("the line names the way out", line.endsWith("switch models to keep chatting."))
        for (text in listOf(title, line)) assertTrue(text, !text.contains("verification failed") && !text.contains("check failed") && !text.contains("tamper"))
    }

    /**
     * The same block through the snapshot the screens draw, for a model near.ai demoted that was NEVER sent to sealed, with a known
     * mismatch in the store (as after a relaunch): the chip, the hero and the question all say it, and the one button is don't send.
     * Before round 5 such a chat read as any plain model's and its sends went out.
     */
    @Test fun aDemotedModelWithAKnownMismatchShowsItsBlockOnTheChipTheHeroAndTheQuestion() {
        val line = kit.getValue("unboundReasonLines").jsonObject.getValue("cannotRecheck").jsonPrimitive.content
        val title = "can't check this model again"
        val record = AttestationRecord.preview
        val p = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
        val store = ai.teemoon.confidential.InMemoryKnownMismatchStore()
        store.save("${p.id}|${p.model}", ai.teemoon.confidential.KnownMismatches(setOf(ai.teemoon.confidential.KnownFile("a".repeat(40), "prod/a.yaml", "1".repeat(64)))))
        NearAIModelCatalog.recordTiers(mapOf(p.model to NearAIModelCatalog.Confidentiality.TEE_THIRD_PARTY))
        try {
            val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p }, services = ConfidentialSession.Services(skipLiveAttestation = true, knownMismatches = store),
                sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
            assertTrue("precondition: the model is no longer attestable", ai.teemoon.providers.ProviderCapability.ATTESTATION !in s.activeProvider!!.capabilities)
            val t = trustSnapshot(s, p)
            assertEquals(TrustSendPolicy.BLOCK, t.composerPolicy)
            assertEquals(title, t.alertTitle)
            assertEquals(line, t.alertMessage)
            assertEquals(listOf<E2EESendChoice>(E2EESendChoice.DontSend), t.sendChoices)
            assertEquals("the title chip", title, t.chip.label)
            assertEquals("sending blocked", t.verdict.heroTitle)
            assertEquals("sending is blocked. ${line.replace(" sending is blocked.", "")}", t.verdict.heroSubtitle)
            assertEquals("the hero and the title lock are the block's, never a plain model's", ai.teemoon.confidential.AttestationSummary.HeaderSeverity.FAILED, t.summary.headerSeverity)
        } finally { NearAIModelCatalog.resetTierCache() }
    }
}
