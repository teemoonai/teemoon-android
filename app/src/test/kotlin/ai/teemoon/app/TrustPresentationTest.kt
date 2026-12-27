// ports: android-only — the chip's caption/tone table, and a snapshot over a session in each headline state.
//
// The five SendPrep gate tests that used to sit here exercised a SECOND copy of
// SendPrep declared in TrustPresentation.kt. chat/SendPrepTest.kt is the mapped
// suite for teemoonTests/SendPrepTests.swift and covers the same five plus
// retryStillMeetsTheTrustGate and the Arrival copy. The duplicate copy is gone
// (2026-09 port review, B4), and with it these tests — they were green against
// code the app never called.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.AttestationState
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.TrustChipMode
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderCapability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test

class TrustPresentationTest {
    /** Models near.ai set up with its list loaded: see [ai.teemoon.providers.NearAIModelCatalog.tierListSeen] (iOS). */
    init { ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf("nearai/tier-list-seen-by-tests" to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_OWN)) }


    // No saved tier list (2026-10-31): the gate cases run where a fresh install does (UnseenTierSendGateTest).
    @Before fun offline() {
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.tierListSeenOverride = false
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
    }
    @After fun online() { NearAIModelCatalog.tierListSeenOverride = null }

    // MARK: - The chip

    /** The chip's word is TrustVerdict's caption; the tone never lets a hard break read as a benign amber, nor an absence as red. */
    @Test fun chip_captionAndToneFollowTheMode() {
        assertEquals(TrustChipModel("end-to-end encrypted", TrustTone.OK, TrustChipMode.VERIFIED), TrustChipModel.from(TrustChipMode.VERIFIED, AttestationState.OK, false))
        assertEquals(TrustChipModel("check failed, sending blocked", TrustTone.FAILED, TrustChipMode.HARD_BLOCK), TrustChipModel.from(TrustChipMode.HARD_BLOCK, AttestationState.DEGRADED, false))
        // 1.1.2 (iOS): no "encrypted — image unpublished" caption any more; a soft state whose send is sealed reads "hardware not confirmed"
        assertEquals(TrustChipModel("encrypted · hardware not confirmed", TrustTone.ADVISORY, TrustChipMode.SOFT_DEGRADE, sealed = true), TrustChipModel.from(TrustChipMode.SOFT_DEGRADE, AttestationState.DEGRADED, true))
        assertEquals(TrustChipModel("not end-to-end encrypted", TrustTone.ADVISORY, TrustChipMode.SOFT_DEGRADE), TrustChipModel.from(TrustChipMode.SOFT_DEGRADE, AttestationState.DEGRADED, false))
        assertEquals(TrustTone.NEUTRAL, TrustChipModel.from(TrustChipMode.ON_DEVICE, AttestationState.NONE, false).tone)
        assertEquals("on your own machine", TrustChipModel.from(TrustChipMode.SELF_HOSTED, AttestationState.NONE, false).label)
    }

    // MARK: - The no-plaintext-fallback guarantee, view-model half (E2EESecurityExploitTests)

    private fun record(key: ByteArray?) = AttestationRecord.preview.copy(modelEd25519PubKey = key, signingAddress = null, gpuSigningAddress = null)

    /** An attested provider with no E2EE peer (key blocked, never arrived, or invalid) gets NO send at all. */
    @Test fun attestedProvider_nilPeer_isRefused() {
        val provider = Provider(id = "p-near", name = "near.ai", endpoint = "https://completions.near.ai/v1", model = "z-ai/glm-5.2")
        assertTrue(ProviderCapability.ATTESTATION in provider.capabilities)
        assertTrue(mustRefuseUnsealedSend(provider, null))                                    // no context at all
        val keyless = TeeContext.from(provider, "k", record(null))!!  // a record with no key: peer is null
        assertNull(keyless.e2eePeer); assertTrue(mustRefuseUnsealedSend(provider, keyless))
        val lowOrder = TeeContext.from(provider, "k", record(ByteArray(32)))!!  // a low-order key: the guard refuses the peer
        assertNull(lowOrder.e2eePeer); assertTrue(mustRefuseUnsealedSend(provider, lowOrder))
    }

    /** Non-attested providers made no E2EE promise — they keep sending. */
    @Test fun nonAttestedProvider_isUnaffected() {
        val provider = Provider(id = "o", name = "Ollama", endpoint = "http://localhost:11434/v1", model = "llama3", requiresAPIKey = false)
        assertTrue(ProviderCapability.ATTESTATION !in provider.capabilities)
        assertTrue(!mustRefuseUnsealedSend(provider, null))
    }

    // MARK: - Snapshots

    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private fun session(provider: Provider?) = ConfidentialSession(scope, { provider }, services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))

    @Test fun snapshot_plainCloudProvider_isNotAttestable() {
        val p = Provider(id = "x", name = "acme", endpoint = "https://api.acme.example/v1", model = "acme/big-model")
        val s = trustSnapshot(session(p), p)
        assertEquals(AttestationState.NONE, s.state); assertEquals(TrustSendPolicy.ALLOW, s.verdict.sendPolicy)
        assertNotNull(s.none); assertEquals("not end-to-end encrypted", s.none!!.heroTitle)
        assertTrue(s.none.heroLead.startsWith("acme doesn't offer hardware proof")); assertEquals("big-model", s.modelName)
        assertEquals(TrustChipMode.NONE, s.chip.mode)
    }

    /** 1.1.1 audit A9 (iOS): the no-encryption row says what is not sealed, not what "only the model" could open. */
    @Test fun snapshot_plainCloudProvider_noEncryptionRowCopy() {
        val p = Provider(id = "x", name = "acme", endpoint = "https://api.acme.example/v1", model = "acme/big-model")
        val row = trustSnapshot(session(p), p).none!!.rows.first { it.title == "acme can read your messages" }
        assertEquals("your messages aren't locked to an enclave, so acme can read what you send.", row.detail)
    }

    /**
     * THE WAY OUT IS OFFERED TO THE PEOPLE WHO NEED IT.
     *
     * `offersEncryptedModels` was `provider.endpoint.contains("near.ai")` until 2026-09-21 — half of iOS's
     * `nearAIProvider`, with its `else providers.first { near.ai }` dropped — so the encrypted-model CTA was
     * hidden on every provider that is not near.ai, which is every provider a user could usefully switch AWAY
     * from. Found by running the build on a phone: the Fireworks screen explained that nothing could be
     * verified and then offered nothing.
     *
     * Broader than iOS deliberately: EncryptedModelCTA resolves to AddNearAIKey when no near.ai setup exists,
     * so unlike iOS's model picker there is never nothing to offer.
     */
    @Test fun everyUnattestableCloudProviderIsOfferedTheWayOut() {
        for (p in listOf(
            Provider(id = "f", name = "fireworks", endpoint = "https://api.fireworks.ai/inference/v1", model = "kimi"),
            Provider(id = "n", name = "nvidia", endpoint = "https://integrate.api.nvidia.com/v1", model = "nemotron"),
            Provider(id = "o", name = "openrouter", endpoint = "https://openrouter.ai/api/v1", model = "anthropic/claude"),
            Provider(id = "x", name = "acme", endpoint = "https://api.acme.example/v1", model = "acme/big"),
        )) {
            val none = trustSnapshot(session(p), p).none
            assertNotNull("${p.name} should be on a not-attestable screen", none)
            assertTrue("${p.name} is not offered the encrypted-model CTA — the screen it is for", none!!.offersEncryptedModels)
        }
    }

    /**
     * …and NOT on the two screens where it would be wrong. Offering to move the user off the most private option
     * teemoon has is the one place this button does harm, and it is why the CTA is scoped to the cloud screen
     * rather than to every `none` screen.
     */
    @Test fun theMostPrivateScreensAreNotOfferedAWayOut() {
        val home = Provider(id = "h", name = "home", endpoint = "http://192.168.1.20:11434/v1", model = "llama3", requiresAPIKey = false)
        assertFalse("self-hosted must not be offered a cloud provider", trustSnapshot(session(home), home).none!!.offersEncryptedModels)
    }

    @Test fun snapshot_selfHosted_namesTheMachineAndItsTransport() {
        val p = Provider(id = "h", name = "home", endpoint = "http://192.168.1.20:11434/v1", model = "llama3", requiresAPIKey = false)
        val s = trustSnapshot(session(p), p)
        assertEquals("on your own machine", s.none!!.heroTitle); assertEquals(TrustChipMode.SELF_HOSTED, s.chip.mode)
        assertTrue(s.none.rows.any { !it.positive && it.title == "not encrypted on the network" })
    }

    // Which of two sentences the page picks (2026-12-26, the iPhone's PlainPageCopyTests)

    private fun none(endpoint: String, name: String = "acme", model: String = "m", noEndpoint: Boolean = false): NoneScreen {
        val p = Provider(id = "x", name = name, endpoint = endpoint, model = model)
        return trustSnapshot(session(p).also { it.noConfidentialEndpoint = noEndpoint }, p).none!!
    }

    /** near.ai does offer hardware proof: for a model it runs outside its enclaves, and on its Messages API, the page says which it is. */
    @Test fun theLeadIsTheSetupsOwnReason() {
        assertEquals("acme doesn't offer hardware proof, so teemoon can't lock this chat to a secure enclave.", none("https://api.acme.example/v1").heroLead)
        val proxied = "anthropic/claude-opus-5-5"
        // by the model's id alone, before near.ai's list has named it
        ai.teemoon.providers.NearAIModelCatalog.resetTierCache()
        val untold = none("https://cloud-api.near.ai/v1/chat/completions", "my near", proxied, noEndpoint = true)
        assertEquals("near.ai's list doesn't say yet whether claude-opus-5-5 runs in a secure enclave, so teemoon can't lock this chat.", untold.heroLead)
        assertNull(untold.footnote); assertEquals(listOf("encrypted on the way"), untold.rows.filter { it.positive }.map { it.title })
        ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf(proxied to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.PROXIED))
        val near = try { none("https://cloud-api.near.ai/v1/chat/completions", "my near", proxied, noEndpoint = true) } finally { ai.teemoon.providers.NearAIModelCatalog.resetTierCache() }
        assertEquals("near.ai doesn't run claude-opus-5-5 in a secure enclave, so teemoon can't lock this chat to one.", near.heroLead)
        assertTrue(near.footnote!!.startsWith("near.ai runs many models in secure enclaves, but not claude-opus-5-5."))
        for (flag in listOf(false, true)) {
            val messages = none("https://cloud-api.near.ai/v1/messages", "near.ai claude", "z-ai/glm-5.3-flash", noEndpoint = flag)
            assertEquals("this setup uses near.ai's Messages API, which isn't end-to-end encrypted.", messages.heroLead)
            assertNull("near.ai may run this model in an enclave", messages.footnote)
        }
    }

    @Test fun plainHttpToAPublicServerHasNoTick() {
        assertEquals(NoneRow(true, "encrypted on the way", "HTTPS protects your messages on the way to acme, like any secure site."), none("https://api.acme.example/v1").rows[0])
        assertEquals(NoneRow(false, "not encrypted on the way", "this connection uses plain HTTP, so others along the way could read your messages."), none("http://models.acme.example:8000/v1").rows[0])
    }

    /** The expert row said "the connection is TLS" under a card that said the connection isn't encrypted (seen on the iPhone, 2026-12-26). */
    @Test fun theExpertRowClaimsTlsOnlyWhereTheCardDoes() {
        fun transport(n: NoneScreen) = n.technicalReasons.single { it.first == "transport" }.second
        val tls = "transport only — the connection is TLS to the gateway/proxy, not end-to-end encrypted to a model key."
        for (endpoint in listOf("https://api.acme.example/v1", "https://cloud-api.near.ai/v1/messages")) assertEquals(endpoint, tls, transport(none(endpoint)))
        val plain = none("http://models.acme.example:8000/v1")
        assertEquals(plain.rows[0].detail, transport(plain)); assertFalse("TLS" in transport(plain))
        // the user's own computer has no such card, as on iOS
        assertTrue(none("http://192.168.1.20:11434/v1").technicalReasons.isEmpty())
    }

    @Test fun yourOwnComputerSaysWhereASearchGoes() = assertEquals(
        "teemoon sends messages straight to your server over your local network or tailnet. no third party gets them. with web search on, search queries go to Brave.",
        none("http://192.168.1.20:11434/v1").rows.single { it.title == "messages stay on your network" }.detail)

    @Test fun plainHttpAtHomeNamesTheVpn() {
        val text = "this connection uses plain HTTP. unless a VPN such as Tailscale protects it, others on the network could read your messages."
        for ((host, title) in listOf("192.168.1.20" to "not encrypted on the network", "box.local" to "not encrypted on the network", "100.101.2.3" to "plain HTTP", "box.tailnet-name.ts.net" to "plain HTTP"))
            assertEquals(host, NoneRow(false, title, text), none("http://$host:11434/v1").rows.single { "plain HTTP" in it.detail })
        assertTrue(none("https://box.tailnet-name.ts.net/v1").rows.none { "plain HTTP" in it.detail })
    }

    @Test fun onlyATailnetAddressIsATailnet() {
        for (host in listOf("100.64.0.1", "100.127.255.254", "box.tail.ts.net")) assertTrue(host, Provider.isTailnetHost(host))
        for (host in listOf("100.128.0.1", "100.64.0.1.attacker.com", "100.box.local", "10.0.0.1", "ts.net.example.com")) assertFalse(host, Provider.isTailnetHost(host))
    }

    /** An attesting provider with no record yet is VERIFYING: the hero says so, the chip says so, and nothing claims a seal. */
    @Test fun snapshot_attestingProvider_beforeTheRecord_isVerifying() {
        val preview = AttestationRecord.preview
        val p = Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model)
        val s = trustSnapshot(session(p), p)
        assertEquals(AttestationState.VERIFYING, s.state); assertEquals("verifying…", s.verdict.heroTitle); assertEquals(TrustChipMode.VERIFYING, s.chip.mode)
        assertNull(s.none); assertEquals("", s.metaLine); assertEquals(TrustSendPolicy.ALLOW, s.verdict.sendPolicy)
    }

    /** A seeded record: the verdict, the chip and the gate all derive from the same session values, and the alert copy matches the policy. */
    /** The record's model with its tier known own-fleet: an unknown tier reads verifying (chip-verifying-until-tier-known). */
    private fun tierKnown() = NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))

    @Test fun snapshot_seededRecord_isConsistentAcrossChipVerdictAndGate() {
        tierKnown()
        val preview = AttestationRecord.preview
        val p = Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model)
        val sess = session(p); sess.attestation = preview
        val s = trustSnapshot(sess, p)
        assertNull(s.none); assertEquals(sess.attestationState, s.state); assertEquals(sess.sendPolicy, s.verdict.sendPolicy)
        assertEquals(sess.requiresE2EEConfirmation, s.isPaused)
        when (s.verdict.sendPolicy) {
            TrustSendPolicy.BLOCK -> { assertNull(s.bypassLabel); assertTrue(s.alertTitle.contains("blocked")) }
            TrustSendPolicy.CONFIRM -> assertNotNull(s.bypassLabel)
            TrustSendPolicy.ALLOW -> assertTrue(s.chip.tone == TrustTone.OK || s.chip.tone == TrustTone.ADVISORY)
        }
        assertTrue(s.verdict.everydayClaims.any { it.id == "sealed" }); assertTrue(s.summary.pillars.isNotEmpty())
    }

    /**
     * T6 (2026-11-06), a test only: a model quote whose signature failed on the phone. The key still sits in its
     * report_data, so e2eeKeyBound is true; the session degrades on !isVerified. Does the "sealed" step (everyday)
     * and the "key in the TDX quote" node (expert) still draw a pass over it? They must not.
     */
    @Test fun aQuoteThatFailedItsSignatureSealsNothing() {
        val preview = AttestationRecord.preview
        val mqv = preview.modelQuoteVerification!!
        val forged = preview.copy(modelQuoteVerification = ai.teemoon.confidential.TdxVerificationResult(mqv.measurements, signatureValid = false, certChainValid = mqv.certChainValid, certChainError = null))
        val p = Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model)
        val sess = session(p); sess.attestation = forged
        val s = trustSnapshot(sess, p)
        assertEquals("precondition: the session degrades", AttestationState.DEGRADED, s.state)
        assertNotEquals(ai.teemoon.confidential.TrustClaim.Status.OK, s.verdict.everydayClaims.first { it.id == "sealed" }.status)
        assertNotEquals(ChainNode.Status.OK, s.expertNodes.first { it.id == "bound" }.status)
        // trust-quote-failed (the maintainer 2026-11-06): the existing failure claim, and the expert node says what happened
        val sealed = s.verdict.everydayClaims.first { it.id == "sealed" }
        assertEquals(ai.teemoon.confidential.TrustClaim.Status.FAIL, sealed.status); assertEquals("couldn't lock this chat", sealed.title)
        val bound = s.expertNodes.first { it.id == "bound" }
        assertEquals("key matched, quote failed", bound.title)
        assertEquals("this key isn't proven to belong to an enclave. `report_data` matched, but the quote's signature or certificate chain failed.", bound.detail)
    }

    /**
     * trust-pending-state Q4 (the maintainer 2026-11-06; iOS hardwareChecksPending): while DCAP or NVIDIA hasn't answered, the
     * seal is not proven — the everyday "sealed" step and the expert target and bound nodes read pending, whatever the
     * key binding reads. Answered, they pass.
     */
    @Test fun theSealWaitsForIntelAndNvidia() {
        val preview = AttestationRecord.preview.copy(nvidiaPayload = "{}")
        val p = Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model)
        val sess = session(p); sess.attestation = preview
        val pending = trustSnapshot(sess, p)
        assertEquals(ai.teemoon.confidential.TrustClaim.Status.PENDING, pending.verdict.everydayClaims.first { it.id == "sealed" }.status)
        assertEquals("locked to ${pending.modelName}'s key", pending.verdict.everydayClaims.first { it.id == "sealed" }.title)
        assertEquals(ChainNode.Status.PENDING, pending.expertNodes.first { it.id == "target" }.status)
        assertEquals("before anything leaves your device, it's sealed to ${pending.modelName}'s enclave key.", pending.expertNodes.first { it.id == "target" }.everydayDetail)
        assertEquals(ChainNode.Status.PENDING, pending.expertNodes.first { it.id == "bound" }.status)
        sess.dcapVerification = ai.teemoon.confidential.RecordDcapVerification(gateway = ai.teemoon.confidential.DcapVerification.Verified(ai.teemoon.confidential.DcapTcbStatus.UP_TO_DATE, "01", ""))
        sess.gpuAttestation = ai.teemoon.confidential.NrasVerification.Verified
        val answered = trustSnapshot(sess, p)
        assertEquals(ChainNode.Status.OK, answered.expertNodes.first { it.id == "target" }.status)
        // iOS (design review): the sealed row and the "bound" node also follow the listed enclaves; this record carries no
        // list, so they stay pending beside "teemoon is checking the enclaves near.ai listed…" (the mapping: KeyCustodyListedStatesTest)
        assertEquals(ai.teemoon.confidential.TrustClaim.Status.PENDING, answered.verdict.everydayClaims.first { it.id == "sealed" }.status)
        assertEquals(ChainNode.Status.PENDING, answered.expertNodes.first { it.id == "bound" }.status)
    }

    /** trust-pending-state Q2 (the maintainer 2026-11-06): the transport row shows while TLS is being checked, not only once it answered. */
    @Test fun theTransportRowShowsWhileTlsIsChecked() {
        val preview = AttestationRecord.preview
        val p = Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model)
        val sess = ConfidentialSession(scope, { p }, services = ConfidentialSession.Services(skipLiveAttestation = true,
            directBase = { "https://x.completions.near.ai/v1" }, verifyTls = { kotlinx.coroutines.awaitCancellation() }), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        sess.attestation = preview
        sess.verifyTls(p)
        val row = trustSnapshot(sess, p).expert.transport
        assertEquals(ExpertSections.TRANSPORT_LABEL, row?.label)
        assertEquals(ai.teemoon.confidential.StepState.PENDING, row?.state)
        assertEquals("checking the model node's certificate…", row?.detail)
    }

    /**
     * trust-pending-state (review ruling on the A6 screen check, 2026-11-06): no green while a check that bears on it is
     * pending. An enclave's seal is its quote — and Intel's DCAP verdict on that quote may still be out, so the seal waits
     * in the pending style until DCAP settles, even when provenance has already answered.
     */
    @Test fun anEnclaveSealWaitsForIntel() {
        val preview = AttestationRecord.preview
        val p = Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model)
        val sess = ConfidentialSession(scope, { p }, services = ConfidentialSession.Services(skipLiveAttestation = true, verifyDcap = { kotlinx.coroutines.awaitCancellation() }), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        sess.attestation = preview
        sess.imageProvenance = ai.teemoon.confidential.ManifestProvenance.AllVerified(listOf(ai.teemoon.confidential.ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList())
        sess.verifyDcap(preview)
        val pending = trustSnapshot(sess, p).expert.enclaveGroups
        assertTrue("no enclave groups to check", pending.isNotEmpty())
        assertTrue("a seal is green while DCAP is still out", pending.filter { it.quoteVerified == true }.all { it.quotePending })
        sess.dcapVerification = ai.teemoon.confidential.RecordDcapVerification(gateway = ai.teemoon.confidential.DcapVerification.Verified(ai.teemoon.confidential.DcapTcbStatus.UP_TO_DATE, "01", ""))
        assertTrue("the seal still waits after DCAP answered", trustSnapshot(sess, p).expert.enclaveGroups.none { it.quotePending })
    }

    /** trust-unchecked-glyph (2026-11-06): a TLS check that couldn't complete is orange, a mismatch stays red. */
    @Test fun anUnreachableTlsCheckIsCouldntCheckAndAMismatchIsRed() {
        val preview = AttestationRecord.preview
        val p = Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model)
        val sess = ConfidentialSession(scope, { p }, services = ConfidentialSession.Services(skipLiveAttestation = true), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        sess.attestation = preview
        sess.tlsAttestation = ai.teemoon.confidential.TlsAttestation.Inconclusive("no server certificate captured")
        val unreachable = trustSnapshot(sess, p).expert.transport
        assertEquals(ai.teemoon.confidential.StepState.UNCHECKED, unreachable?.state)
        assertEquals("teemoon couldn't check the model node's tls certificate (unreachable).", unreachable?.detail)
        assertEquals("probe of the model node: no server certificate captured — could not complete", unreachable?.line)
        sess.tlsAttestation = ai.teemoon.confidential.TlsAttestation.Failed("fingerprint mismatch")
        assertEquals(ai.teemoon.confidential.StepState.STUCK, trustSnapshot(sess, p).expert.transport?.state)
        // trust-verifier-error: teemoon's own fault reads the approved line alone, nothing added (A6 screen check)
        sess.tlsAttestation = ai.teemoon.confidential.TlsAttestation.Inconclusive(ai.teemoon.confidential.NrasVerification.TEEMOON_FAULT)
        assertEquals(ai.teemoon.confidential.NrasVerification.TEEMOON_FAULT, trustSnapshot(sess, p).expert.transport?.detail)
    }

    /**
     * review audit-index sweep #4f: with no verdict recorded, the block still says "source reviewed … · this exact build"
     * under the review's link. Nothing in hand says what the review found; the line claims more than is known.
     */
    @Test fun aReviewWithNoVerdictClaimsNoReview() {
        val (shown, note) = FableAuditCopy.withoutVerdict("source reviewed for egress · this exact build")
        assertTrue("no 'reviewed' claim without a verdict: $shown", shown?.contains("reviewed") != true)
        assertEquals(FableAuditCopy.VERDICT_NOT_RECORDED, note)
    }

    /**
     * trust-audit-tag-pages (the maintainer 2026-11-06; the #4c pin flipped): a tag page reviews whatever the tag named then, not
     * the bytes running — it is not coverage for "reviewed … in this exact setup", and the row shows no link to it.
     */
    @Test fun aTagPageIsNotCoverage() {
        val tagged = ai.teemoon.confidential.ImageEntry(id = "proxy", name = "nearaidev/vllm-proxy-rs", kind = ai.teemoon.confidential.ImageEntry.Kind.TAG_PINNED,
            tag = "v1").apply { plaintextRole = ai.teemoon.confidential.PlaintextExposure.Role.E2EE_TERMINATOR; auditURL = "https://example.org/images/nearaidev/vllm-proxy-rs/tag-v1.md" }
        assertFalse(coversForEveryday(tagged))
        assertFalse(coversForEveryday(tagged.copy().apply { auditURL = null }))
    }

    /**
     * ios/2026-11-06 (near-send-gate-rule): wherever the seal holds — the key bound in a verified quote, no hard
     * break — a soft state's question must not say encryption is unavailable or offer "send without encryption": the message
     * would go out sealed. Today an NVIDIA outage (Inconclusive) reaches exactly that alert. Held until iOS lands its
     * "still checking near.ai's hardware" alert and Android matches it.
     */
    @Test fun aSoftStateWhereTheSealHoldsNeverOffersUnencrypted() {
        val preview = AttestationRecord.preview.copy(nvidiaPayload = "{}")
        val p = Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model)
        val sess = session(p); sess.attestation = preview; sess.lastRequestUsedE2EE = true
        sess.dcapVerification = ai.teemoon.confidential.RecordDcapVerification(gateway = ai.teemoon.confidential.DcapVerification.Verified(ai.teemoon.confidential.DcapTcbStatus.UP_TO_DATE, "01", ""))
        sess.gpuAttestation = ai.teemoon.confidential.NrasVerification.Inconclusive("service unreachable")
        // near.ai's own fleet is known by now: an unknown tier is itself still being checked
        ai.teemoon.providers.NearAIModelCatalog.recordTiers(mapOf(p.model to ai.teemoon.providers.NearAIModelCatalog.Confidentiality.TEE_OWN))
        val s = try { trustSnapshot(sess, p) } finally { ai.teemoon.providers.NearAIModelCatalog.resetTierCache() }
        assertEquals("precondition: a soft state", TrustSendPolicy.CONFIRM, s.verdict.sendPolicy)
        assertEquals(true, preview.e2eeKeyBoundToModelTEE)
        assertNotEquals("couldn't lock this message", s.alertTitle)
        assertFalse(s.sendChoices.contains(E2EESendChoice.SendAnyway(stillEncrypted = false)))
        // near-send-gate-words (the maintainer 2026-11-06), from iOS
        // kit 0.9.14 endedAskRule: NVIDIA's check has ended, so nothing is "still checking" and there is nothing to wait for
        assertEquals("couldn't check near.ai's hardware", s.alertTitle)
        assertEquals(listOf("send anyway", "don't send"), s.sendChoices.map { it.label })
    }

    /**
     * trust-caption-sealed (the maintainer 2026-11-06): a soft state in which the send stays sealed reads "encrypted · hardware
     * not confirmed" under a closed (orange) lock; a hard break and a record with no key keep their own lines.
     */
    @Test fun aSealedSoftStateSaysEncryptedHardwareNotConfirmed() {
        val sealed = SendGateFixtures.snapshot(SendGateFixtures.nvidiaOutage)
        assertEquals("encrypted · hardware not confirmed", sealed.chip.label)
        assertTrue("closed lock", sealed.chip.sealed); assertEquals(TrustTone.ADVISORY, sealed.chip.tone)
        val hard = SendGateFixtures.snapshot { it.gpuAttestation = ai.teemoon.confidential.NrasVerification.Failed("rejected") }
        assertNotEquals("encrypted · hardware not confirmed", hard.chip.label); assertFalse(hard.chip.sealed)
        val noKey = SendGateFixtures.snapshot { it.attestation = it.attestation!!.copy(modelEd25519PubKey = null) }
        assertEquals("not end-to-end encrypted", noKey.chip.label); assertFalse(noKey.chip.sealed)
    }

    /**
     * trust-provenance-unchecked (the maintainer 2026-11-06): no image was checked (GitHub didn't answer the first pass). The chip
     * keeps "end-to-end encrypted" and nothing is asked at send; the trust screen says so in step B. 1.1.2 (iOS TrustReviewEntriesTests (iOS v1.3.0)): the
     * HEADLINE no longer speaks for the code check, so header A is the plain sealed sentence.
     */
    @Test fun aProvenancePassThatCouldNotRunIsSaidOnTheTrustScreen() {
        tierKnown()
        val t = SendGateFixtures.snapshot { it.imageProvenance = null; it.provenanceUnchecked = true }
        assertEquals("end-to-end encrypted", t.chip.label)
        assertEquals(ai.teemoon.confidential.TrustSendPolicy.ALLOW, t.verdict.sendPolicy)
        assertTrue("1.1.2: the headline never speaks for the code check: ${t.verdict.heroSubtitle}", !t.verdict.heroSubtitle.contains("running code"))
        val step = "couldn't check the running code right now — github didn't answer. teemoon will try again."
        assertEquals(step, t.verdict.everydayClaims.first { it.id == "identity" }.title)
        assertEquals(ai.teemoon.confidential.StepState.UNCHECKED, t.summary.provenanceState)
        assertEquals(step, t.summary.provenanceDetail)
    }

    /** protects: a launch file teemoon can't read is orange, "couldn't check", in its own words; a refused image beside it is red (2026-12-24). */
    @Test fun aLaunchFileThatIsntReadIsOrangeAndARefusedImageRed() {
        tierKnown()
        fun failure(image: String, r: ai.teemoon.confidential.ImageProvenance.Reason) = ai.teemoon.confidential.ProvenanceFailure(ai.teemoon.confidential.ImageRef(image, ""), ai.teemoon.confidential.ImageProvenance.Unverified(r))
        val unread = failure("compose file", ai.teemoon.confidential.ImageProvenance.Reason.ComposeFileUnread("a tab"))
        val refused = failure("nearaidev/app", ai.teemoon.confidential.ImageProvenance.Reason.SignatureInvalid)
        fun shown(vararg f: ai.teemoon.confidential.ProvenanceFailure) = SendGateFixtures.snapshot { it.imageProvenance = ai.teemoon.confidential.ManifestProvenance.Incomplete(emptyList(), f.toList(), emptyList()) }
        val file = shown(unread); val both = shown(unread, refused)
        assertEquals(TrustTone.ADVISORY, file.heroTone)
        assertEquals(ai.teemoon.confidential.PROVENANCE_UNREAD_STEP, file.verdict.everydayClaims.first { it.id == "identity" }.title)
        assertEquals(ai.teemoon.confidential.PROVENANCE_UNREAD_STEP, file.expertNodes.first { it.id == "source" }.everydayTitle)
        assertEquals("a real failure was made softer", TrustTone.FAILED to ai.teemoon.confidential.StepState.STUCK, both.heroTone to both.summary.provenanceState)
        assertEquals("the send asks nothing either way", ai.teemoon.confidential.TrustSendPolicy.ALLOW, file.verdict.sendPolicy)
    }

    /** protects: that a build proof was checked with older Sigstore keys is said on that image's row in the expert view, and nowhere in the everyday one. */
    @Test fun olderSigstoreKeysAreTheExpertViewsAlone() {
        val image = TrustScopeFixtures.group(bound = true, usedOlderKeys = true).images.single { it.usedOlderKeys }
        assertEquals("nearaidev/compose-manager", image.name)
        assertEquals("checked with older sigstore keys; the newest couldn't be fetched." to null, ImageRowPresentation.keysNote(image, TrustRung.EXPERT) to ImageRowPresentation.keysNote(image, TrustRung.EVERYDAY))
        assertEquals(null, ImageRowPresentation.keysNote(image.copy(usedOlderKeys = false), TrustRung.EXPERT))
    }
}
