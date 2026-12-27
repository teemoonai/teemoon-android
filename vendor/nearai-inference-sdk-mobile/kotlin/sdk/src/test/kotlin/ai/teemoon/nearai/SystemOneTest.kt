package ai.teemoon.nearai

import ai.teemoon.nearai.json.GoJson
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

class SystemOneTest {
    private val decision = """{"model":"canonical/model","answers":{"__proto__":{"type":"noul","noul":0.8}},"usage":{"input_tokens":null,"output_tokens":0}}"""
    private val questions: Map<String, SystemOneDecisionQuestion> = mapOf("__proto__" to SystemOneDecisionQuestion.Noul(JsonNode.of("Is this a greeting?")))

    private fun reply(body: String = decision, id: String? = "gen-1", status: Int = 200, headers: List<Pair<String, String>> = emptyList()) =
        TestCloud.Reply.json(body, status, listOfNotNull(id?.let { "X-Generation-Id" to it }) + headers)

    private suspend fun ask(
        client: InferenceClient, questions: Map<String, SystemOneDecisionQuestion> = this.questions,
        state: JsonNode = JsonNode.obj("text" to JsonNode.of("hello")), headers: HttpHeaders = HttpHeaders(), maxRetries: Int? = null,
    ): SystemOneDecision = client.systemOne(TestCloud.MODEL, state, questions, extraHeaders = headers, maxRetries = maxRetries)

    private fun invalid(body: ByteArray, what: String): NearAIException {
        val error = assertFailsWith<NearAIException>(what) { SystemOneDecoding.response(body) }
        assertEquals(ErrorCode.API_INVALID_RESPONSE, error.code, what)
        return error
    }

    @Test fun repliesAreReadAsUpstreamsVectorsSay() {
        val vectors = GoJson.parseObject(TestFiles.file("test-fixtures/systemone-responses.json").readBytes())!!
        val valid = vectors["valid"]!!.arrayOrNull!!.items
        for (vector in valid) {
            val body = GoJson.encode(vector)
            val decoded = SystemOneDecoding.response(body)
            assertEquals(0.8, (decoded.answers["__proto__"] as SystemOneDecisionAnswer.Noul).noul)
            assertTrue(decoded.answers["region"] is SystemOneDecisionAnswer.Box)
            val score = decoded.answers["score"] as SystemOneDecisionAnswer.Score
            assertTrue(score.score == 2.5 && score.confidence == 1.0 && score.probabilities == mapOf("2.5" to 1.0))
            assertTrue(score.legend["2"]?.get("text") == JsonNode.of("high") && score.legend["3"] == JsonNode.arr(JsonNode.of("yes")))
            val choice = decoded.answers["choice"] as SystemOneDecisionAnswer.Choice
            assertTrue(choice.choice == "" && choice.probabilities["constructor"] == 0.7 && decoded.model == "vendor/model")
            for (field in listOf("model", "answers", "top")) {
                invalid(String(body, Charsets.UTF_8).replace("\"$field\"", "\"${field.uppercase()}\"").toByteArray(), field)
            }
        }
        val first = SystemOneDecoding.response(GoJson.encode(valid[0]))
        assertTrue(first.inputTokens == null && first.outputTokens == 0uL)
        val region = first.answers["region"] as SystemOneDecisionAnswer.Box
        assertTrue(region.box == SystemOneDecisionBoxCoordinates(0.31, 0.69, 0.25, 0.75) && region.confidence == 0.82)
        val invalid = vectors["invalid"]!!.objectOrNull!!.fields
        assertEquals(30, invalid.size)
        for ((name, value) in invalid) assertEquals("systemone", invalid(GoJson.encode(value), name).details["resource"])
        invalid(byteArrayOf('{'.code.toByte(), 0xff.toByte(), '}'.code.toByte()), "invalid UTF-8")
    }

