package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Entropy
import ai.teemoon.nearai.verifier.TcbStatus
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList

internal const val COMPLETION =
    """{"id":"chat-1","object":"chat.completion","created":1700000000,"model":"canonical/model","choices":[{"index":0,"message":{"role":"assistant","content":"answer","reasoning_content":"because","tool_calls":[{"id":"call_1","type":"function","function":{"name":"weather","arguments":"{\"city\":\"Oslo\"}"}}]},"finish_reason":"stop","future":1}],"usage":{"prompt_tokens":3,"completion_tokens":5,"total_tokens":8},"future_field":{"kept":9007199254740993}}"""

class InferenceClientTest {
    private fun text(bytes: ByteArray) = String(bytes, Charsets.UTF_8)
    private val user = listOf(ChatMessage.user("x"))
    private val review = listOf(ChatMessage.user("review"))

    @Test fun aChatCompletionIsBuiltSentReadAndVerified() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(COMPLETION)))
        val client = world.client()
        val reply = client.chat.completions.create(
            model = TestCloud.MODEL, messages = listOf(ChatMessage.system("Be brief."), ChatMessage.user("review")), temperature = 0.2, maxTokens = 64,
            stop = listOf("\n"), extraBody = mapOf("top_k" to JsonNode.of(40), "temperature" to JsonNode.of(0.5)), extraHeaders = HttpHeaders.of("X-Trace" to "t-1"),
        )
        val sent = world.cloud.requests("/chat/completions")[0]
        assertEquals(
            """{"max_tokens":64,"messages":[{"content":"Be brief.","role":"system"},{"content":"review","role":"user"}],"model":"canonical/model","stop":["\n"],"temperature":0.5,"top_k":40}""",
            text(sent.body),
        )
        assertTrue(sent.headers["X-Trace"] == "t-1" && sent.headers["Authorization"] == "Bearer test")
        assertTrue(reply.id == "chat-1" && reply.model == "canonical/model" && reply.created == 1_700_000_000L && reply.`object` == "chat.completion")
        assertTrue(reply.choices.size == 1 && reply.choices[0].message.content == "answer" && reply.choices[0].finishReason == "stop")
        assertTrue(reply.choices[0].message.reasoningContent == "because" && reply.choices[0].message.role == "assistant")
        val call = reply.choices[0].message.toolCalls.first()
        assertTrue(call.name == "weather" && call.arguments == """{"city":"Oslo"}""")
        val usage = reply.usage
        assertTrue(usage?.totalTokens == 8L && usage.promptTokens == 3L)
        assertEquals(JsonNode.Number(JsonNumber.parse("9007199254740993")!!), reply.json["future_field"]?.get("kept"))
        assertEquals(1, reply.choices[0].json["future"]?.intValue)
        assertEquals(COMPLETION, text(reply.data))
        val receipt = client.verifyResponse(reply)
        assertTrue(receipt.id == "chat-1" && receipt.signatureKind == SignatureKind.PROVIDER_TEE)
        client.closeAndJoin()
    }

    @Test fun rawJSONGoesInAsItIsAndComesOutAsItCame() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(COMPLETION)))
        val client = world.client()
        val body = """{ "model":"canonical/model",  "messages":[], "x": 1.50 }"""
        val reply = client.chat.completions.create(json = body.toByteArray())
        assertEquals(body, text(world.cloud.requests("/chat/completions")[0].body))
        assertContentEquals(COMPLETION.toByteArray(), reply.data)
        client.verifyResponse(reply.id)
        client.closeAndJoin()
    }

    @Test fun aStatusOutside2xxThrowsWithTheStatusAndTheBody() = runBlocking<Unit> {
        val world = ClientWorld()
        val refusal = TestCloud.Reply.json("""{"error":{"message":"no such model"}}""", status = 404)
        val busy = TestCloud.Reply.json("""{"error":"slow down"}""", status = 429, headers = listOf("Retry-After" to "7"))
        world.cloud.script("chat/completions", listOf(refusal, busy, busy))
        world.cloud.script("responses", listOf(refusal))
        world.cloud.script("messages", listOf(refusal))
        val client = world.client()
        val error = expectCode(ErrorCode.API_HTTP_STATUS) { client.chat.completions.create(TestCloud.MODEL, user) }
        assertTrue(error.details["status"] == 404 && error.details["body"] == """{"error":{"message":"no such model"}}""")
        val limited = expectCode(ErrorCode.API_HTTP_STATUS) { client.chat.completions.create(TestCloud.MODEL, user) }
        assertTrue(limited.details["status"] == 429 && limited.details["retryAfterMs"] == 7000 && !limited.isRetryable)
        val stream = client.chat.completions.stream(TestCloud.MODEL, user)
        expectCode(ErrorCode.API_HTTP_STATUS) { stream.collect() }
        assertNull(stream.receiptId)
        expectCode(ErrorCode.API_HTTP_STATUS) { client.responses.create(TestCloud.MODEL, JsonNode.of("x")) }
        expectCode(ErrorCode.API_HTTP_STATUS) { client.messages.create(TestCloud.MODEL, 8, listOf(MessageParam.user("x"))) }
        assertEquals(3, world.cloud.requests("/chat/completions").size)
        client.closeAndJoin()
    }

    @Test fun aChatStreamYieldsTypedChunksAndVerifiesOnlyOnceItEnded() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        val wire =
            ": keep-alive\n\ndata: {\"id\":\"chat-1\",\"model\":\"canonical/model\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"ans\"}}]}\n\n" +
                "data: {\"id\":\"chat-1\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"wer\"},\"finish_reason\":\"stop\"}],\"x\":true}\n\n" +
                "data: {\"id\":\"chat-1\",\"choices\":[],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":2,\"total_tokens\":3}}\n\ndata: [DONE]\n\n"
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.events(wire, chunk = 11)))
        val client = world.client()
        val stream = client.chat.completions.stream(
            TestCloud.MODEL, review, extraBody = mapOf("stream_options" to JsonNode.obj("include_usage" to JsonNode.of(true))),
        )
        assertTrue(world.cloud.requests.isEmpty() && stream.receiptId == null)
        expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse(stream) }
        val chunks = stream.toList()
        assertTrue(chunks.joinToString("") { it.text } == "answer" && chunks.size == 3)
        assertTrue(chunks[0].choices[0].delta.role == "assistant" && chunks[1].choices[0].finishReason == "stop" && chunks[1].json["x"] == JsonNode.of(true))
        assertTrue(chunks[2].usage?.totalTokens == 3L && chunks[0].id == "chat-1" && chunks[0].model == "canonical/model")
        val sent = world.cloud.requests("/chat/completions")
        assertTrue(sent.size == 1 && text(sent[0].body).contains("\"stream\":true") && text(sent[0].body).contains("\"stream_options\":{\"include_usage\":true}"))
        assertEquals("chat-1", stream.receiptId)
        assertEquals(SignatureKind.PROVIDER_TEE, client.verifyResponse(stream).signatureKind)
        assertTrue(stream.toList().isEmpty())
        assertEquals(1, world.cloud.requests("/chat/completions").size)
        client.closeAndJoin()
    }

    @Test fun aStreamThatStartedIsNeverSentASecondTime() = runBlocking<Unit> {
        val gate = TestGate()
        val world = ClientWorld()
        world.cloud.script(
            "chat/completions", listOf(TestCloud.Reply.events("data: {\"id\":\"chat-1\",\"choices\":[]}\n\ndata: [DONE]\n\n", chunk = 40).copy(bodyGate = gate)),
        )
        val client = world.client()
        val stream = client.chat.completions.stream(TestCloud.MODEL, review)
        val first = async(Dispatchers.Default) { stream.toList() }
        until { world.cloud.requests("/chat/completions").size == 1 }
        assertEquals("already_collected", expectCode(ErrorCode.API_INVALID_INPUT) { stream.collect() }.details["reason"])
        first.cancelAndJoin()
        expectCode(ErrorCode.API_INVALID_INPUT) { stream.collect() }
        assertEquals(1, world.cloud.requests("/chat/completions").size)
        gate.open()
        client.closeAndJoin()
    }

    @Test fun cancellingTheConsumerCancelsTheRequestAndIsNotAQuietEnd() = runBlocking<Unit> {
        val gate = TestGate()
        val world = ClientWorld()
        val stalled = TestCloud.Reply.events("data: {\"id\":\"chat-1\",\"choices\":[]}\n\ndata: {\"id\":\"chat-1\",\"choices\":[]}\n\ndata: [DONE]\n\n", chunk = 40)
            .copy(bodyGate = gate)
        world.cloud.script("chat/completions", listOf(stalled))
        val client = world.client()
        val stream = client.chat.completions.stream(TestCloud.MODEL, review)
        val seen = AtomicInteger()
        val consumer = async(Dispatchers.Default) { stream.collect { seen.incrementAndGet() } }
        until { seen.get() == 1 }
        consumer.cancel()
        assertFailsWith<CancellationException> { consumer.await() }
        until { client.engine.snapshot.streams == 0 && client.engine.snapshot.active == 0 }
        assertNull(stream.receiptId)
        expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse(stream) }
        gate.open()
        val head = TestGate()
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(COMPLETION).copy(gate = head)))
        val waiting = async(Dispatchers.Default) { client.chat.completions.create(TestCloud.MODEL, review) }
        until { world.cloud.requests("/chat/completions").size == 2 }
        waiting.cancel()
        assertFailsWith<CancellationException> { waiting.await() }
        until { client.engine.snapshot.active == 0 }
        assertTrue(client.engine.snapshot.responses.isEmpty())
        head.open()
        client.closeAndJoin()
    }

    @Test fun aStreamDroppedBeforeItsEndClosesItsConnection() = runBlocking<Unit> {
        val gate = TestGate()
        val world = ClientWorld()
        world.cloud.script(
            "chat/completions", listOf(TestCloud.Reply.events("data: {\"id\":\"chat-1\",\"choices\":[]}\n\ndata: [DONE]\n\n", chunk = 40).copy(bodyGate = gate)),
        )
        val client = world.client()
        val stream = client.chat.completions.stream(TestCloud.MODEL, review)
        assertEquals("chat-1", stream.first().id)
        until { client.engine.snapshot.streams == 0 }
        assertNull(stream.receiptId)
        client.closeAndJoin()
    }

    @Test fun theErrorEventOfAStreamIsHandedOnAndThenTheStreamFails() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script(
            "chat/completions", listOf(TestCloud.Reply.events("data: {\"id\":\"chat-1\",\"choices\":[]}\n\nevent: error\ndata: {\"error\":{\"message\":\"overloaded\"}}\n\n")),
        )
        val client = world.client()
        val stream = client.chat.completions.stream(TestCloud.MODEL, review)
        val events = ArrayList<ChatCompletionChunk>()
        expectCode(ErrorCode.API_INVALID_RESPONSE) { stream.collect { events += it } }
        assertTrue(events.size == 2 && events[1].json["error"]?.get("message") == JsonNode.of("overloaded"))
        expectCode(ErrorCode.API_INVALID_RESPONSE) { client.verifyResponse("chat-1") }
        expectCode(ErrorCode.API_INVALID_RESPONSE) { stream.collect() }
        assertEquals(1, world.cloud.requests("/chat/completions").size)
        client.closeAndJoin()
    }

    @Test fun createRefusesAStreamedReplyAndStreamRefusesACompleteOne() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script(
            "chat/completions", listOf(TestCloud.Reply.events("data: {\"id\":\"chat-1\",\"choices\":[]}\n\ndata: [DONE]\n\n"), TestCloud.Reply.json(COMPLETION)),
        )
        val client = world.client()
        expectCode(ErrorCode.API_INVALID_INPUT) { client.chat.completions.create(json = """{"model":"canonical/model","stream":true}""".toByteArray()) }
        val stream = client.chat.completions.stream(json = """{"model":"canonical/model"}""".toByteArray())
        expectCode(ErrorCode.API_INVALID_RESPONSE) { stream.collect() }
        client.closeAndJoin()
    }

    @Test fun aJsonNodeHoldsSixtyFourLevelsAndNotOneMore() = runBlocking<Unit> {
        fun arrays(depth: Int) = "[".repeat(depth) + "]".repeat(depth)
        fun objects(depth: Int) = "{\"a\":".repeat(depth - 1) + "[1,\"x\"]" + "}".repeat(depth - 1)
        assertEquals(64, JsonNode.MAX_DEPTH)
        for (document in listOf(arrays(64), objects(64))) assertEquals(document, text(JsonNode.parse(document.toByteArray()).toBytes()))
        for (document in listOf(arrays(65), objects(65), arrays(512))) {
            val error = assertFailsWith<NearAIException>(document.take(8)) { JsonNode.parse(document.toByteArray()) }
            assertTrue(error.code == ErrorCode.API_INVALID_JSON && error.details["reason"] == "nested deeper than 64", "$error ${error.details}")
        }
        val world = ClientWorld()
        val deep = "{\"id\":\"chat-1\",\"choices\":[],\"x\":${arrays(64)}}"
        world.cloud.script(
            "chat/completions",
            listOf(TestCloud.Reply.json(deep), TestCloud.Reply.events("data: $deep\n\ndata: [DONE]\n\n"), TestCloud.Reply.json("{\"id\":\"chat-2\",\"x\":${arrays(63)}}")),
        )
        val client = world.client()
        expectCode(ErrorCode.API_INVALID_JSON) { client.chat.completions.create(json = """{"model":"canonical/model"}""".toByteArray()) }
        expectCode(ErrorCode.API_INVALID_RESPONSE) { client.chat.completions.stream(json = """{"model":"canonical/model","stream":true}""".toByteArray()).collect() }
        assertEquals("chat-2", client.chat.completions.create(json = """{"model":"canonical/model"}""".toByteArray()).id)
        client.closeAndJoin()
    }

    @Test fun jsonNodesReadWriteAndKeepNumbers() {
        val node = JsonNode.parse("""{"b":[1,2.50,1e3,null,true,"é"],"a":{"n":9007199254740993}}""".toByteArray())
        assertEquals("""{"a":{"n":9007199254740993},"b":[1,2.50,1e3,null,true,"é"]}""", text(node.toBytes()))
        assertTrue(node["b"]?.get(0)?.intValue == 1 && node["b"]?.get(1)?.doubleValue == 2.5 && node["b"]?.get(3)?.isNull == true && node["b"]?.get(9) == null)
        assertTrue(node["a"]?.get("n")?.longValue == 9_007_199_254_740_993L && node["missing"] == null)
        val built = JsonNode.obj(
            "s" to JsonNode.of("x"), "i" to JsonNode.of(3), "d" to JsonNode.of(0.25), "t" to JsonNode.of(true), "n" to JsonNode.Null,
            "l" to JsonNode.arr(JsonNode.of(1), JsonNode.of("two")),
        )
        assertEquals("""{"d":0.25,"i":3,"l":[1,"two"],"n":null,"s":"x","t":true}""", text(built.toBytes()))
        assertEquals(built, JsonNode.parse(built.toBytes()))
        assertTrue(JsonNumber.parse("01") == null && JsonNumber.parse("1e5")?.doubleValue == 100_000.0)
        assertTrue(JsonNumber.of(Double.POSITIVE_INFINITY).text == "0" && JsonNumber.of(2.0).text == "2")
        assertEquals(ErrorCode.API_INVALID_JSON, assertFailsWith<NearAIException> { JsonNode.parse("{".toByteArray()) }.code)
    }
}

