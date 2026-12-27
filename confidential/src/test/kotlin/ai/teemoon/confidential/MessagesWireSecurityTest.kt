// android-side red tests for the 1.2.2 security review of (iOS port pending (1.2.2)).
//
// The Messages wire is plain TLS on every host, near.ai's /v1/messages included. So the trust ladder's "switch to an end-to-end
// encrypted model" never resolves to a setup on that wire (with none on the chat wire it offers to add near.ai), a pick from the
// encrypted-only picker is never written onto one, a near.ai Messages setup owes the downgrade ask for any model in the sealed record
// (round 2, D1: keyed by model, not setup) in its own words (D4), deleting one setup keeps another's record (D2), and a near.ai TEE model id over /v1/messages — on the gateway or a model's
// direct host — never starts an attestation or signature request.
package ai.teemoon.confidential

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

class MessagesWireSecurityTest {
    @Before fun offline() {
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
    }

    private val ownFleet = "z-ai/glm-5.3-flash"
    private fun nearMessages(id: String = "m", model: String = ownFleet, endpoint: String = "https://cloud-api.near.ai/v1/messages") =
        Provider.nearAI.copy(id = id, endpoint = endpoint, model = model)

    // MARK: 1. the encrypted-model call to action

    @Test fun aMessagesSetupNeverReceivesTheSwitch() {
        val cta = EncryptedModelCTA.resolve(nearMessages(), hasKey = true)
        assertEquals("with no near.ai chat setup: the add-near.ai path, not an edit of the Messages one", EncryptedModelCTA.AddNearAIKey(null), cta)
        assertFalse(cta.opensPicker)
        assertEquals(EncryptedModelCTA.AddNearAIKey(null), EncryptedModelCTA.resolve(nearMessages(), hasKey = false))
        val chat = Provider.nearAI.copy(id = "c")
        assertEquals("control", EncryptedModelCTA.SwitchToNearAI(chat), EncryptedModelCTA.resolve(chat, hasKey = true))
    }

    /** The picker's pick is written onto its setup only when that setup is near.ai on the chat wire. */
    @Test fun anEncryptedPickIsNeverWrittenOntoAMessagesSetup() {
        assertFalse(EncryptedModelCTA.acceptsEncryptedPick(nearMessages()))
        assertFalse(EncryptedModelCTA.acceptsEncryptedPick(nearMessages(endpoint = "https://glm-5-1.completions.near.ai/v1/messages")))
        assertFalse(EncryptedModelCTA.acceptsEncryptedPick(Provider(id = "a", name = "anthropic", endpoint = "https://api.anthropic.com/v1/messages", model = "x")))
        assertFalse(EncryptedModelCTA.acceptsEncryptedPick(Provider.fireworks))
        assertTrue(EncryptedModelCTA.acceptsEncryptedPick(Provider.nearAI))
    }

    // MARK: 8. the downgrade ask on a near.ai Messages setup

    /**
     * D1 (the maintainer's process: 2026-12-18): the seal rule is keyed by MODEL, not by setup. Any near.ai setup that will send
     * plain owes the ask for a model in the sealed-models record, whether or not this setup ever sealed it. Until round 2 a Messages setup
     * asked only for a model sealed through that same setup id; this test pinned that (it asserted NO ask here) and is flipped.
     */
    @Test fun aMessagesSetupAsksForAModelSealedOnAnotherSetup() {
        val sealed = SealedModels(InMemorySealedModelStore())
        sealed.arm(ownFleet, setupID = Provider.nearAI.id)   // sealed on the chat setup
        assertTrue("a second setup, on /v1/messages, with the same model asks", TierDowngrade.owed(nearMessages(id = "second"), sealed.read, sealed.setupsRead))
        assertTrue("the id-only overload agrees", TierDowngrade.owed(nearMessages(), setOf(ownFleet)))
        assertTrue("and the no-marks overload", TierDowngrade.owed(nearMessages(), sealed.read))
        assertFalse("a model never sealed anywhere: no ask", TierDowngrade.owed(nearMessages(model = "anthropic/claude-haiku-5-5"), sealed.read, sealed.setupsRead))
    }

