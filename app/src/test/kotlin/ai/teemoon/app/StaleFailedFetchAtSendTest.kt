// 1.1.2 AVD finding (after-112 B_nearai routes 1 and 2, 2026-11-27): a near.ai key saved offline ("key saved, not checked"), the
// device back online, and the first send asked the GENERIC "end-to-end encryption unavailable" with "send without encryption",
// not "near.ai rejected this key". The offline save's refresh failed (no key answer), nothing refetched when the network came
// back, and the composer read that stale failure: the 60 s retry lives in prepareTurn, which a CONFIRM never reaches.
// Only "retry verification" refetched and met the 401. A key near.ai rejects must reach the fix-key ask on the FIRST send,
// whatever order the fetch and the send land in.
package ai.teemoon.app

import ai.teemoon.confidential.AttestationKeyRejected
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.InMemorySealedModelStore
import ai.teemoon.confidential.SealedModels
import ai.teemoon.confidential.TrustScopeText
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StaleFailedFetchAtSendTest {
    @After fun down() { NearAIModelCatalog.tierListSeenOverride = null; NearAIModelCatalog.resetTierCache() }

    private val model = "zai-org/STALE-FAILED-FETCH-PROBE"
    private val near = Provider.nearAI.copy(id = AttestationRecord.preview.providerID, model = model)
    private val rejected = AttestationRecord.preview.copy(model = model, modelCandidates = null, modelCandidatesListFailed = true, keyRejected = true)

    /** The network as the session sees it: [online] false fails every fetch the way an offline phone does. */
    private class Net { var online = false; var directHost = false; var fetches = 0 }

    private fun session(scope: CoroutineScope, net: Net, fetch: suspend () -> AttestationRecord): ConfidentialSession {
        NearAIModelCatalog.recordTiers(mapOf(model.lowercase() to NearAIModelCatalog.Confidentiality.TEE_OWN))
        return ConfidentialSession(scope, { near }, credentialFor = { "sk-fake-0" }, services = ConfidentialSession.Services(
            directBase = { if (net.directHost || net.online) "https://model.example" else null },
            verifyManifests = null, fetchModelLayerManifest = null, verifyDcap = null, verifyNras = null, verifyTls = null,
            tierDeadlineMs = null, fetchRecord = { _, _, _, _, _ -> net.fetches += 1; if (!net.online) throw IOException("Unable to resolve host"); fetch() }),
            sealedModels = SealedModels(InMemorySealedModelStore()))
    }

    private fun ConfidentialSession.ask() = trustSnapshot(this, near)

    private fun assertTheKeysAsk(s: ConfidentialSession, label: String) {
        val snap = s.ask()
        assertEquals("$label: the first send's ask", TrustScopeText.KeyRejected.ASK_TITLE, snap.alertTitle)
        assertEquals(label, listOf(E2EESendChoice.FixKey, E2EESendChoice.DontSend), snap.sendChoices)
        assertFalse("$label: never send without encryption", snap.sendChoices.any { it is E2EESendChoice.SendAnyway })
        assertEquals(label, TrustSendPolicy.BLOCK, s.sendPolicy)
    }

    /** Route 2: offline save (the fetch throws), back online, the first send. */
    @Test fun anOfflineFailureThenARejectedKeyAsksForTheKeyOnTheFirstSend() = runTest {
        val net = Net().apply { directHost = true }
        val s = session(this, net) { throw AttestationKeyRejected(401) }
        s.refreshAttestation(); advanceUntilIdle()   // AppState.setCredential, offline
        // precondition: the stale failure is the generic ask, the one the AVD showed
        assertEquals("end-to-end encryption unavailable", s.ask().alertTitle)
        net.online = true                            // back online: nothing refetches by itself
        // the first send, as the composer runs it: the refetch before the ask, then the gate it reads
        s.refetchFailedBeforeAsk(waitingUpToMs = 10_000); advanceUntilIdle()
        assertTheKeysAsk(s, "thrown 401")
    }

    /**
     * The same sequence through prepareTurn (iOS SendRefetchAfterUnreachableTests.theFirstSendOnlineGetsTheFixKeyAsk (iOS v1.2.0)): the
     * failed fetch is seconds old, so the 60 s interval kept the send from asking near.ai again; and the key wait ran its full 15 s.
     */
    @Test fun prepareTurnAsksNearAIAgainAfterAnUnreachableFetch() = runTest {
        val net = Net().apply { directHost = true }
        val s = session(this, net) { throw AttestationKeyRejected(401) }
        s.refreshAttestation(); advanceUntilIdle()
        assertTrue(s.attestationFetchFailed); assertFalse(s.keyRejectedAsks)
        net.online = true
        val started = System.nanoTime()
        val turn = launch { s.prepareTurn(near) }
        advanceUntilIdle(); turn.join()
        assertTrue("the send asked near.ai again instead of reusing the offline answer", s.keyRejectedAsks)
        assertTheKeysAsk(s, "prepareTurn")
        assertTrue("a failed fetch ends the wait for a key", (System.nanoTime() - started) / 1_000_000 < 5_000)
    }

    /** Route 1's shape: offline the directory has no host (own fleet: degraded, no key answer); online the record says the key is rejected. */
    @Test fun aMissingHostOfflineThenARejectedKeyAsksForTheKeyOnTheFirstSend() = runTest {
        val net = Net()
        val s = session(this, net) { rejected }
        s.refreshAttestation(); advanceUntilIdle()
        assertTrue("precondition: the offline refresh failed", s.attestationFetchFailed)
        assertEquals("end-to-end encryption unavailable", s.ask().alertTitle)
        net.online = true
        s.refetchFailedBeforeAsk(waitingUpToMs = 10_000); advanceUntilIdle()
        assertTheKeysAsk(s, "record keyRejected")
    }

    /**
     * The other order (route 3 and dark): the offline save's fetch is still out when the network comes back, and its 401 lands
     * after the send started. The composer reads verifying (ALLOW), so the send reaches prepareTurn, whose gate reads the block.
     */
    @Test fun aRejectionLandingAfterTheSendStartedAsksForTheKey() = runTest {
        val net = Net().apply { online = true }
        val answer = CompletableDeferred<AttestationRecord>()
        val s = session(this, net) { answer.await() }
        s.refreshAttestation(); advanceUntilIdle()
        assertEquals("the composer lets a send through to prepareTurn", TrustSendPolicy.ALLOW, s.sendPolicyAfterConfirmations)
        val turn = launch { s.prepareTurn(near) }
        answer.completeExceptionally(AttestationKeyRejected(401))
        advanceUntilIdle(); turn.join()
        assertTheKeysAsk(s, "late 401")
    }

    /** Still offline at the send: one refetch, then the same ask as before. No loop, and nothing new offered. */
    @Test fun stillOfflineTheSendRefetchesOnceAndKeepsTheAsk() = runTest {
        val net = Net().apply { directHost = true }
        val s = session(this, net) { rejected }
        s.refreshAttestation(); advanceUntilIdle()
        val before = s.ask()
        s.refetchFailedBeforeAsk(waitingUpToMs = 10_000); advanceUntilIdle()
        assertEquals("one refetch for the send", 2, net.fetches)
        assertEquals(before.alertTitle, s.ask().alertTitle)
        assertEquals(before.sendChoices, s.ask().sendChoices)
    }

    /** A rejected key is near.ai's answer: the send never refetches with the same key (the fix-key ask has no retry either). */
    @Test fun aRejectedKeyIsNotRefetchedAtTheSend() = runTest {
        val net = Net().apply { online = true }
        val s = session(this, net) { throw AttestationKeyRejected(401) }
        s.refreshAttestation(); advanceUntilIdle()
        assertTheKeysAsk(s, "precondition")
        assertFalse(s.refetchFailedBeforeAsk(waitingUpToMs = 10_000)); advanceUntilIdle()
        assertEquals(1, net.fetches)
    }

}
