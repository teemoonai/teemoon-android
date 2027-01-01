// The trust page, the title lock and the hero of a held place: the shape follows the hold as the colour does.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.InMemorySealedModelStore
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.ResponseVerification
import ai.teemoon.confidential.SealedModels
import ai.teemoon.confidential.SignatureHold
import ai.teemoon.confidential.SignatureHoldCopy
import ai.teemoon.confidential.SignatureHolds
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A fully verified record, held at [phase]; null: not held. */
internal object HeldTrust {
    fun snapshot(phase: SignatureHold.Phase?, noRecord: Boolean = false): TrustSnapshot {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        val record = AttestationRecord.preview.copy(fetchedAt = java.time.Instant.now(), nvidiaPayload = "{}")
        val place = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
        NearAIModelCatalog.recordTiers(mapOf(place.model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val holds = SignatureHolds()
        // the session's own launches never run: the hold stays where it is put
        val never = CoroutineScope(object : kotlinx.coroutines.CoroutineDispatcher() { override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {} })
        val s = ConfidentialSession(never, { place }, services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = SealedModels(InMemorySealedModelStore()), signatureHolds = holds)
        s.attestation = record; s.lastRequestUsedE2EE = true
        s.imageProvenance = ai.teemoon.confidential.ManifestProvenance.AllVerified(listOf(ai.teemoon.confidential.ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList())
        val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", "")
        s.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate)
        s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
        if (phase != null) {
            fun wrong() = holds.note(ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.ContentMismatch("signed response hash does not match observed content")), place.model, 0)
            wrong()
            if (phase != SignatureHold.Phase.DUE) holds.checkStarted(place.model)
            when (phase) {
                SignatureHold.Phase.PASSED -> holds.checkEnded(place.model, SignatureHold.Check.PASSED)
                SignatureHold.Phase.FAILED -> holds.checkEnded(place.model, SignatureHold.Check.FAILED)
                SignatureHold.Phase.UNFINISHED -> holds.checkEnded(place.model, SignatureHold.Check.UNFINISHED)
                SignatureHold.Phase.BLOCKED -> wrong()
                else -> Unit
            }
            assertEquals(phase, holds.hold(place.model)?.phase)
        }
        if (noRecord) { s.attestation = null; s.attestationFetchFailed = true }
        return trustSnapshot(s, place)
    }
}

class HeldTrustTest {
    /** The card's buttons for each place it can stand, in order, are the shared rows' (conformance/vendor/signaturehold.json). */
    @Test fun theCardsButtonsAreTheSharedOnes() {
        val words = Json.parseToJsonElement(javaClass.getResourceAsStream("/signaturehold.json")!!.reader().readText()).jsonObject.getValue("words").jsonObject
        val label = words.getValue("button").jsonObject.mapValues { it.value.jsonPrimitive.content }
        val rows = words.getValue("card").jsonObject.getValue("buttons").jsonObject
        for (phase in SignatureHold.Phase.entries) {
            val row = rows.getValue(if (phase == SignatureHold.Phase.DUE) "checking" else phase.kit).jsonArray.map { label.getValue(it.jsonPrimitive.content) }
            assertEquals("$phase", row, E2EEAsk.signature(SignatureHold(phase, SignatureHold.Cause.REPLY_DIFFERS)).choices.map { it.label })
        }
    }

    /** After the new check the record's own count is zero again, and "no signed responses yet" would be false. */
    @Test fun theSignedRepliesStepFailsWhileHeldCountedFromTheHold() {
        for (phase in SignatureHold.Phase.entries) {
            val s = HeldTrust.snapshot(phase)
            val words = if (phase == SignatureHold.Phase.BLOCKED) "2 replies didn't check out" else "one reply didn't check out"
            val everyday = TrustChain.everyday(s.verdict.everydayLadder, halted = s.chainHalted).single { it.id == "signed" }
            val expert = s.expertNodes.single { it.id == "signed" }
            for (node in listOf(everyday, expert)) assertEquals("$phase", ChainNode.Status.FAIL to words, node.status to node.title)
            // the expert view says the everyday sentence under it
            for (node in listOf(everyday, expert)) assertEquals("$phase", ai.teemoon.confidential.KeyCustodyCopy.replySignatureFailed(s.modelName, if (phase == SignatureHold.Phase.BLOCKED) 2 else 1), node.detail)
            // and with no record at all
            val bare = HeldTrust.snapshot(phase, noRecord = true)
            for (node in listOf(TrustChain.everyday(bare.verdict.everydayLadder, halted = bare.chainHalted).single { it.id == "signed" }, bare.expertNodes.single { it.id == "signed" }))
                assertEquals("$phase, no record", ChainNode.Status.FAIL to words, node.status to node.title)
        }
        // not held: as before
        val free = HeldTrust.snapshot(null)
        assertEquals(ChainNode.Status.NOT_CHECKED, free.expertNodes.single { it.id == "signed" }.status)
        assertEquals(ChainNode.Status.NOT_CHECKED, TrustChain.everyday(free.verdict.everydayLadder).single { it.id == "signed" }.status)
    }

    @Test fun aHeldPlaceShowsTheBlockedShieldAndNeverSaysVerified() {
        val free = HeldTrust.snapshot(null)
        assertEquals("the control", "checkmark.shield.fill" to TrustTone.OK, free.heroIcon to free.heroTone)
        for (phase in SignatureHold.Phase.entries) {
            val s = HeldTrust.snapshot(phase)
            assertEquals("$phase", "xmark.shield.fill" to TrustTone.FAILED, s.heroIcon to s.heroTone)
            assertEquals("$phase", SignatureHoldCopy.LOCK, s.verdict.heroTitle)
            assertEquals("$phase", SignatureHoldCopy.state(phase), s.verdict.heroSubtitle)
            // the title's lock is the chip's tone: the closed lock in red
            assertEquals("$phase", SignatureHoldCopy.LOCK to TrustTone.FAILED, s.chip.label to s.chip.tone)
            assertFalse("$phase: ${s.metaLine}", "verified" in s.metaLine)
            // the steps that passed keep their own marks: what failed is a reply's signature, not them
            val passed = free.expertNodes.filter { it.status == ChainNode.Status.OK && it.id != "signed" }.map { it.id }
            assertTrue("$phase: ${free.expertNodes.map { it.id to it.status }}", passed.isNotEmpty())
            for (id in passed) s.expertNodes.single { it.id == id }.let { assertEquals("$phase $id", ChainNode.Status.OK to false, it.status to it.dimmed) }
        }
    }
}
