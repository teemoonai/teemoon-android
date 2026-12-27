//  (1.2.2), android-side guard; the iOS rule is Provider.capabilities on the Messages wire (iOS port pending (1.2.2)).
//
// near.ai serves Claude over /v1/messages as plain TLS (`x-serving-provider: non-attested`, conformance/anthropic-wire-via-nearai-nontee),
// and its gateway still signs the bytes it relays. Nothing here may turn that into a lock: with a near.ai Messages setup active the
// session reads as a plain model's (no attestation state, no TEE context to seal under), even when a record for the same model is
// at hand. The chat wire for the same model is the control.
package ai.teemoon.confidential

import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.IOException

class MessagesWireNoLockTest {
    @Before fun offline() {
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
    }

    private fun session(scope: CoroutineScope, provider: Provider) =
        ConfidentialSession(scope, { provider }, credentialFor = { "" }, services = ConfidentialSession.Services(skipLiveAttestation = true), warn = {},
            sealedModels = SealedModels(InMemorySealedModelStore()))

    /** The provider [AttestationRecord.preview] was stamped for, on [endpoint]. */
    private fun previewProvider(endpoint: String): Provider {
        val preview = AttestationRecord.preview
        return Provider.nearAI.copy(id = preview.providerID, model = preview.model ?: Provider.nearAI.model, endpoint = endpoint)
    }

    @Test fun nearAIsMessagesRouteHasNoLockAndNothingToSealUnder() = runTest {
        val chat = session(this, previewProvider("https://cloud-api.near.ai/v1/chat/completions"))
        chat.attestation = AttestationRecord.preview
        assertNotNull("control: the same model on the chat wire seals", chat.currentTeeContext())

        val messages = session(this, previewProvider("https://cloud-api.near.ai/v1/messages"))
        messages.attestation = AttestationRecord.preview
        assertEquals("a plain model's state: no lock, no verified", AttestationState.NONE, messages.attestationState)
        assertNull("no TEE context: the transport is never handed a seal it cannot keep", messages.currentTeeContext())
    }
}