class InferenceEngineTest {
    @Test fun aRequestLeavesOnlyAfterTheGatewayAndTheModelVerified() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val client = world.client()
        val reply = client.send(inferenceRequest())
        assertTrue(reply.status == 200 && reply.text == CHAT_JSON)
        val paths = world.cloud.requests.map { it.path + if ("model" in it.query) "?model" else "" }
        assertTrue(paths.size == 4 && paths.first() == "/v1/attestation/report" && paths.last() == "/v1/chat/completions", "$paths")
        assertEquals(setOf("/v1/model/canonical%2Fmodel", "/v1/attestation/report?model"), paths.subList(1, 3).toSet())
        assertNull(world.cloud.requests[0].pin)
        assertTrue(world.cloud.requests.drop(1).all { it.pin.contentEquals(world.cloud.options.spki) })
        val chat = world.cloud.requests.last()
        assertEquals(world.cloud.options.signer.address, chat.headers["X-Model-Pub-Key"])
        assertTrue(chat.headers["Authorization"] == "Bearer test" && chat.headers["Content-Type"] == "application/json")
        assertTrue(chat.headers["X-Signing-Algo"] == null && chat.headers["X-Client-Pub-Key"] == null)
        assertEquals(emptyList(), world.cloud.problems)
        val receipt = client.verifyResponse("chat-1")
        assertTrue(receipt.id == "chat-1" && receipt.signatureKind == SignatureKind.PROVIDER_TEE && receipt.attestations.size == 1)
        assertEquals(world.cloud.options.signer.address, receipt.attestation.signingPublicKey)
        client.closeAndJoin()
    }

    @Test fun aModelWithoutNearAttestationIsVerifiedByTheGatewayAlone() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val client = world.client()
        val verified = client.verify(TestCloud.MODEL)
        assertTrue(verified.models.isEmpty() && verified.gateway.spkiFingerprint == hex(world.cloud.options.spki!!))
        client.send(inferenceRequest())
        assertNull(world.cloud.requests("/chat/completions").single().headers["X-Model-Pub-Key"])
        val receipt = client.verifyResponse("chat-1")
        assertTrue(receipt.signatureKind == SignatureKind.GATEWAY && receipt.attestations.isEmpty() && receipt.attestation.spkiFingerprint != null)
        assertTrue(world.cloud.gatewayReports == 1 && world.cloud.modelReports <= 1, "${world.cloud.gatewayReports} ${world.cloud.modelReports}")
        client.closeAndJoin()
    }

    @Test fun aRejectedGatewayFetchesNoModelReportAndSendsNothing() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true, debugGateway = true))
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val client = world.client()
        expectCode(ErrorCode.POLICY_DEBUG_ENABLED) { client.send(inferenceRequest()) }
        assertEquals(listOf("/v1/attestation/report"), world.cloud.requests.map { it.path })
        assertTrue(client.engine.snapshot.sessions.isEmpty())
        client.closeAndJoin()
    }

    @Test fun whatOnlyAModelReportCanGiveIsRefusedWithoutOne() = runBlocking<Unit> {
        val changes: List<InferenceConfig.() -> Unit> = listOf(
            { e2ee = true }, { requireGpuEvidence = true }, { modelAcceptedTcbStatuses = listOf(TcbStatus.UP_TO_DATE) },
            { deploymentPolicy = { _, _ -> } }, { modelDeploymentVerifier = DeploymentVerifier { } },
        )
        for (change in changes) {
            val world = ClientWorld()
            world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
            val client = world.client(change)
            expectCode(ErrorCode.POLICY_MODEL_ATTESTATION_REQUIRED) { client.send(inferenceRequest()) }
            assertTrue(world.cloud.requests("/chat/completions").isEmpty())
            client.closeAndJoin()
        }
        val world = ClientWorld(TestCloud.Options(tee = true, missingModelKey = true))
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val client = world.client()
        expectCode(ErrorCode.E2EE_MODEL_PUBLIC_KEY_REQUIRED) { client.send(inferenceRequest()) }
        assertTrue(world.cloud.requests("/chat/completions").isEmpty())
        client.closeAndJoin()
    }

    @Test fun theDeploymentPolicyIsAskedWithTheModelAndCanRefuse() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val asked = Collections.synchronizedList(ArrayList<String>())
        class No : Exception()
        val client = world.client {
            modelDeploymentVerifier = DeploymentVerifier { asked += "verifier" }
            deploymentPolicy = { model, deployment ->
                asked += model + ":" + deployment.appCompose
                throw No()
            }
        }
        expectCode(ErrorCode.PROVENANCE_VERIFICATION_FAILED) { client.send(inferenceRequest()) }
        assertEquals(listOf("verifier", "canonical/model:" + TestCloud.APP_COMPOSE), asked.toList())
        assertTrue(world.cloud.requests("/chat/completions").isEmpty())
        client.closeAndJoin()
    }

    @Test fun optionsThatCannotBeHonouredAreRefusedWhenTheClientIsMade() {
        val world = ClientWorld()
        val changes: List<InferenceConfig.() -> Unit> = listOf(
            { maxRetries = -1 },
            {
                ohttp = true
                signingAlgorithm = SigningAlgorithm.ECDSA
            },
            { modelKeyMode = E2eeKeyMode.EPHEMERAL },
            {
                modelKeyMode = E2eeKeyMode.EPHEMERAL
                e2ee = true
                e2eeVersion = E2eeVersion.V3
            },
            { attestationTtl = (-1).seconds }, { responseTtl = (-1).seconds },
        )
        for (change in changes) assertEquals(ErrorCode.API_INVALID_INPUT, assertFailsWith<NearAIException> { world.engine(change = change) }.code)
    }

    @Test fun onlyPostsToTheThreeEndpointsWithAModelAreTaken() = runBlocking<Unit> {
        val world = ClientWorld()
        val client = world.client()
        val refused = listOf(
            inferenceRequest().copy(method = "GET"),
            TransportRequest("POST", TestCloud.BASE + "/chat/completions", purpose = RequestPurpose.INFERENCE),
            inferenceRequest("embeddings"), inferenceRequest("chat/completions", "{}"), inferenceRequest("chat/completions", """{"model":7}"""),
            TransportRequest("POST", "https://other.test/v1/chat/completions", body = "{}".toByteArray(), purpose = RequestPurpose.INFERENCE),
            inferenceRequest().let { TransportRequest("POST", "https://other.test/v1/chat/completions", it.headers, it.body, purpose = RequestPurpose.INFERENCE) },
            inferenceRequest().let { TransportRequest("POST", TestCloud.BASE + "/x/chat/completions", it.headers, it.body, purpose = RequestPurpose.INFERENCE) },
        )
        for (request in refused) expectCode(ErrorCode.API_INVALID_INPUT) { client.send(request) }
        expectCode(ErrorCode.API_INVALID_RESPONSE) { client.send(inferenceRequest("chat/completions", "[]")) }
        expectCode(ErrorCode.API_INVALID_INPUT) { client.send(inferenceRequest(), maxRetries = -1) }
        assertTrue(world.cloud.requests.isEmpty())
        val sealed = world.client { e2ee = true }
        for (endpoint in listOf("responses", "messages")) {
            val error = expectCode(ErrorCode.API_INVALID_INPUT) { sealed.send(inferenceRequest(endpoint)) }
            assertEquals("Gateway Responses or Messages with field-level E2EE disabled", error.details["expected"])
        }
        assertTrue(world.cloud.requests.isEmpty())
        client.closeAndJoin()
        sealed.closeAndJoin()
    }

    @Test fun theClientsCredentialsWinAndNothingDescribesAnotherBody() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        world.cloud.script("messages", listOf(TestCloud.Reply.json("""{"id":"msg_1","type":"message"}"""), TestCloud.Reply.json("""{"id":"msg_2","type":"message"}""")))
        val client = world.client { headers = HttpHeaders.of("X-Org" to "acme", "X-Api-Key" to "client-key", "Api-Key" to "dropped") }
        val headers = HttpHeaders.of(
            "authorization" to "Bearer stolen", "Api-Key" to "caller", "x-org" to "caller", "X-Trace" to "1", "Content-Length" to "999",
            "Content-Encoding" to "gzip", "X-Signing-Algo" to "ecdsa", "X-Model-Pub-Key" to "00", "X-Client-Pub-Key" to "00", "X-Key-Mode" to "ephemeral",
            "Accept-Encoding" to "br", "Content-Type" to "text/plain", "X-Api-Key" to "caller-key", "Host" to "evil.test",
        )
        client.send(inferenceRequest(headers = headers))
        val chat = world.cloud.requests("/chat/completions")[0].headers
        assertTrue(chat["Authorization"] == "Bearer test" && chat.values("Authorization").size == 1)
        assertTrue(chat["Api-Key"] == null && chat["X-Org"] == "caller" && chat["X-Trace"] == "1")
        assertTrue(chat["Content-Length"] == null && chat["Content-Encoding"] == null && chat["Host"] == null)
        assertTrue(chat["X-Signing-Algo"] == null && chat["X-Model-Pub-Key"] == null && chat["X-Client-Pub-Key"] == null && chat["X-Key-Mode"] == null)
        assertTrue(chat["Accept-Encoding"] == "identity" && chat["Content-Type"] == "application/json" && chat["X-No-Aliasing"] == "true")
        assertTrue(chat["X-Api-Key"] == "caller-key" && chat["Anthropic-Version"] == null)
        client.send(inferenceRequest("messages", headers = headers))
        val messages = world.cloud.requests("/messages")[0].headers
        assertTrue(messages["X-Api-Key"] == "client-key" && messages["Anthropic-Version"] == "2023-06-01" && messages["X-Model-Pub-Key"] == null)
        client.send(inferenceRequest("messages", """{"model":"canonical/model","n":2}""", HttpHeaders.of("anthropic-version" to "2024-01-01")))
        assertEquals("2024-01-01", world.cloud.requests("/messages")[1].headers["Anthropic-Version"])
        client.closeAndJoin()
    }

    private fun body(endpoint: String, stream: Boolean): String = when (endpoint) {
        "responses" -> """{"model":"canonical/model","store":false,"stream":$stream,"input":"hello"}"""
        "messages" -> """{"model":"canonical/model","max_tokens":16,"stream":$stream,"messages":[{"role":"user","content":"hi"}]}"""
        else -> """{"model":"canonical/model","stream":$stream,"messages":[{"role":"user","content":"review"}]}"""
    }

    @Test fun aChangedTLSKeyStopsARequestBeforeItIsWritten() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val client = world.client()
        client.verify(TestCloud.MODEL)
        world.cloud.options = world.cloud.options.copy(spki = ByteArray(32) { 0x11 })
        expectCode(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH) { client.send(inferenceRequest(), maxRetries = 3) }
        val attempts = world.cloud.requests("/chat/completions")
        assertTrue(attempts.size == 1 && attempts[0].pin.contentEquals(ByteArray(32) { 0x5a }))
        client.closeAndJoin()
    }

    @Test fun aVerificationIsReusedUntilItsTimeIsUpAndThenRunsAgain() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        world.cloud.script("chat/completions", listOf(CHAT_JSON, """{"id":"chat-2"}""", """{"id":"chat-3"}""", """{"id":"chat-4"}""").map { TestCloud.Reply.json(it) })
        val client = world.client { attestationTtl = 60.seconds }
        client.send(inferenceRequest())
        client.send(inferenceRequest())
        assertTrue(world.cloud.gatewayReports == 1 && world.cloud.modelReports == 1)
        world.clock.advance(59.seconds)
        client.send(inferenceRequest())
        assertEquals(1, world.cloud.gatewayReports)
        world.clock.advance(1.seconds)
        until { client.engine.snapshot.sessions.isEmpty() }
        client.send(inferenceRequest())
        assertTrue(world.cloud.gatewayReports == 2 && world.cloud.modelReports == 2)
        val first = client.verify(TestCloud.MODEL)
        assertEquals(2, world.cloud.gatewayReports)
        val again = client.verify(TestCloud.MODEL, forceRefresh = true)
        assertTrue(world.cloud.gatewayReports == 3 && first.models.size == 1 && again.models.size == 1)
        client.closeAndJoin()
    }

    @Test fun withAZeroTTLEveryRequestVerifiesAndNothingIsKept() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON), TestCloud.Reply.json("""{"id":"chat-2"}""")))
        val client = world.client {
            attestationTtl = Duration.ZERO
            responseTtl = Duration.ZERO
        }
        client.send(inferenceRequest())
        client.send(inferenceRequest())
        assertEquals(2, world.cloud.gatewayReports)
        val held = client.engine.snapshot
        assertTrue(held.sessions.isEmpty() && held.responses.isEmpty() && !held.pruning)
        expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("chat-1") }
        client.closeAndJoin()
    }

    @Test fun oneVerificationPerModelRunsAtATimeAndTheOthersWaitForIt() = runBlocking<Unit> {
        val gate = TestGate()
        val world = ClientWorld(TestCloud.Options(tee = true, attestationGate = gate))
        world.cloud.script("chat/completions", listOf(CHAT_JSON, """{"id":"chat-2"}""", """{"id":"chat-3"}""", """{"id":"chat-4"}""").map { TestCloud.Reply.json(it) })
        val client = world.client()
        val sends = List(4) { async(Dispatchers.Default) { client.send(inferenceRequest()).status } }
        until { client.engine.snapshot.active == 4 && world.cloud.gatewayReports == 1 }
        assertTrue(client.engine.snapshot.pending == 1 && world.cloud.requests("/chat/completions").isEmpty())
        gate.open()
        assertEquals(listOf(200, 200, 200, 200), sends.awaitAll())
        assertTrue(world.cloud.gatewayReports == 1 && world.cloud.modelReports == 1 && world.cloud.maxInFlight("gateway-report") == 1)
        assertEquals(4, world.cloud.requests("/chat/completions").size)
        client.closeAndJoin()
    }

    @Test fun aCancelledWaiterLeavesAtOnceAndTheVerificationGoesOnForTheOthers() = runBlocking<Unit> {
        val gate = TestGate()
        val world = ClientWorld(TestCloud.Options(attestationGate = gate))
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val client = world.client()
        val first = async(Dispatchers.Default) { client.send(inferenceRequest()) }
        val second = async(Dispatchers.Default) { client.send(inferenceRequest()) }
        until { client.engine.snapshot.active == 2 && world.cloud.gatewayReports == 1 }
        first.cancel()
        assertFailsWith<CancellationException> { first.await() }
        assertEquals(1, client.engine.snapshot.pending)
        gate.open()
        assertEquals(200, second.await().status)
        assertEquals(1, world.cloud.gatewayReports)
        client.closeAndJoin()
    }

    @Test fun aVerificationNobodyWaitsForIsCancelledAndKeepsNothing() = runBlocking<Unit> {
        val gate = TestGate()
        val world = ClientWorld(TestCloud.Options(attestationGate = gate))
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val client = world.client()
        val only = async(Dispatchers.Default) { client.send(inferenceRequest()) }
        until { world.cloud.gatewayReports == 1 }
        only.cancelAndJoin()
        assertTrue(only.isCancelled)
        gate.open()
        until { client.engine.snapshot.flights == 0 }
        until { client.engine.snapshot.active == 0 }
        val held = client.engine.snapshot
        assertTrue(held.sessions.isEmpty() && held.pending == 0 && held.active == 0)
        assertTrue(world.cloud.requests("/chat/completions").isEmpty())
        assertEquals(200, client.send(inferenceRequest()).status)
        assertEquals(2, world.cloud.gatewayReports)
        client.closeAndJoin()
    }

    @Test fun aFailedVerificationIsNotRememberedAndTheNextRequestVerifiesAgain() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(gatewayReportFailures = 1))
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val client = world.client { maxRetries = 3 }
        expectCode(ErrorCode.API_HTTP_STATUS) { client.send(inferenceRequest()) }
        assertTrue(world.cloud.gatewayReports == 1 && client.engine.snapshot.sessions.isEmpty() && client.engine.snapshot.pending == 0)
        assertEquals(200, client.send(inferenceRequest()).status)
        client.closeAndJoin()
    }

    @Test fun aVerificationPastItsBudgetFailsAndKeepsNothing() = runBlocking<Unit> {
        val gate = TestGate()
        val world = ClientWorld(TestCloud.Options(attestationGate = gate))
        val client = world.client()
        val send = async(Dispatchers.Default) { runCatching { client.send(inferenceRequest()) } }
        until { world.cloud.gatewayReports == 1 && world.clock.pendingWaits == 1 }
        world.clock.advance(120.seconds)
        val error = send.await().exceptionOrNull() as NearAIException
        assertEquals(ErrorCode.API_TRANSPORT_FAILED, error.code)
        assertTrue(error.details["reason"] == "timeout" && error.isRetryable)
        gate.open()
        assertTrue(client.engine.snapshot.sessions.isEmpty())
        client.closeAndJoin()
    }

    @Test fun closeEndsEverythingThatRunsAndForgetsEverything() = runBlocking<Unit> {
        val attestation = TestGate()
        val world = ClientWorld(TestCloud.Options(attestationGate = attestation))
        val client = world.client()
        val waiting = async(Dispatchers.Default) { runCatching { client.send(inferenceRequest()) } }
        until { world.cloud.gatewayReports == 1 }
        val (ended) = closedWithAll(client, waiting)
        assertEquals(ErrorCode.API_CLIENT_CLOSED, (ended.exceptionOrNull() as NearAIException).code)
        val held = client.engine.snapshot
        assertTrue(held.sessions.isEmpty() && held.pending == 0 && held.responses.isEmpty() && held.active == 0 && held.flights == 0 && !held.pruning)
        assertEquals(0, world.clock.pendingWaits)
        expectCode(ErrorCode.API_CLIENT_CLOSED) { client.send(inferenceRequest()) }
        expectCode(ErrorCode.API_CLIENT_CLOSED) { client.verify(TestCloud.MODEL) }
        expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("chat-1") }
        client.closeAndJoin()
        attestation.open()
    }

    @Test fun aReplyThatArrivesAfterCloseIsNotKept() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val client = world.client()
        client.send(inferenceRequest())
        val session = client.engine.snapshot.sessions.values.first()
        client.closeAndJoin()
        expectCode(ErrorCode.API_CLIENT_CLOSED) { client.engine.register("late", byteArrayOf(1), byteArrayOf(2), session, false, client.engine.responseCacheGeneration) }
        assertTrue(client.engine.snapshot.responses.isEmpty())
    }

    @Test fun closeDuringARetryDelayOrAStreamOrAReceiptCheckEndsEach() = runBlocking<Unit> {
        val second = TestGate()
        val body = TestGate()
        val signature = TestGate()
        val world = ClientWorld(TestCloud.Options(signatureGate = signature))
        val held = TestCloud.Reply.json(CHAT_JSON).copy(gate = second)
        val stalled = TestCloud.Reply.events(CHAT_EVENTS, chunk = 9).copy(bodyGate = body)
        world.cloud.script(
            "chat/completions",
            listOf(TestCloud.Reply.json("""{"id":"chat-0"}"""), TestCloud.Reply.json("{}", status = 503, headers = listOf("Retry-After" to "0")), held),
        )
        world.cloud.script("responses", listOf(stalled))
        val client = world.client { maxRetries = 1 }
        client.send(inferenceRequest())
        val retrying = async(Dispatchers.Default) { runCatching { client.send(inferenceRequest()) } }
        val streaming = client.stream(inferenceRequest("responses", body("responses", stream = true)))
        val reading = async(Dispatchers.Default) {
            runCatching {
                var pieces = 0
                streaming.body.collect { pieces++ }
                pieces
            }
        }
        val checking = async(Dispatchers.Default) { runCatching { client.verifyResponse("chat-0") } }
        until { world.cloud.requests("/chat/completions").size == 3 && world.cloud.signatureCalls == 1 && client.engine.snapshot.streams == 1 }
        for (ended in closedWithAll(client, retrying, checking, reading)) {
            assertEquals(ErrorCode.API_CLIENT_CLOSED, (ended.exceptionOrNull() as? NearAIException)?.code, "$ended")
        }
        val after = client.engine.snapshot
        assertTrue(after.active == 0 && after.flights == 0 && after.streams == 0 && after.responses.isEmpty())
        second.open()
        body.open()
        signature.open()
    }

    private suspend fun readAll(client: InferenceClient, request: TransportRequest) = readAllEvents(client, request)

    @Test fun aReceiptIsCheckedOnceAndItsOutcomeIsKeptWithoutTheBytes() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val client = world.client()
        client.send(inferenceRequest())
        val a = async(Dispatchers.Default) { client.verifyResponse("chat-1") }
        val b = async(Dispatchers.Default) { client.verifyResponse("chat-1") }
        assertEquals(a.await().id, b.await().id)
        client.verifyResponse("chat-1")
        assertEquals(1, world.cloud.signatureCalls)
        client.closeAndJoin()
    }

    @Test fun aReceiptThatDoesNotMatchIsRefusedAndThatIsKeptToo() = runBlocking<Unit> {
        val cases: List<Pair<(TestCloud.Options) -> TestCloud.Options, ErrorCode>> = listOf(
            { o: TestCloud.Options -> o.copy(tamperReceipt = true) } to ErrorCode.SIGNATURE_PAYLOAD_MISMATCH,
            { o: TestCloud.Options -> o.copy(receiptSigner = TestCloud.Signer(ByteArray(32) { 3 })) } to ErrorCode.SIGNATURE_SIGNER_MISMATCH,
            { o: TestCloud.Options -> o.copy(signatureKind = "provider_tee") } to ErrorCode.SIGNATURE_KIND_MISMATCH,
        )
        for ((change, code) in cases) {
            val world = ClientWorld()
            world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
            val client = world.client()
            client.send(inferenceRequest())
            world.cloud.options = change(world.cloud.options)
            expectCode(code) { client.verifyResponse("chat-1") }
            world.cloud.options = TestCloud.Options()
            expectCode(code) { client.verifyResponse("chat-1") }
            assertEquals(1, world.cloud.signatureCalls)
            client.closeAndJoin()
        }
    }

    @Test fun aGatewayOnlyEndpointRefusesAModelsReceiptAndAModelsRequestRefusesAnotherVerifiedSigner() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        world.cloud.script("responses", listOf(TestCloud.Reply.json("""{"id":"resp_1"}""")))
        val client = world.client()
        client.send(inferenceRequest("responses", body("responses", stream = false)))
        expectCode(ErrorCode.SIGNATURE_KIND_MISMATCH) { client.verifyResponse("resp_1") }
        client.closeAndJoin()
        val other = TestCloud.Signer(ByteArray(32) { 4 })
        val two = ClientWorld(TestCloud.Options(tee = true, extraSigners = listOf(other)))
        two.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val second = two.client()
        second.send(inferenceRequest())
        assertEquals(other.address, two.cloud.requests.last().headers["X-Model-Pub-Key"])
        expectCode(ErrorCode.SIGNATURE_SIGNER_MISMATCH) { second.verifyResponse("chat-1") }
        second.closeAndJoin()
    }

    @Test fun aReceiptThatIsNotReadyCanBeAskedForAgain() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(signaturePending = true))
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val client = world.client()
        client.send(inferenceRequest())
        expectCode(ErrorCode.API_COMPLETION_SIGNATURE_UNAVAILABLE) { client.verifyResponse("chat-1") }
        world.cloud.options = world.cloud.options.copy(signaturePending = false, signatureStatus = 503)
        assertTrue(expectCode(ErrorCode.API_HTTP_STATUS) { client.verifyResponse("chat-1") }.isRetryable)
        world.cloud.options = world.cloud.options.copy(signatureStatus = 0)
        assertEquals("chat-1", client.verifyResponse("chat-1").id)
        assertEquals(3, world.cloud.signatureCalls)
        client.closeAndJoin()
    }

    @Test fun aCancelledReceiptCheckLeavesTheOthersWaitingAndAnAbandonedOneCanRunAgain() = runBlocking<Unit> {
        val gate = TestGate()
        val world = ClientWorld(TestCloud.Options(signatureGate = gate))
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val client = world.client()
        client.send(inferenceRequest())
        val only = async(Dispatchers.Default) { client.verifyResponse("chat-1") }
        until { world.cloud.signatureCalls == 1 }
        only.cancelAndJoin()
        assertTrue(only.isCancelled)
        until { client.engine.snapshot.flights == 0 }
        world.cloud.options = world.cloud.options.copy(signatureGate = null)
        assertEquals("chat-1", client.verifyResponse("chat-1").id)
        assertEquals(2, world.cloud.signatureCalls)
        gate.open()
        client.closeAndJoin()
    }

    @Test fun anIdIsHeldOnceAndFreedByItsExpiryOrByClearing() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val client = world.client { responseTtl = 10.seconds }
        client.send(inferenceRequest())
        expectCode(ErrorCode.API_DUPLICATE_COMPLETION_ID) { client.send(inferenceRequest()) }
        assertEquals("chat-1", client.verifyResponse("chat-1").id)
        world.clock.advance(10.seconds)
        until { client.engine.snapshot.responses.isEmpty() }
        expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("chat-1") }
        client.send(inferenceRequest())
        client.clearResponseCache()
        expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("chat-1") }
        assertTrue(client.engine.snapshot.sessions.size == 1 && world.cloud.gatewayReports == 1)
        client.closeAndJoin()
    }

    @Test fun clearingTheCacheWhileAStreamIsReadKeepsThatStreamOutOfIt() = runBlocking<Unit> {
        val gate = TestGate()
        val world = ClientWorld()
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.events(CHAT_EVENTS, chunk = 9).copy(bodyGate = gate)))
        val client = world.client()
        val response = client.stream(inferenceRequest())
        client.clearResponseCache()
        gate.open()
        response.body.collect { }
        expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("chat-1") }
        client.closeAndJoin()
    }

    @Test fun aCompressedReplyIsDecodedAndTheReceiptIsOverTheDecodedBytes() = runBlocking<Unit> {
        val compressed = ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(compressed).use { it.write(CHAT_JSON.toByteArray()) }
        for (stream in listOf(false, true)) {
            val world = ClientWorld()
            world.cloud.script(
                "chat/completions",
                listOf(
                    TestCloud.Reply(
                        headers = listOf("Content-Type" to "application/json", "Content-Encoding" to " GZIP "), body = compressed.toByteArray(),
                        plain = CHAT_JSON.toByteArray(),
                    ),
                ),
            )
            val client = world.client()
            val response = if (stream) readAll(client, inferenceRequest()).first else client.send(inferenceRequest()).text
            assertEquals(CHAT_JSON, response)
            assertEquals("chat-1", client.verifyResponse("chat-1").id)
            client.closeAndJoin()
        }
    }

    @Test fun aReportThatFailsStopsTheSessionOutsideEphemeralModeAndInItWhenNoneIsLeft() = runBlocking<Unit> {
        val seed = ByteArray(32) { 7 }
        val other = ByteArray(32) { 4 }
        val orders = listOf(
            TestCloud.Options(tee = true, extraSigners = listOf(TestCloud.Signer(other, debug = true))),
            TestCloud.Options(tee = true, signer = TestCloud.Signer(seed, debug = true), extraSigners = listOf(TestCloud.Signer(other))),
        )
        for (options in orders) {
            val world = ClientWorld(options)
            world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
            val client = world.client()
            expectCode(ErrorCode.POLICY_DEBUG_ENABLED) { client.verify(TestCloud.MODEL) }
            expectCode(ErrorCode.POLICY_DEBUG_ENABLED) { client.send(inferenceRequest()) }
            assertTrue(world.cloud.requests("/chat/completions").isEmpty() && client.engine.snapshot.sessions.isEmpty())
            client.closeAndJoin()
        }
        val none = ClientWorld(TestCloud.Options(tee = true, signer = TestCloud.Signer(seed, debug = true), extraSigners = listOf(TestCloud.Signer(other, debug = true))))
        none.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val refused = none.client {
            e2ee = true
            modelKeyMode = E2eeKeyMode.EPHEMERAL
        }
        expectCode(ErrorCode.POLICY_DEBUG_ENABLED) { refused.verify(TestCloud.MODEL) }
        expectCode(ErrorCode.POLICY_DEBUG_ENABLED) { refused.send(inferenceRequest()) }
        assertTrue(none.cloud.requests("/chat/completions").isEmpty() && refused.engine.snapshot.sessions.isEmpty())
        refused.closeAndJoin()
        val one = ClientWorld(TestCloud.Options(tee = true, extraSigners = listOf(TestCloud.Signer(other, debug = true))))
        val client = one.client {
            e2ee = true
            modelKeyMode = E2eeKeyMode.EPHEMERAL
        }
        val verified = client.verify(TestCloud.MODEL)
        assertEquals(listOf(one.cloud.options.signer.address), verified.models.map { it.signingPublicKey })
        client.closeAndJoin()
    }

    @Test fun thePoliciesAndDeploymentVerifiersReachTheVerifier() = runBlocking<Unit> {
        class No : Exception()
        val cases: List<Triple<InferenceConfig.() -> Unit, ErrorCode, Boolean>> = listOf(
            Triple({ gatewayDeploymentVerifier = DeploymentVerifier { throw No() } }, ErrorCode.PROVENANCE_VERIFICATION_FAILED, true),
            Triple({ modelDeploymentVerifier = DeploymentVerifier { throw No() } }, ErrorCode.PROVENANCE_VERIFICATION_FAILED, false),
            Triple({ gatewayAcceptedTcbStatuses = listOf(TcbStatus.OUT_OF_DATE) }, ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED, true),
            Triple({ modelAcceptedTcbStatuses = listOf(TcbStatus.OUT_OF_DATE) }, ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED, false),
            Triple({ requireGpuEvidence = true }, ErrorCode.POLICY_GPU_EVIDENCE_REQUIRED, false),
        )
        for ((change, code, atGateway) in cases) {
            val world = ClientWorld(TestCloud.Options(tee = true))
            world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
            val client = world.client(change)
            expectCode(code) { client.send(inferenceRequest()) }
            assertEquals(if (atGateway) 0 else 1, world.cloud.modelReports, "$code")
            assertTrue(world.cloud.requests("/chat/completions").isEmpty() && client.engine.snapshot.sessions.isEmpty())
            client.closeAndJoin()
        }
    }

    @Test fun aCallersAuthorizationIsTheClientsOrNothingAndItsApiKeysPassOnlyAsUpstreamLetsThem() = runBlocking<Unit> {
        val systemOne = TestCloud.Reply.json(
            """{"model":"canonical/model","answers":{"q":{"type":"noul","noul":0.8}},"usage":{"input_tokens":1,"output_tokens":1}}""",
            headers = listOf("X-Generation-Id" to "gen-1"),
        )
        val headers = HttpHeaders.of("authorization" to "Bearer caller", "Api-Key" to "caller", "X-Api-Key" to "caller-key")
        suspend fun sent(world: ClientWorld, client: InferenceClient): List<HttpHeaders> {
            world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
            world.cloud.script("responses", listOf(TestCloud.Reply.json("""{"id":"resp_1","object":"response"}""")))
            world.cloud.script("messages", listOf(TestCloud.Reply.json("""{"id":"msg_1","type":"message"}""")))
            world.cloud.script("systemone", listOf(systemOne))
            client.send(inferenceRequest(headers = headers))
            client.send(inferenceRequest("responses", headers = headers))
            client.send(inferenceRequest("messages", headers = headers))
            client.systemOne(TestCloud.MODEL, JsonNode.of("state"), mapOf("q" to SystemOneDecisionQuestion.Noul(JsonNode.of("Urgent?"))), extraHeaders = headers)
            client.closeAndJoin()
            return listOf("/chat/completions", "/responses", "/messages", "/systemone").map { world.cloud.requests(it)[0].headers }
        }
        fun credentials(h: HttpHeaders) = listOf(h["Authorization"], h["Api-Key"], h["X-Api-Key"])
        val bare = ClientWorld(TestCloud.Options(authorization = null))
        val (chat, responses, messages, decision) = sent(bare, bare.client { apiKey = null })
        assertTrue(bare.cloud.requests.none { it.headers["Authorization"] != null })
        assertEquals(listOf(null, "caller", "caller-key"), credentials(chat))
        assertEquals(listOf(null, "caller", "caller-key"), credentials(responses))
        assertEquals(listOf(null, "caller", null), credentials(messages))
        assertEquals(listOf(null, null, "caller-key"), credentials(decision))
        val keyed = ClientWorld()
        val (chat2, responses2, messages2, decision2) = sent(keyed, keyed.client())
        assertEquals(listOf("Bearer test", null, "caller-key"), credentials(chat2))
        assertEquals(listOf("Bearer test", null, "caller-key"), credentials(responses2))
        assertEquals(listOf("Bearer test", null, null), credentials(messages2))
        assertEquals(listOf("Bearer test", null, "caller-key"), credentials(decision2))
        assertTrue(keyed.cloud.requests.none { r -> r.headers.any { it.second.contains("caller") && it.first != "X-Api-Key" } })
    }

    @Test fun aCompleteReplyWithoutAnIdIsRefusedAndNothingIsKept() = runBlocking<Unit> {
        for (reply in listOf("""{"choices":[]}""", """{"id":"","choices":[]}""", """{"id":7,"choices":[]}""")) {
            val world = ClientWorld()
            world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(reply)))
            val client = world.client { maxRetries = 2 }
            expectCode(ErrorCode.API_INVALID_RESPONSE) { client.send(inferenceRequest()) }
            assertEquals(1, world.cloud.requests("/chat/completions").size, reply)
            assertTrue(client.engine.snapshot.responses.isEmpty() && world.cloud.signatureCalls == 0)
            client.closeAndJoin()
        }
    }

    @Test fun aReplyLargerThanTheBoundIsRefused() = runBlocking<Unit> {
        val large = """{"id":"chat-1","choices":[],"pad":"${"a".repeat(300)}"}"""
        val compressed = ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(compressed).use { it.write(large.toByteArray()) }
        assertTrue(compressed.size() < 128, "the compressed reply is under the bound, the decoded one over it")
        val replies = listOf(
            TestCloud.Reply.json(large),
            TestCloud.Reply.json(large, status = 400),
            TestCloud.Reply(headers = listOf("Content-Type" to "application/json", "Content-Encoding" to "gzip"), body = compressed.toByteArray()),
            TestCloud.Reply(headers = listOf("Content-Type" to "text/event-stream", "Content-Encoding" to "gzip"), body = compressed.toByteArray()),
        )
        for (reply in replies) {
            val world = ClientWorld()
            world.cloud.script("chat/completions", listOf(reply))
            val client = world.client {
                maxResponseBytes = 128
                maxRetries = 2
            }
            expectCode(ErrorCode.API_BODY_TOO_LARGE) { client.send(inferenceRequest()) }
            val sent = world.cloud.requests("/chat/completions")
            assertTrue(sent.size == 1 && sent[0].maxResponseBytes == 128)
            assertTrue(client.engine.snapshot.responses.isEmpty() && client.engine.snapshot.streams == 0)
            client.closeAndJoin()
        }
        val world = ClientWorld()
        world.cloud.script("systemone", listOf(TestCloud.Reply.json("{}", status = 400)))
        val client = world.client { maxResponseBytes = 128 }
        expectCode(ErrorCode.API_HTTP_STATUS) { client.systemOne(TestCloud.MODEL, JsonNode.of("state"), mapOf("q" to SystemOneDecisionQuestion.Box(JsonNode.of("Where?")))) }
        assertEquals(128, world.cloud.requests("/systemone")[0].maxResponseBytes)
        client.closeAndJoin()
    }

    @Test fun aModelNamedAsAPathStepIsRefused() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        val client = world.client()
        for (name in listOf(".", "..")) {
            expectCode(ErrorCode.API_INVALID_INPUT) { client.verify(name) }
            expectCode(ErrorCode.API_INVALID_INPUT) { client.send(inferenceRequest(body = """{"model":"$name","messages":[]}""")) }
            expectCode(ErrorCode.API_INVALID_INPUT) { client.systemOne(name, JsonNode.of("state"), mapOf("q" to SystemOneDecisionQuestion.Box(JsonNode.of("Where?")))) }
        }
        assertTrue(world.cloud.requests.isEmpty())
        client.closeAndJoin()
    }

    @Test fun aBodyCancelledMidWayIsCancellationAndLeavesNoRecord() = runBlocking<Unit> {
        val decision = """{"model":"canonical/model","answers":{"q":{"type":"noul","noul":0.8}},"usage":{"input_tokens":1,"output_tokens":1}}"""
        val calls: List<Triple<String, TestCloud.Reply, suspend (InferenceClient) -> Unit>> = listOf(
            Triple("chat/completions", TestCloud.Reply.json(CHAT_JSON)) { it.send(inferenceRequest()) },
            Triple("chat/completions", TestCloud.Reply.events(CHAT_EVENTS)) { it.send(inferenceRequest()) },
            Triple("systemone", TestCloud.Reply.json(decision, headers = listOf("X-Generation-Id" to "gen-1"))) {
                it.systemOne(TestCloud.MODEL, JsonNode.of("state"), mapOf("q" to SystemOneDecisionQuestion.Noul(JsonNode.of("Urgent?"))))
            },
        )
        for ((endpoint, reply, call) in calls.flatMap { listOf(it, it.copy(second = it.second.copy(failsWhenCancelled = true))) }) {
            val gate = TestGate()
            val world = ClientWorld()
            world.cloud.script(endpoint, listOf(reply.copy(chunk = 10, bodyGate = gate)))
            val client = world.client { maxRetries = 2 }
            val ended = kotlinx.coroutines.CompletableDeferred<Throwable?>()
            val pending = async(Dispatchers.Default) {
                try {
                    call(client)
                    ended.complete(null)
                } catch (e: Throwable) {
                    ended.complete(e)
                    throw e
                }
            }
            until { world.cloud.requests("/$endpoint").size == 1 && world.cloud.maxInFlight("inference") == 1 }
            kotlinx.coroutines.delay(50)
            assertTrue(pending.isActive, endpoint)
            pending.cancel()
            val outcome = ended.await()
            assertTrue(outcome is CancellationException, "$endpoint, failsWhenCancelled=${reply.failsWhenCancelled}: $outcome")
            until { client.engine.snapshot.active == 0 && client.engine.snapshot.streams == 0 }
            assertTrue(client.engine.snapshot.responses.isEmpty() && world.cloud.requests("/$endpoint").size == 1)
            for (id in listOf("chat-1", "gen-1")) expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse(id) }
            assertEquals(0, world.cloud.signatureCalls)
            gate.open()
            client.closeAndJoin()
        }
    }

    @Test fun aReaderThatFailedFailsAgainAndRefusesTwoReadersAtOnce() = runBlocking<Unit> {
        val record = "data: {\"id\":\"chat-1\",\"choices\":[]}\n\n"
        val second = "data: {\"id\":\"chat-2\",\"choices\":[]}\n\n"
        val world = ClientWorld()
        val gate = TestGate()
        world.cloud.script(
            "chat/completions",
            listOf(TestCloud.Reply.events(record + "data: not json\n\n", chunk = 40), TestCloud.Reply.events(second + second + "data: [DONE]\n\n", chunk = 40).copy(bodyGate = gate)),
        )
        val client = world.client()
        val failing = (client.engine.roundTrip(inferenceRequest(body = body("chat/completions", stream = true))).body as InferenceReply.Body.Events).reader
        assertNotNull(failing.next())
        repeat(3) { expectCode(ErrorCode.API_INVALID_RESPONSE) { failing.next() } }
        val reader = (client.engine.roundTrip(inferenceRequest(body = body("chat/completions", stream = true))).body as InferenceReply.Body.Events).reader
        assertNotNull(reader.next())
        val first = async(Dispatchers.Default) { reader.next() }
        kotlinx.coroutines.delay(100)
        assertTrue(first.isActive)
        val refusal = kotlinx.coroutines.withTimeoutOrNull(5.seconds) { expectCode(ErrorCode.API_INVALID_INPUT) { reader.next() } }
        assertEquals("concurrent_iteration", refusal?.details?.get("reason"))
        gate.open()
        assertNotNull(first.await())
        while (reader.next() != null) {  }
        assertEquals("chat-2", client.verifyResponse("chat-2").id)
        expectCode(ErrorCode.API_INVALID_RESPONSE) { client.verifyResponse("chat-1") }
        client.closeAndJoin()
    }

    @Test fun signersUnderAnotherAlgorithmAreRefused() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
        val client = world.client { signingAlgorithm = SigningAlgorithm.ECDSA }
        expectCode(ErrorCode.SIGNATURE_SIGNER_MISMATCH) { client.send(inferenceRequest()) }
        assertEquals(listOf("/v1/attestation/report"), world.cloud.requests.map { it.path })
        client.closeAndJoin()
        for ((address, code) in listOf(null to ErrorCode.API_INVALID_RESPONSE, "22".repeat(20) to ErrorCode.SIGNATURE_SIGNER_MISMATCH)) {
            val second = ClientWorld()
            second.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON)))
            val plain = second.client()
            plain.send(inferenceRequest())
            second.cloud.options = second.cloud.options.copy(receiptAlgorithm = "ecdsa", receiptAddress = address)
            expectCode(code) { plain.verifyResponse("chat-1") }
            assertEquals(1, second.cloud.signatureCalls)
            plain.closeAndJoin()
        }
    }

    @Test fun anExpiredSessionOrRecordIsNotUsedEvenIfNothingRemovedIt() = runBlocking<Unit> {
        val world = ClientWorld(sleepers = true)
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(CHAT_JSON), TestCloud.Reply.json("""{"id":"chat-2","choices":[]}""")))
        val client = world.client {
            attestationTtl = 60.seconds
            responseTtl = 10.seconds
        }
        client.send(inferenceRequest())
        world.clock.advance(11.seconds)
        assertEquals(listOf("chat-1"), client.engine.snapshot.responses)
        expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("chat-1") }
        assertEquals(0, world.cloud.signatureCalls)
        world.clock.advance(50.seconds)
        assertEquals(1, client.engine.snapshot.sessions.size)
        client.send(inferenceRequest())
        assertEquals(2, world.cloud.gatewayReports)
        client.closeAndJoin()
    }
}

