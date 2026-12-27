package ai.teemoon.nearai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

class MessagesTest {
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

    @Test fun messagesAreBuiltReadAndStreamedFromUpstreamsRecordedReplies() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script(
            "messages",
            listOf(
                TestCloud.Reply(headers = listOf("Content-Type" to "application/json"), body = TestFiles.file("test-fixtures/messages/message.json").readBytes()),
                TestCloud.Reply(headers = listOf("Content-Type" to "text/event-stream"), body = TestFiles.file("test-fixtures/messages/message.sse").readBytes(), chunk = 13),
            ),
        )
        val client = world.client()
        val reply = client.messages.create(TestCloud.MODEL, 64, listOf(MessageParam.user("Hello")), system = "Be brief.", stopSequences = listOf("END"))
        val sent = world.cloud.requests("/messages")[0]
        assertEquals(
            """{"max_tokens":64,"messages":[{"content":"Hello","role":"user"}],"model":"canonical/model","stop_sequences":["END"],"system":"Be brief."}""",
            text(sent.body),
        )
        assertEquals("2023-06-01", sent.headers["Anthropic-Version"])
        assertTrue(reply.id == "msg_fixture" && reply.role == "assistant" && reply.content.isNotEmpty() && reply.json["id"] == JsonNode.of("msg_fixture"))
        assertEquals(SignatureKind.GATEWAY, client.verifyResponse(reply).signatureKind)
        client.clearResponseCache()
        val stream = client.messages.stream(TestCloud.MODEL, 64, listOf(MessageParam.user("Hello")))
        val events = stream.toList()
        assertTrue(events.first().type == "message_start" && events.first().message?.id == "msg_fixture" && events.last().type == "message_stop")
        assertEquals("Hello 🌍", events.joinToString("") { it.text })
        assertEquals("weather", events.first { it.type == "content_block_start" && it.index == 1 }.contentBlock?.name)
        assertEquals(JsonNode.of("tool_use"), events.first { it.type == "message_delta" }.delta?.get("stop_reason"))
        assertEquals("msg_fixture", stream.receiptId)
        client.verifyResponse(stream)
        client.closeAndJoin()
    }

    @Test fun messagesStreamsEndAsUpstreamsFixtureSays() = runBlocking<Unit> {
        val start = "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_fixture\"}}\n\n"
        for (tc in streamFixture["messages"]!!.jsonArray.map { it.jsonObject }) {
            val world = ClientWorld()
            val events = start + tc.str("ending")
            val code = tc.errorCode()
            val ok = code == null
            val wire = events.toByteArray() + if (ok) "data: tail\n\n".toByteArray() + 0xff.toByte() else ByteArray(0)
            world.cloud.script("messages", listOf(TestCloud.Reply(headers = listOf("Content-Type" to "text/event-stream"), body = wire, chunk = 7)))
            val client = world.client()
            val (visible, readError) = readAll(client, inferenceRequest("messages", body("messages", stream = true)))
            if (ok) {
                assertTrue(readError == null && visible == events, "${tc.str("name")}: $readError")
                val receipt = client.verifyResponse("msg_fixture")
                assertTrue(receipt.id == "msg_fixture" && receipt.signatureKind == SignatureKind.GATEWAY)
            } else {
                assertEquals(code, (readError as? NearAIException)?.code?.value, "${tc.str("name")}: $readError")
                expectCode(ErrorCode(code)) { client.verifyResponse("msg_fixture") }
            }
            expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("other") }
            assertEquals(1, world.cloud.requests("/messages").size)
            assertEquals(if (ok) 1 else 0, world.cloud.signatureCalls, tc.str("name"))
            client.closeAndJoin()
        }
    }

    @Test fun messagesStreamsRefuseAnEventNamedOtherThanItsTypeAndASecondStart() = runBlocking<Unit> {
        val start = "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_fixture\"}}\n\n"
        val stop = "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n"
        val endings = listOf(
            "event: ping\ndata: {\"type\":\"message_stop\"}\n\n",
            "event: message_delta\ndata: {\"type\":\"content_block_stop\",\"index\":0}\n\n$stop",
            start + stop,
        )
        for (ending in endings) {
            val world = ClientWorld()
            world.cloud.script("messages", listOf(TestCloud.Reply(headers = listOf("Content-Type" to "text/event-stream"), body = (start + ending).toByteArray(), chunk = 7)))
            val client = world.client { maxRetries = 2 }
            val (_, readError) = readAll(client, inferenceRequest("messages", body("messages", stream = true)))
            assertEquals(ErrorCode.API_INVALID_RESPONSE, (readError as? NearAIException)?.code, ending)
            expectCode(ErrorCode.API_INVALID_RESPONSE) { client.verifyResponse("msg_fixture") }
            assertTrue(world.cloud.requests("/messages").size == 1 && world.cloud.signatureCalls == 0)
            client.closeAndJoin()
        }
    }
}
