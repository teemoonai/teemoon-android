// ports: teemoon/Inference/HTTPTransport.swift (iOS v1.3.2; maxTokens, lowestEffort) + teemoonTests/ChatTitleRequestTests.swift (iOS v1.3.2)
//        (theHTTPBodyCarriesMaxTokensAndNoTools, anAttestedProvidersTitleGoesSealed; the title's body as the transport builds it)
//
// The chat-title request (CHAT_TITLES.md) is one transport call with two optional knobs: a token cap and the lowest reasoning level.
// Turns set neither, and a turn's body must not move by a byte (adding a key moves every prompt cache).
package ai.teemoon.inference

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.NearSealedKey
import ai.teemoon.confidential.E2EEPeer
import ai.teemoon.confidential.TeeContext
import ai.teemoon.providers.Provider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.security.KeyPairGenerator
import java.time.Instant

class OpenAiTransportTitleTest {
    private val fireworks = Provider(id = "f", name = "Fireworks", endpoint = "https://api.fireworks.ai/inference/v1", model = "accounts/fireworks/models/glm-5p3-flash", requiresAPIKey = true)
    private val messages = listOf(mapOf<String, Any>("role" to "system", "content" to "SYSTEM"), mapOf("role" to "user", "content" to "a private question"))

    @Before fun forget() { ReasoningEffort.forgetRefusals(); ReasoningControl.forget(); ReasoningLevel.chooser = { null } }
    @After fun restore() { ReasoningLevel.chooser = { null }; ReasoningControl.forget() }

    /** The request as it reaches the wire: headers and body, answered with an offline error. */
    private class Capture : Interceptor {
        var body: String? = null; var url: String? = null; var auth: String? = null
        override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
            body = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8(); url = chain.request().url.toString(); auth = chain.request().header("Authorization")
            throw IOException("offline")
        }
    }

    private fun send(transport: OpenAiTransport, includeTools: Boolean = false) { runCatching { runBlocking { transport.runTurn(messages, includeTools, emptyList()) {} } } }
    private fun transport(capture: Capture, maxTokens: Int? = null, lowestEffort: Boolean = false, extra: Map<String, String> = emptyMap(), context: TeeContext? = null, provider: Provider = fireworks) =
        OpenAiTransport(provider.chatCompletionsUrl, provider.model, apiKey = "key-123", client = OkHttpClient.Builder().addInterceptor(capture).build(), teeContext = context,
            extraParams = extra, providerName = provider.name, effort = ReasoningEffort.For(ReasoningEffort.FAST, provider), maxTokens = maxTokens, lowestEffort = lowestEffort)
    private fun json(s: String?): JsonObject = Json.parseToJsonElement(s!!).jsonObject

    @Test fun theTitleBodyCarriesMaxTokensAndNoTools() {
        ReasoningControl.note(ReasoningControl.Effort(null), fireworks)
        val c = Capture(); send(transport(c, maxTokens = 1024, lowestEffort = true))
        val body = json(c.body)
        assertEquals("1024 tokens", "1024", body["max_tokens"]!!.jsonPrimitive.content)
        assertNull("no tools", body["tools"]); assertNull(body["tool_choice"])
        assertEquals("the lowest level", "low", body["reasoning_effort"]!!.jsonPrimitive.content)
        assertEquals("the chat's own model", fireworks.model, body["model"]!!.jsonPrimitive.content)
        assertEquals("the chat's own endpoint", fireworks.chatCompletionsUrl, c.url)
        assertEquals("the chat's own key", "Bearer key-123", c.auth)
    }

    /** A turn sets neither knob: its body has no max_tokens (Fireworks/xAI/OpenRouter turns send none) and is the bytes it always was. */
    @Test fun aTurnsBodyIsUnchanged() {
        ReasoningControl.note(ReasoningControl.Effort(null), fireworks)
        val turn = Capture(); send(transport(turn))
        assertNull("a turn sends no max_tokens", json(turn.body)["max_tokens"])
        val title = Capture(); send(transport(title, maxTokens = 1024, lowestEffort = true))
        val expected = json(turn.body).toMutableMap().also { it["max_tokens"] = kotlinx.serialization.json.JsonPrimitive(1024) }
        assertEquals("the title body is the turn's plus max_tokens, nothing else", JsonObject(expected.toSortedMap()).toString(), json(title.body).toString())
    }

    /** Developer mode's pick is for turns (ReasoningLevel.chosen): the title always asks for the lowest. */
    @Test fun theTitleIgnoresDeveloperModesPick() {
        ReasoningControl.note(ReasoningControl.Effort(null), fireworks)
        ReasoningLevel.chooser = { "high" }
        val turn = Capture(); send(transport(turn))
        assertEquals("a turn honours the pick", "high", json(turn.body)["reasoning_effort"]!!.jsonPrimitive.content)
        val title = Capture(); send(transport(title, maxTokens = 1024, lowestEffort = true))
        assertEquals("low", json(title.body)["reasoning_effort"]!!.jsonPrimitive.content)
    }

    /** The title's cap replaces a place's own max_tokens extra (iOS sets the key last). */
    @Test fun theCapWinsOverAPlacesExtraParameter() {
        val c = Capture(); send(transport(c, maxTokens = 1024, lowestEffort = true, extra = mapOf("max_tokens" to "4096")))
        assertEquals("1024", json(c.body)["max_tokens"]!!.jsonPrimitive.content)
    }

    /** near.ai-style: with a peer the body goes out as a v4 envelope (the default), the text never in clear (iOS). */
    @Test fun anAttestedProvidersTitleGoesSealed() {
        val near = Provider(id = "n", name = "near.ai", endpoint = "https://cloud-api.near.ai/v1", model = "z-ai/glm-5.2", requiresAPIKey = true)
        ReasoningControl.note(ReasoningControl.Effort(THINK_CAP), near)
        val key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().public.encoded.takeLast(32).toByteArray()
        val record = AttestationRecord(composeHash = "test", mrtd = "test", osImageHash = "test", intelQuote = "", composeManifest = null, gpuArch = null,
            gpuNodeComposeHash = null, modelFileHash = null, signingAddress = null, gpuSigningAddress = null, sealedKey = NearSealedKey.today(key),
            quoteVerification = null, gpuQuoteVerification = null, modelQuoteVerification = null, fetchedAt = Instant.now(), providerID = "n")
        val context = TeeContext(near.openAIBaseUrl!!, near.model, "key-123", record, null, E2EEPeer(key))
        val c = Capture(); send(transport(c, maxTokens = 1024, lowestEffort = true, context = context, provider = near))
        val wire = json(c.body)
        assertEquals("keys ${wire.keys}", setOf("model", "encrypted_request", "stream"), wire.keys)
        assertTrue(wire["encrypted_request"]!!.jsonPrimitive.content.isNotEmpty())
        assertFalse("the prompt went out in clear", c.body!!.contains("a private question"))
        assertFalse("the system prompt went out in clear", c.body!!.contains("SYSTEM"))
    }

    private companion object { const val THINK_CAP = 8192 }
}
