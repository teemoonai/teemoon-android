// ports: teemoonTests/SentBeforeConfirmedWiringTests.swift (iOS v1.3.0; anUnknownTierResolvingToThirdPartyIsNotAPass; F5)
//        teemoon/Chat/ChatViewModel.swift (iOS v1.3.0; settleSentBeforeConfirmed: the outcome is degradeIsHardFailure, else
//        allow = pass, else unsettled; only while the provider can attest) — Android settles in ConfidentialSession.settleDue
//
// The trust side of reply-machine.json's sentBeforeConfirmedResolution, as a send marked "pending|<record>" sees it settle.
package ai.teemoon.confidential

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderCapability
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test

class SentMarkSettleTest {
    @Before fun offline() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null }) }
    @After fun clean() { NearAIModelCatalog.resetTierCache() }

    private val upToDate = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "", "")
    private val boundScope = NearTrustScope(DeployLogBinding.Bound, BootLogReplay.Matches, null, emptyList(), LauncherIndex.NotChecked)
    private val record = AttestationRecord.preview
    private val near = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)

    /** A fully verified near.ai record but for TLS, still checking; a sealed send was marked pending on it. */
    private fun markedWhileChecking(scope: CoroutineScope, tls: CompletableDeferred<TlsAttestation>): Pair<ConfidentialSession, MutableList<String>> {
        val s = ConfidentialSession(scope, { near }, services = ConfidentialSession.Services(skipLiveAttestation = true,
            directBase = { "https://model.example" }, verifyTls = { tls.await() }, now = { record.fetchedAt }), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        s.attestation = record; s.lastRequestUsedE2EE = true
        s.imageProvenance = ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList())
        s.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate)
        s.gpuAttestation = NrasVerification.Verified
        s.nearScopeOverride = boundScope
        s.verifyTls(near)
        val outcomes = mutableListOf<String>()
        s.onRecordSettled = { _, o -> outcomes += o }
        assertNotNull("precondition: marked pending", s.sentBeforeConfirmedMark(sealed = true))
        return s to outcomes
    }

    @Test fun aCleanSettleIsAPass() = runTest {
        val tls = CompletableDeferred<TlsAttestation>()
        val (_, outcomes) = markedWhileChecking(this, tls)
        tls.complete(TlsAttestation.Verified); advanceUntilIdle()
        assertEquals(listOf("pass"), outcomes)
    }

    /**
     * Trust scope breaks hard (an actions-hash mismatch) while DCAP, NVIDIA and TLS all pass: the send was not
     * confirmed, so its mark is a hard fail. Android read only the three verdicts and called it a pass — the mark
     * cleared and the reply counted as end-to-end encrypted.
     */
    @Test fun aHardTrustScopeIsAHardFailNotAPass() = runTest {
        val tls = CompletableDeferred<TlsAttestation>()
        val (s, outcomes) = markedWhileChecking(this, tls)
        s.nearScopeOverride = boundScope.copy(deployLogBinding = DeployLogBinding.Mismatch(DeployLogBinding.Check.ACTIONS_HASH))
        tls.complete(TlsAttestation.Verified); advanceUntilIdle()
        assertEquals(listOf("hardFail"), outcomes)
    }

    /**
     * protects: a reply sent with "send anyway" while a check hadn't finished says that, and never "failed": nothing did. A real failure of the same record turns it into
     * "failed", a pass clears it, and an outage that goes on is no news. Until 2026-12-24 such a reply had no mark at all, and no later failure reached it.
     */
    @Test fun aReplySentOverACheckThatDidntFinishIsMarkedAsThat() {
        for ((later, want) in listOf(NrasVerification.Failed("NVIDIA attestation verdict: FAIL") to listOf("hardFail"), NrasVerification.Verified to listOf("pass"), NrasVerification.Inconclusive("still out") to emptyList())) runTest {
            val tls = CompletableDeferred<TlsAttestation>(); val (s, outcomes) = markedWhileChecking(this, tls)
            tls.complete(TlsAttestation.Verified); advanceUntilIdle(); outcomes.clear()
            assertEquals("a confirmed record marks nothing", null, s.sentBeforeConfirmedMark(sealed = true))
            s.gpuAttestation = NrasVerification.Inconclusive("NVIDIA attestation service unreachable")
            assertEquals("precondition", TrustSendPolicy.CONFIRM to false, s.sendPolicy to s.sendPending)
            val mark = s.sentBeforeConfirmedMark(sealed = true)
            assertEquals("$mark", "unconfirmed", mark?.substringBefore('|'))
            assertEquals("a plain send has no such mark", null, s.sentBeforeConfirmedMark(sealed = false))
            val before = s.e2eeMessageCount; s.recordRequestOutcome(isE2EEActive = true, error = null, sentOn = mark?.substringAfter('|'))
            assertEquals("counted as confirmed", before, s.e2eeMessageCount)
            s.gpuAttestation = later; advanceUntilIdle()
            assertEquals(want, outcomes)
            assertEquals("counted only once it passed", if (want == listOf("pass")) before + 2 else before, s.e2eeMessageCount)
        }
    }

    private val kit = kotlinx.serialization.json.Json.parseToJsonElement(javaClass.getResourceAsStream("/reply-machine.json")!!.reader().readText()).jsonObject
    private fun rows(vararg path: String) = path.fold(kit) { at, name -> at.getValue(name).jsonObject }.getValue("vectors").jsonArray.map { it.jsonObject }

    /** kit 0.6.7 `sentBeforeConfirmedAtSend`: what a send that leaves writes, for a session in each row's state. */
    @Test fun everySendWritesWhatTheKitSays() {
        val vectors = rows("sentBeforeConfirmedAtSend"); assertEquals(5, vectors.size)
        for (v in vectors) runTest {
            val name = v.getValue("name").jsonPrimitive.content; fun flag(k: String) = v.getValue(k).jsonPrimitive.content == "true"
            val tls = CompletableDeferred<TlsAttestation>(); val (s, _) = markedWhileChecking(this, tls)
            if (v.getValue("policy").jsonPrimitive.content == "confirm") s.gpuAttestation = NrasVerification.Inconclusive("NVIDIA attestation service unreachable")
            if (!flag("pending")) { tls.complete(TlsAttestation.Verified); advanceUntilIdle() }
            assertEquals("$name: the state", flag("pending") to v.getValue("policy").jsonPrimitive.content, s.sendPending to s.sendPolicy.name.lowercase())
            val key = "${record.fetchedAt.toEpochMilli()}|${(record.gatewayNonce ?: record.gpuNonce ?: "").lowercase()}"
            assertEquals(name, v.getValue("value").jsonPrimitive.contentOrNull?.substringBefore('|')?.let { "$it|$key" }, s.sentBeforeConfirmedMark(flag("sealed")))
            tls.complete(TlsAttestation.Verified)
        }
    }

    /** kit 0.6.7 `settles`: which end of a record's checks counts as a failure. The words of a block decide, not the block. */
    @Test fun everyEndSettlesAsTheKitSays() {
        val vectors = rows("sentBeforeConfirmedResolution", "settles"); assertEquals(6, vectors.size)
        val framings = mapOf("couldntCheck" to BlockFraming.COULDNT_CHECK, "unconfirmed" to BlockFraming.UNCONFIRMED, "checking" to BlockFraming.CHECKING, "failed" to BlockFraming.FAILED)
        for (v in vectors) assertEquals(v.getValue("name").jsonPrimitive.content, v.getValue("outcome").jsonPrimitive.content,
            ConfidentialSession.settleOutcome(TrustSendPolicy.valueOf(v.getValue("policy").jsonPrimitive.content.uppercase()), v.getValue("framing").jsonPrimitive.contentOrNull?.let(framings::getValue)))
    }

    /**
     * protects: a reply counts as end-to-end encrypted only once the record IT went out on turned green. A new record that lands green while the reply streams says nothing of
     * the old one: the line stays, and so does the count. Until 2026-12-25 the count was booked on whatever record was held when the reply ended.
     */
    @Test fun aNewGreenRecordDoesNotCountAReplySentOnTheOldOne() = runTest {
        NearAIModelCatalog.recordTiers(mapOf(near.model to NearAIModelCatalog.Confidentiality.TEE_OWN))
        val tls = CompletableDeferred<TlsAttestation>(); val (s, outcomes) = markedWhileChecking(this, tls)
        val mark = s.sentBeforeConfirmedMark(sealed = true)!!; val before = s.e2eeMessageCount
        s.attestation = record.copy(fetchedAt = record.fetchedAt.plusSeconds(60)); tls.complete(TlsAttestation.Verified); advanceUntilIdle()
        s.dcapVerification = RecordDcapVerification(gateway = upToDate, model = upToDate); s.gpuAttestation = NrasVerification.Verified; s.lastRequestUsedE2EE = true
        assertEquals("precondition: the new record is green: ${s.e2eeDegradedReason}", TrustSendPolicy.ALLOW, s.sendPolicy); assertFalse("pass" in outcomes)
        s.recordRequestOutcome(isE2EEActive = true, error = null, sentOn = mark.substringAfter('|'))
        assertEquals("counted by another record's check", before, s.e2eeMessageCount)
        s.recordRequestOutcome(isE2EEActive = true, error = null)
        assertEquals("a reply sent on the green one counts", before + 2, s.e2eeMessageCount)
    }

    /** protects: the same for a reply sent while the check ran, whose check then didn't finish: that is not the end of it. */
    @Test fun aLaterFailureReachesAReplyWhoseCheckDidntFinish() = runTest {
        val tls = CompletableDeferred<TlsAttestation>(); val (s, outcomes) = markedWhileChecking(this, tls)
        tls.complete(TlsAttestation.Inconclusive("probe unreachable")); advanceUntilIdle()
        assertEquals(listOf("unsettled"), outcomes)
        s.imageProvenance = null; assertEquals("said twice", listOf("unsettled"), outcomes)
        s.tlsAttestation = TlsAttestation.Failed("live TLS certificate does not match the attested fingerprint"); advanceUntilIdle()
        assertEquals(listOf("unsettled", "hardFail"), outcomes)
        s.tlsAttestation = TlsAttestation.Verified; advanceUntilIdle()
        assertEquals("a failure is final", listOf("unsettled", "hardFail"), outcomes)
    }

    /** protects: a mismatch nobody's hardware confirms blocks, and every surface words it as unconfirmed; the reply's line may not say "failed" either. */
    @Test fun anUnconfirmedMismatchIsNotCalledAFailure() = runTest {
        val tls = CompletableDeferred<TlsAttestation>(); val (s, outcomes) = markedWhileChecking(this, tls)
        s.nearScopeOverride = boundScope.copy(deployLogBinding = DeployLogBinding.NotBound(DeployLogBinding.Reason.NO_LOG),
            composeFiles = listOf(ComposeFilePair("a".repeat(40), "prod/a.yaml", "s", null, listOf("a"), ComposeFileCheck.Mismatch("0".repeat(64)))))
        tls.complete(TlsAttestation.Verified); advanceUntilIdle()
        assertEquals("precondition: it blocks", TrustSendPolicy.BLOCK to BlockFraming.UNCONFIRMED, s.sendPolicy to s.blockFraming)
        assertEquals(listOf("unsettled"), outcomes)
    }

    /**
     * F5 (reply-machine.json tier-change-to-third-party-keeps-pending): near.ai's tier list turns the model third-party
     * while a check runs. Losing the attestation capability is not a verdict: the mark stays pending, never a pass, even
     * when the check later passes.
     */
    @Test fun anUnknownTierResolvingToThirdPartyIsNotAPass() = runTest {
        val tls = CompletableDeferred<TlsAttestation>()
        val (_, outcomes) = markedWhileChecking(this, tls)
        NearAIModelCatalog.recordTiers(mapOf(near.model to NearAIModelCatalog.Confidentiality.TEE_THIRD_PARTY))
        assertFalse("precondition: the capability is gone", ProviderCapability.ATTESTATION in near.capabilities)
        tls.complete(TlsAttestation.Verified); advanceUntilIdle()
        assertFalse("a lost capability settled as a pass: $outcomes", "pass" in outcomes)
    }

    /**
     * Android-only (main-thread profile on the Pixel 10 Pro, 2026-11-07): the chip, the alert and the composer read
     * canSeal / softButSealed on every recomposition, and each built a whole TeeContext — decrypting the API key from
     * the Android Keystore on the main thread (1.5 s across one chat open, verification and a send). The peer comes
     * from the record alone, so these never ask for the key; only a request does.
     */
    @Test fun theSealChecksNeverReadTheKey() {
        var asked = 0
        val s = ConfidentialSession(CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), { near }, credentialFor = { asked++; "sk" },
            services = ConfidentialSession.Services(skipLiveAttestation = true, now = { record.fetchedAt }), sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        s.attestation = record
        val sealed = s.canSeal; s.softButSealed
        assertEquals("the seal checks read the API key", 0, asked)
        assertEquals("a request still carries it", "sk", s.currentTeeContext()?.apiKey)
        assertEquals(record.modelEd25519PubKey != null, sealed)
    }
}

