// ports: teemoonTests/GatewayPinTests.swift (iOS v1.2.0; SDK track C1b, docs/NEARAI_SDK_C.md rules 4-5, TLA+ GatewayPin)
//
// The chat connection is pinned to the gateway's attested TLS key, and a refused pin sends nothing, never wedges, and
// refetches on the next send. The transport's half (the client a sealed request rides, the refusal's mapping) is
// inference's GatewayPinTransportTest.
package ai.teemoon.confidential

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.cert.CertificateFactory

class GatewayPinTest {
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }

    private val fp = "ab".repeat(32)

    /** A record whose gateway leg is bound: the live capture through fetch, the peer captured on its connection. */
    private fun boundRecord(): AttestationRecord = runBlocking {
        val c = LiveGatewayTLS.load()
        AttestationService.fetch(LiveGatewayTLS.BASE, "", providerID = "p", http = { _, _ -> error("unused") }, gatewayHttp = { _, _ -> Triple(200, c.body, c.peerSPKI) })
    }

    // MARK: the decision

    @Test fun aPeerOutsideThePinIsRefusedBeforeAnyByte() {
        assertEquals(GatewayPin.Decision.REFUSE_OUTSIDE_PIN, GatewayPin.decide(trustPassed = true, leafSPKI = "cd".repeat(32), pins = setOf(fp)))
        assertEquals(GatewayPin.Decision.REFUSE_OUTSIDE_PIN, GatewayPin.decide(trustPassed = true, leafSPKI = null, pins = setOf(fp)))
    }

    @Test fun aPinnedKeyThatFailsTheSystemTrustIsStillRefused() {
        assertEquals(GatewayPin.Decision.REFUSE_UNTRUSTED, GatewayPin.decide(trustPassed = false, leafSPKI = fp, pins = setOf(fp)))
    }

    @Test fun thePinnedKeyWithTheSystemTrustGoes() {
        assertEquals(GatewayPin.Decision.ACCEPT, GatewayPin.decide(trustPassed = true, leafSPKI = fp.uppercase(), pins = setOf(fp)))
    }

    // MARK: the handshake the pinned client inspects (OkHttp's network interceptor reads these certificates)

    private fun liveLeaf() = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(LiveGatewayTLS.load().peerLeafDER))

    @Test fun theLiveLeafPassesItsOwnPinAndNoOther() {
        val c = LiveGatewayTLS.load()
        GatewayPin.session(c.peerSPKI).inspect(listOf(liveLeaf()))           // no throw
        val other = GatewayPin.session("cd".repeat(32))
        val before = other.refusals
        try { other.inspect(listOf(liveLeaf())); fail("a leaf outside the pin must be refused") } catch (e: GatewayPinRefused) { /* expected */ }
        assertEquals(before + 1, other.refusals)
    }

    @Test fun aHandshakeWithNoCertificateIsRefused() {
        val s = GatewayPin.session("ef".repeat(32))
        try { s.inspect(emptyList()); fail() } catch (e: GatewayPinRefused) { /* expected */ }
        assertEquals(1, s.refusals)
    }

    // MARK: which client a request rides

    @Test fun sealedRequestsUseThePinnedClient() {
        val record = boundRecord()
        val pin = record.gatewayTLS!!.fingerprint!!
        val ctx = TeeContext(LiveGatewayTLS.BASE, "m", "", record, null, null)
        assertEquals(pin.lowercase(), ctx.pinnedFingerprint)
        // One session per pin, for the app's life: the same key in either case is the same session.
        assertSame(GatewayPin.session(pin), GatewayPin.session(pin.uppercase()))
        assertNotSame(GatewayPin.session(pin), GatewayPin.session("12".repeat(32)))
    }

    /**
     * 1.2.0 amendment (iOS): a gateway leg whose peer wasn't captured is Bound on the quote alone, and the chat is still
     * pinned to its attested key (the send-time pin is the real check).
     */
    @Test fun aBindingWithNoCapturedPeerStillPinsTheChat() {
        val c = LiveGatewayTLS.load()
        val record = runBlocking { AttestationService.fetch(LiveGatewayTLS.BASE, "", providerID = "p", http = { _, _ -> error("unused") }, gatewayHttp = { _, _ -> Triple(200, c.body, null) }) }
        assertNull(record.gatewayTLS?.peerSPKI)
        assertEquals(GatewayTLSBinding.Bound, record.gatewayTLSBinding)
        assertEquals(c.leg["tls_cert_fingerprint"]!!.toString().trim('"').removePrefix("0x").lowercase(), TeeContext(LiveGatewayTLS.BASE, "m", "", record, null, null).pinnedFingerprint)
    }

    /** A gateway binding that didn't hold gives no pin; the gate blocks that record anyway (SendGateRuleTest). */
    @Test fun anUnboundGatewayGivesNoPin() {
        val record = AttestationRecord.preview.copy(gatewayTLS = GatewayTLSEvidence(fingerprint = fp, peerSPKI = fp))
        assertNull(TeeContext(LiveGatewayTLS.BASE, "m", "", record, null, null).pinnedFingerprint)
    }

    /** No gateway leg, or one not asked for the fingerprint, makes no claim and so no pin (rule 7 asks instead; the preview itself is bound since iOS). */
    @Test fun noGatewayEvidenceGivesNoPin() {
        assertNull(TeeContext(LiveGatewayTLS.BASE, "m", "", AttestationRecord.preview.copy(gatewayTLS = null), null, null).pinnedFingerprint)
    }

    /** The preview's gateway is bound (iOS), so previews pin and never ask. */
    @Test fun thePreviewGatewayIsBoundAndPinned() {
        assertEquals(GatewayTLSBinding.Bound, AttestationRecord.preview.gatewayTLSBinding)
        assertEquals(true, AttestationRecord.preview.signingKeyBoundToHardware)
        assertEquals(AttestationRecord.PREVIEW_GATEWAY_FINGERPRINT, TeeContext(LiveGatewayTLS.BASE, "m", "", AttestationRecord.preview, null, null).pinnedFingerprint)
    }

    // MARK: a refusal at send time

    private fun session(): ConfidentialSession {
        val record = AttestationRecord.preview
        val p = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
        val s = ConfidentialSession(CoroutineScope(Dispatchers.Unconfined), { p }, services = ConfidentialSession.Services(skipLiveAttestation = true, now = { record.fetchedAt }), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        s.attestation = record
        return s
    }

    /**
     * pm's case: near.ai renewed its key between the fetch and the send. The send is refused once; the session is not
     * hard and doesn't block; the next send refetches before it goes (formal RotationRecovers).
     */
    @Test fun aRenewedCertificateRefusesThenRefetches() {
        val s = session()
        s.beginRequest(expectingE2EE = true)
        s.gatewayPinRefused()
        assertNull("nothing went out: never \"sent unsealed\"", s.lastRequestUsedE2EE)
        assertFalse(s.degradeIsHardFailure)
        assertNotEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
        assertTrue(s.recordNeedsRefetch(s.attestation!!))
        // A fresh record (a new fetch) is not the refused one.
        assertFalse(s.recordNeedsRefetch(s.attestation!!.copy(gatewayNonce = "f".repeat(64))))
    }

    /** A refused send must not read as sealed: the expert row's "near.ai E2EE v3" belongs to a turn that went out, and this one didn't. */
    @Test fun aRefusalNeverReadsAsSealed() {
        val s = session()
        s.recordRequestOutcome(isE2EEActive = true, error = null, requestHeaders = mapOf("X-Encryption-Version" to "3"))
        assertEquals("precondition: the earlier turn went out sealed v3", "3", s.lastSealedE2EEVersion)
        s.beginRequest(expectingE2EE = true)
        s.gatewayPinRefused()
        assertNull(s.lastRequestUsedE2EE)
        assertNull("no sealed version for a turn that sent nothing", s.lastSealedE2EEVersion)
    }

    /** near.ai renewed its certificate: after the refusal, the refetched record's new key is the pin on the next send, a new session. */
    @Test fun aRenewedCertificateIsPinnedOnTheNextSend() {
        val s = session()
        val old = s.attestation!!   // the preview is computed per read (its fetchedAt is the read's moment): keep the one the session holds
        s.gatewayPinRefused()
        assertTrue(s.recordNeedsRefetch(old))
        val renewedFp = "5c".repeat(32)
        val renewed = AttestationRecord.previewBoundTo(renewedFp).copy(fetchedAt = old.fetchedAt.plusMillis(1))   // a new fetch (a nonce the quote does not echo would be hard)
        s.attestation = renewed
        assertFalse("the new record is not the refused one", s.recordNeedsRefetch(renewed))
        assertEquals(GatewayTLSBinding.Bound, renewed.gatewayTLSBinding)
        val ctx = TeeContext(LiveGatewayTLS.BASE, "m", "", renewed, null, null)
        assertEquals(renewedFp, ctx.pinnedFingerprint)
        assertNotSame(GatewayPin.session(AttestationRecord.PREVIEW_GATEWAY_FINGERPRINT), ctx.gatewayPinSession())
        assertFalse(s.degradeIsHardFailure)
        assertNotEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
    }

    /**
     * iOS: the refusal is booked by finishTurn itself, after the outcome and before anything reads the turn's E2EE
     * flag, so no reader between two calls ever sees a refused turn as sealed.
     */
    @Test fun finishTurnBooksARefusedPinAsNothingSent() {
        val s = session()
        s.recordRequestOutcome(isE2EEActive = true, error = null, requestHeaders = mapOf("X-Encryption-Version" to "3"))
        s.beginRequest(expectingE2EE = true)
        s.finishTurn(isE2EEActive = null, error = ConfidentialSession.RequestError(null, GatewayPinRefused.USER_MESSAGE, gatewayPinRefused = true), verification = null)
        assertNull(s.lastRequestUsedE2EE)
        assertNull(s.lastSealedE2EEVersion)
        assertTrue(s.recordNeedsRefetch(s.attestation!!))
        assertFalse(s.degradeIsHardFailure)
    }

    @Test fun aSessionThatWasNeverRefusedRefetchesOnAgeAlone() {
        val s = session()
        assertFalse(s.recordNeedsRefetch(s.attestation!!))
    }

    /** A turn that ended after a provider switch books nothing on the new provider, a pin refusal included. */
    @Test fun aRefusalFromAnotherPlaceMarksNothing() {
        val s = session()
        s.gatewayPinRefused(Provider.nearAI.copy(id = "somewhere-else"))
        assertFalse(s.recordNeedsRefetch(s.attestation!!))
    }
}
