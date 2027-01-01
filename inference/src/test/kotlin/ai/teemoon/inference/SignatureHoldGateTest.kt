// The one gate of a held place: every request to near.ai asks the hold in the transport itself, so no sender has to.
package ai.teemoon.inference

import ai.teemoon.confidential.ResponseVerification
import ai.teemoon.confidential.SignatureHold
import ai.teemoon.confidential.SignatureHoldCopy
import ai.teemoon.confidential.SignatureHolds
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test

class SignatureHoldGateTest {
    private val asked = java.util.concurrent.atomic.AtomicInteger()
    private val holds = SignatureHolds()
    private val client = OkHttpClient.Builder().addInterceptor { asked.incrementAndGet(); throw java.io.IOException("offline") }.build()
    private fun transport(model: String, url: String = "https://cloud-api.near.ai/v1/chat/completions") =
        OpenAiTransport(url, model, apiKey = "k", client = client, signatureHolds = holds)

    /** What the turn failed with, and whether a request left. */
    private fun send(model: String = "m", ticket: Int? = null, url: String? = null): Pair<String?, Int> = runBlocking {
        val before = asked.get()
        val said = try {
            withContext(SignatureRelease(ticket)) { (url?.let { transport(model, it) } ?: transport(model)).runTurn(listOf(mapOf("role" to "user", "content" to "hi")), false, emptyList()) {} }; null
        } catch (e: LlmError) { e.userMessage } catch (e: java.io.IOException) { e.message }
        said to asked.get() - before
    }

    @Test fun nothingLeavesForAHeldPlaceWithoutTheTap() {
        holds.note(ResponseVerification.Unverified(ResponseVerification.UnverifiedReason.ContentMismatch("signed response hash does not match observed content")), "m", 0)
        assertEquals("nobody tapped, and the check has not passed", SignatureHoldCopy.REFUSED to 0, send())
        holds.checkStarted("m"); holds.checkEnded("m", SignatureHold.Check.PASSED)
        assertEquals("passed, but nobody tapped", SignatureHoldCopy.REFUSED to 0, send())
        holds.release("m")
        assertEquals("control: the released turn goes", 1, send(ticket = holds.takeRelease("m")).second)
        assertEquals("another model goes on", 1, send(model = "other").second)
        assertEquals("the same model elsewhere is not near.ai's", 1, send(url = "https://api.example.com/v1/chat/completions").second)
    }
}