    @Test fun aRequestIsWrittenAsUpstreamsGoWritesIt() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script(
            "systemone",
            listOf(
                reply(
                    """{"model":"m","answers":{"n":{"type":"noul","noul":1},"c":{"type":"choice","choice":"billing","confidence":1,"probabilities":{"billing":1}},"s":{"type":"score","score":1,"confidence":1,"probabilities":{"1":1},"legend":{}},"b":{"type":"box","box":{"top":0,"bottom":1,"left":0,"right":1}}},"usage":{"input_tokens":1,"output_tokens":1}}""",
                ),
            ),
        )
        val client = world.client()
        client.systemOne(
            TestCloud.MODEL, JsonNode.parse("""{"n":9007199254740993}""".toByteArray()),
            mapOf(
                "n" to SystemOneDecisionQuestion.Noul(JsonNode.of("Urgent?"), yes = JsonNode.of("Urgent")),
                "c" to SystemOneDecisionQuestion.Choice(JsonNode.of("Team?"), mapOf("billing" to JsonNode.Null)),
                "s" to SystemOneDecisionQuestion.Score(JsonNode.of("Priority?"), listOf(JsonNode.of("Low"), JsonNode.of("High"))),
                "b" to SystemOneDecisionQuestion.Box(JsonNode.of("Locate the logo")),
            ),
            assets = mapOf("logo" to SystemOneImageAsset(SystemOneImageAsset.Format.PNG, byteArrayOf(1, 2, 3))),
        )
        assertEquals(
            """{"model":"canonical/model","state":{"n":9007199254740993},"questions":{"b":{"type":"box","instructions":"Locate the logo"},"c":{"type":"choice","instructions":"Team?","criteria":{"billing":null}},"n":{"type":"noul","instructions":"Urgent?","criteria":{"true":"Urgent"}},"s":{"type":"score","instructions":"Priority?","criteria":["Low","High"]}},"assets":{"logo":{"format":"png","data_base64":"AQID"}}}""",
            String(world.cloud.requests("/systemone")[0].body),
        )
        client.closeAndJoin()
    }

    @Test fun aDecisionIsRoutedByTheVerifiedKeyAndItsReceiptComesFromTheHeader() = runBlocking<Unit> {
        for (tee in listOf(false, true)) {
            val world = ClientWorld(TestCloud.Options(tee = tee))
            world.cloud.script("systemone", listOf(reply()))
            val client = world.client()
            val headers = HttpHeaders.of(
                "Authorization" to "Bearer bad", "Api-Key" to "bad", "Accept-Encoding" to "gzip", "Content-Encoding" to "gzip", "X-Model-Pub-Key" to "bad",
                "Digest" to "bad", "X-Trace" to "1",
            )
            val result = ask(client, headers = headers)
            assertTrue(result.decisionId == "gen-1" && result.model == "canonical/model" && (result.answers["__proto__"] as SystemOneDecisionAnswer.Noul).noul == 0.8)
            assertTrue(result.inputTokens == null && result.outputTokens == 0uL)
            val sent = world.cloud.requests("/systemone")[0].headers
            assertTrue(sent["Authorization"] == "Bearer test" && sent["Api-Key"] == null && sent["Accept-Encoding"] == "identity" && sent["Content-Encoding"] == null)
            assertTrue(sent["Digest"] == null && sent["Accept"] == "application/json" && sent["X-No-Aliasing"] == "true" && sent["X-Trace"] == "1")
            assertEquals(if (tee) world.cloud.options.signer.address else null, sent["X-Model-Pub-Key"])
            val receipt = client.verifyResponse(result)
            assertTrue(receipt.id == "gen-1" && receipt.signatureKind == if (tee) SignatureKind.PROVIDER_TEE else SignatureKind.GATEWAY)
            client.verifyResponse(result)
            assertEquals(1, world.cloud.signatureCalls)
            client.clearResponseCache()
            expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse(result) }
            client.closeAndJoin()
        }
    }

    @Test fun aDecisionGivesItsJsonWithWhatTheTypedMembersLeaveOut() = runBlocking<Unit> {
        val body = """{"usage":{"output_tokens":0,"input_tokens":null,"cached":3},"model":"canonical/model","answers":{"__proto__":{"type":"noul","noul":0.80,"why":"greeting"}},"trace":["a"]}"""
        fun deep(levels: Int) = decision.dropLast(1) + ",\"x\":" + "[".repeat(levels - 1) + "]".repeat(levels - 1) + "}"
        val world = ClientWorld()
        world.cloud.script("systemone", listOf(reply(body), reply(deep(68), id = "gen-2"), reply(deep(69), id = "gen-3")))
        val client = world.client()
        val result = ask(client)
        assertEquals(body, String(result.data, Charsets.UTF_8))
        assertEquals(JsonNode.parse(body.toByteArray()), result.json)
        assertTrue(result.json["usage"]?.get("cached") == JsonNode.of(3) && result.json["answers"]?.get("__proto__")?.get("why") == JsonNode.of("greeting"))
        assertEquals(JsonNode.arr(JsonNode.of("a")), result.json["trace"])
        assertTrue(ask(client).json["x"] != null)
        assertEquals("systemone", expectCode(ErrorCode.API_INVALID_RESPONSE) { ask(client) }.details["resource"])
        expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("gen-3") }
        client.closeAndJoin()
    }

    @Test fun anAnswerPrintsWhatItSays() {
        val answers = SystemOneDecoding.response(
            """{"model":"m","answers":{"n":{"type":"noul","noul":0.8},"c":{"type":"choice","choice":"billing","confidence":0.9,"probabilities":{"billing":0.9}},"s":{"type":"score","score":2.5,"confidence":1,"probabilities":{"2.5":1},"legend":{"2":"high"}},"b":{"type":"box","box":{"top":1,"bottom":2,"left":3,"right":4}}},"usage":{"input_tokens":1,"output_tokens":1}}""".toByteArray(),
        ).answers
        assertEquals("Noul(noul=0.8)", answers["n"].toString())
        assertEquals("Choice(choice=billing, confidence=0.9, probabilities={billing=0.9})", answers["c"].toString())
        assertEquals("Score(score=2.5, confidence=1.0, probabilities={2.5=1.0}, legend={2=\"high\"})", answers["s"].toString())
        assertEquals("Box(box=SystemOneDecisionBoxCoordinates(top=1.0, bottom=2.0, left=3.0, right=4.0), confidence=null)", answers["b"].toString())
    }

    @Test fun whatCannotBeSentIsRefusedBeforeAnythingLeaves() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        world.cloud.script("systemone", listOf(reply()))
        for (sealed in listOf(true, false)) {
            val client = world.client {
                e2ee = sealed
                ohttp = !sealed
            }
            assertEquals("systemone", expectCode(ErrorCode.API_INVALID_INPUT) { ask(client) }.details["resource"])
            client.closeAndJoin()
        }
        val client = world.client()
        expectCode(ErrorCode.API_INVALID_INPUT) { ask(client, state = JsonNode.Null) }
        expectCode(ErrorCode.API_INVALID_INPUT) { ask(client, state = JsonNode.of(3)) }
        expectCode(ErrorCode.API_INVALID_INPUT) { ask(client, questions = emptyMap()) }
        expectCode(ErrorCode.API_INVALID_INPUT) { ask(client, questions = mapOf("q" to SystemOneDecisionQuestion.Choice(JsonNode.Null, mapOf("keep" to JsonNode.Null)))) }
        expectCode(ErrorCode.API_INVALID_INPUT) { ask(client, headers = HttpHeaders.of("Bad Name" to "x")) }
        expectCode(ErrorCode.API_INVALID_INPUT) { ask(client, headers = HttpHeaders.of("X-Ok" to "line\nbreak")) }
        expectCode(ErrorCode.API_INVALID_INPUT) { ask(client, maxRetries = -1) }
        expectCode(ErrorCode.API_INVALID_INPUT) { client.systemOne("", JsonNode.of("x"), questions) }
        assertTrue(world.cloud.requests.isEmpty())
        client.closeAndJoin()
    }

    @Test fun aReplyThatIsNotADecisionHasNoReceipt() = runBlocking<Unit> {
        val cases = listOf(
            reply("{}") to "systemone",
            reply("not JSON") to "systemone",
            reply("""{"model":"canonical/model","answers":{"__proto__":{"type":"noul","noul":1.2}},"usage":{"input_tokens":4,"output_tokens":2}}""") to "systemone",
            reply("""{"model":"canonical/model","answers":{},"usage":{"input_tokens":1,"output_tokens":1}}""") to "systemone.answers",
            reply("""{"model":"canonical/model","answers":{"__proto__":{"type":"choice","choice":"a","confidence":1,"probabilities":{}}},"usage":{"input_tokens":1,"output_tokens":1}}""") to "systemone.answers",
            reply(id = null) to "systemone.x-generation-id",
            reply(id = "") to "systemone.x-generation-id",
        )
        for ((scripted, resource) in cases) {
            val world = ClientWorld(TestCloud.Options(tee = true))
            world.cloud.script("systemone", listOf(scripted))
            val client = world.client { maxRetries = 2 }
            val error = expectCode(ErrorCode.API_INVALID_RESPONSE) { ask(client) }
            assertEquals(resource, error.details["resource"], String(scripted.body))
            assertEquals(1, world.cloud.requests("/systemone").size)
            expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("gen-1") }
            assertTrue(world.cloud.signatureCalls == 0 && client.engine.snapshot.responses.isEmpty())
            client.closeAndJoin()
        }
    }

    @Test fun aRefusalCarriesTheGatewaysBodyAndTheDelayItNames() = runBlocking<Unit> {
        val world = ClientWorld()
        val long = "x".repeat((64 shl 10) + 5)
        world.cloud.script(
            "systemone",
            listOf(
                reply("""{"error":{"message":"this key may not use System One"}}""", status = 403),
                reply("""{"error":"slow down"}""", status = 429, headers = listOf("Retry-After" to "7")),
                reply(long, status = 400),
                reply("", status = 500),
            ),
        )
        val client = world.client()
        val refused = expectCode(ErrorCode.API_HTTP_STATUS) { ask(client, maxRetries = 0) }
        assertTrue(refused.details["status"] == 403 && refused.details["resource"] == "systemone")
        assertEquals("""{"error":{"message":"this key may not use System One"}}""", refused.details["body"])
        assertTrue("retryAfterMs" !in refused.details)
        val limited = expectCode(ErrorCode.API_HTTP_STATUS) { ask(client, maxRetries = 0) }
        assertTrue(limited.details["body"] == """{"error":"slow down"}""" && limited.details["retryAfterMs"] == 7000 && !limited.isRetryable)
        val large = expectCode(ErrorCode.API_HTTP_STATUS) { ask(client, maxRetries = 0) }
        assertEquals("x".repeat(64 shl 10), large.details["body"])
        val empty = expectCode(ErrorCode.API_HTTP_STATUS) { ask(client, maxRetries = 0) }
        assertTrue(empty.details["status"] == 500 && "body" !in empty.details)
        assertTrue(world.cloud.signatureCalls == 0 && client.engine.snapshot.responses.isEmpty())
        client.closeAndJoin()
    }

    @Test fun aRefusalIsNotMarkedRetryableAndRetriesFollowUpstreamsFixture() = runBlocking<Unit> {
        for (status in listOf(429, 503)) {
            val world = ClientWorld()
            world.cloud.script("systemone", listOf(reply(status = status)))
            val client = world.client()
            val error = expectCode(ErrorCode.API_HTTP_STATUS) { ask(client) }
            assertTrue(error.details["status"] == status && error.details["resource"] == "systemone" && !error.isRetryable)
            assertEquals(1, world.cloud.requests("/systemone").size)
            client.closeAndJoin()
        }
        for (count in TestFiles.json("test-fixtures/inference-retry.json").jsonObject["send_counts"]!!.jsonArray.map { it.jsonObject }) {
            fun number(name: String) = count[name]?.takeUnless { it is JsonNull }?.jsonPrimitive?.int
            val world = ClientWorld()
            world.cloud.script("systemone", listOf(reply(status = 503, headers = listOf("Retry-After-Ms" to "1"))))
            val client = world.client { number("client")?.let { maxRetries = it } }
            expectCode(ErrorCode.API_HTTP_STATUS) { ask(client, maxRetries = number("request")) }
            assertEquals(number("sends"), world.cloud.requests("/systemone").size, "$count")
            client.closeAndJoin()
        }
    }

    @Test fun aFailedSendIsRepeatedOnlyWhenTransientAndABrokenBodyNever() = runBlocking<Unit> {
        val cases = listOf(
            Triple(TestCloud.Failure.RESET, 0, 1), Triple(TestCloud.Failure.RESET, 1, 2), Triple(TestCloud.Failure.OTHER, 3, 1),
            Triple(TestCloud.Failure.CERTIFICATE, 3, 1),
        )
        for ((failure, retries, sends) in cases) {
            val world = ClientWorld()
            world.cloud.script("systemone", listOf(TestCloud.Reply.failure(failure), reply()))
            val client = world.client { maxRetries = retries }
            if (sends == 2) {
                assertEquals("gen-1", ask(client).decisionId)
            } else {
                val error = expectCode(ErrorCode.API_TRANSPORT_FAILED) { ask(client) }
                assertTrue(error.details["reason"] == "request" && error.details["resource"] == "systemone" && !error.isRetryable)
            }
            assertEquals(sends, world.cloud.requests("/systemone").size)
            client.closeAndJoin()
        }
        val world = ClientWorld()
        world.cloud.script("systemone", listOf(reply().copy(chunk = 10, dropAfter = 20), reply()))
        val client = world.client { maxRetries = 2 }
        val error = expectCode(ErrorCode.API_TRANSPORT_FAILED) { ask(client) }
        assertTrue(error.details["reason"] == "response_body" && !error.isRetryable)
        assertTrue(world.cloud.requests("/systemone").size == 1 && client.engine.snapshot.responses.isEmpty())
        client.closeAndJoin()
    }

    @Test fun nothingIsWrittenWhenTheClientClosedBetweenTheSessionAndTheSend() = runBlocking<Unit> {
        val armed = AtomicBoolean(false)
        var client: InferenceClient? = null
        val world = ClientWorld(TestCloud.Options(tee = true), onMonotonic = { if (armed.compareAndSet(true, false)) client!!.close() })
        world.cloud.script("systemone", listOf(reply()))
        client = world.client()
        ask(client)
        assertEquals(1, world.cloud.requests("/systemone").size)
        armed.set(true)
        val error = withTimeout(10.seconds) { runCatching { ask(client) }.exceptionOrNull() }
        assertFalse(armed.get(), "the clock was not read between the open check and the send")
        assertEquals(ErrorCode.API_CLIENT_CLOSED, (error as? NearAIException)?.code, "$error")
        assertEquals(1, world.cloud.requests("/systemone").size, "a decision request was handed to the transport after the client closed")
        client.closeAndJoin()
    }

    @Test fun aDecisionSharesTheChatSessionAndEndsOnCancelAndClose() = runBlocking<Unit> {
        val gate = TestGate()
        val world = ClientWorld(TestCloud.Options(tee = true))
        val held = reply().copy(gate = gate)
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(COMPLETION)))
        world.cloud.script("systemone", listOf(reply(), held, held))
        val client = world.client()
        client.chat.completions.create(TestCloud.MODEL, listOf(ChatMessage.user("x")))
        ask(client)
        assertTrue(world.cloud.gatewayReports == 1 && world.cloud.modelReports == 1)
        val cancelled = async(Dispatchers.Default) { ask(client) }
        until { world.cloud.requests("/systemone").size == 2 }
        cancelled.cancel()
        assertFailsWith<CancellationException> { cancelled.await() }
        val closing = async(Dispatchers.Default) { runCatching { ask(client) } }
        until { world.cloud.requests("/systemone").size == 3 }
        val (ended) = closedWithAll(client, closing)
        assertEquals(ErrorCode.API_CLIENT_CLOSED, (ended.exceptionOrNull() as? NearAIException)?.code)
        expectCode(ErrorCode.API_CLIENT_CLOSED) { ask(client) }
        gate.open()
    }
}
