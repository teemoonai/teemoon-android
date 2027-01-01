// ports: teemoonTests/ChatTitleRequestTests.swift (iOS v1.3.2; "The send gate at an attested place": anAttestedChatsTitleGoesSealed,
//        anAttestedChatsTitleIsNeverPlain, noTitleWhenTheSendPolicyNoLongerAllows, noTitleWhileASendWouldWait,
//        noTitleWhenTheTurnNoLongerOwnsTheSession). TLA+ TeemoonTrust `RequestTitle` (docs/TLA_MAPPING.md, "RequestTitle").
//
// The chat's title is a SECOND request to the turn's place, made after the turn's gate (ChatViewModel.requestTitleIfDue).
// The turn's `titleSendClear` is read at the gate; by the time the title goes, any of the gate's inputs may have moved. So the
// title re-reads the gate itself, and each test below changes exactly one input while the reply streams and expects no title:
//   1. the turn still owns the session (ownsTurn(place))        → noTitleWhenTheTurnNoLongerOwnsTheSession
//   2. the send policy still allows (sendPolicy == ALLOW)       → noTitleWhenTheSendPolicyNoLongerAllows
//   3. nothing a send would wait on (!sendPending)              → noTitleWhileASendWouldWait
//   4. an attested place gets a sealed context or nothing       → anAttestedChatsTitleGoesSealedAndNeverPlain
// The model's must-fail variants are the mutants: t_titleSkipsGate (no re-check) breaks 1–3, t_titlePlain (no TEE context) breaks 4.
// Each test was run red with its guard removed from requestTitleIfDue (the commit that added this file records the four runs).
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatTitleSendGateTest {
    private val dispatcher = UnconfinedTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher); ChatTitlesThisLaunch.reset() }
    @After fun down() { Dispatchers.resetMain(); NearAIModelCatalog.resetTierCache() }

    /**
     * The turn's transport: [midTurn] runs while the reply streams, after the gate passed — the state the title must re-read.
     * It reports what a real transport reports: sealed exactly when its context carries a peer (an attested turn booked as
     * plain would block the session, and every case below would pass for that reason alone).
     */
    private class Turn(val sealed: Boolean, val midTurn: () -> Unit) : GenerationTransport {
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            midTurn()
            onPartial("The Louvre.")
            return TurnResult(content = "The Louvre.", finishReason = "stop", report = ai.teemoon.inference.TurnReport(isE2eeActive = sealed))
        }
    }

    /** The title's transport: how many requests went out on it. */
    private class Title : GenerationTransport {
        var sent = 0
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            sent++; return TurnResult(content = "paris", finishReason = "stop")
        }
    }

    private class Run(val session: ConfidentialSession, val place: Provider, val made: List<TeeContext?>, val title: Title, val dao: FakeChatDao)

    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")

    /**
     * One turn to [place] with every verdict in, so the gate allows and the title is due. [selected] is the session's
     * selected provider, read on every call (a test moves it mid-turn). [midTurn] runs while the reply streams.
     */
    private fun TestScope.turn(place: Provider, selected: () -> Provider = { place }, model: String = place.model,
                               services: ConfidentialSession.Services? = null,
                               midTurn: (ConfidentialSession) -> Unit = {}): Run {
        val record = AttestationRecord.preview.copy(model = model)
        val session = ConfidentialSession(this, selected, credentialFor = { "" },
            services = services ?: ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { record.fetchedAt }),
            sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        session.verifierSettleTimeoutMs = 300
        session.attestation = record
        session.lastRequestUsedE2EE = true
        session.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
        session.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate)
        session.gpuAttestation = NrasVerification.Verified
        session.tlsAttestation = TlsAttestation.Verified
        runCurrent()
        assertTrue("precondition: the gate allows: ${session.sendPolicy}", session.sendPolicy == TrustSendPolicy.ALLOW && !session.sendPending)
        val dao = FakeChatDao(); dao.threads += ai.teemoon.chat.ThreadEntity(id = "t", title = null, timestamp = 0)
        val made = ArrayList<TeeContext?>()
        val title = Title()
        val vm = ChatViewModel(repo = ai.teemoon.chat.ChatRepository(dao), threadId = "t", provider = { place }, credential = { "sk-test" }, session = session,
            makeTransport = { permit, _, _, _ -> val tee = permit.seal?.context; Turn(tee?.e2eePeer != null) { midTurn(session) } },
            generatedTitlesEnabled = { true }, makeTitleTransport = { permit -> val c = permit.seal?.context; made += c; title })
        vm.send("a private question"); advanceUntilIdle()
        assertEquals("precondition: the turn went out and was answered", "The Louvre.",
            dao.messages.lastOrNull { it.role == "assistant" }?.content)
        return Run(session, place, made, title, dao)
    }

    /** A near.ai model with a known own-fleet tier: attested, so its title must go sealed. */
    private fun near(model: String): Provider {
        NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val preview = AttestationRecord.preview
        return Provider.nearAI.copy(id = preview.providerID, model = model)
    }

    /** Check 4, the control and the rule: an attested chat's title is built with the session's sealed context, once — never plain. */
    @Test fun anAttestedChatsTitleGoesSealedAndNeverPlain() = runTest(dispatcher) {
        val run = turn(near("zai-org/TITLE-GATE-SEALED-PROBE"))
        assertEquals("one title request was built", 1, run.made.size)
        assertTrue("the title to an attested place was built without a sealed context: ${run.made.map { it?.e2eePeer != null }}",
            run.made.all { it?.e2eePeer != null })
        assertEquals("one title request went out", 1, run.title.sent)
        assertEquals("paris", run.dao.threads.single().title)
    }

    /** Check 2: a verdict fails while the reply streams; the policy now blocks, so the title does not go. */
    @Test fun noTitleWhenTheSendPolicyNoLongerAllows() = runTest(dispatcher) {
        val run = turn(near("zai-org/TITLE-GATE-POLICY-PROBE")) { s -> s.tlsAttestation = TlsAttestation.Failed("fingerprint mismatch") }
        assertTrue("precondition: the policy forbids a send", run.session.sendPolicy != TrustSendPolicy.ALLOW)
        assertFalse("precondition: nothing pending", run.session.sendPending)
        assertTrue("precondition: the turn still owns the session", run.session.ownsTurn(run.place))
        assertTrue("precondition: a sealed context is still there", run.session.currentTeeContext()?.e2eePeer != null)
        assertEquals("the title went out while the send policy forbids sending", 0, run.title.sent)
        assertTrue(run.made.isEmpty())
    }

    // protects: a deleted or edited place gets nothing more (send faults, 2026-12-22): the title request carried the chat's first words to the
    // address the turn was tapped for, with whatever key the place has by then
    @Test fun noTitleToAPlaceDeletedOrEditedMeanwhile() = runTest(dispatcher) {
        for (what in listOf("deleted or moved", "another key", "nothing changed")) {
            ChatTitlesThisLaunch.reset()
            var stands = true; var key = 1; val title = Title()
            val dao = FakeChatDao(); dao.threads += ai.teemoon.chat.ThreadEntity(id = "t", title = null, timestamp = 0)
            val vm = ChatViewModel(repo = ai.teemoon.chat.ChatRepository(dao), threadId = "t", provider = { Provider.fireworks }, credential = { "sk-test" },
                keyRevision = { key }, placeStands = { stands }, generatedTitlesEnabled = { true }, makeTitleTransport = { _ -> title },
                makeTransport = { _, _, _, _ -> Turn(false) { when (what) { "another key" -> key = 2; "deleted or moved" -> stands = false } } })
            vm.send("a private question"); advanceUntilIdle()
            assertEquals("precondition: answered", "The Louvre.", dao.messages.last { it.role == "assistant" }.content)
            assertEquals(what, if (what == "nothing changed") 1 else 0, title.sent)
        }
    }

    // protects: a check counts for an hour, for the title as for the message (security review, 2026-12-23). The record passed its age while the
    // reply streamed, or while the phone lay asleep before a dropped title's retry; the policy alone still allows (nothing has failed) and no
    // refetch is in flight, so the title was sealed to that record's key with no check behind it for over an hour.
    @Test fun noTitleOnARecordPastItsHour() = runTest(dispatcher) {
        val model = "zai-org/TITLE-GATE-AGE-PROBE"
        var now = AttestationRecord.preview.fetchedAt
        val run = turn(near(model), model = model, services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { now })) {
            now = now.plusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 60) }
        assertTrue("precondition: the record is past its age", run.session.heldRecordExpired)
        assertTrue("precondition: the policy alone allows and nothing is pending", run.session.sendPolicy == TrustSendPolicy.ALLOW && !run.session.sendPending)
        assertTrue("precondition: a sealed context is still there", run.session.currentTeeContext()?.e2eePeer != null)
        assertEquals("the title was sealed to a record past its hour", 0, run.title.sent)
        assertTrue(run.made.isEmpty())
    }

    // protects: the same for a record whose gateway pin a send refused: it is asked for again before anything is sealed to it
    @Test fun noTitleOnARecordWhosePinWasRefused() = runTest(dispatcher) {
        val run = turn(near("zai-org/TITLE-GATE-PIN-PROBE")) { s -> s.gatewayPinRefused(requestBytesWritten = true) }
        assertTrue("precondition: the record is marked for a refetch", run.session.heldRecordPinRefused)
        assertTrue("precondition: the policy alone allows and nothing is pending", run.session.sendPolicy == TrustSendPolicy.ALLOW && !run.session.sendPending)
        assertEquals("the title was sealed to a record whose pin was refused", 0, run.title.sent)
        assertTrue(run.made.isEmpty())
    }

    // protects: a title goes only where a send could go now (the send-path security review, 2026-12-23; iOS port pending (1.2.2)). The guards were
    // read before the coroutine that sends was started; one that has to wait for the main thread sent on what had stood before the wait. Each
    // case changes one thing in that gap, after the guards were read and before the request.
    @Test fun aChangeBeforeTheTitlesCoroutineRunsSendsNothing() = runTest(dispatcher) {
        for (what in listOf("nothing changed", "the place deleted or moved", "another key", "the chat deleted", "titles turned off", "a record past its hour", "a refused pin", "a check that began", "a failed check", "a reply with a wrong signature")) {
            ChatTitlesThisLaunch.reset(); ChatTitlesOwed.reset()
            val model = "zai-org/TITLE-GATE-GAP-PROBE"; val place = near(model); val record = AttestationRecord.preview.copy(model = model); var at = record.fetchedAt
            val session = ConfidentialSession(this, { place }, credentialFor = { "" }, signatureHolds = ai.teemoon.confidential.SignatureHolds(), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()),
                services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, directBase = { "https://model.example" }, verifyTls = { awaitCancellation() }, now = { at }))
            session.attestation = record; session.lastRequestUsedE2EE = true; session.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
            session.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate); session.gpuAttestation = NrasVerification.Verified; session.tlsAttestation = TlsAttestation.Verified
            runCurrent()
            var stands = true; var key = 1; var on = true; val title = Title(); val made = ArrayList<TeeContext?>(); lateinit var vm: ChatViewModel
            val dao = FakeChatDao(); dao.threads += ai.teemoon.chat.ThreadEntity(id = "t", title = null, timestamp = 0)
            vm = ChatViewModel(repo = ai.teemoon.chat.ChatRepository(dao), threadId = "t", provider = { place }, credential = { "sk-test" }, session = session,
                keyRevision = { key }, placeStands = { stands }, generatedTitlesEnabled = { on }, makeTitleTransport = { permit -> val c = permit.seal?.context; made += c; title },
                makeTransport = { permit, _, _, _ -> val tee = permit.seal?.context; Turn(tee?.e2eePeer != null) {} })
            // told as the request's work starts, which is after the guards were read and before its coroutine runs
            vm.onTitleWork = { starts -> if (starts) when (what) {
                "the place deleted or moved" -> stands = false; "another key" -> key = 2; "the chat deleted" -> vm.threadDeleted(); "titles turned off" -> on = false
                "a record past its hour" -> at = at.plusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 60); "a refused pin" -> session.gatewayPinRefused(requestBytesWritten = true)
                "a check that began" -> session.verifyTls(place); "a reply with a wrong signature" -> session.signatureHolds.note(ai.teemoon.confidential.ResponseVerification.Unverified(ai.teemoon.confidential.ResponseVerification.UnverifiedReason.SignatureMismatch("a key", "0x11")), model, 0).also { assertTrue("precondition: held", session.signatureHold != null) }
                "a failed check" -> session.tlsAttestation = TlsAttestation.Failed("fingerprint mismatch") } }
            vm.send("a private question"); advanceUntilIdle()
            // (a deleted chat's reply is written nowhere)
            if (what != "the chat deleted") assertEquals("$what, precondition: answered", "The Louvre.", dao.messages.last { it.role == "assistant" }.content)
            assertEquals(what, if (what == "nothing changed") 1 else 0, title.sent)
            assertEquals("$what: a transport was built for it", title.sent, made.size)
            session.clearDerivedState(resetCounts = true)
        }
    }

    /**
     * protects: a request is sealed to the record its gate read (the iPhone's security review, 2026-12-23). A title's body is built and sealed on
     * another thread after its last read on the main one: a newer record, or a check that failed, in that gap leaves word on the title's
     * context, which the transport reads last thing before the request. The title is owed, not tried.
     */
    @Test fun aChangeWhileTheTitleIsSealedSendsNothing() = runTest(dispatcher) {
        for (what in listOf("nothing changed", "a newer record", "a failed check", "a refused pin", "a second new record, while the title is sealed again")) {
            ChatTitlesThisLaunch.reset(); ChatTitlesOwed.reset()
            val model = "zai-org/TITLE-SEAL-GAP-PROBE"; val place = near(model); val record = AttestationRecord.preview.copy(model = model)
            fun pass(s: ConfidentialSession, r: AttestationRecord) {
                s.attestation = r; s.lastRequestUsedE2EE = true; s.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())
                s.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate); s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
            }
            val session = ConfidentialSession(this, { place }, credentialFor = { "" }, sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()),
                services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { record.fetchedAt }))
            pass(session, record); runCurrent()
            var sent = 0; var built = 0
            fun newer(n: Int) = record.copy(gpuNonce = "newer $n", fetchedAt = record.fetchedAt.plusSeconds(30L * n))
            val dao = FakeChatDao(); dao.threads += ai.teemoon.chat.ThreadEntity(id = "t", title = null, timestamp = 0)
            val vm = ChatViewModel(repo = ai.teemoon.chat.ChatRepository(dao), threadId = "t", provider = { place }, credential = { "sk-test" }, session = session, generatedTitlesEnabled = { true },
                makeTransport = { permit, _, _, _ -> val tee = permit.seal?.context; Turn(tee?.e2eePeer != null) {} },
                // as OpenAiTransport: the body is built, then the context's word is read, then the request leaves
                makeTitleTransport = { permit -> val tee = permit.seal?.context; val nth = ++built; object : GenerationTransport {
                    override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
                        if (what.startsWith("a second")) {
                            pass(session, newer(nth))
                            if (nth == 1) tee!!.noteRequestLeaves()
                            if (nth == 1) return currentCoroutineContext()[ai.teemoon.inference.Resend]!!.next().runTurn(messages, includeTools, tools, onPartial)
                        }
                        when (what) { "a newer record" -> pass(session, newer(1))
                            "a failed check" -> session.tlsAttestation = TlsAttestation.Failed("fingerprint mismatch"); "a refused pin" -> session.gatewayPinRefused(requestBytesWritten = true) }
                        kotlinx.coroutines.yield()
                        tee!!.refusalAtSeal()?.let { throw ai.teemoon.inference.LlmError(ai.teemoon.inference.LlmError.Source.Provider(place.name), it.reason, underlyingError = it) }
                        tee.noteRequestLeaves(); sent++; return TurnResult(content = "paris", finishReason = "stop")
                    }
                } })
            vm.send("a private question"); advanceUntilIdle()
            assertEquals(what, if (what == "nothing changed") 1 else 0, sent)
            assertEquals("$what: owed while nothing of it has left", what != "nothing changed" && built == 1, ChatTitlesOwed.contains("t"))
            session.clearDerivedState(resetCounts = true)
        }
    }

    /** Check 3: a TLS re-check starts while the reply streams; a send would wait, so the title does not go. */
    @Test fun noTitleWhileASendWouldWait() = runTest(dispatcher) {
        val model = "zai-org/TITLE-GATE-PENDING-PROBE"
        val place = near(model)
        val record = AttestationRecord.preview.copy(model = model)
        val run = turn(place, model = model, services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true,
            directBase = { "https://model.example" }, verifyTls = { awaitCancellation() }, now = { record.fetchedAt })) { s -> s.verifyTls(place) }
        try {
            assertTrue("precondition: a send would wait", run.session.sendPending)
            assertEquals("precondition: the policy alone allows", TrustSendPolicy.ALLOW, run.session.sendPolicy)
            assertTrue("precondition: the turn still owns the session", run.session.ownsTurn(run.place))
            assertTrue("precondition: a sealed context is still there", run.session.currentTeeContext()?.e2eePeer != null)
            assertEquals("the title went out while a send would be pending", 0, run.title.sent)
            assertTrue(run.made.isEmpty())
        } finally { run.session.clearDerivedState(resetCounts = true) }
    }

    /**
     * Check 1: the model was switched while the reply streamed; the turn no longer owns the session, so no title. The chat's
     * place is a plain one (Fireworks) so that only this check stands in the way: for an attested place the switch also takes
     * the sealed context away (currentTeeContext reads the selected provider), and check 4 would stop it first.
     */
    @Test fun noTitleWhenTheTurnNoLongerOwnsTheSession() = runTest(dispatcher) {
        var selected: Provider = Provider.fireworks
        val other = Provider.fireworks.copy(model = "accounts/fireworks/models/another-model")
        val run = turn(Provider.fireworks, selected = { selected }) { _ -> selected = other }
        assertFalse("precondition: the turn no longer owns the session", run.session.ownsTurn(run.place))
        assertEquals("precondition: the policy allows", TrustSendPolicy.ALLOW, run.session.sendPolicy)
        assertFalse("precondition: nothing pending", run.session.sendPending)
        assertEquals("the title went out for a place the session no longer serves", 0, run.title.sent)
        assertTrue(run.made.isEmpty())
    }

    /** The control for check 1: the same plain chat with no switch is titled (so the test above fails on the switch alone). */
    @Test fun aPlainChatWithNoSwitchIsTitled() = runTest(dispatcher) {
        val run = turn(Provider.fireworks)
        assertEquals(1, run.title.sent)
        assertEquals("a plain place's title carries no TEE context", listOf<TeeContext?>(null), run.made)
    }
}
