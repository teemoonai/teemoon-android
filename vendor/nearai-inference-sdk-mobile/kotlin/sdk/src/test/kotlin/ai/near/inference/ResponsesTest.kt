package ai.near.inference

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

class ResponsesTest {
    private fun text(bytes: ByteArray) = String(bytes, Charsets.UTF_8)
    private val user = listOf(ChatMessage.user("x"))
    private fun JsonObject.str(name: String) = this[name]!!.jsonPrimitive.content
    private fun JsonObject.errorCode(): String? = this["error"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content

    private fun body(endpoint: String, stream: Boolean): String = when (endpoint) {
        "responses" -> """{"model":"canonical/model","store":false,"stream":$stream,"input":"hello"}"""
        "messages" -> """{"model":"canonical/model","max_tokens":16,"stream":$stream,"messages":[{"role":"user","content":"hi"}]}"""
        else -> """{"model":"canonical/model","stream":$stream,"messages":[{"role":"user","content":"review"}]}"""
    }

    private val streamFixture get() = TestFiles.json("test-fixtures/stream-receipts.json").jsonObject
    private suspend fun readAll(client: InferenceClient, request: TransportRequest) = readAllEvents(client, request)

    @Test fun responsesAreBuiltReadAndStreamedFromUpstreamsRecordedReplies() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script(
            "responses",
            listOf(
                TestCloud.Reply(headers = listOf("Content-Type" to "application/json"), body = TestFiles.file("test-fixtures/responses/response.json").readBytes()),
                TestCloud.Reply(headers = listOf("Content-Type" to "text/event-stream"), body = TestFiles.file("test-fixtures/responses/response.sse").readBytes(), chunk = 13),
            ),
        )
        val client = world.client()
        val reply = client.responses.create(TestCloud.MODEL, JsonNode.of("Hello"), instructions = "Be brief.", maxOutputTokens = 32, store = false)
        assertEquals(
            """{"input":"Hello","instructions":"Be brief.","max_output_tokens":32,"model":"canonical/model","store":false}""",
            text(world.cloud.requests("/responses")[0].body),
        )
        assertTrue(reply.id == "resp_fixture" && reply.status == "completed" && reply.outputText == "Original UTF-8: A é € 🌍")
        assertTrue(reply.output.size == 3 && reply.usage?.totalTokens == 17L && reply.json["future_field"]?.get("preserved") == JsonNode.of(true))
        assertEquals(SignatureKind.GATEWAY, client.verifyResponse(reply).signatureKind)
        client.clearResponseCache()
        val input = JsonNode.arr(JsonNode.obj("type" to JsonNode.of("message"), "role" to JsonNode.of("user"), "content" to JsonNode.of("Hello")))
        val stream = client.responses.stream(TestCloud.MODEL, input)
        val events = stream.toList()
        assertEquals(
            listOf("response.created", "response.output_item.added", "response.output_text.delta", "response.function_call_arguments.delta", "response.completed"),
            events.map { it.type },
        )
        assertTrue(events[2].delta == "Original UTF-8: A é € 🌍" && events[2].sequenceNumber == 2)
        assertTrue(events[4].response?.status == "completed" && events[4].response?.outputText == "Original UTF-8: A é € 🌍" && events[0].response?.id == "resp_fixture")
        assertTrue(text(world.cloud.requests("/responses")[1].body).contains("\"stream\":true"))
        assertEquals("resp_fixture", stream.receiptId)
        client.verifyResponse(stream)
        client.closeAndJoin()
    }

    @Test fun responsesStreamsEndAsUpstreamsFixtureSays() = runBlocking<Unit> {
        val start = "event: response.created\ndata: {\"type\":\"response.created\",\"response\":{\"id\":\"resp_fixture\",\"status\":\"in_progress\"}}\n\n"
        for (tc in streamFixture["responses"]!!.jsonArray.map { it.jsonObject }) {
            val world = ClientWorld()
            val events = start + tc.str("ending")
            val code = tc.errorCode()
            val ok = code == null
            val wire = events.toByteArray() + if (ok && tc.str("ending").isNotEmpty()) "data: tail\n\n".toByteArray() + 0xff.toByte() else ByteArray(0)
            world.cloud.script("responses", listOf(TestCloud.Reply(headers = listOf("Content-Type" to "text/event-stream"), body = wire, chunk = 7)))
            val client = world.client()
            val (visible, readError) = readAll(client, inferenceRequest("responses", body("responses", stream = true)))
            if (ok) {
                assertTrue(readError == null && visible == events, "${tc.str("name")}: $readError")
                val receipt = client.verifyResponse("resp_fixture")
                assertTrue(receipt.id == "resp_fixture" && receipt.signatureKind == SignatureKind.GATEWAY)
            } else {
                assertEquals(code, (readError as? NearAIException)?.code?.value, "${tc.str("name")}: $readError")
                expectCode(ErrorCode(code)) { client.verifyResponse("resp_fixture") }
            }
            assertEquals(1, world.cloud.requests("/responses").size)
            for (id in listOf("msg_1", "event_only", "other")) expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse(id) }
            assertEquals(if (ok) 1 else 0, world.cloud.signatureCalls, tc.str("name"))
            client.closeAndJoin()
        }
    }

    @Test fun upstreamsRecordedResponsesAndMessagesStreamsPassWholeAndVerify() = runBlocking<Unit> {
        for ((endpoint, file, id) in listOf(
            Triple("responses", "test-fixtures/responses/response.sse", "resp_fixture"), Triple("messages", "test-fixtures/messages/message.sse", "msg_fixture"),
        )) {
            val wire = TestFiles.file(file).readBytes()
            for (chunk in listOf(1, 7, wire.size)) {
                val world = ClientWorld()
                world.cloud.script(endpoint, listOf(TestCloud.Reply(headers = listOf("Content-Type" to "text/event-stream; charset=utf-8"), body = wire, chunk = chunk)))
                val client = world.client()
                val (visible, readError) = readAll(client, inferenceRequest(endpoint, body(endpoint, stream = true)))
                assertNull(readError, endpoint)
                assertTrue(String(wire, Charsets.UTF_8).startsWith(visible) && !visible.contains("ignored after"))
                assertEquals(SignatureKind.GATEWAY, client.verifyResponse(id).signatureKind)
                client.closeAndJoin()
            }
        }
    }
}
