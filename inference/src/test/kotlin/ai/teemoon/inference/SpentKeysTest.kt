package ai.teemoon.inference

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.E2EEError
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.postQuantumPeer
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class SpentKeysTest {
    private val base = "https://cloud-api.near.ai/v1"
    private val model = "z-ai/glm-5.3-flash"
    private val stale = """{"error":{"message":"the model key is stale","type":"conflict","code":"stale_model_key"}}"""
    private val peer = postQuantumPeer()
    private val record = AttestationRecord(composeHash = "t", mrtd = "t", osImageHash = "t", intelQuote = "", composeManifest = null, gpuArch = null,
        gpuNodeComposeHash = null, modelFileHash = null, signingAddress = null, gpuSigningAddress = null, sealedKey = peer.sealedKey,
        quoteVerification = null, gpuQuoteVerification = null, modelQuoteVerification = null, fetchedAt = Instant.now(), providerID = "p", attestedModelName = model)
    private val requests = ArrayList<Request>()
    private val nearAI = Interceptor { chain ->
        requests += chain.request()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(409).message("x").body(stale.toResponseBody("application/json".toMediaType())).build()
    }

    private fun failure(context: TeeContext): LlmError {
        val transport = OpenAiTransport("$base/chat/completions", model, "k", client = OkHttpClient.Builder().addInterceptor(nearAI).build(), teeContext = context)
        return runCatching { runBlocking { transport.runTurn(listOf(mapOf("role" to "user", "content" to "hello")), false, emptyList()) {} } }.exceptionOrNull() as LlmError
    }

    // protects: once near.ai calls the last verified machine's key stale, nothing more is sealed to that record; the turn ends as an ordinary failure that says a new check is due
    @Test fun nothingIsSealedToARecordWhoseKeysAllWentStale() {
        val context = TeeContext(base, model, "k", record, null, peer)
        val answered = failure(context)
        assertEquals("near.ai's own answer is the failure", 409, answered.httpStatus)
        assertTrue(answered.underlyingError is OpenAiTransport.KeysSpent)
        assertEquals("one sealed request left", listOf(130), requests.map { it.header("X-Model-Pub-Key")?.length })
        assertEquals("ephemeral", requests.single().header("X-Key-Mode"))

        val unsent = failure(context)
        assertEquals("no second request on the same record", 1, requests.size)
        assertTrue(unsent.underlyingError is OpenAiTransport.KeysSpent)
        assertEquals(E2EEError.EncryptionFailed.message, unsent.userMessage)

        val checkedAgain = TeeContext(base, model, "k", record.copy(fetchedAt = record.fetchedAt.plusSeconds(60)), null, peer).also { it.staleKeys = context.staleKeys }
        failure(checkedAgain)
        assertEquals("a new record is sealed to again", 2, requests.size)
    }
}
