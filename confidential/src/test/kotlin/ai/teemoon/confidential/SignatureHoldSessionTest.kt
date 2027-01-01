// A mismatch heard by the holds starts the open place's new check, and the composer asks before anything goes.
package ai.teemoon.confidential

import ai.teemoon.providers.Provider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SignatureHoldSessionTest {
    private val provider = Provider(id = "p-near", name = "near.ai", endpoint = "https://cloud-api.near.ai/v1", model = "held-model")
    private val wrong = ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.ContentMismatch("signed response hash does not match observed content"))

    init { ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf("held-model" to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_OWN)) }

    @Test fun aMismatchStartsTheCheckAndTheComposerAsks() = runTest {
        val holds = SignatureHolds(); var fetches = 0
        val session = ConfidentialSession(backgroundScope, { provider }, sealedModels = SealedModels(InMemorySealedModelStore()), signatureHolds = holds,
            services = ConfidentialSession.Services(fetchRecord = { _, _, _, _, _ -> fetches++; throw java.io.IOException("offline") }, directBase = { "https://node.completions.near.ai/v1" }, tierDeadlineMs = null))
        advanceTimeBy(60_000); runCurrent()
        val before = fetches
        holds.note(wrong, provider.model, holds.wrongs(provider.model))
        advanceTimeBy(60_000); runCurrent()
        assertNotEquals("near.ai is asked again, at once", before, fetches)
        assertEquals(SignatureHold.Phase.UNFINISHED, session.signatureHold?.phase)
        assertEquals(TrustSendPolicy.BLOCK, session.composerPolicy)
        // the card's "send" once a check passed
        holds.checkStarted(provider.model); holds.checkEnded(provider.model, SignatureHold.Check.PASSED)
        session.releaseSignatureHold()
        assertNull("tapped: nothing more to ask", session.signatureCard)
        assertEquals(session.sendPolicyAfterConfirmations, session.composerPolicy)
        assertEquals("still held until a verified reply", SignatureHold.Phase.PASSED, session.signatureHold?.phase)
    }

    private val other = Provider(id = "p-other", name = "near.ai", endpoint = "https://cloud-api.near.ai/v1", model = "other-model")

    private fun TestScope.session(holds: SignatureHolds, active: () -> Provider, asked: () -> Unit = {}) = ConfidentialSession(backgroundScope, active,
        sealedModels = SealedModels(InMemorySealedModelStore()), signatureHolds = holds,
        services = ConfidentialSession.Services(fetchRecord = { _, _, _, _, _ -> asked(); throw java.io.IOException("offline") },
            directBase = { "https://node.completions.near.ai/v1" }, tierDeadlineMs = null))
    private fun TestScope.settle() { advanceTimeBy(60_000); runCurrent() }

    @Test fun aMismatchThatLandsWhileAnotherModelIsOpenIsCheckedWhenItsPlaceIsOpened() = runTest {
        val holds = SignatureHolds(); var active = other; var fetches = 0
        val session = session(holds, { active }) { fetches++ }
        settle()
        holds.note(wrong, provider.model, 0); settle()
        assertEquals("not the open place: no check", SignatureHold.Phase.DUE, holds.hold(provider.model)?.phase)
        val before = fetches
        active = provider; session.refreshAttestation(); settle()
        assertNotEquals(before, fetches)
        assertEquals(SignatureHold.Phase.UNFINISHED, session.signatureHold?.phase)
    }

    @Test fun aModelNoLongerAttestedIsNotLeftChecking() = runTest {
        ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf("plain-model" to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.PROXIED))
        val plain = provider.copy(model = "plain-model")
        assertTrue("precondition", ai.teemoon.providers.ProviderCapability.ATTESTATION !in plain.capabilities)
        val holds = SignatureHolds()
        val session = session(holds, { plain })
        settle()
        holds.note(wrong, plain.model, 0); settle()
        assertEquals("check again, or change model", SignatureHold.Phase.UNFINISHED, session.signatureHold?.phase)
        assertEquals(TrustSendPolicy.BLOCK, session.composerPolicy)
    }

    @Test fun anUnusedSendIsDroppedOnASwitchOfModel() = runTest {
        val holds = SignatureHolds(); var active = provider
        val session = session(holds, { active })
        settle()
        holds.note(wrong, provider.model, 0); settle()
        holds.checkStarted(provider.model); holds.checkEnded(provider.model, SignatureHold.Check.PASSED)
        session.releaseSignatureHold()
        assertTrue(holds.hasRelease(provider.model))
        active = other; session.refreshAttestation(); settle()
        active = provider; session.refreshAttestation(); settle()
        assertTrue("tapped for that message, not for a later one", !holds.hasRelease(provider.model) && session.signatureCard != null)
    }

    @Test fun theSummaryCountsTheHoldsRepliesAndReadsAsBeforeOnceItIsCleared() = runTest {
        val holds = SignatureHolds()
        val session = session(holds, { provider })
        settle()
        fun summary() = AttestationSummary.of(session, provider)
        holds.note(wrong, provider.model, 0); settle()
        assertEquals("the new check zeroed the record's count", 0, session.effectiveMismatchCount)
        assertEquals(1 to StepState.STUCK, summary().mismatchedResponseCount to summary().signedStep)
        holds.checkStarted(provider.model); holds.checkEnded(provider.model, SignatureHold.Check.PASSED)
        holds.note(ResponseVerification.Verified("a"), provider.model, holds.wrongs(provider.model)); settle()
        assertNull(session.signatureHold)
        assertEquals(0 to null, summary().mismatchedResponseCount to summary().signedStep)
    }

    /**
     * protects: a check that couldn't be made (NVIDIA out of reach) ended as "near.ai passed a new check" and offered "send". The session ends
     * the check here, from the record it fetched and that record's verdicts.
     */
    @Test fun theSessionPassesOnlyACheckThatWasMade() = runTest {
        val model = AttestationRecord.preview.model!!
        ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf(model to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_OWN))
        val place = provider.copy(model = model)
        val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
        var fetches = 0
        fun check(gpu: NrasVerification, tls: TlsAttestation): Pair<TrustSendPolicy, SignatureHold.Phase?> {
            val holds = SignatureHolds()
            val session = ConfidentialSession(backgroundScope, { place }, credentialFor = { "k" }, sealedModels = SealedModels(InMemorySealedModelStore()), signatureHolds = holds,
                services = ConfidentialSession.Services(directBase = { "https://gpu.invalid/v1" },
                    fetchRecord = { _, _, _, _, _ -> fetches++; AttestationRecord.preview.copy(providerID = place.id, fetchedAt = java.time.Instant.now(), nvidiaPayload = "{}") },
                    verifyManifests = null, fetchModelLayerManifest = null,
                    verifyDcap = { RecordDcapVerification(gateway = upToDate, model = upToDate) }, verifyNras = { _, _ -> gpu }, verifyTls = { tls }, tierDeadlineMs = null))
            session.refreshAttestation(); runCurrent()
            fetches = 0
            holds.note(wrong, model, 0); runCurrent()
            assertEquals("near.ai is asked again, at once", 1, fetches)
            advanceTimeBy(5_000); runCurrent()
            return session.sendPolicy to session.signatureHold?.phase
        }
        assertEquals(TrustSendPolicy.ALLOW to SignatureHold.Phase.PASSED, check(NrasVerification.Verified, TlsAttestation.Verified))
        assertEquals("the ordinary gate asks, and a check that couldn't be made is not a pass", TrustSendPolicy.CONFIRM to SignatureHold.Phase.UNFINISHED,
            check(NrasVerification.Inconclusive("NVIDIA attestation service unreachable"), TlsAttestation.Verified))
        assertEquals(TrustSendPolicy.BLOCK to SignatureHold.Phase.FAILED, check(NrasVerification.Verified, TlsAttestation.Failed("the certificate is not the attested one")))
    }
}
