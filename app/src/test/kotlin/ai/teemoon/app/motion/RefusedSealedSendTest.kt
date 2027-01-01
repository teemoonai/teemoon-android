// ports: teemoonTests/GatewayPinTests.swift (iOS v1.3.2; aRefusedSealedSendIsNotShownSealedAndKeepsTheModelArmed), on Android's path:
//        ChatViewModel.send → GenerationEngine → OpenAiTransport, pinned over a stand-in for the network.
//
// In the motion JVM (testDebugMotionCheck), as RequestBytesVs111Test: it builds real OkHttp clients, and OkHttp's Android platform
// fails to initialise under Paparazzi's layoutlib (NoClassDefFoundError: com/android/org/conscrypt/TrustManagerImpl).
package ai.teemoon.app.motion

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import ai.teemoon.app.ChatViewModel
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.confidential.withPeer
import ai.teemoon.providers.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RefusedSealedSendTest {
    private val dispatcher = StandardTestDispatcher()
    @Before fun up() { Dispatchers.setMain(dispatcher); ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = false }
    // Teardown: each ChatViewModel's viewModelScope runs on Dispatchers.Main; its work is drained (MotionDrain), then the scope is
    // cancelled and the dispatcher drained before resetMain(),
    // or a job left behind fails a later test in this JVM with a Dispatchers.Main error (trust review LOW, 2026-12-18).
    private val vms = ArrayList<ChatViewModel>()
    private fun closeViewModels() { drain(vms, dispatcher.scheduler); vms.forEach { it.viewModelScope.cancel() }; vms.clear(); dispatcher.scheduler.advanceUntilIdle() }
    @After fun down() { closeViewModels(); Dispatchers.resetMain(); ai.teemoon.providers.NearAIModelCatalog.tierListSeenOverride = null }

    /**
     * iOS GatewayPinTests.aRefusedSealedSendIsNotShownSealedAndKeepsTheModelArmed, on Android's path: the real
     * transport pinned to the preview's attested gateway key, over a stand-in whose connection the pin refuses. One attempt,
     * the "nothing was sent" error, the model armed (B1 runs first), and the session books the turn neither sealed nor
     * unsealed, with the record marked for refetch.
     */
    @Test fun aRefusedSealedSendIsNotShownSealedAndKeepsTheModelArmed() = runTest(dispatcher) {
        val preview = AttestationRecord.preview
        val near = Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model)
        val sealed = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore())
        val session = ConfidentialSession(this, { near }, credentialFor = { "" },
            services = ConfidentialSession.Services(skipLiveAttestation = true, directBase = { "https://model.example" }, tierDeadlineMs = null,
                verifyTls = { TlsAttestation.Verified }), sealedModels = sealed)
        session.attestation = preview
        session.lastRequestUsedE2EE = true
        session.lastSealedE2EEVersion = "3"
        session.verifyTls(near)
        val attempts = intArrayOf(0)
        var armedAtRefusal: Set<String>? = null
        val stub = ai.teemoon.confidential.StubWire(okhttp3.OkHttpClient.Builder().addInterceptor(okhttp3.Interceptor {
            attempts[0]++; armedAtRefusal = sealed.ids; throw ai.teemoon.confidential.GatewayPinRefused() }).build())
        val vm = ChatViewModel(provider = { near }, credential = { "sk-test" }, session = session, makeTransport = { permit, _, _, _ -> val endpoint = permit.place.chatCompletionsUrl; val model = permit.place.model; val context = permit.seal?.context;
            ai.teemoon.inference.OpenAiTransport(endpoint, model, "sk-test", teeContext = context?.withPeer(ai.teemoon.confidential.ModelEnclave().peer()), nearWire = stub.wire)
        }).also { vms += it }
        vm.send("hello"); advanceUntilIdle()
        if (vm.state.value.hardwareConfirmRequested) { vm.answerStillChecking(sendIt = true); advanceUntilIdle() }
        // the real transport runs its call on OkHttp's IO thread: wait in real time for the turn to end, letting the test dispatcher run
        val until = System.currentTimeMillis() + 10_000
        while (vm.state.value.isStreaming && System.currentTimeMillis() < until) { Thread.sleep(20); advanceUntilIdle() }
        assertEquals("the turn had a pin (the preview's gateway is bound); state=${vm.state.value}", listOf<String?>(AttestationRecord.PREVIEW_GATEWAY_FINGERPRINT), stub.pins)
        assertEquals("one attempt, no retry, no unpinned fallback; error=${vm.state.value.lastError?.underlyingError}", 1, attempts[0])
        assertEquals("armed before the refusal (SealedModels keeps ids lowercase)", setOf(near.model.lowercase()), armedAtRefusal)
        assertNull("not shown sealed", session.lastRequestUsedE2EE)
        assertNull(session.lastSealedE2EEVersion)
        assertTrue(session.recordNeedsRefetch(preview))
        assertFalse(session.degradeIsHardFailure)
    }

}
