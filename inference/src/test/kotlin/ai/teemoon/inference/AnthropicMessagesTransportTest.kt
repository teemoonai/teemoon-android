// ports: teemoonTests/AnthropicMessagesTransportTests.swift @ iOS port pending (1.2.2)
//
//  (1.2.2): the Messages wire through the real OpenAiTransport and GenerationEngine, only the server stubbed.
// What leaves (path, headers, bytes), what comes back (turn, echo, card usage), the errors, and the tool round's echo of
// thinking and tool_use blocks (teemoon-ios docs/ANTHROPIC_MESSAGES.md §3–§5). Also the trust half of the transport: this
// wire is plain TLS on every host, so it never seals, never carries a TEE context and never offers a reply-signature check
// (near.ai's /v1/messages returns a gateway signature that says nothing about where the model ran).
package ai.teemoon.inference

import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.E2EEPeer
import ai.teemoon.confidential.TeeContext
import ai.teemoon.providers.ModelCapabilities
import ai.teemoon.providers.Provider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.security.KeyPairGenerator
import java.time.Instant

class AnthropicMessagesTransportTest {

    /** Answers each request with the next scripted reply; records what was sent. */
    private class MessagesWire(vararg replies: Reply) : Interceptor {
        data class Reply(val body: String, val status: Int = 200, val contentType: String = "text/event-stream", val headers: Map<String, String> = emptyMap())
        class Sent(val request: Request, val body: String)
        private val script = replies.toMutableList()
        val sent = ArrayList<Sent>()
        val client: OkHttpClient get() = OkHttpClient.Builder().addInterceptor(this).build()
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            sent += Sent(req, Buffer().also { req.body?.writeTo(it) }.readUtf8())
            val reply = script.removeFirstOrNull() ?: throw IOException("offline")
            return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(reply.status).message("x")
                .header("Content-Type", reply.contentType).apply { reply.headers.forEach { (k, v) -> header(k, v) } }
                .body(reply.body.toResponseBody(reply.contentType.toMediaType())).build()
        }
    }

    private class KitSearch : Tool {
        override val name = "web_search"
        override val description = "Search the web."
        override val parametersSchema = """{"type":"object","properties":{"query":{"type":"string","description":"The search query."}},"required":["query"]}"""
        override suspend fun execute(argumentsJson: String) = "<source>Lisbon 21°C</source>"
    }

    private class Events : StreamCallbacks {
        val texts = ArrayList<String>()
        override fun onText(text: String) { texts += text }
    }

    private fun obj(vararg pairs: Pair<String, Any?>): JsonObject = AnthropicMessagesRequest.toJson(mapOf(*pairs)) as JsonObject

    private fun sse(vararg events: JsonObject): String =
        events.joinToString("") { "event: ${it["type"]!!.jsonPrimitive.content}\ndata: $it\n\n" }

    private val textReply = sse(
        obj("type" to "message_start", "message" to mapOf("id" to "msg_t", "usage" to mapOf("input_tokens" to 12, "cache_read_input_tokens" to 2048,
            "cache_creation_input_tokens" to 0, "output_tokens" to 1))),
        obj("type" to "content_block_start", "index" to 0, "content_block" to mapOf("type" to "text", "text" to "")),
        obj("type" to "ping"),
        obj("type" to "content_block_delta", "index" to 0, "delta" to mapOf("type" to "text_delta", "text" to "Hello")),
        obj("type" to "content_block_stop", "index" to 0),
        obj("type" to "message_delta", "delta" to mapOf("stop_reason" to "end_turn"), "usage" to mapOf("output_tokens" to 5)),
        obj("type" to "message_stop"),
    )

    /** A thinking block (summary + signature), a redacted one, and a tool_use carrying near.ai's `caller`. */
    private val toolRoundReply = sse(
        obj("type" to "message_start", "message" to mapOf("id" to "msg_r", "usage" to mapOf("input_tokens" to 600, "output_tokens" to 1))),
        obj("type" to "content_block_start", "index" to 0, "content_block" to mapOf("type" to "thinking", "thinking" to "", "signature" to "")),
        obj("type" to "content_block_delta", "index" to 0, "delta" to mapOf("type" to "thinking_delta", "thinking" to "Search for it.")),
        obj("type" to "content_block_delta", "index" to 0, "delta" to mapOf("type" to "signature_delta", "signature" to "SIG_A")),
        obj("type" to "content_block_stop", "index" to 0),
        obj("type" to "content_block_start", "index" to 1, "content_block" to mapOf("type" to "redacted_thinking", "data" to "REDACTED")),
        obj("type" to "content_block_stop", "index" to 1),
        obj("type" to "content_block_start", "index" to 2, "content_block" to mapOf("type" to "tool_use", "id" to "toolu_1", "name" to "web_search",
            "input" to emptyMap<String, Any>(), "caller" to mapOf("type" to "direct"))),
        obj("type" to "content_block_delta", "index" to 2, "delta" to mapOf("type" to "input_json_delta", "partial_json" to "{\"query\":\"Lisbon\"}")),
        obj("type" to "content_block_stop", "index" to 2),
        obj("type" to "message_delta", "delta" to mapOf("stop_reason" to "tool_use"), "usage" to mapOf("output_tokens" to 40)),
        obj("type" to "message_stop"),
    )

    private fun anthropic(model: String = "claude-haiku-4-5", caps: ModelCapabilities? = null, endpoint: String = "https://api.anthropic.com/v1/messages") =
        Provider(id = "a", name = "anthropic", endpoint = endpoint, model = model, modelCapabilities = caps)

    /** The transport exactly as the app builds it for [place] (AppState.transportFor, ChatViewModel): from the place's request URL. */
    private fun transport(place: Provider, wire: MessagesWire, apiKey: String = "k", maxTokens: Int? = null, effort: ReasoningEffort? = null,
                          affinityID: String? = null, teeContext: TeeContext? = null) =
        OpenAiTransport(place.chatCompletionsUrl, place.model, apiKey = apiKey, authHeaderName = place.authHeaderName, client = wire.client,
            teeContext = teeContext, extraParams = place.extraParams, providerName = place.name, effort = effort?.let { ReasoningEffort.For(it, place) },
            affinityID = affinityID, maxTokens = maxTokens, anthropicThinking = AnthropicMessagesRequest.thinking(place))

    private fun parse(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    @Before fun forget() { ReasoningEffort.forgetRefusals(); ReasoningControl.forget(); ReasoningLevel.chooser = { null } }
    @After fun restore() { ReasoningControl.forget() }

    @Test fun plainChatLeavesAsTheKitsBytesToMessages() = runBlocking {
        val wire = MessagesWire(MessagesWire.Reply(textReply))
        val place = anthropic()
        ReasoningControl.note(ReasoningControl.Effort(null), place)   // even if something offered effort, this body never carries it
        transport(place, wire, apiKey = "sk-ant-api03-CONFORMANCE", effort = ReasoningEffort.THINK_HARDER, affinityID = "thread-1")
            .runTurn(listOf(mapOf("role" to "user", "content" to "What is a tide pool?\n\n[Sent at 9:41 AM]")), true, emptyList()) {}
        val sent = wire.sent.single()
        assertEquals("https://api.anthropic.com/v1/messages", sent.request.url.toString())
        assertEquals("POST", sent.request.method)
        assertEquals("sk-ant-api03-CONFORMANCE", sent.request.header("x-api-key"))
        assertEquals(AnthropicMessagesRequest.VERSION, sent.request.header("anthropic-version"))
        assertNull("never Bearer on this wire", sent.request.header("Authorization"))
        assertNull(sent.request.header("anthropic-beta"))
        val names = sent.request.headers.names().map { it.lowercase() }.toSet()
        assertTrue("no affinity header: $names", AnthropicMessagesRequest.ALLOWED_HEADERS.containsAll(names))
        val expect = AnthropicKit.requestVector("plain-chat")["expect"]!!.jsonObject
        assertEquals("effort is never merged into this body", expect["bodyBytes"]!!.jsonPrimitive.content, sent.body)
    }

    /** Adaptive thinking only where Anthropic's own list said so; max_tokens is the transport's own (the title's override). */
    @Test fun chatWithSystemLeavesAsTheKitsBytes() = runBlocking {
        val vector = AnthropicKit.requestVector("chat-with-system")
        val input = vector["input"]!!.jsonObject
        val wire = MessagesWire(MessagesWire.Reply(textReply))
        val place = anthropic("claude-opus-5-5", caps = ModelCapabilities.TOOLS + ModelCapabilities.THINKING)
            .copy(extraParams = mapOf("service_tier" to "auto", "temperature" to "0.7"))
        val messages = input["messages"]!!.jsonArray.map { m -> m.jsonObject.mapValues { (_, v) -> v.jsonPrimitive.content } }
        transport(place, wire, apiKey = "sk-ant-api03-CONFORMANCE", maxTokens = 64_000).runTurn(messages, true, emptyList()) {}
        assertEquals("extra parameters never reach this body", vector["expect"]!!.jsonObject["bodyBytes"]!!.jsonPrimitive.content, wire.sent.single().body)
    }

    @Test fun thinkingIsAdaptiveOnlyOnAnthropicsOwnListsWord() {
        assertEquals(AnthropicMessagesRequest.Thinking.ADAPTIVE, AnthropicMessagesRequest.thinking(anthropic(caps = ModelCapabilities.THINKING)))
        assertEquals(AnthropicMessagesRequest.Thinking.NONE, AnthropicMessagesRequest.thinking(anthropic(caps = ModelCapabilities.TOOLS)))
        assertEquals(AnthropicMessagesRequest.Thinking.NONE, AnthropicMessagesRequest.thinking(anthropic(caps = null)))
        val nearai = anthropic("anthropic/claude-haiku-5-5", caps = ModelCapabilities.THINKING, endpoint = "https://cloud-api.near.ai/v1/messages")
        assertEquals("near.ai's `reasoning` feature is not adaptive support", AnthropicMessagesRequest.Thinking.NONE, AnthropicMessagesRequest.thinking(nearai))
    }

    @Test fun aTextTurnReadsIntoTheTurnAndTheCard() = runBlocking {
        val wire = MessagesWire(MessagesWire.Reply(textReply))
        val shown = ArrayList<String>()
        val turn = transport(anthropic(), wire).runTurn(listOf(mapOf("role" to "user", "content" to "hi")), true, emptyList()) { shown += it }
        assertEquals("Hello", turn.content)
        assertEquals("Hello", shown.last())
        assertEquals("stop", turn.finishReason)
        assertFalse(turn.endedWithoutDone)
        assertTrue(turn.toolCalls.isEmpty())
        assertEquals("input + cache writes + cache reads", 12 + 2048, turn.report.promptTokens)
        assertEquals("cached ⊂ prompt, so the card's cache % reads as on OpenAI", 2048, turn.report.cachedPromptTokens)
        assertFalse(turn.report.isE2eeActive)
        assertNull("no signature story on this wire", turn.report.verify)
        assertEquals(5, turn.completionTokens)
        assertNotNull("the first answer token is timed", turn.report.firstVisibleTokenAt)
    }

    @Test fun aToolRoundCarriesItsBlocksForTheEcho() = runBlocking {
        val wire = MessagesWire(MessagesWire.Reply(toolRoundReply))
        val turn = transport(anthropic(), wire).runTurn(listOf(mapOf("role" to "user", "content" to "weather?")), true, listOf(KitSearch())) {}
        assertEquals("web_search", turn.toolCalls[2]?.name)
        assertEquals("{\"query\":\"Lisbon\"}", turn.toolCalls[2]?.arguments)
        assertFalse(turn.isTextBasedToolCall)
        assertEquals("Search for it.", turn.reasoning)
        assertNull("a tool round has no stop finish", turn.finishReason)
        val blocks = turn.assistantBlocks!!.map { it.jsonObject }
        assertEquals(listOf("thinking", "redacted_thinking", "tool_use"), blocks.map { it["type"]!!.jsonPrimitive.content })
        assertEquals("SIG_A", blocks[0]["signature"]!!.jsonPrimitive.content)
        assertEquals("kept as received", JsonObject(mapOf("type" to JsonPrimitive("direct"))), blocks[2]["caller"])
    }

    /** The engine's second request echoes the round's blocks unchanged, then the tool_result, with `tools` byte-identical. */
    @Test fun theEngineEchoesThinkingAndToolUseWithinTheTurn() = runBlocking {
        val wire = MessagesWire(MessagesWire.Reply(toolRoundReply), MessagesWire.Reply(textReply))
        GenerationEngine(transport(anthropic(), wire), listOf(KitSearch()), Events())
            .run(listOf(WireMessage("system", "be brief")), "weather?")
        assertEquals(2, wire.sent.size)
        val first = parse(wire.sent[0].body); val second = parse(wire.sent[1].body)
        assertEquals(AnthropicKit.canonical(first["tools"]!!), AnthropicKit.canonical(second["tools"]!!))
        val messages = second["messages"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("user", "assistant", "user"), messages.map { it["role"]!!.jsonPrimitive.content })
        val echoed = messages[1]["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("thinking", "redacted_thinking", "tool_use"), echoed.map { it["type"]!!.jsonPrimitive.content })
        assertEquals("SIG_A", echoed[0]["signature"]!!.jsonPrimitive.content)
        assertEquals("REDACTED", echoed[1]["data"]!!.jsonPrimitive.content)
        assertTrue("never a breakpoint on an assistant block", echoed.none { "cache_control" in it })
        val results = messages[2]["content"]!!.jsonArray.map { it.jsonObject }
        assertEquals("tool_result", results.first()["type"]!!.jsonPrimitive.content)
        assertEquals("toolu_1", results.first()["tool_use_id"]!!.jsonPrimitive.content)
        assertEquals(emptyList<AnthropicMessagesRequest.Violation>(), AnthropicMessagesRequest.violations(AnthropicMessagesRequest.headers("k"), second))
        assertFalse(wire.sent[1].body.contains(AnthropicMessagesRequest.PRIVATE_BLOCKS_KEY))
    }

    /** Spent rounds keep `tools` and say `tool_choice: none`; the engine's notice joins the results' user turn. */
    @Test fun spentRoundsKeepToolsAndSayNone() = runBlocking {
        val wire = MessagesWire(MessagesWire.Reply(toolRoundReply), MessagesWire.Reply(textReply))
        GenerationEngine(transport(anthropic(), wire), listOf(KitSearch()), Events(), maxToolRounds = 1).run(emptyList(), "weather?")
        assertEquals(2, wire.sent.size)
        val first = parse(wire.sent[0].body); val second = parse(wire.sent[1].body)
        assertNull(first["tool_choice"])
        assertEquals(JsonObject(mapOf("type" to JsonPrimitive("none"))), second["tool_choice"])
        fun strip(b: JsonObject) = AnthropicKit.canonical(AnthropicKit.withoutCacheControl(b["tools"]!!))
        assertEquals("tools never change inside a turn (the prefix check)", strip(first), strip(second))
        val last = second["messages"]!!.jsonArray.last().jsonObject["content"]!!.jsonArray.map { it.jsonObject["type"]!!.jsonPrimitive.content }
        assertEquals("results first, then the notice", listOf("tool_result", "text"), last)
    }

    @Test fun anErrorEventAfterA200FailsTheTurnAsItsStatus() = runBlocking {
        val failing = sse(
            obj("type" to "message_start", "message" to mapOf("id" to "msg_e", "usage" to mapOf("input_tokens" to 1, "output_tokens" to 1))),
            obj("type" to "content_block_start", "index" to 0, "content_block" to mapOf("type" to "text", "text" to "")),
            obj("type" to "content_block_delta", "index" to 0, "delta" to mapOf("type" to "text_delta", "text" to "Tide pools are")),
            obj("type" to "error", "error" to mapOf("type" to "overloaded_error", "message" to "Overloaded")),
            obj("type" to "content_block_delta", "index" to 0, "delta" to mapOf("type" to "text_delta", "text" to " never read")),
        )
        val wire = MessagesWire(MessagesWire.Reply(failing))
        try {
            transport(anthropic(), wire).runTurn(listOf(mapOf("role" to "user", "content" to "hi")), true, emptyList()) {}
            fail("an error event must fail the turn")
        } catch (e: LlmError) {
            assertEquals(529, e.httpStatus)
            assertEquals("anthropic (http 529): Overloaded", e.userMessage)
            assertFalse("nothing after the error event is read", e.responseBody.orEmpty().contains("never read"))
        }
    }

    @Test fun anHTTPErrorIsWordedFromItsBody() = runBlocking {
        for ((status, type, message, keyLine) in listOf(
            Quad(401, "authentication_error", "invalid x-api-key", true),
            Quad(402, "billing_error", "Your credit balance is too low", true),
            Quad(429, "rate_limit_error", "Number of request tokens has exceeded your per-minute rate limit", false),
            Quad(529, "overloaded_error", "Overloaded", false),
        )) {
            val body = """{"type":"error","error":{"type":"$type","message":"$message"},"request_id":"req_1"}"""
            val wire = MessagesWire(MessagesWire.Reply(body, status, "application/json"))
            try {
                transport(anthropic(), wire).runTurn(listOf(mapOf("role" to "user", "content" to "hi")), true, emptyList()) {}
                fail("HTTP $status must throw")
            } catch (e: LlmError) {
                assertEquals(status, e.httpStatus)
                assertEquals("anthropic (http $status): $message", e.userMessage)
                assertEquals("$status", keyLine, e.isKeyRejection)
            }
            assertEquals("no automatic retry (§11 Q9)", 1, wire.sent.size)
        }
    }
    private data class Quad(val status: Int, val type: String, val message: String, val keyLine: Boolean)

    @Test fun aBodyOutsideTheAllowlistNeverReachesTheWire() = runBlocking {
        val wire = MessagesWire(MessagesWire.Reply(textReply))
        try {
            transport(anthropic(), wire).runTurn(listOf(mapOf("role" to "user", "content" to listOf(
                mapOf("type" to "text", "text" to "this?"),
                mapOf("type" to "image_url", "image_url" to mapOf("url" to "https://example.org/a.png"))))), true, emptyList()) {}
            fail("a remote image must be refused")
        } catch (e: LlmError) {
            assertEquals(AnthropicMessagesRequest.MappingError.IMAGE_URL, (e.underlyingError as? AnthropicMessagesRequest.MappingException)?.error)
        }
        assertTrue("refused before the wire", wire.sent.isEmpty())
    }

    @Test fun theOpenAIBodyNeverCarriesTheEchoKey() {
        val messages = listOf<Map<String, Any>>(mapOf("role" to "assistant", "content" to "x", AnthropicMessagesRequest.PRIVATE_BLOCKS_KEY to JsonArray(emptyList())))
        assertEquals(setOf("content", "role"), OpenAiTransport.withoutPrivateKeys(messages).single().keys)
    }

    /** The same history on an OpenAI-compatible place: chat/completions, Bearer, no echo key, the wire untouched. */
    @Test fun anOpenAIPlaceStaysOnItsOwnWire() = runBlocking {
        val wire = MessagesWire()
        val fireworks = Provider(id = "f", name = "Fireworks", endpoint = "https://api.fireworks.ai/inference/v1", model = "m")
        runCatching { transport(fireworks, wire).runTurn(listOf(mapOf("role" to "user", "content" to "hi"),
            mapOf("role" to "assistant", "content" to "x", AnthropicMessagesRequest.PRIVATE_BLOCKS_KEY to JsonArray(emptyList())),
            mapOf("role" to "user", "content" to "again")), true, emptyList()) {} }
        val sent = wire.sent.single()
        assertEquals("https://api.fireworks.ai/inference/v1/chat/completions", sent.request.url.toString())
        assertEquals("Bearer k", sent.request.header("Authorization"))
        assertNull(sent.request.header("x-api-key")); assertNull(sent.request.header("anthropic-version"))
        assertFalse(sent.body.contains(AnthropicMessagesRequest.PRIVATE_BLOCKS_KEY))
    }

    // MARK: trust — plain TLS on every host

    /**
     * The Messages wire is plain TLS: a TEE context handed to it would be a promise it cannot keep, so nothing is sent (iOS
     * HTTPTransport: "this place can't encrypt end to end, so nothing was sent."). near.ai's /v1/messages included.
     */
    @Test fun aTeeContextOnThisWireSendsNothing() = runBlocking {
        val near = anthropic("anthropic/claude-haiku-5-5", endpoint = "https://cloud-api.near.ai/v1/messages").copy(name = "near.ai")
        val key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().public.encoded.takeLast(32).toByteArray()
        val record = AttestationRecord(composeHash = "test", mrtd = "test", osImageHash = "test", intelQuote = "", composeManifest = null, gpuArch = null,
            gpuNodeComposeHash = null, modelFileHash = null, signingAddress = null, gpuSigningAddress = null, modelEd25519PubKey = key,
            quoteVerification = null, gpuQuoteVerification = null, modelQuoteVerification = null, fetchedAt = Instant.now(), providerID = "a")
        val context = TeeContext("https://cloud-api.near.ai/v1", near.model, "k", record, null, E2EEPeer(key))
        val wire = MessagesWire(MessagesWire.Reply(textReply))
        try {
            transport(near, wire, teeContext = context).runTurn(listOf(mapOf("role" to "user", "content" to "hi")), true, emptyList()) {}
            fail("a sealed promise on the Messages wire must refuse")
        } catch (e: LlmError) {
            assertEquals("this place can't encrypt end to end, so nothing was sent.", e.userMessage)
        }
        assertTrue("nothing reached the wire", wire.sent.isEmpty())
    }

    /**
     * near.ai's /v1/messages, as recorded (conformance/anthropic-wire-via-nearai-nontee n0: `x-serving-provider: non-attested`):
     * the reply reads, and the turn is plain — not sealed, no signature check offered, even though near.ai's gateway would sign it.
     */
    @Test fun nearAIsMessagesReplyIsPlainTLS() = runBlocking {
        val raw = AnthropicKit.resource("anthropic-wire-via-nearai-nontee/n0.response.sse")
        assertTrue(AnthropicKit.resource("anthropic-wire-via-nearai-nontee/n0.response.meta").contains("x-serving-provider: non-attested"))
        val near = anthropic("anthropic/claude-haiku-5-5", endpoint = "https://cloud-api.near.ai/v1/messages").copy(name = "near.ai")
        val wire = MessagesWire(MessagesWire.Reply(raw))
        val turn = transport(near, wire).runTurn(listOf(mapOf("role" to "user", "content" to "say hi")), true, emptyList()) {}
        assertTrue(turn.content.isNotEmpty())
        assertFalse(turn.report.isE2eeActive)
        assertNull("a gateway signature is never asked for on this wire", turn.report.verify)
        assertNull(turn.report.sealedBodyJson)
        assertEquals("https://cloud-api.near.ai/v1/messages", wire.sent.single().request.url.toString())
        assertEquals("k", wire.sent.single().request.header("x-api-key"))
    }

    /** No effort control for a body that cannot carry it (§11 Q2), near.ai's /v1/messages included. */
    @Test fun noEffortControlIsOfferedForABodyThatCannotCarryIt() {
        val nearai = anthropic("anthropic/claude-haiku-5-5", endpoint = "https://cloud-api.near.ai/v1/messages")
        assertEquals(ReasoningControl.None, ReasoningControl.resolve(nearai, null, null))
        assertEquals(ReasoningControl.None, ReasoningControl.resolve(anthropic(), null, null))
        assertTrue("control", ReasoningControl.resolve(anthropic("x", endpoint = "https://cloud-api.near.ai/v1"), null, null) != ReasoningControl.None)
    }

    // MARK: recorded wires (conformance/anthropic-wire-via-*)

    /** near.ai f5: a tool_use with no input sends ONE empty `partial_json` (OpenRouter sends "{}"); both read as {}. */
    @Test fun aRecordedNoArgumentToolCallReadsAsAnEmptyObject() {
        for (dir in listOf("anthropic-wire-via-nearai-nontee", "anthropic-wire-via-openrouter")) {
            val raw = AnthropicKit.resource("$dir/f5.response.sse")
            val parser = SseStreamParser(wire = Provider.WireFormat.ANTHROPIC_MESSAGES)
            for (line in raw.split("\n")) { parser.consume(line + "\n"); if (parser.sawDone) break }
            assertEquals(dir, listOf("{}"), parser.toolCalls.values.map { it.arguments })
            val echo: JsonArray = parser.anthropic!!.assistantContent!!
            val body = AnthropicMessagesRequest.body(
                listOf(mapOf("role" to "user", "content" to "time?"),
                    mapOf("role" to "assistant", "content" to "", AnthropicMessagesRequest.PRIVATE_BLOCKS_KEY to echo),
                    mapOf("role" to "tool", "tool_call_id" to parser.toolCalls.values.first().id, "content" to "noon")),
                listOf(mapOf("name" to "get_time", "description" to "time", "parameters" to mapOf("type" to "object"))),
                true, "claude-haiku-5-5", 16_000, AnthropicMessagesRequest.Thinking.NONE)
            assertEquals("$dir: the recorded block goes back out as it came", emptyList<AnthropicMessagesRequest.Violation>(),
                AnthropicMessagesRequest.violations(AnthropicMessagesRequest.headers("k"), body))
        }
    }

    /** Every recorded reply, both routes, reads to a turn that ended (message_stop) with no error. */
    @Test fun everyRecordedReplyReadsToAnEndedTurn() {
        for (dir in listOf("anthropic-wire-via-nearai-nontee", "anthropic-wire-via-openrouter")) {
            val names = listOf("f1", "f2", "f5", "f8a", "f8b", "f8c") + (if (dir.contains("nearai")) listOf("n0") else listOf("f0"))
            for (n in names) {
                val parser = SseStreamParser(wire = Provider.WireFormat.ANTHROPIC_MESSAGES)
                for (line in AnthropicKit.resource("$dir/$n.response.sse").split("\n")) { parser.consume(line + "\n"); if (parser.sawDone) break }
                assertTrue("$dir/$n ended", parser.sawDone)
                assertFalse("$dir/$n", parser.streamFailed)
                assertNotNull("$dir/$n echo", parser.anthropic!!.assistantContent)
                assertNotNull("$dir/$n usage", parser.promptTokens)
            }
        }
    }

    // MARK: the 1.2.2 security review

    /**
     * Item 4. OkHttp drops Authorization on a cross-host redirect, not x-api-key, and a 307 re-sends the body: the whole conversation.
     * A Messages turn never follows a redirect to another host, 302 or 307: the second host sees no request at all. Both servers are
     * this machine, by two names (127.0.0.1 and localhost), through the app's own chat client.
     */
    @Test fun aMessagesTurnIsNeverRedirectedToAnotherHost() = runBlocking {
        for (code in listOf(302, 307)) {
            val other = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())
            val first = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())
            val otherGot = java.util.concurrent.atomic.AtomicReference("")
            val firstGot = java.util.concurrent.atomic.AtomicReference("")
            val t2 = kotlin.concurrent.thread { runCatching { other.accept().use { c -> c.soTimeout = 2_000
                otherGot.set(runCatching { c.getInputStream().bufferedReader().readLine() ?: "" }.getOrDefault("")) } } }
            val t1 = kotlin.concurrent.thread { runCatching { first.accept().use { c ->
                val rd = c.getInputStream().bufferedReader(); val lines = ArrayList<String>()
                while (true) { val l = rd.readLine() ?: break; if (l.isEmpty()) break; lines += l }
                firstGot.set(lines.joinToString("\n"))
                c.getOutputStream().write(("HTTP/1.1 $code Moved\r\nLocation: http://localhost:${other.localPort}/v1/messages\r\n" +
                    "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray()); c.getOutputStream().flush() } } }
            val place = anthropic(endpoint = "http://127.0.0.1:${first.localPort}/v1/messages")
            assertEquals(Provider.WireFormat.ANTHROPIC_MESSAGES, place.wireFormat)
            runCatching {
                OpenAiTransport(place.chatCompletionsUrl, place.model, apiKey = "sk-ant-redirect", providerName = place.name)
                    .runTurn(listOf(mapOf("role" to "user", "content" to "the secret question")), true, emptyList()) {}
            }
            t1.join(5_000); first.close(); t2.join(3_000); other.close()
            assertTrue("$code: the first host got the key: ${firstGot.get()}", firstGot.get().contains("sk-ant-redirect"))
            assertEquals("$code: a second request reached the other host", "", otherGot.get())
        }
    }

    /**
     * Review N5 (round 2). A Messages turn with no key carries no x-api-key, so the header test let the client follow a 307 and re-send
     * the whole conversation to another host. The wire itself decides: `noRedirects = messagesWire || has x-api-key`.
     */
    @Test fun aKeylessMessagesTurnIsNeverRedirectedEither() = runBlocking {
        for (code in listOf(302, 307)) {
            val other = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())
            val first = java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())
            val otherGot = java.util.concurrent.atomic.AtomicReference("")
            val firstGot = java.util.concurrent.atomic.AtomicReference("")
            val t2 = kotlin.concurrent.thread { runCatching { other.accept().use { c -> c.soTimeout = 2_000
                otherGot.set(runCatching { c.getInputStream().bufferedReader().readLine() ?: "" }.getOrDefault("")) } } }
            val t1 = kotlin.concurrent.thread { runCatching { first.accept().use { c ->
                val rd = c.getInputStream().bufferedReader(); val lines = ArrayList<String>()
                while (true) { val l = rd.readLine() ?: break; if (l.isEmpty()) break; lines += l }
                firstGot.set(lines.joinToString("\n"))
                c.getOutputStream().write(("HTTP/1.1 $code Moved\r\nLocation: http://localhost:${other.localPort}/v1/messages\r\n" +
                    "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray()); c.getOutputStream().flush() } } }
            val place = anthropic(endpoint = "http://127.0.0.1:${first.localPort}/v1/messages")
            runCatching {
                OpenAiTransport(place.chatCompletionsUrl, place.model, apiKey = "", providerName = place.name)
                    .runTurn(listOf(mapOf("role" to "user", "content" to "the secret question")), true, emptyList()) {}
            }
            t1.join(5_000); first.close(); t2.join(3_000); other.close()
            assertTrue("$code: the first host got the turn: ${firstGot.get()}", firstGot.get().startsWith("POST /v1/messages"))
            assertFalse("$code: no key went out", firstGot.get().contains("x-api-key", ignoreCase = true))
            assertEquals("$code: a second request reached the other host", "", otherGot.get())
        }
    }

    /** Item 6: the headers the allowlist checks are the ones on the wire, every one of them. */
    @Test fun everyHeaderOnTheWireIsOnTheAllowlist() = runBlocking {
        val wire = MessagesWire(MessagesWire.Reply(textReply))
        transport(anthropic().copy(authHeaderName = "X-Custom-Key"), wire, affinityID = "t-1")
            .runTurn(listOf(mapOf("role" to "user", "content" to "hi")), true, emptyList()) {}
        val sent = wire.sent.single().request.headers.toMultimap().mapValues { it.value.single() }
        assertEquals(emptyList<AnthropicMessagesRequest.Violation>(),
            AnthropicMessagesRequest.violations(sent, parse(wire.sent.single().body)))
    }

    /**
     * Item 9. A near.ai TEE (own-fleet) model id over /v1/messages, on the gateway and on a model's direct host: plain TLS. Extra
     * parameters and effort never reach the body, nothing is sealed, no signature check is offered, and near.ai's
     * `x-serving-provider: non-attested` changes nothing — the same turn with or without it.
     */
    @Test fun aTeeModelIdOverMessagesIsPlainWithOrWithoutTheNonAttestedHeader() = runBlocking {
        for (endpoint in listOf("https://cloud-api.near.ai/v1/messages", "https://glm-5-1.completions.near.ai/v1/messages")) {
            val near = Provider(id = "n", name = "near.ai", endpoint = endpoint, model = "z-ai/glm-5.3-flash",
                extraParams = mapOf("temperature" to "0.2", "reasoning_effort" to "high", "top_k" to "5"))
            assertTrue(endpoint, ai.teemoon.providers.ProviderCapability.ATTESTATION !in near.capabilities)
            val bodies = ArrayList<String>()
            for (served in listOf(mapOf("x-serving-provider" to "non-attested"), emptyMap())) {
                val wire = MessagesWire(MessagesWire.Reply(textReply, headers = served))
                val turn = transport(near, wire, effort = ReasoningEffort.THINK_HARDER)
                    .runTurn(listOf(mapOf("role" to "user", "content" to "hi")), true, emptyList()) {}
                val sent = wire.sent.single()
                assertEquals(endpoint, endpoint, sent.request.url.toString())
                val body = parse(sent.body)
                for (key in listOf("temperature", "reasoning_effort", "top_k", "reasoning", "effort", "output_config"))
                    assertNull("$endpoint: $key reached the body", body[key])
                assertFalse(turn.report.isE2eeActive)
                assertNull("$endpoint: no signature check", turn.report.verify)
                assertNull(turn.report.sealedBodyJson)
                assertEquals("Hello", turn.content)
                bodies += sent.body
            }
            assertEquals("$endpoint: the header changes nothing", bodies[0], bodies[1])
        }
    }

    /**
     * Item 9. Thinking signatures, redacted blocks and tool_use ids live inside one turn of one provider: after a mid-thread switch
     * (the next turn on another place, OpenAI-compatible or another Messages host) none of them is sent.
     */
    @Test fun echoFieldsNeverReachASecondProviderAfterASwitch() = runBlocking {
        val first = MessagesWire(MessagesWire.Reply(toolRoundReply), MessagesWire.Reply(textReply))
        val history = ArrayList<WireMessage>()
        val answer = GenerationEngine(transport(anthropic(), first), listOf(KitSearch()), Events()).run(emptyList(), "weather?")
        assertTrue("the first provider echoed within its turn", first.sent[1].body.contains("SIG_A"))
        history += WireMessage("user", "weather?"); history += WireMessage("assistant", answer)
        val openRouterMessages = Provider(id = "o", name = "openrouter", endpoint = "https://openrouter.ai/api/v1/messages", model = "anthropic/claude-haiku-5-5")
        val fireworks = Provider(id = "f", name = "fireworks", endpoint = "https://api.fireworks.ai/inference/v1", model = "m")
        for (next in listOf(openRouterMessages, fireworks)) {
            val wire = if (next.wireFormat == Provider.WireFormat.ANTHROPIC_MESSAGES) MessagesWire(MessagesWire.Reply(textReply))
                else MessagesWire(MessagesWire.Reply("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"))
            runCatching { GenerationEngine(transport(next, wire), listOf(KitSearch()), Events()).run(history, "and tomorrow?") }
            val body = wire.sent.first().body
            for (leak in listOf("SIG_A", "REDACTED", "toolu_1", "redacted_thinking", "signature", "caller", AnthropicMessagesRequest.PRIVATE_BLOCKS_KEY))
                assertFalse("${next.name}: $leak reached the second provider", body.contains(leak))
        }
    }
}
