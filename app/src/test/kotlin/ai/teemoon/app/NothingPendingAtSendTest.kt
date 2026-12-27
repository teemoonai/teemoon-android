// ports: teemoonTests/NothingPendingAtSendTests.swift (iOS v1.3.0; all 7)
//
// S30 (the maintainer 2026-11-07): "the user feels like the e2ee is theater if status show verifying and the message still
// goes out". Nothing leaves while anything is pending: a hard verdict, a stale record's refetch, image provenance, the near.ai
// tier. At the settle timeout the send asks; provenance alone asks its own question. An inconclusive provenance lookup (T2b)
// asks too. TLA+ NothingPendingAtSend, ChipNeverVerifyingAtSend.
//
// The Pixel log behind it (2026-11-07 15:07:30): a record 82 min past attestationMaxAge sent at once, sealed to the old key,
// while its refetch ran; the new record landed ~0.7 s later and the chip read "verifying" for the rest of the reply.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.inference.GenerationTransport
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.inference.Tool
import ai.teemoon.inference.TurnResult
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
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
class NothingPendingAtSendTest {
    private val dispatcher = UnconfinedTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher) }
    @After fun down() { Dispatchers.resetMain(); NearAIModelCatalog.tierListSeenOverride = null; NearAIModelCatalog.resetTierCache() }

    private class Recorder : GenerationTransport {
        var calls = 0
        /** What happens between the reply's first word and its end. */
        var midReply: suspend () -> Unit = {}
        override suspend fun runTurn(messages: List<Map<String, Any>>, includeTools: Boolean, tools: List<Tool>, onPartial: (String) -> Unit): TurnResult {
            calls++; onPartial("an answer"); midReply(); return TurnResult(content = "an answer", report = ai.teemoon.inference.TurnReport(isE2eeActive = true))
        }
    }

    /** What the request carried as it left: the record it was sealed to, and what the chip read then. */
    private data class Sent(val nonce: String?, val sealed: Boolean, val chip: AttestationState, val hardwareUnconfirmed: Boolean)

    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")

    private class Chat(val vm: ChatViewModel, val session: ConfidentialSession, val transport: Recorder, val sent: MutableList<Sent>, val dao: FakeChatDao)

    /**
     * The preview record for [model] with every verdict in and verified, the tier known own-fleet unless [knownTier] is
     * false. [services] replaces the session's (a test that holds a check passes its own).
     */
    private fun TestScope.chat(model: String, knownTier: Boolean = true, services: ConfidentialSession.Services? = null,
                               settleMs: Long = 10_000, storeOver: (FakeChatDao) -> ai.teemoon.chat.ChatDao = { it }, setUp: (ConfidentialSession) -> Unit = {}): Chat {
        if (knownTier) NearAIModelCatalog.recordTiers(mapOf(model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val record = AttestationRecord.preview.copy(model = model)
        val near = Provider.nearAI.copy(id = record.providerID, model = model)
        val session = ConfidentialSession(this, { near }, credentialFor = { "" },
            services = services ?: ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, now = { record.fetchedAt }), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        session.verifierSettleTimeoutMs = settleMs
        session.attestation = record
        session.lastRequestUsedE2EE = true
        session.imageProvenance = ManifestProvenance.AllVerified(emptyList(), emptyList())

        session.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate)
        session.gpuAttestation = NrasVerification.Verified
        session.tlsAttestation = TlsAttestation.Verified
        setUp(session)
        runCurrent()
        val transport = Recorder()
        val sent = mutableListOf<Sent>()
        val dao = FakeChatDao(); dao.threads += ai.teemoon.chat.ThreadEntity(id = "t", title = null, timestamp = 0)
        val vm = ChatViewModel(repo = ai.teemoon.chat.ChatRepository(storeOver(dao)), threadId = "t", provider = { near }, credential = { "sk-test" }, session = session,
            makeTransport = { _, _, _, tee, _, _, _ -> sent += Sent(tee?.attestation?.gpuNonce, tee?.e2eePeer != null, session.chipState, session.sealedButHardwareUnconfirmed); transport })
        return Chat(vm, session, transport, sent, dao)
    }

    /** (a) A record past its age: the send waits for the refetch AND the new record's checks, then goes to the new record's key. */
    @Test fun aStaleRecordSendsOnlyToItsRefetchedRecordOnceItsChecksSettle() = runTest(dispatcher) {
        val fetchGate = CompletableDeferred<Unit>(); val dcapGate = CompletableDeferred<RecordDcapVerification>()
        val record = AttestationRecord.preview.copy(model = "zai-org/S30-STALE-PROBE")
        // fetched when the send asked for it: a record past its age is not sent to, refetched or not (N1, docs/SDK_ADOPTION.md)
        val fresh = record.copy(gpuNonce = "s30-fresh", fetchedAt = record.fetchedAt.plusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 1))
        var fetches = 0; var dcaps = 0
        var started = false
        // the first fetch is the session's own (the record it holds); the second is the send's refetch, held
        val c = chat("zai-org/S30-STALE-PROBE", services = ConfidentialSession.Services(
            directBase = { "https://model.example" },
            fetchRecord = { _, _, _, _, _ -> if (++fetches == 1) record else { started = true; fetchGate.await(); fresh } },
            verifyManifests = null, fetchModelLayerManifest = null,
            verifyDcap = { if (++dcaps == 1) RecordDcapVerification(gateway = upToDate, model = upToDate) else dcapGate.await() },
            verifyNras = null, verifyTls = { TlsAttestation.Verified },
            now = { record.fetchedAt.plusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 1) })) { s -> s.refreshAttestation() }
        c.vm.send("hello"); runCurrent()
        assertTrue("no refetch started for a record past attestationMaxAge", started)
        dispatcher.scheduler.advanceTimeBy(300); runCurrent()
        assertEquals("sent to the stale record while its refetch ran", 0, c.transport.calls)
        fetchGate.complete(Unit); runCurrent()
        assertEquals("the refetch was not adopted", "s30-fresh", c.session.attestation?.gpuNonce)
        dispatcher.scheduler.advanceTimeBy(300); runCurrent()
        assertEquals("sent before the new record's DCAP answered", 0, c.transport.calls)
        dcapGate.complete(RecordDcapVerification(gateway = upToDate, model = upToDate)); advanceUntilIdle()
        assertEquals("refused: ${c.vm.state.value.error}; ${c.session.sendPolicy} ${c.session.attestationState}", 1, c.transport.calls)
        assertFalse("nothing was left pending; no question", c.vm.state.value.hardwareConfirmRequested)
        assertEquals("sealed to the wrong record", listOf("s30-fresh"), c.sent.map { it.nonce })
        assertTrue(c.sent.all { it.sealed })
        assertTrue("the chip read verifying as the request left: ${c.sent}", c.sent.none { it.chip == AttestationState.VERIFYING })
    }

    /** (a) A stale record whose refetch fails: nothing goes out; the record soft-degrades and the send asks. */
    @Test fun aStaleRecordWhoseRefetchFailsSendsNothingAndAsks() = runTest(dispatcher) {
        val record = AttestationRecord.preview.copy(model = "zai-org/S30-STALE-FAIL-PROBE")
        var fetches = 0
        val c = chat("zai-org/S30-STALE-FAIL-PROBE", services = ConfidentialSession.Services(
            directBase = { "https://model.example" },
            fetchRecord = { _, _, _, _, _ -> if (++fetches == 1) record else { kotlinx.coroutines.delay(200); throw java.io.IOException("not connected") } },
            verifyManifests = null, fetchModelLayerManifest = null,
            verifyDcap = { RecordDcapVerification(gateway = upToDate, model = upToDate) }, verifyTls = { TlsAttestation.Verified },
            now = { record.fetchedAt.plusSeconds(ConfidentialSession.ATTESTATION_MAX_AGE_SECONDS + 1) })) { s -> s.refreshAttestation() }
        c.vm.send("hello"); advanceUntilIdle()
        assertEquals("sent to a stale record whose refetch failed", 0, c.transport.calls)
        assertEquals(TrustSendPolicy.CONFIRM, c.session.sendPolicy)
        assertEquals("couldn't reach the attestation server.", c.session.e2eeDegradedReason)
    }

    /** 1.1.2 (iOS, provenanceInFlightNeverHoldsTheSend): image provenance in flight never holds a send and never asks: it goes out sealed at once. */
    @Test fun provenanceInFlightNeverHoldsTheSend() = runTest(dispatcher) {
        val c = chat("zai-org/S30-PROVENANCE-PROBE", settleMs = 300, services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true,
            verifyManifests = { awaitCancellation() }, fetchModelLayerManifest = null, now = { AttestationRecord.preview.fetchedAt })) { s ->
            s.verifyImageProvenance(s.attestation!!)
        }
        try {
            assertFalse(c.session.sendPending)
            assertEquals(TrustSendPolicy.ALLOW, c.session.sendPolicy)
            c.vm.send("hello"); advanceUntilIdle()
            assertEquals("provenance held the send", 1, c.transport.calls)
            assertEquals(listOf(true), c.sent.map { it.sealed })
            assertFalse(c.vm.state.value.hardwareConfirmRequested)
        } finally { c.session.clearDerivedState(resetCounts = true) }
    }

    /** The same with the real check of a real proof, while Sigstore's server takes the request for its keys and says nothing: the message goes out sealed, at once. */
    @Test fun aSilentSigstoreNeverHoldsTheSend() = runTest(dispatcher) {
        val kit = (kotlinx.serialization.json.Json.parseToJsonElement(javaClass.getResourceAsStream("/sigstore.json")!!.readBytes().decodeToString())
            as kotlinx.serialization.json.JsonObject).let { ((it["vectors"] as kotlinx.serialization.json.JsonObject)["positives"] as kotlinx.serialization.json.JsonArray)[0] as kotlinx.serialization.json.JsonObject }
        fun text(name: String) = (kit[name] as kotlinx.serialization.json.JsonPrimitive).content
        val asked = java.util.concurrent.CountDownLatch(1); val folder = java.nio.file.Files.createTempDirectory("sigstore").toFile()
        val silent = object : ai.teemoon.nearai.HttpTransport {
            override suspend fun stream(request: ai.teemoon.nearai.TransportRequest) = error("nothing here streams")
            override suspend fun send(request: ai.teemoon.nearai.TransportRequest): ai.teemoon.nearai.TransportResponse { asked.countDown(); awaitCancellation() }
        }
        val verifier = ai.teemoon.confidential.ProvenanceVerifier(keys = ai.teemoon.confidential.CurrentSigstoreKeys(java.io.File(folder, "keys"), silent))
        val c = chat("zai-org/S30-SIGSTORE-PROBE", settleMs = 300, services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true,
            verifyManifests = {
                val proof = verifier.verify(java.util.Base64.getDecoder().decode(text("attestationJSONB64")), text("expectedDigest"))
                val image = ai.teemoon.confidential.ImageRef("nearaidev/cloud-api", text("expectedDigest"))
                if (proof.isVerified) ManifestProvenance.AllVerified(listOf(image), emptyList()) else ManifestProvenance.Incomplete(emptyList(), listOf(ai.teemoon.confidential.ProvenanceFailure(image, proof)), emptyList())
            },
            fetchModelLayerManifest = null, now = { AttestationRecord.preview.fetchedAt })) { s -> s.verifyImageProvenance(s.attestation!!) }
        try {
            runCurrent()
            assertTrue("Sigstore was not asked", asked.await(30, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("the proof was checked without waiting", null, c.session.imageProvenance)
            assertFalse(c.session.sendPending)
            assertEquals(TrustSendPolicy.ALLOW to AttestationState.OK, c.session.sendPolicy to c.session.attestationState)
            c.vm.send("hello"); runCurrent()
            assertEquals("Sigstore held the send", 1, c.transport.calls)
            assertEquals(listOf(true), c.sent.map { it.sealed })
        } finally { c.session.clearDerivedState(resetCounts = true); advanceUntilIdle(); folder.deleteRecursively() }
    }

    /** Provenance answering a little after the send (1.1.2: nothing waits for it): the send goes at once, with no question and a verified chip. */
    @Test fun provenanceAnsweringInsideTheWaitSendsWithoutAsking() = runTest(dispatcher) {
        val c = chat("zai-org/S30-PROVENANCE-QUICK-PROBE", services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true,
            verifyManifests = { kotlinx.coroutines.delay(300); ManifestProvenance.AllVerified(listOf(ai.teemoon.confidential.ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList()) },
            fetchModelLayerManifest = null, now = { AttestationRecord.preview.fetchedAt })) { s -> s.verifyImageProvenance(s.attestation!!) }
        c.vm.send("hello"); advanceUntilIdle()
        assertEquals(1, c.transport.calls)
        assertFalse(c.vm.state.value.hardwareConfirmRequested)
        assertEquals("the chip as the request left", listOf(AttestationState.OK), c.sent.map { it.chip })
    }

    /** (c) The near.ai tier still unknown: nothing goes out until it resolves; at the timeout the hardware ask; "send anyway" leaves as "encrypted · hardware not confirmed". */
    @Test fun anUnknownTierHoldsTheSendAndAsksAtTheTimeout() = runTest(dispatcher) {
        val model = "zai-org/S30-UNKNOWN-TIER-PROBE"
        NearAIModelCatalog.tierListSeenOverride = false
        val c = chat(model, knownTier = false, settleMs = 300)
        assertEquals("precondition: the tier is unknown", NearAIModelCatalog.Confidentiality.UNKNOWN, NearAIModelCatalog.confidentiality(model))
        c.vm.send("hello"); advanceUntilIdle()
        assertEquals("sent while the tier was unknown", 0, c.transport.calls)
        assertTrue(c.vm.state.value.hardwareConfirmRequested)
        assertEquals(ConfidentialSession.PendingKind.HARDWARE, c.vm.state.value.pendingAskKind)
        c.vm.answerStillChecking(sendIt = true); advanceUntilIdle()
        assertEquals(1, c.transport.calls)
        assertEquals("the chip as the request left", listOf(AttestationState.DEGRADED), c.sent.map { it.chip })
        assertEquals("the answered look is 'encrypted · hardware not confirmed'", listOf(true), c.sent.map { it.hardwareUnconfirmed })
    }

    /** A pending hardware verdict answered with "send anyway": the request leaves under the answered look. */
    @Test fun anAnsweredHardwareAskLeavesWithTheChipOffVerifying() = runTest(dispatcher) {
        val c = chat("zai-org/S30-TLS-PROBE", settleMs = 300, services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true,
            directBase = { "https://model.example" }, verifyTls = { awaitCancellation() }, now = { AttestationRecord.preview.fetchedAt })) { s ->
            s.tlsAttestation = null
            s.verifyTls(s.activeProvider!!)
        }
        try {
            c.vm.send("hello"); advanceUntilIdle()
            assertTrue(c.vm.state.value.hardwareConfirmRequested)
            assertEquals(ConfidentialSession.PendingKind.HARDWARE, c.vm.state.value.pendingAskKind)
            c.vm.answerStillChecking(sendIt = true); advanceUntilIdle()
            assertEquals(1, c.transport.calls)
            assertEquals("the chip as the request left", listOf(AttestationState.DEGRADED), c.sent.map { it.chip })
        } finally { c.session.clearDerivedState(resetCounts = true) }
    }

    /** A message sent while NVIDIA is still being asked: [answer] is what comes of it. The turn waits for the check, and nothing has left yet. */
    private suspend fun TestScope.sentWhileNvidiaIsAsked(model: String, answer: NrasVerification, then: suspend (Chat) -> Unit) {
        val nvidia = CompletableDeferred<NrasVerification>()
        val c = chat(model, services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, directBase = { "https://model.example" },
            verifyNras = { _, _ -> nvidia.await() }, now = { AttestationRecord.preview.fetchedAt })) { s -> s.verifyGpu(s.attestation!!.copy(nvidiaPayload = "{}")) }
        try {
            assertTrue("precondition: the check runs", c.session.sendPending)
            c.vm.send("hello"); runCurrent()
            assertEquals("sent before the check ended", 0, c.transport.calls)
            nvidia.complete(answer); advanceUntilIdle()
            then(c)
        } finally { c.session.clearDerivedState(resetCounts = true) }
    }

    /**
     * protects: NVIDIA not answering while a message waits for the check raises the question, the message held for its answer. Until 2026-12-24 the turn ended in a card ("verification
     * changed while preparing this message…"), and the question came only with another tap on send. It is as hard to send as before: one answer, about this record and this reason.
     */
    @Test fun aCheckThatDoesntFinishUnderAWaitingMessageAsksWithTheMessageHeld() = runTest(dispatcher) {
        val out = NrasVerification.Inconclusive("NVIDIA attestation service unreachable")
        sentWhileNvidiaIsAsked("zai-org/S30-NVIDIA-OUT", out) { c ->
            assertEquals("precondition", TrustSendPolicy.CONFIRM to false, c.session.sendPolicy to c.session.sendPending)
            assertEquals("sent unasked", 0, c.transport.calls)
            assertEquals("an error card instead of the question", true to null, c.vm.state.value.run { hardwareConfirmRequested to error })
            assertFalse("the ordinary question, in the words of what the check ended on", asksStillChecking(true, c.session.sendPolicy, c.session.sendPending))
            c.vm.answerStillChecking(sendIt = true, askedKey = c.session.confirmationKey(pending = false)); advanceUntilIdle()
            assertEquals(1, c.transport.calls); assertEquals(listOf(true), c.sent.map { it.sealed })
            val reply = c.dao.messages.single { it.role == "assistant" }
            assertEquals("the reply doesn't say how it was sent: ${reply.sentBeforeConfirmed}", "unconfirmed", reply.sentBeforeConfirmed?.substringBefore('|'))
            assertEquals("one question", 1, c.dao.messages.count { it.role == "user" })
            assertEquals("counted as encrypted before the record was confirmed", 0, c.session.e2eeMessageCount)
            c.session.gpuAttestation = NrasVerification.Verified; advanceUntilIdle()
            assertEquals("a green end counts it", 2, c.session.e2eeMessageCount)
        }
        sentWhileNvidiaIsAsked("zai-org/S30-NVIDIA-OUT-NO", out) { c ->
            c.vm.answerStillChecking(sendIt = false); advanceUntilIdle()
            assertEquals(0, c.transport.calls); assertFalse(c.vm.state.value.hardwareConfirmRequested)
        }
        // an answer to other words is no answer
        sentWhileNvidiaIsAsked("zai-org/S30-NVIDIA-OUT-OTHER", out) { c ->
            c.vm.answerStillChecking(sendIt = true, askedKey = "another record|another reason"); advanceUntilIdle()
            assertEquals("an answer to another question sent it", 0, c.transport.calls)
        }
    }

    /**
     * kit 0.6.8 `counting`, each row played through the chat, the session and the store, the marks rewritten as MainActivity wires it.
     * protects: a reply counts as encrypted by the record it went out on and by no other; and the reply's own end never puts back a mark that its record's end changed while it was
     * written. Until 2026-12-25 it did: a cleared line came back, and "failed" turned into "still being checked" again.
     */
    @Test fun everyReplyCountsAndIsMarkedAsTheKitSays() = runTest(dispatcher) {
        fun kotlinx.serialization.json.JsonElement.at(name: String) = (this as kotlinx.serialization.json.JsonObject).getValue(name)
        fun kotlinx.serialization.json.JsonElement?.text() = (this as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
        val vectors = kotlinx.serialization.json.Json.parseToJsonElement(javaClass.getResourceAsStream("/reply-machine.json")!!.readBytes().decodeToString())
            .at("sentBeforeConfirmedResolution").at("counting").at("vectors") as kotlinx.serialization.json.JsonArray
        assertEquals(9, vectors.size)
        val wrong = ArrayList<String>()
        for ((i, vector) in vectors.withIndex()) {
            val name = vector.at("name").text()!!; val steps = (vector.at("steps") as kotlinx.serialization.json.JsonArray).map { it as kotlinx.serialization.json.JsonObject }
            val sent = steps.first().getValue("sent").text(); val how = sent?.substringBefore('|'); val kitKey = sent?.substringAfter('|')
            val tls = CompletableDeferred<TlsAttestation>()
            val c = chat("zai-org/S30-COUNT-$i", settleMs = 300, services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, directBase = { "https://model.example" },
                verifyTls = { tls.await() }, now = { AttestationRecord.preview.fetchedAt })) { s ->
                if (how == "pending") { s.tlsAttestation = null; s.verifyTls(s.activeProvider!!) }
                if (how == "unconfirmed") s.gpuAttestation = NrasVerification.Inconclusive("NVIDIA attestation service unreachable")
            }
            val s = c.session; val repo = ai.teemoon.chat.ChatRepository(c.dao); val record = s.attestation!!
            val key = "${record.fetchedAt.toEpochMilli()}|${(record.gatewayNonce ?: record.gpuNonce ?: "").lowercase()}"
            s.onRecordSettled = { k, raw -> val o = ai.teemoon.chat.SentBeforeConfirmed.Outcome.entries.first { it.rawValue == raw }
                c.vm.resolveSentMarks(k, o); backgroundScope.launch { repo.settleSentBeforeConfirmed(k, o) } }
            fun settle(step: kotlinx.serialization.json.JsonObject) {
                if (step.getValue("settled").text() != kitKey) {   // another record, and that one is green
                    s.attestation = record.copy(fetchedAt = record.fetchedAt.plusSeconds(60)); s.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate)
                    s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified; s.lastRequestUsedE2EE = true
                    assertEquals("$name: precondition, the new record is green: ${s.e2eeDegradedReason}", TrustSendPolicy.ALLOW, s.sendPolicy)
                } else when (step.getValue("outcome").text()) {
                    "pass" -> { s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified }
                    "hardFail" -> s.gpuAttestation = NrasVerification.Failed("NVIDIA attestation verdict: FAIL")
                    else -> s.gpuAttestation = NrasVerification.Inconclusive("still out")
                }
            }
            val ended = steps.indexOfFirst { "ended" in it }
            c.transport.midReply = { steps.subList(1, ended).forEach(::settle) }
            try {
                c.vm.send("hello"); advanceUntilIdle()
                if (how != null) { c.vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
                assertEquals("$name: precondition, it was sent: ${c.vm.state.value.error}", 1, c.transport.calls)
                steps.drop(ended + 1).forEach { settle(it); advanceUntilIdle() }
                val want = vector.at("mark").text()?.substringBefore('|')?.let { "$it|$key" } to vector.at("messages").toString().toInt()
                val stored = c.dao.messages.single { it.role == "assistant" }.sentBeforeConfirmed; val shown = c.vm.state.value.messages.last { it.role == "assistant" }.sentBeforeConfirmed
                if (want != (stored to s.e2eeMessageCount) || shown != stored) wrong += "$name: stored $stored, shown $shown, counted ${s.e2eeMessageCount}; the kit: $want"
            } finally { tls.cancel(); s.onRecordSettled = null; s.clearDerivedState(resetCounts = true); advanceUntilIdle() }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** protects: the same when the record settles after the reply ended and before its row has landed in the store: the rewrite found no row, and the row then came with the old mark. */
    @Test fun aRecordThatSettlesWhileTheRowIsOnItsWayIsNotUndone() = runTest(dispatcher) {
        val landing = CompletableDeferred<Unit>(); val tls = CompletableDeferred<TlsAttestation>()
        val c = chat("zai-org/S30-LANDING", settleMs = 300, storeOver = { dao -> object : ai.teemoon.chat.ChatDao by dao {
            override suspend fun upsertMessage(message: ai.teemoon.chat.MessageEntity) { if (message.status == "complete") landing.await(); dao.upsertMessage(message) }
        } }, services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, directBase = { "https://model.example" }, verifyTls = { tls.await() },
            now = { AttestationRecord.preview.fetchedAt })) { s -> s.tlsAttestation = null; s.verifyTls(s.activeProvider!!) }
        val repo = ai.teemoon.chat.ChatRepository(c.dao)
        c.session.onRecordSettled = { k, raw -> val o = ai.teemoon.chat.SentBeforeConfirmed.Outcome.entries.first { it.rawValue == raw }
            c.vm.resolveSentMarks(k, o); backgroundScope.launch { repo.settleSentBeforeConfirmed(k, o) } }
        try {
            c.vm.send("hello"); advanceUntilIdle(); c.vm.answerStillChecking(sendIt = true); advanceUntilIdle()
            assertEquals("precondition: the reply ended, marked", "pending", c.vm.state.value.messages.last().sentBeforeConfirmed?.substringBefore('|'))
            assertTrue("precondition: its row is on its way", c.dao.messages.none { it.status == "complete" })
            tls.complete(TlsAttestation.Verified); advanceUntilIdle()
            landing.complete(Unit); advanceUntilIdle()
            assertEquals("complete" to null, c.dao.messages.single { it.role == "assistant" }.let { it.status to it.sentBeforeConfirmed })
        } finally { landing.complete(Unit); tls.cancel(); c.session.onRecordSettled = null; c.session.clearDerivedState(resetCounts = true); advanceUntilIdle() }
    }

    private fun marks(rows: List<ai.teemoon.chat.MessageEntity>) = rows.sortedBy { it.timestamp }.map { it.role to it.sentBeforeConfirmed?.substringBefore('|') }

    /**
     * A reply that streams until [end] has landed: NVIDIA didn't answer, the user sent anyway, and then the check of the record it went out on ends. Gives the marks while it still streams
     * (the store's), and after it ended (the store's, and the screen's), the marks rewritten as MainActivity wires it.
     */
    private fun marksWhenTheCheckEndsMidReply(model: String, end: NrasVerification): List<List<Pair<String, String?>>> {
        var seen: List<List<Pair<String, String?>>> = emptyList()
        runTest(dispatcher) {
            sentWhileNvidiaIsAsked(model, NrasVerification.Inconclusive("NVIDIA attestation service unreachable")) { c ->
                val repo = ai.teemoon.chat.ChatRepository(c.dao)
                c.session.onRecordSettled = { key, raw -> val o = ai.teemoon.chat.SentBeforeConfirmed.Outcome.entries.first { it.rawValue == raw }
                    c.vm.resolveSentMarks(key, o); backgroundScope.launch { repo.settleSentBeforeConfirmed(key, o) } }
                val streaming = CompletableDeferred<Unit>(); c.transport.midReply = { streaming.await() }
                c.vm.answerStillChecking(sendIt = true, askedKey = c.session.confirmationKey(pending = false)); advanceUntilIdle()
                assertEquals("precondition: the reply streams", 1, c.transport.calls)
                c.session.gpuAttestation = end; advanceUntilIdle()
                val meanwhile = marks(c.dao.messages)
                streaming.complete(Unit); advanceUntilIdle()
                seen = listOf(meanwhile, marks(c.dao.messages), c.vm.state.value.messages.map { it.role to it.sentBeforeConfirmed?.substringBefore('|') })
            }
        }
        return seen
    }
    /** protects: a check that ends while the reply streams (found on the emulator, 2026-12-25): its question's and its reply's mark follow it at once, and the reply's end leaves them so. */
    @Test fun aGreenEndMidReplyClearsTheMark() =
        assertEquals(List(3) { listOf("user" to null, "assistant" to null) }, marksWhenTheCheckEndsMidReply("zai-org/S30-MID-GREEN", NrasVerification.Verified))
    @Test fun aFailureMidReplyMarksItFailed() =
        assertEquals(List(3) { listOf("user" to "failed", "assistant" to "failed") }, marksWhenTheCheckEndsMidReply("zai-org/S30-MID-RED", NrasVerification.Failed("NVIDIA attestation verdict: FAIL")))

    /**
     * protects: the mark is stored as the message leaves, on the question and on its reply, in the save that marks them sealed. The app killed while the reply streams comes back with "didn't
     * finish" and the line that says how it was sent. Until 2026-12-25 the line was written with the reply's end, which a kill never reaches.
     */
    @Test fun aKillMidReplyKeepsHowItWasSent() = runTest(dispatcher) {
        for (how in listOf("pending", "unconfirmed", null)) {
            val tls = CompletableDeferred<TlsAttestation>()
            val c = chat("zai-org/S30-KILL-$how", settleMs = 300, services = ConfidentialSession.Services(tierDeadlineMs = null, skipLiveAttestation = true, directBase = { "https://model.example" },
                verifyTls = { tls.await() }, now = { AttestationRecord.preview.fetchedAt })) { s ->
                if (how == "pending") { s.tlsAttestation = null; s.verifyTls(s.activeProvider!!) }
                if (how == "unconfirmed") s.gpuAttestation = NrasVerification.Inconclusive("NVIDIA attestation service unreachable")
            }
            val streaming = CompletableDeferred<Unit>(); c.transport.midReply = { streaming.await() }
            try {
                c.vm.send("hello"); advanceUntilIdle()
                if (how != null) { assertEquals("$how: marked before it left", listOf("user" to null, "assistant" to null), marks(c.dao.messages)); c.vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
                assertEquals("precondition: the reply streams", 1, c.transport.calls)
                val kept = c.dao.messages.sortedBy { it.timestamp }   // what a kill now leaves
                assertEquals("$how", listOf("user" to how, "assistant" to how), marks(kept)); assertTrue(kept.all { it.isE2EE })
                val next = ChatViewModel(repo = ai.teemoon.chat.ChatRepository(c.dao), threadId = "t", provider = { null }, makeTransport = { _, _, _, _, _, _, _ -> error("nothing is sent") })
                next.restore(kept)
                val reply = next.state.value.messages.last()
                val line = when (how) { "pending" -> ReplyMarkerCopy.SENT_WHILE_CHECKING; "unconfirmed" -> ReplyMarkerCopy.SENT_UNCONFIRMED; else -> null }
                assertEquals("$how", "marker.didntFinish" to line, reply.marker to sentMarkOf(reply.sentBeforeConfirmed)?.let { ReplyMarkerCopy.text(it.first) })
            } finally { streaming.complete(Unit); tls.cancel(); advanceUntilIdle(); c.session.clearDerivedState(resetCounts = true); advanceUntilIdle() }
        }
    }

    /**
     * protects: Think Harder with "send anyway" is a send like any other. Its own new row and its question say how it was sent from the gate save on, so a kill mid-reply keeps the line (and the old
     * answer); a green end clears both marks and counts the reply, a failure marks both and counts nothing, whether it comes while the reply streams or after it; and a stop keeps the line too.
     */
    @Test fun thinkHarderSentAnywaySaysSoOnItsOwnRowAndItsQuestion() = runTest(dispatcher) {
        val out = NrasVerification.Inconclusive("NVIDIA attestation service unreachable"); val wrong = ArrayList<String>()
        for (end in listOf("pass", "fail", "kill", "stop")) for (midReply in listOf(true, false)) {
            if (!midReply && end in listOf("kill", "stop")) continue
            val name = "$end${if (midReply) ", mid-reply" else ""}"
            val c = chat("zai-org/S30-HARDER-$end-$midReply"); val s = c.session; val repo = ai.teemoon.chat.ChatRepository(c.dao)
            s.onRecordSettled = { key, raw -> val o = ai.teemoon.chat.SentBeforeConfirmed.Outcome.entries.first { it.rawValue == raw }
                c.vm.resolveSentMarks(key, o); backgroundScope.launch { repo.settleSentBeforeConfirmed(key, o) } }
            val streaming = CompletableDeferred<Unit>()
            try {
                c.vm.send("hello"); advanceUntilIdle()
                val old = c.dao.messages.single { it.role == "assistant" }; val counted = s.e2eeMessageCount
                assertEquals("precondition: a confirmed first answer", listOf("user" to null, "assistant" to null) to 2, marks(c.dao.messages) to counted)
                s.gpuAttestation = out; c.transport.midReply = { streaming.await() }
                c.vm.thinkHarder(old.id); advanceUntilIdle()
                assertTrue("precondition: it asks", c.vm.state.value.hardwareConfirmRequested)
                c.vm.answerStillChecking(sendIt = true, askedKey = s.confirmationKey(pending = false)); advanceUntilIdle()
                assertEquals("precondition: the new reply streams", 2, c.transport.calls)
                fun own() = c.dao.messages.filter { it.role == "user" || it.id != old.id }
                val streamed = own(); assertEquals("$name: the rows as it left", listOf("user" to "unconfirmed", "assistant" to "unconfirmed"), marks(streamed))
                assertTrue("$name: the old answer went before the new one came", c.dao.messages.any { it.id == old.id })
                fun settle() { s.gpuAttestation = if (end == "pass") NrasVerification.Verified else NrasVerification.Failed("NVIDIA attestation verdict: FAIL") }
                val want: Pair<List<String?>, Int> = when (end) {
                    "kill" -> {
                        val next = ChatViewModel(repo = repo, threadId = "t", provider = { null }, makeTransport = { _, _, _, _, _, _, _ -> error("nothing is sent") })
                        next.restore(c.dao.messages.sortedBy { it.timestamp }); val reply = next.state.value.messages.last()
                        assertEquals("marker.didntFinish" to ReplyMarkerCopy.SENT_UNCONFIRMED, reply.marker to sentMarkOf(reply.sentBeforeConfirmed)?.let { ReplyMarkerCopy.text(it.first) })
                        listOf("unconfirmed", "unconfirmed") to counted
                    }
                    "stop" -> { c.vm.stop(); streaming.complete(Unit); advanceUntilIdle(); listOf("unconfirmed", "unconfirmed") to counted }
                    else -> { if (midReply) settle(); advanceUntilIdle(); streaming.complete(Unit); advanceUntilIdle(); if (!midReply) settle(); advanceUntilIdle()
                        assertTrue("$name: the new answer replaces the old one", c.dao.messages.none { it.id == old.id })
                        if (end == "pass") listOf(null, null) to counted + 2 else listOf("failed", "failed") to counted }
                }
                val got = marks(own()).map { it.second } to s.e2eeMessageCount
                if (got != want) wrong += "$name: $got, wanted $want"
                if (end != "kill") c.vm.state.value.messages.filter { it.role == "user" || it.id != old.id }.map { it.sentBeforeConfirmed?.substringBefore('|') }.let { if (it != want.first) wrong += "$name: the screen says $it" }
            } finally { streaming.complete(Unit); advanceUntilIdle(); s.onRecordSettled = null; s.clearDerivedState(resetCounts = true); advanceUntilIdle() }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** protects: a message the last gate refuses, after its rows were marked and before anything left, says nowhere that it was sent; a question sent before keeps what that send said. */
    @Test fun aMessageThatNeverLeftLosesTheMarkAgain() = runTest(dispatcher) {
        val saving = CompletableDeferred<Unit>(); var held = false
        val c = chat("zai-org/S30-NEVER-LEFT", storeOver = { dao -> object : ai.teemoon.chat.ChatDao by dao {
            override suspend fun gateSave(questionId: String, at: Long?, reply: ai.teemoon.chat.MessageEntity) { dao.gateSave(questionId, at, reply); if (held) saving.await() }
        } }) { s -> s.gpuAttestation = NrasVerification.Inconclusive("NVIDIA attestation service unreachable") }
        try {
            c.vm.send("first"); advanceUntilIdle(); c.vm.answerStillChecking(sendIt = true, askedKey = c.session.confirmationKey(pending = false)); advanceUntilIdle()
            val first = marks(c.dao.messages); assertEquals("precondition", listOf("user" to "unconfirmed", "assistant" to "unconfirmed"), first)
            // another record, and the same question asked harder: it is refused after its rows were saved
            val old = c.dao.messages.first { it.role == "user" }.sentBeforeConfirmed
            c.session.attestation = c.session.attestation!!.let { it.copy(fetchedAt = it.fetchedAt.plusSeconds(60)) }
            c.session.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate); c.session.tlsAttestation = TlsAttestation.Verified; c.session.lastRequestUsedE2EE = true
            c.session.gpuAttestation = NrasVerification.Inconclusive("NVIDIA attestation service unreachable")
            held = true
            c.vm.thinkHarder(c.vm.state.value.messages.last().id); advanceUntilIdle()
            if (c.vm.state.value.hardwareConfirmRequested) { c.vm.answerStillChecking(sendIt = true, askedKey = c.session.confirmationKey(pending = false)); advanceUntilIdle() }
            assertTrue("precondition: its rows are saved with another record's mark", c.dao.messages.single { it.role == "user" }.sentBeforeConfirmed.let { it != null && it != old })
            c.session.gpuAttestation = NrasVerification.Failed("NVIDIA attestation verdict: FAIL")
            saving.complete(Unit); advanceUntilIdle()
            assertEquals("precondition: nothing left", 1, c.transport.calls)
            assertEquals("the store", first, marks(c.dao.messages)); assertEquals(old, c.dao.messages.single { it.role == "user" }.sentBeforeConfirmed)
            assertEquals("the screen", listOf(old, old), c.vm.state.value.messages.map { it.sentBeforeConfirmed })
        } finally { saving.complete(Unit); c.session.clearDerivedState(resetCounts = true); advanceUntilIdle() }
    }

    /** protects: what the question is not for: evidence still ends the turn with nothing sent and no question, and a clean end sends as before. */
    @Test fun aFailureUnderAWaitingMessageStillRefuses() = runTest(dispatcher) {
        sentWhileNvidiaIsAsked("zai-org/S30-NVIDIA-NO", NrasVerification.Failed("NVIDIA attestation verdict: FAIL")) { c ->
            assertEquals(0, c.transport.calls); assertFalse(c.vm.state.value.hardwareConfirmRequested); assertTrue(c.vm.state.value.error != null)
        }
        sentWhileNvidiaIsAsked("zai-org/S30-NVIDIA-YES", NrasVerification.Verified) { c ->
            assertEquals(1, c.transport.calls); assertEquals(null, c.dao.messages.single { it.role == "assistant" }.sentBeforeConfirmed)
        }
    }

    /** 1.1.2 (iOS anInconclusiveProvenanceLookupNeverAsks): an inconclusive provenance lookup is information only: no question, the send goes out sealed. */
    @Test fun anInconclusiveProvenanceLookupNeverAsks() = runTest(dispatcher) {
        val c = chat("zai-org/S30-T2B-PROBE") { s -> s.imageProvenance = null; s.provenanceUnchecked = true }
        val s = c.session
        assertEquals(AttestationState.OK, s.chipState)
        assertEquals("an inconclusive lookup asked", TrustSendPolicy.ALLOW, s.sendPolicy)
        c.vm.send("hello"); advanceUntilIdle()
        assertEquals(1, c.transport.calls)
    }
}
