// protects: "the near.ai API key never goes to a near.ai server that this app hasn't verified yet" (rule), for the
// title request, over a real TLS server. The checks, the re-verify, the key save and the model list: NearKeyOnTheWireTest (:confidential).
// iOS port pending (1.2.2).
//
// In the motion JVM (testDebugMotionCheck), as RefusedSealedSendTest: it builds real OkHttp clients, which fail under Paparazzi's layoutlib.
package ai.teemoon.app.motion

import ai.teemoon.app.ChatTitleRequest
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ModelEnclave
import ai.teemoon.confidential.NearWire
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.pinnedFingerprint
import ai.near.inference.testing.LocalTestServer
import ai.near.inference.testing.TestCertificate
import ai.teemoon.providers.Provider
import ai.teemoon.providers.TeemoonHttp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TitleKeyOnTheWireTest {
    @get:Rule val tmp = TemporaryFolder()

    /** A server the phone trusts that shows another key than the gateway's attested one gets no byte of a title request, the API key's included. */
    @Test fun aTitleSendsNothingToAnotherServer() {
        val certificate = TestCertificate.generate(tmp.root, "another")
        val wire = NearWire.over(TeemoonHttp.builder().build(), TestCertificate.trustRoots(certificate))
        for (pinned in listOf(true, false)) LocalTestServer(certificate).use { server ->
            val place = Provider.nearAI.copy(endpoint = server.url("/v1/chat/completions"))
            val record = AttestationRecord.preview.let { if (pinned) it else it.copy(gatewayTLS = null) }
            val context = TeeContext(server.url("/v1"), place.model, "sk-key", record, null, ModelEnclave().peer())
            if (pinned) assertNotNull("precondition: a verified gateway's key is the pin", context.pinnedFingerprint)
            val outcome = runBlocking { ChatTitleRequest.run(ChatTitleRequest.liveTransport(ai.teemoon.confidential.permitForTests(place, "sk-key", context), nearWire = wire)!!, place, "t", true, "a question", "a reply") }
            assertEquals("the server was reached", 1, server.connections)
            if (pinned) assertEquals("${outcome.debugInfo.responseBody}", 0L, server.applicationBytes)
            else assertTrue("the control: with no pin this server is sent the key", server.requests.single().header("Authorization") == "Bearer sk-key")
        }
    }
}
