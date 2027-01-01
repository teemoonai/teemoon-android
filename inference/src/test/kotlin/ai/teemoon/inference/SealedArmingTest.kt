// ports: teemoonTests/TierDowngradeTests.swift (iOS v1.3.2; SealedArmingTests: error, stop, plain, no-key; the intent test is
//        ConfidentialSessionArmingTest in :confidential: Android has no Shortcuts path, a send is prepareTurn -> currentTeeContext -> transport)
//
// A near.ai model is armed when its sealed request reaches the wire, not when a reply ends. Each test runs the
// real transport (OpenAiTransport.runTurn) against an interceptor; no network. The last test pins that arming changes no byte.
package ai.teemoon.inference

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.NearSealedKey
import ai.teemoon.confidential.E2EEPeer
import ai.teemoon.confidential.ModelEnclave
import ai.teemoon.confidential.SealedModels
import ai.teemoon.confidential.TeeContext
import ai.teemoon.confidential.hexToBytesOrNull
import ai.teemoon.confidential.toHex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.KeyPairGenerator
import java.time.Instant

class SealedArmingTest {
    private val model = "z-ai/arming-test"

    private fun record(key: ByteArray?) = AttestationRecord(composeHash = "test", mrtd = "test", osImageHash = "test", intelQuote = "", composeManifest = null, gpuArch = null,
        gpuNodeComposeHash = null, modelFileHash = null, signingAddress = null, gpuSigningAddress = null, sealedKey = key?.let(NearSealedKey::today),
        quoteVerification = null, gpuQuoteVerification = null, modelQuoteVerification = null, fetchedAt = Instant.now(), providerID = "p")

    /** A near.ai context carrying [sealed] (what currentTeeContext builds for near.ai); [peer] null is a record with no usable key. */
    private fun context(peer: E2EEPeer?, key: ByteArray?, sealed: SealedModels?) =
        TeeContext("https://cloud-api.near.ai/v1", model, "k", record(key), null, peer).also { it.sealedModels = sealed }

    private fun transport(i: Interceptor, ctx: TeeContext?) = OpenAiTransport("https://cloud-api.near.ai/v1/chat/completions", model, "k",
        client = OkHttpClient.Builder().addInterceptor(i).build(), teeContext = ctx)

    private val hello = listOf(mapOf<String, Any>("role" to "user", "content" to "my private data"))
    private fun send(t: OpenAiTransport) = runCatching { runBlocking { t.runTurn(hello, false, emptyList()) {} } }
    private fun fail(chain: Interceptor.Chain): Response = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(500).message("boom")
        .header("Content-Type", "application/json").body("""{"error":"boom"}""".toResponseBody("application/json".toMediaType())).build()

    @Test fun aSealedSendThatErrorsBeforeAReplyArms() {
        val key = ModelEnclave(); val sealed = SealedModels(ai.teemoon.confidential.InMemorySealedModelStore())
        val result = send(transport({ fail(it) }, context(E2EEPeer(key.edPub), key.edPub, sealed)))
        assertTrue("no reply came", result.isFailure)
        assertEquals(setOf(model), sealed.ids)
    }

    /** Armed as the request is handed to the network: by the time the interceptor sees it, before any reply can exist. */
    @Test fun theModelIsArmedBeforeTheRequestReachesTheServer() {
        val key = ModelEnclave(); val sealed = SealedModels(ai.teemoon.confidential.InMemorySealedModelStore())
        var armedAtTheWire: Set<String>? = null
        send(transport({ armedAtTheWire = sealed.ids; throw IOException("no reply") }, context(E2EEPeer(key.edPub), key.edPub, sealed)))
        assertEquals(setOf(model), armedAtTheWire)
    }

    @Test fun aSealedSendStoppedBeforeAReplyArms() {
        val key = ModelEnclave(); val sealed = SealedModels(ai.teemoon.confidential.InMemorySealedModelStore())
        val atWire = CompletableDeferred<Unit>(); val release = java.util.concurrent.CountDownLatch(1)
        val t = transport({ atWire.complete(Unit); release.await(10, java.util.concurrent.TimeUnit.SECONDS); throw IOException("cancelled") }, context(E2EEPeer(key.edPub), key.edPub, sealed))
        runBlocking {
            val turn = async(Dispatchers.Default) { runCatching { t.runTurn(hello, false, emptyList()) {} } }
            withTimeout(10_000) { atWire.await() }
            turn.cancelAndJoin()   // the user's stop
            release.countDown()
        }
        assertEquals(setOf(model), sealed.ids)
    }

    @Test fun aPlainSendNeverArms() {
        val sealed = SealedModels(ai.teemoon.confidential.InMemorySealedModelStore())
        // no context at all, as a plain-TLS near.ai model gets; and the store sits nowhere a plain request can reach it
        send(transport({ fail(it) }, null))
        assertTrue(sealed.ids.isEmpty())
    }

    /** An attested model whose record carries no key: the context exists and nothing can be sealed, so there is no permit to send with and nothing arms. */
    @Test fun anAttestedTurnThatCannotBeSealedIsNotSent() {
        val sealed = SealedModels(ai.teemoon.confidential.InMemorySealedModelStore())
        assertTrue("no protection can be made of it", ai.teemoon.confidential.protectionFor(ai.teemoon.providers.Provider.nearAI, context(null, null, sealed)) == null)
        assertThrows(IllegalArgumentException::class.java) { ai.teemoon.confidential.permitForTests(ai.teemoon.providers.Provider.nearAI, "k", context(null, null, sealed)) }
        assertTrue(sealed.ids.isEmpty())
    }

    // protects: a message for the phone's own model cannot be built into a network request, whatever address its place has
    @Test fun anOnDevicePermitBuildsNoNetworkRequest() {
        val phone = ai.teemoon.providers.Provider.fireworks.copy(localModelID = "a-phone-model")
        assertThrows(IllegalArgumentException::class.java) { OpenAiTransport(ai.teemoon.confidential.permitForTests(phone, null, null)) }
    }

    /**
     * No request bytes change: the same messages, with and without a SealedModels on the context, put the same headers on the wire (but for
     * the client key, fresh per request) and the same plaintext inside the seal, opened with the model's key.
     */
    @Test fun armingChangesNoByteOfTheRequest() {
        val key = ModelEnclave(); val peer = E2EEPeer(key.edPub)
        class Seen(var headers: Map<String, String> = emptyMap(), var plaintext: String = "")
        fun capture(sealed: SealedModels?): Seen {
            val seen = Seen()
            send(transport({ chain ->
                val body = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
                seen.headers = chain.request().headers.toMultimap().mapValues { it.value.joinToString(",") }.toSortedMap().apply { assertTrue(remove("x-client-pub-key") != null) }
                seen.plaintext = key.open(chain.request().header("X-Client-Pub-Key"), body).plaintext
                throw IOException("no reply")
            }, context(peer, key.edPub, sealed)))
            return seen
        }
        val without = capture(null); val with = capture(SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        assertEquals("4", with.headers["x-encryption-version"])
        assertTrue("something was sealed", with.plaintext.contains("my private data"))
        assertEquals(without.headers, with.headers)
        assertEquals(without.plaintext, with.plaintext)
    }
}