class InferenceWaitsTest {
    private val chatJson = """{"id":"chat-1","choices":[{"message":{"content":"answer"}}]}"""
    private val chatEvents = "data: {\"id\":\"chat-1\",\"choices\":[{\"delta\":{\"content\":\"answer\"}}]}\r\n\r\ndata: [DONE]\r\n\r\n"

    private suspend fun closed(client: InferenceClient) {
        assertNotNull(withTimeoutOrNull(10.seconds) { client.closeAndJoin() }, "close() did not return")
    }

    private suspend fun within(what: String, condition: () -> Boolean) {
        withTimeoutOrNull(10.seconds) { while (!condition()) delay(2.milliseconds) }
        assertTrue(condition(), "never happened: $what")
    }

    @Test fun aWaiterThatLeavesWhileTheOutcomeIsBeingKeptDoesNotAbandonTheFlight() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val flight = SharedFlight<String>()
        assertTrue(flight.join())
        val abandons = AtomicInteger()
        val waiting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val waiter = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            waiting.complete(Unit)
            flight.wait { abandons.incrementAndGet() }
        }
        waiting.await()
        var abandonedWhenKept: Boolean? = null
        val kept = CompletableDeferred<Unit>()
        flight.start(scope, work = { release.await(); "outcome" }) {
            abandonedWhenKept = flight.isAbandoned
            waiter.cancel()
            kept.complete(Unit)
        }
        release.complete(Unit)
        withTimeout(10.seconds) { kept.await(); waiter.join() }
        assertEquals(false, abandonedWhenKept)
        assertFalse(flight.isAbandoned, "the flight was abandoned after its outcome was kept")
        assertEquals(0, abandons.get(), "the owner was told to forget a flight whose outcome it had kept")
        assertTrue(flight.join())
        assertEquals("outcome", withTimeout(10.seconds) { flight.wait { abandons.incrementAndGet() } })
        scope.cancel()
    }

    @Test fun aWaiterThatLeavesBeforeTheWorkEndedStillAbandonsTheFlight() = runBlocking<Unit> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val flight = SharedFlight<String>()
        assertTrue(flight.join())
        val abandons = AtomicInteger()
        val completed = CompletableDeferred<Result<String>>()
        flight.start(scope, work = { CompletableDeferred<String>().await() }) { completed.complete(it) }
        val waiter = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { flight.wait { abandons.incrementAndGet() } }
        waiter.cancelAndJoin()
        assertTrue(flight.isAbandoned)
        assertEquals(1, abandons.get())
        assertFalse(flight.join())
        assertTrue(withTimeout(10.seconds) { completed.await() }.isFailure)
        scope.cancel()
    }

    @Test fun nothingIsWrittenWhenTheClientClosedBetweenTheSessionAndTheSend() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        val armed = AtomicBoolean(false)
        var client: InferenceClient? = null
        val entropy = Entropy { count ->
            if (armed.compareAndSet(true, false)) client!!.close()
            Entropy.system.bytes(count)
        }
        client = InferenceClient.of(world.engine(entropy = entropy) { e2ee = true })
        world.cloud.respond("chat/completions") { TestCloud.Reply.json("""{"error":"not opened"}""", status = 400) }
        assertEquals(400, client.send(inferenceRequest()).status)
        assertEquals(1, world.cloud.requests("/chat/completions").size)
        armed.set(true)
        val error = withTimeout(10.seconds) { runCatching { client.send(inferenceRequest()) }.exceptionOrNull() }
        assertEquals(ErrorCode.API_CLIENT_CLOSED, (error as? NearAIException)?.code, "$error")
        assertEquals(1, world.cloud.requests("/chat/completions").size, "a request was handed to the transport after the client closed")
        closed(client)
    }

    private class Deaf(val cloud: TestCloud) : HttpTransport {
        val returned = CompletableDeferred<Unit>()
        val closed = AtomicBoolean(false)
        override suspend fun send(request: TransportRequest): TransportResponse = cloud.send(request)
        override suspend fun stream(request: TransportRequest): TransportStreamingResponse {
            if (!request.url.endsWith("/chat/completions")) return cloud.stream(request)
            val r = withContext(NonCancellable) { cloud.stream(request) }
            returned.complete(Unit)
            return TransportStreamingResponse(r.status, r.headers, r.body, r.peerSpkiSha256) {
                closed.set(true)
                r.close()
            }
        }
    }

    @Test fun aStreamedReplyThatArrivesForACallerWhoLeftIsClosed() = runBlocking<Unit> {
        val gate = TestGate()
        var deaf: Deaf? = null
        val world = ClientWorld(transport = { Deaf(it).also { d -> deaf = d } })
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.events(chatEvents).copy(gate = gate)))
        val client = world.client()
        val caller: Job = launch(Dispatchers.Default) { client.stream(inferenceRequest()) }
        within("the request reached the gateway") { world.cloud.requests("/chat/completions").size == 1 }
        caller.cancelAndJoin()
        gate.open()
        withTimeout(10.seconds) { assertNotNull(deaf).returned.await() }
        within("the reply nobody reads was closed") { deaf!!.closed.get() }
        within("the client holds no stream") { client.engine.snapshot.streams == 0 }
        closed(client)
    }

    @Test fun closeReturnsWithinABoundWhileARequestIsHeldAtEveryStage() = runBlocking<Unit> {
        for (stage in listOf("verification", "send", "body", "receipt")) {
            val gate = TestGate()
            val options = when (stage) {
                "verification" -> TestCloud.Options(attestationGate = gate)
                "receipt" -> TestCloud.Options(signatureGate = gate)
                else -> TestCloud.Options()
            }
            val world = ClientWorld(options)
            val reply = when (stage) {
                "send" -> TestCloud.Reply.json(chatJson).copy(gate = gate)
                "body" -> TestCloud.Reply.events(chatEvents, chunk = 20).copy(bodyGate = gate)
                else -> TestCloud.Reply.json(chatJson)
            }
            world.cloud.script("chat/completions", listOf(reply))
            val client = world.client()
            val callers = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val outcome = CompletableDeferred<Throwable?>()
                callers.launch {
                    outcome.complete(
                        runCatching {
                            when (stage) {
                                "body" -> client.stream(inferenceRequest()).body.collect {}
                                "receipt" -> {
                                    client.send(inferenceRequest())
                                    client.verifyResponse("chat-1")
                                }
                                else -> client.send(inferenceRequest())
                            }
                        }.exceptionOrNull(),
                    )
                }
                within("$stage: the request is held") {
                    when (stage) {
                        "verification" -> world.cloud.gatewayReports == 1
                        "receipt" -> world.cloud.signatureCalls == 1
                        else -> world.cloud.requests("/chat/completions").size == 1
                    }
                }
                val closed = withTimeoutOrNull(10.seconds) { client.closeAndJoin() }
                assertNotNull(closed, "$stage: close() did not return: something the client started was not cancelled")
                val error = withTimeoutOrNull(10.seconds) { outcome.await() }
                assertEquals(ErrorCode.API_CLIENT_CLOSED, (error as? NearAIException)?.code, "$stage: the caller got $error")
                val held = client.engine.snapshot
                assertTrue(held.active == 0 && held.flights == 0 && held.streams == 0 && !held.pruning, "$stage: still held after close")
            } finally {
                callers.cancel()
                gate.open()
            }
        }
    }

    @Test fun aSecondCollectionOfAStartedStreamIsRefusedWithinABound() = runBlocking<Unit> {
        val gate = TestGate()
        val world = ClientWorld()
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.events(chatEvents, chunk = 20).copy(bodyGate = gate)))
        val client = world.client()
        val stream = client.chat.completions.stream(TestCloud.MODEL, listOf(ChatMessage.user("review")))
        val callers = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            callers.launch { runCatching { stream.collect {} } }
            within("the first collection sent the request") { world.cloud.requests("/chat/completions").size == 1 }
            val second = withTimeoutOrNull(10.seconds) { runCatching { stream.collect {} } }
            assertNotNull(second, "the second collection was let in and waits for a reply of its own")
            val error = second.exceptionOrNull() as? NearAIException
            assertEquals("already_collected", error?.details?.get("reason"), "the second collection ended with ${second.exceptionOrNull()}")
            assertEquals(1, world.cloud.requests("/chat/completions").size, "the request was sent a second time")
        } finally {
            callers.cancel()
            gate.open()
            withTimeoutOrNull(10.seconds) { client.closeAndJoin() }
        }
    }

    private class TimesOut(val cloud: TestCloud, val inBody: Boolean) : HttpTransport {
        override suspend fun send(request: TransportRequest): TransportResponse = cloud.send(request)
        override suspend fun stream(request: TransportRequest): TransportStreamingResponse {
            if (!request.url.endsWith("/chat/completions")) return cloud.stream(request)
            if (!inBody) withTimeout(1.milliseconds) { kotlinx.coroutines.awaitCancellation() }
            val r = cloud.stream(request)
            val body = kotlinx.coroutines.flow.flow<ByteArray> {
                emit("data: {\"id\":\"chat-1\",\"choices\":[]}\n\n".toByteArray())
                withTimeout(1.milliseconds) { kotlinx.coroutines.awaitCancellation() }
            }
            return TransportStreamingResponse(r.status, r.headers, body, r.peerSpkiSha256) { r.close() }
        }
    }

    @Test fun aCancellationThatIsNobodysIsAFailedTransportNotAQuietEnd() = runBlocking<Unit> {
        for (inBody in listOf(false, true)) {
            val world = ClientWorld(transport = { TimesOut(it, inBody) })
            world.cloud.script("chat/completions", listOf(TestCloud.Reply.events(chatEvents)))
            val client = world.client()
            val error = withTimeout(10.seconds) { runCatching { client.send(inferenceRequest()) }.exceptionOrNull() }
            assertEquals(ErrorCode.API_TRANSPORT_FAILED, (error as? NearAIException)?.code, "in the body: $inBody, got $error")
            assertTrue(client.engine.snapshot.responses.isEmpty())
            closed(client)
        }
    }
}