    /**
     * Review N1 (HIGH). After an upgrade from 1.2.1 the sealed-models record holds M but no setup mark exists (1.2.1 wrote none). The user
     * edits their near.ai setup to /v1/messages: the next send is plain, and it must ask.
     */
    @Test fun afterTheUpgradeASetupEditedToMessagesAsks() {
        val store = InMemorySealedModelStore().apply { write(setOf(ownFleet)) }   // 1.2.1's record: ids only
        val sealed = SealedModels(store)
        assertEquals(SealedModels.Read.Ids(emptySet()), sealed.setupsRead)
        val edited = Provider.nearAI.copy(model = ownFleet, endpoint = "https://cloud-api.near.ai/v1/messages")
        assertEquals(Provider.WireFormat.ANTHROPIC_MESSAGES, edited.wireFormat)
        assertTrue(TierDowngrade.owed(edited, sealed.read, sealed.setupsRead))
        val session = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { edited },
            services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = sealed)
        assertTrue(session.sealedModelWentPlain)
        assertNotNull(session.tierDowngradeAsk)
    }

    @Test fun theDowngradeAskStaysForAModelSealedOnThatSetup() {
        val sealed = SealedModels(InMemorySealedModelStore())
        sealed.arm(ownFleet, setupID = "m")   // the setup was on the chat wire then, and has since moved to /v1/messages
        assertTrue(TierDowngrade.owed(nearMessages(id = "m"), sealed.read, sealed.setupsRead))
        // D1: flipped from assertFalse — the model was sealed, so another Messages setup with it asks too
        assertTrue("another Messages setup with the same model", TierDowngrade.owed(nearMessages(id = "other"), sealed.read, sealed.setupsRead))
        val session = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { nearMessages(id = "m") },
            services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = sealed)
        assertTrue(session.sealedModelWentPlain)
        session.acceptPlainModel()
        assertFalse("answered once, it doesn't ask again", session.sealedModelWentPlain)
        assertFalse(TierDowngrade.owed(nearMessages(id = "m"), sealed.read, sealed.setupsRead, sealed.acceptedRead))
        // R1 (review round 3): flipped from assertFalse — a Messages setup's answer is its own; the model stays armed for the others
        assertTrue("answered on this setup: the other setup still asks", TierDowngrade.owed(nearMessages(id = "other"), sealed.read, sealed.setupsRead, sealed.acceptedRead))
    }

    /** A setup mark is extra data: it can add an ask, never remove one. A mark whose id left the record (answered) doesn't bring it back. */
    @Test fun aSetupMarkNeverTurnsTheAskOff() {
        val store = InMemorySealedModelStore().apply { write(setOf(ownFleet)); writeSetups(setOf(SealedModels.entry("elsewhere", ownFleet))) }
        assertTrue(TierDowngrade.owed(nearMessages(id = "m"), SealedModels(store).read, SealedModels(store).setupsRead))
        assertTrue("an unreadable mark list still asks", TierDowngrade.owed(nearMessages(id = "m"), SealedModels.Read.Ids(setOf(ownFleet)), SealedModels.Read.Unreadable))
        assertTrue("an unreadable record asks", TierDowngrade.owed(nearMessages(id = "m"), SealedModels.Read.Unreadable, SealedModels.Read.Ids(emptySet())))
    }

    // MARK: D4. the ask's words on a Messages setup

    /** The route is the cause on a Messages setup, so the words say so; "near.ai moved it out of its enclaves" stays for the chat wire. */
    @Test fun theAskOnAMessagesSetupNamesTheRouteNotAnEnclaveMove() {
        val sealed = SealedModels(InMemorySealedModelStore()).apply { arm(ownFleet, setupID = Provider.nearAI.id) }
        val messages = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { nearMessages(id = "second") },
            services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = sealed)
        val ask = messages.tierDowngradeAsk!!
        val name = ai.teemoon.providers.ModelCatalog.compactName(ownFleet)
        assertEquals(TierDowngrade.DOWNGRADE_ASK_MESSAGES_ROUTE_TITLE, ask.title)
        assertEquals(TierDowngrade.messagesRouteMessage(name), ask.message)
        // approved: the maintainer, 2026-12-26
        assertEquals("send without end-to-end encryption?", ask.title)
        assertEquals("this setup uses near.ai's Messages API, which isn't end-to-end encrypted. near.ai can read this message. earlier messages to $name were end-to-end encrypted.", ask.message)
        assertFalse("never the enclave-move words", ask.message.contains("enclaves"))

        NearAIModelCatalog.recordTiers(mapOf(ownFleet to NearAIModelCatalog.Confidentiality.PROXIED))
        val chat = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { Provider.nearAI.copy(model = ownFleet) },
            services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = sealed)
        assertEquals("the chat wire keeps the approved card", TierDowngrade.message(name), chat.tierDowngradeAsk?.message)
        assertEquals(TierDowngrade.title(name), chat.tierDowngradeAsk?.title)
    }

    // MARK: R1. "send without encryption" on a Messages setup is that setup's consent, not the model's

    /**
     * R1 (review round 3, MEDIUM; the maintainer's process: 2026-12-18: per-setup consent). Accepting the route ask on Messages
     * setup B removed model M from `nearai.sealedModels` for EVERY setup: if near.ai later moved M out of its enclaves, chat setup A's
     * next turn went plain with no ask; and A re-armed M on each sealed send, so alternating A and B re-asked on B every time.
     */
    @Test fun acceptingOnAMessagesSetupLeavesTheModelArmedForTheOthers() {
        val store = InMemorySealedModelStore()
        val sealed = SealedModels(store)
        val a = Provider.nearAI.copy(id = "a", model = ownFleet)
        val b = nearMessages(id = "b")
        sealed.arm(ownFleet, setupID = "a")   // A sent M sealed
        val onB = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { b },
            services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = sealed)
        assertTrue(onB.sealedModelWentPlain)
        onB.acceptPlainModel()
        assertFalse("B answered: B doesn't ask again", onB.sealedModelWentPlain)
        assertEquals("the model stays armed", setOf(ownFleet), store.read())
        assertEquals("the acceptance is B's own", setOf(SealedModels.entry("b", ownFleet)), store.readAccepted())

        // near.ai moves M out of its enclaves: A's next turn would go plain, and must ask
        NearAIModelCatalog.recordTiers(mapOf(ownFleet to NearAIModelCatalog.Confidentiality.PROXIED))
        val onA = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { a },
            services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = sealed)
        assertTrue("A still asks: B's answer was never A's", onA.sealedModelWentPlain)
        assertTrue(TierDowngrade.owed(a, sealed.read, sealed.setupsRead, sealed.acceptedRead))
        assertTrue("another Messages setup asks too", TierDowngrade.owed(nearMessages(id = "c"), sealed.read, sealed.setupsRead, sealed.acceptedRead))
    }

    @Test fun aSealedSendOnAnotherSetupNeverReAsksOnTheOneThatAnswered() {
        val sealed = SealedModels(InMemorySealedModelStore())
        val b = nearMessages(id = "b")
        sealed.arm(ownFleet, setupID = "a")
        val onB = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { b },
            services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = sealed)
        onB.acceptPlainModel()
        repeat(3) {
            sealed.arm(ownFleet, setupID = "a")   // A sends sealed again
            assertFalse("B doesn't re-ask after A's sealed send (round $it)", onB.sealedModelWentPlain)
        }
    }

    /** B's own sealed send (back on the chat wire) withdraws B's acceptance: a later move to /v1/messages asks again. */
    @Test fun aSealedSendThroughTheSetupWithdrawsItsAcceptance() {
        val store = InMemorySealedModelStore()
        val sealed = SealedModels(store)
        sealed.arm(ownFleet, setupID = "a")
        sealed.accept(nearMessages(id = "b"))
        assertFalse(TierDowngrade.owed(nearMessages(id = "b"), sealed.read, sealed.setupsRead, sealed.acceptedRead))
        sealed.arm(ownFleet, setupID = "b")
        assertNull(store.readAccepted())
        assertTrue(TierDowngrade.owed(nearMessages(id = "b"), sealed.read, sealed.setupsRead, sealed.acceptedRead))
    }

    /** An unreadable acceptance list is never "accepted": the ask stands. */
    @Test fun anUnreadableAcceptanceListStillAsks() {
        assertTrue(TierDowngrade.owed(nearMessages(id = "b"), SealedModels.Read.Ids(setOf(ownFleet)), SealedModels.Read.Ids(emptySet()), SealedModels.Read.Unreadable))
    }

    /** Deleting a setup takes its own acceptance entries with it, and only its own; the last near.ai setup clears them all (D2). */
    @Test fun deletingASetupRemovesItsOwnAcceptance() {
        val store = InMemorySealedModelStore()
        val sealed = SealedModels(store)
        val a = Provider.nearAI.copy(id = "a", model = ownFleet)
        val b = nearMessages(id = "b"); val c = nearMessages(id = "c")
        sealed.arm(ownFleet, setupID = "a")
        sealed.accept(b); sealed.accept(c)
        sealed.setupRemoved(b, remaining = listOf(a, c))
        assertEquals(setOf(SealedModels.entry("c", ownFleet)), store.readAccepted())
        assertEquals("the model stays armed", setOf(ownFleet), store.read())
        sealed.setupRemoved(c, remaining = listOf(a))
        assertNull(store.readAccepted())
        sealed.accept(nearMessages(id = "d"))
        sealed.setupRemoved(a, remaining = listOf(Provider.openRouter))
        assertNull(store.read()); assertNull(store.readAccepted())
    }

    /**
     * Re-review follow-up 1: the preset near.ai setup has a fixed id (Provider.nearAI). It answers "send without encryption" on
     * /v1/messages, is edited to another host, deleted (off near.ai at delete time), re-added from the preset — same id — and edited back
     * to /v1/messages. Its old acceptance must not survive the delete: the next plain send asks.
     */
    @Test fun aPresetSetupDeletedOffNearAILeavesNoAcceptanceForItsReAdd() {
        val store = InMemorySealedModelStore()
        val sealed = SealedModels(store)
        val chat = Provider.nearAI.copy(id = "a", model = ownFleet)
        val preset = nearMessages(id = Provider.nearAI.id)
        sealed.arm(ownFleet, setupID = "a")
        sealed.arm(ownFleet, setupID = preset.id); sealed.accept(preset)   // a mark and an acceptance under the preset id
        assertFalse(TierDowngrade.owed(preset, sealed.read, sealed.setupsRead, sealed.acceptedRead))
        val elsewhere = preset.copy(endpoint = "https://openrouter.ai/api/v1/chat/completions")
        assertFalse(elsewhere.isNearAI)
        sealed.setupRemoved(elsewhere, remaining = listOf(chat))
        assertEquals("the deleted id's acceptance went with it", null, store.readAccepted())
        assertEquals("and its marks", setOf(SealedModels.entry("a", ownFleet)), store.readSetups())
        assertEquals("the model stays armed for the setups that remain", setOf(ownFleet), store.read())
        val readded = nearMessages(id = Provider.nearAI.id)   // re-added from the preset, edited back to /v1/messages
        assertTrue("the re-added setup asks", TierDowngrade.owed(readded, sealed.read, sealed.setupsRead, sealed.acceptedRead))
    }

    /**
     * Re-review follow-up 2 (pins the design): "send without encryption" on the chat wire removes the model from the record, and leaves a
     * Messages setup's own acceptance for that model where it is. That setup answered for its route; once the model is re-armed by
     * another setup's sealed send, it still doesn't ask.
     */
    @Test fun aChatWireAcceptLeavesMessagesAcceptancesBehind() {
        val store = InMemorySealedModelStore()
        val sealed = SealedModels(store)
        val b = nearMessages(id = "b")
        sealed.arm(ownFleet, setupID = "a")
        sealed.accept(b)
        sealed.accept(Provider.nearAI.copy(id = "a", model = ownFleet))   // chat wire: the model's removal
        assertNull(store.read())
        assertEquals("B's acceptance stays", setOf(SealedModels.entry("b", ownFleet)), store.readAccepted())
        sealed.arm(ownFleet, setupID = "a")
        assertFalse("B doesn't ask after the re-arm", TierDowngrade.owed(b, sealed.read, sealed.setupsRead, sealed.acceptedRead))
        assertTrue("another Messages setup does", TierDowngrade.owed(nearMessages(id = "c"), sealed.read, sealed.setupsRead, sealed.acceptedRead))
    }

    /** Re-review follow-up 4: an accepted Messages setup edited to the chat wire with a plain model asks — the acceptance never reaches the chat wire. */
    @Test fun anAcceptedMessagesSetupEditedToTheChatWireWithAPlainModelAsks() {
        val sealed = SealedModels(InMemorySealedModelStore())
        val b = nearMessages(id = "b")
        sealed.arm(ownFleet, setupID = "a")
        sealed.accept(b)
        NearAIModelCatalog.recordTiers(mapOf(ownFleet to NearAIModelCatalog.Confidentiality.PROXIED))
        val onChat = b.copy(endpoint = Provider.nearAI.endpoint)
        assertEquals(Provider.WireFormat.OPENAI_CHAT, onChat.wireFormat)
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { onChat },
            services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = sealed)
        assertTrue(s.sealedModelWentPlain)
        assertTrue(TierDowngrade.owed(onChat, sealed.read, sealed.setupsRead, sealed.acceptedRead))
    }

    /** Re-review follow-up 4: the acceptance is for the setup's model; a different sealed model on the same setup asks. */
    @Test fun changingTheModelOnAnAcceptedSetupAsks() {
        val sealed = SealedModels(InMemorySealedModelStore())
        val other = "z-ai/glm-5.3"
        sealed.arm(ownFleet, setupID = "a"); sealed.arm(other, setupID = "a")
        val b = nearMessages(id = "b")
        sealed.accept(b)
        assertFalse(TierDowngrade.owed(b, sealed.read, sealed.setupsRead, sealed.acceptedRead))
        assertTrue(TierDowngrade.owed(b.copy(model = other), sealed.read, sealed.setupsRead, sealed.acceptedRead))
    }

    /**
     * Re-review follow-up 3: arm runs from the transport and accept from the UI; each read-modify-write of a string set holds one lock,
     * so two concurrent updates never lose one. The store's reads are slowed so an unlocked pair would both read the old set.
     */
    @Test fun concurrentUpdatesNeverLoseAnEntry() {
        val store = object : SealedModelStore {
            @Volatile var held: Set<String>? = null; @Volatile var setups: Set<String>? = null; @Volatile var accepted: Set<String>? = null
            override fun read(): Set<String>? = held.also { Thread.sleep(20) }
            override fun write(ids: Set<String>?) { held = ids }
            override fun readSetups(): Set<String>? = setups.also { Thread.sleep(20) }
            override fun writeSetups(entries: Set<String>?) { setups = entries }
            override fun readAccepted(): Set<String>? = accepted.also { Thread.sleep(20) }
            override fun writeAccepted(entries: Set<String>?) { accepted = entries }
        }
        val sealed = SealedModels(store)
        val n = 6
        val start = java.util.concurrent.CyclicBarrier(n * 2)
        val threads = (0 until n).flatMap { i ->
            listOf(
                Thread { start.await(); sealed.arm("m$i", setupID = "s$i") },
                Thread { start.await(); sealed.accept(nearMessages(id = "b$i", model = "x$i")) },
            )
        }
        threads.forEach { it.start() }; threads.forEach { it.join() }
        assertEquals((0 until n).map { "m$it" }.toSet(), store.held)
        assertEquals((0 until n).map { SealedModels.entry("s$it", "m$it") }.toSet(), store.setups)
        assertEquals((0 until n).map { SealedModels.entry("b$it", "x$it") }.toSet(), store.accepted)
    }

    /** The chat wire is unchanged: the consent is the model's removal (rule 3, iOS). */
    @Test fun acceptingOnTheChatWireStillDisarmsTheModel() {
        val store = InMemorySealedModelStore()
        val sealed = SealedModels(store).apply { arm(ownFleet, setupID = "a") }
        sealed.accept(Provider.nearAI.copy(id = "a", model = ownFleet))
        assertNull(store.read()); assertNull(store.readAccepted())
    }

    // MARK: R2. an unreadable record never claims an earlier sealed send

    private fun unreadable() = object : SealedModelStore {
        override fun read(): Set<String>? = throw ClassCastException("a key of another type")
        override fun write(ids: Set<String>?) {}
        override fun readSetups(): Set<String>? = throw ClassCastException("a key of another type")
    }

    @Test fun anUnreadableRecordNeverSaysYouSentEncryptedBefore() {
        val name = ai.teemoon.providers.ModelCatalog.compactName(ownFleet)
        val messages = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { nearMessages(id = "b") },
            services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = SealedModels(unreadable()))
        val ask = messages.tierDowngradeAsk!!
        assertTrue(ask.recordUnreadable)
        assertEquals("this setup uses near.ai's Messages API, which isn't end-to-end encrypted. near.ai can read this message.", ask.message)

        NearAIModelCatalog.recordTiers(mapOf(ownFleet to NearAIModelCatalog.Confidentiality.PROXIED))
        val chat = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { Provider.nearAI.copy(model = ownFleet) },
            services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = SealedModels(unreadable()))
        val chatAsk = chat.tierDowngradeAsk!!
        assertTrue(chatAsk.recordUnreadable)
        assertEquals("the chat wire's card drops its earlier-messages line too",
            "near.ai now lists $name as running outside its secure enclaves, so near.ai could read new messages.", chatAsk.message)
    }

    @Test fun aReadableRecordKeepsTheSealedBeforeLine() {
        val sealed = SealedModels(InMemorySealedModelStore()).apply { arm(ownFleet, setupID = "a") }
        val ask = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { nearMessages(id = "b") },
            services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = sealed).tierDowngradeAsk!!
        assertFalse(ask.recordUnreadable)
        assertTrue(ask.message.contains("earlier messages to"))
    }

    @Test fun theSetupMarkIsIdsOnlyAndClearsWithTheList() {
        val store = InMemorySealedModelStore()
        val sealed = SealedModels(store)
        sealed.arm("Z-AI/GLM-5.3-Flash", setupID = "A0000000-0000-0000-0000-000000000001")
        assertEquals(setOf("z-ai/glm-5.3-flash"), store.read())
        assertEquals(setOf("A0000000-0000-0000-0000-000000000001 z-ai/glm-5.3-flash"), store.readSetups())
        sealed.clear()
        assertNull(store.read()); assertNull(store.readSetups())
    }

    /**
     * D2 (the maintainer's process: 2026-12-18; review N3): deleting a setup never wipes another setup's seal record. Only the
     * deleted setup's own marks go, until the last near.ai setup goes, which clears the record.
     */
    @Test fun deletingOneNearAISetupKeepsTheOthersRecord() {
        val store = InMemorySealedModelStore()
        val sealed = SealedModels(store)
        val a = Provider.nearAI.copy(id = "a", model = ownFleet)
        val b = Provider.nearAI.copy(id = "b", model = "z-ai/glm-5.3")
        val router = Provider.openRouter.copy(id = "r")
        sealed.arm(ownFleet, setupID = "a"); sealed.arm("z-ai/glm-5.3", setupID = "b")

        sealed.setupRemoved(a, remaining = listOf(b, router))
        assertEquals("b's model, and a's: the model rule outlives the setup", setOf(ownFleet, "z-ai/glm-5.3"), store.read())
        assertEquals("only a's marks went", setOf(SealedModels.entry("b", "z-ai/glm-5.3")), store.readSetups())
        assertTrue("b, moved to /v1/messages, still asks", TierDowngrade.owed(nearMessages(id = "b", model = "z-ai/glm-5.3"), sealed.read, sealed.setupsRead))

        sealed.setupRemoved(router, remaining = listOf(b))
        assertEquals("not a near.ai setup: nothing changes", setOf(ownFleet, "z-ai/glm-5.3"), store.read())

        sealed.setupRemoved(b, remaining = listOf(router))
        assertNull("the last near.ai setup gone clears the record", store.read()); assertNull(store.readSetups())
    }

    /** A near.ai Messages setup left behind keeps the record: D1 owes it the ask for a sealed model. */
    @Test fun aRemainingMessagesSetupKeepsTheRecord() {
        val store = InMemorySealedModelStore()
        val sealed = SealedModels(store).apply { arm(ownFleet, setupID = "a") }
        sealed.setupRemoved(Provider.nearAI.copy(id = "a"), remaining = listOf(nearMessages(id = "m")))
        assertEquals(setOf(ownFleet), store.read())
        assertTrue(TierDowngrade.owed(nearMessages(id = "m"), sealed.read, sealed.setupsRead))
    }

    /** The context the transport arms through names its setup, so a sealed request marks the setup it went through. */
    @Test fun aSealedRequestMarksItsSetup() {
        val record = AttestationRecord.preview
        val provider = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
        val sealed = SealedModels(InMemorySealedModelStore())
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { provider }, credentialFor = { "k" },
            services = ConfidentialSession.Services(skipLiveAttestation = true, now = { record.fetchedAt }), sealedModels = sealed).also { it.attestation = record }
        s.currentTeeContext()!!.noteSealedRequest()
        assertEquals(setOf("${provider.id} ${provider.model.lowercase()}"), sealed.setupsRead.let { (it as SealedModels.Read.Ids).ids })
    }

    // MARK: 9. a TEE model id over /v1/messages asks nothing of near.ai's attestation

    @Test fun aTeeModelOverMessagesStartsNoAttestationOrSignatureRequest() = runBlocking {
        for (endpoint in listOf("https://cloud-api.near.ai/v1/messages", "https://glm-5-1.completions.near.ai/v1/messages")) {
            NearAIModelCatalog.recordTiers(mapOf(ownFleet to NearAIModelCatalog.Confidentiality.TEE_OWN))
            val asked = ArrayList<String>()
            val services = ConfidentialSession.Services(
                directBase = { asked += "directBase $it"; "https://glm-5-1.completions.near.ai/v1" },
                fetchRecord = { base, _, _, _, _ -> asked += "record $base"; throw IOException("never") },
                verifyTls = { asked += "tls $it"; throw IOException("never") },
                verifyDcap = { asked += "dcap"; throw IOException("never") },
                fetchTiers = { asked += "tiers"; true },
            )
            val provider = nearMessages(endpoint = endpoint)
            val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { provider }, credentialFor = { "k" }, services = services, warn = {},
                sealedModels = SealedModels(InMemorySealedModelStore()))
            s.refreshAttestation()
            assertNull("$endpoint: nothing to seal under", s.prepareTurn())
            assertEquals("$endpoint: a plain model's state", AttestationState.NONE, s.attestationState)
            assertTrue("$endpoint asked near.ai's attestation: $asked", asked.none { it.startsWith("record") || it.startsWith("tls") || it.startsWith("dcap") || it.startsWith("directBase") })
            NearAIModelCatalog.resetTierCache()
        }
    }

    // MARK: 10. each public seal-record operation is atomic (trust review LOW, 2026-12-18)

    /**
     * Deterministic (replaces a 5,000-round barrier stress). A store whose first [SealedModelStore.writeSetups] after [armBlock] blocks on a
     * latch stands in for a slow SharedPreferences write: the blocked thread is mid-operation, past its model-id write and inside its
     * setup-mark write. While it is held, the other thread's operation must not complete: no interleaving in the middle of a public
     * seal-record operation, so no setup mark is left with no model id. After the release both finish and every mark names a model.
     */
    private class BlockingStore : SealedModelStore {
        @Volatile var held: Set<String>? = null; @Volatile var setups: Set<String>? = null
        val entered = java.util.concurrent.CountDownLatch(1); val release = java.util.concurrent.CountDownLatch(1)
        val armBlock = java.util.concurrent.atomic.AtomicBoolean(false)
        override fun read(): Set<String>? = held
        override fun write(ids: Set<String>?) { held = ids }
        override fun readSetups(): Set<String>? = setups
        override fun writeSetups(entries: Set<String>?) {
            if (armBlock.compareAndSet(true, false)) { entered.countDown(); check(release.await(10, java.util.concurrent.TimeUnit.SECONDS)) }
            setups = entries
        }
    }

    private fun holdOneAndRaceOther(blocked: (SealedModels) -> Unit, other: (SealedModels) -> Unit) {
        val store = BlockingStore()
        val sealed = SealedModels(store)
        sealed.arm(ownFleet, setupID = "seed")
        store.armBlock.set(true)
        val t1 = Thread { blocked(sealed) }.also { it.start() }
        assertTrue("the first operation reached its setup-mark write", store.entered.await(10, java.util.concurrent.TimeUnit.SECONDS))
        var otherDone = false
        val t2 = Thread { other(sealed); otherDone = true }.also { it.start() }
        t2.join(500)
        assertFalse("the other operation completed while the first was mid-write", otherDone)
        store.release.countDown()
        t1.join(10_000); t2.join(10_000)
        assertTrue(otherDone)
        val ids = (sealed.read as SealedModels.Read.Ids).ids
        val orphans = (sealed.setupsRead as SealedModels.Read.Ids).ids.filter { it.substringAfter(' ') !in ids }
        assertTrue("setup marks with no model id: $orphans (ids $ids)", orphans.isEmpty())
    }

    @Test fun anArmHeldMidWriteBlocksTheLastNearAIDeletesClear() = holdOneAndRaceOther({ it.arm(ownFleet, setupID = "a") }) { it.clear() }

    @Test fun anArmHeldMidWriteBlocksAChatWireAccept() = holdOneAndRaceOther({ it.arm(ownFleet, setupID = "a") }) { it.accept(ownFleet) }

    /** The other direction: a chat-wire accept held mid-write (its setup marks being filtered) blocks an arm. */
    @Test fun aChatWireAcceptHeldMidWriteBlocksAnArm() = holdOneAndRaceOther({ it.accept(ownFleet) }) { it.arm(ownFleet, setupID = "a") }

    /**
     * The latch tests above can't see the gap between an operation's helpers (each helper takes the lock itself, and no store call runs
     * between them), so this pins the property directly: while a public operation writes the record, the calling thread holds the
     * SealedModels monitor at least twice (the operation's own hold, and the helper's nested one). A public operation missing its
     * @Synchronized holds it once, and another thread can step into the gap. Held monitors come from ThreadMXBean, one entry per hold.
     */
    private class DepthProbeStore(val owner: () -> Any) : SealedModelStore {
        var held: Set<String>? = null; var setups: Set<String>? = null
        val depths = mutableListOf<Int>()
        private fun probe() {
            val info = java.lang.management.ManagementFactory.getThreadMXBean().getThreadInfo(longArrayOf(Thread.currentThread().threadId()), true, false)[0]
            val me = System.identityHashCode(owner())
            depths += info.lockedMonitors.count { it.identityHashCode == me }
        }
        override fun read() = held
        override fun write(ids: Set<String>?) { probe(); held = ids }
        override fun readSetups() = setups
        override fun writeSetups(entries: Set<String>?) { probe(); setups = entries }
    }

    private fun assertHeldAcrossHelpers(op: String, run: (SealedModels) -> Unit) {
        lateinit var sealed: SealedModels
        val store = DepthProbeStore { sealed }
        sealed = SealedModels(store)
        sealed.arm(ownFleet, setupID = "seed"); store.depths.clear()
        run(sealed)
        assertTrue("$op wrote nothing to probe", store.depths.isNotEmpty())
        assertTrue("$op: the SealedModels lock must be held across its helpers (depths ${store.depths})", store.depths.all { it >= 2 })
    }

    @Test fun armHoldsTheLockAcrossItsUpdates() = assertHeldAcrossHelpers("arm") { it.arm(ownFleet, setupID = "a") }

    @Test fun aChatWireAcceptHoldsTheLockAcrossItsUpdates() = assertHeldAcrossHelpers("accept(modelID)") { it.accept(ownFleet) }
}
