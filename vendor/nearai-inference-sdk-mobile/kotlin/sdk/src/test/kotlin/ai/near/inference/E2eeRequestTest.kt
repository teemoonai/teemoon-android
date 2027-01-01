package ai.near.inference

import java.util.Collections
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal const val PLAIN_REQUEST = """{"model":"canonical/model","messages":[{"role":"user","content":"review"}]}"""

private const val STREAM_REQUEST = """{"model":"canonical/model","stream":true,"messages":[{"role":"user","content":"review"}]}"""

class InferenceEngineE2eeTest {
    private fun expectSealed(seen: TestCloud.Seen) = assertFalse(String(seen.body).contains("review"), "the plaintext left the device")

    @Test fun v4SealsTheWholeRequestToTheVerifiedKeyAndOpensTheReply() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        val model = E2eeModel(world.cloud.options.signer)
        val asked = Collections.synchronizedList(ArrayList<String>())
        world.cloud.respond("chat/completions") { seen ->
            val opened = model.openV4(seen)
            asked += opened.inner
            if (opened.stream) {
                model.streamV4(
                    listOf("""{"id":"chat-1","choices":[{"delta":{"content":"ans"}}]}""", """{"id":"chat-1","choices":[{"delta":{"content":"wer"}}]}"""), opened, "chat-1",
                )
            } else {
                model.replyV4("""{"id":"chat-1","choices":[{"message":{"content":"answer"}}]}""", opened, "chat-1")
            }
        }
        val client = world.client { e2ee = true }
        val reply = client.send(inferenceRequest("chat/completions", PLAIN_REQUEST))
        assertEquals("""{"choices":[{"message":{"content":"answer"}}],"id":"chat-1"}""", reply.text)
        val seen = world.cloud.requests("/chat/completions")[0]
        expectSealed(seen)
        assertTrue(seen.headers["X-Encryption-Version"] == "4" && seen.headers["X-Signing-Algo"] == "ed25519")
        assertTrue(seen.headers["X-Model-Pub-Key"] == world.cloud.options.signer.address && seen.headers["X-Key-Mode"] == null)
        assertEquals(listOf(PLAIN_REQUEST), asked.toList())
        assertEquals(SignatureKind.PROVIDER_TEE, client.verifyResponse("chat-1").signatureKind)
        client.clearResponseCache()
        val (events, error) = readAllEvents(client, inferenceRequest("chat/completions", STREAM_REQUEST))
        assertNull(error)
        assertEquals(
            "data: {\"choices\":[{\"delta\":{\"content\":\"ans\"}}],\"id\":\"chat-1\"}\n\ndata: {\"choices\":[{\"delta\":{\"content\":\"wer\"}}],\"id\":\"chat-1\"}\n\ndata: [DONE]\n\n",
            events,
        )
        expectSealed(world.cloud.requests("/chat/completions")[1])
        assertEquals("chat-1", client.verifyResponse("chat-1").id)
        client.closeAndJoin()
    }

    @Test fun aV4StreamWithoutItsEndFrameFailsIsNotReplayedAndHasNoReceipt() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        val model = E2eeModel(world.cloud.options.signer)
        world.cloud.respond("chat/completions") { seen -> model.streamV4(listOf("""{"id":"chat-1","choices":[]}"""), model.openV4(seen), "chat-1", truncated = true) }
        val client = world.client {
            e2ee = true
            maxRetries = 3
        }
        val (events, error) = readAllEvents(client, inferenceRequest("chat/completions", STREAM_REQUEST))
        assertTrue(events.contains("chat-1") && !events.contains("[DONE]"))
        assertEquals(ErrorCode.E2EE_DECRYPTION_FAILED, (error as? NearAIException)?.code)
        assertEquals(1, world.cloud.requests("/chat/completions").size)
        expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("chat-1") }
        client.closeAndJoin()
    }

    @Test fun aV4ReplyInAnotherFormOrInTheClearIsRefusedAndNotReplayed() = runBlocking<Unit> {
        val cases = listOf(
            PLAIN_REQUEST to TestCloud.Reply.events("data: {\"id\":\"chat-1\",\"choices\":[]}\n\ndata: [DONE]\n\n"),
            STREAM_REQUEST to TestCloud.Reply.json("""{"id":"chat-1","choices":[]}"""),
            PLAIN_REQUEST to TestCloud.Reply(headers = listOf("Content-Type" to "text/plain"), body = """{"id":"chat-1"}""".toByteArray()),
            PLAIN_REQUEST to TestCloud.Reply.json("""{"id":"chat-1","choices":[{"message":{"content":"answer"}}]}"""),
        )
        for ((request, reply) in cases) {
            val world = ClientWorld(TestCloud.Options(tee = true))
            world.cloud.script("chat/completions", listOf(reply))
            val client = world.client {
                e2ee = true
                maxRetries = 2
            }
            expectCode(ErrorCode.E2EE_DECRYPTION_FAILED) { client.send(inferenceRequest("chat/completions", request)) }
            assertEquals(1, world.cloud.requests("/chat/completions").size)
            expectSealed(world.cloud.requests("/chat/completions")[0])
            assertTrue(client.engine.snapshot.responses.isEmpty())
            client.closeAndJoin()
        }
    }

    @Test fun v3EncryptsTheFieldsAndOpensTheReply() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        val model = E2eeModel(world.cloud.options.signer)
        val opened = Collections.synchronizedList(ArrayList<String>())
        world.cloud.respond("chat/completions") { seen ->
            opened += model.openV3(seen)
            val sealed = model.sealV3("answer", seen)
            if (String(seen.body).contains("\"stream\":true")) {
                TestCloud.Reply.events("data: {\"id\":\"chat-1\",\"choices\":[{\"delta\":{\"content\":\"$sealed\"}}]}\r\n\r\ndata: [DONE]\r\n\r\n")
            } else {
                TestCloud.Reply.json("""{"id":"chat-1","choices":[{"message":{"content":"$sealed"}}]}""")
            }
        }
        val client = world.client {
            e2ee = true
            e2eeVersion = E2eeVersion.V3
        }
        val reply = client.send(inferenceRequest("chat/completions", PLAIN_REQUEST))
        assertEquals("""{"choices":[{"message":{"content":"answer"}}],"id":"chat-1"}""", reply.text)
        val seen = world.cloud.requests("/chat/completions")[0]
        expectSealed(seen)
        assertTrue(seen.headers["X-Signing-Algo"] == "ed25519" && seen.headers["X-Model-Pub-Key"] == world.cloud.options.signer.address)
        assertEquals(64, seen.headers["X-Client-Pub-Key"]?.length)
        assertEquals(SignatureKind.PROVIDER_TEE, client.verifyResponse("chat-1").signatureKind)
        client.clearResponseCache()
        val (events, error) = readAllEvents(client, inferenceRequest("chat/completions", STREAM_REQUEST))
        assertTrue(error == null && events.contains("\"content\":\"answer\"") && events.endsWith("data: [DONE]\r\n\r\n"), "$error")
        assertEquals("chat-1", client.verifyResponse("chat-1").id)
        assertEquals(listOf("review", "review"), opened.toList())
        client.closeAndJoin()
    }

    @Test fun chatStreamsUnderV3EndAsUpstreamsFixtureSays() = runBlocking<Unit> {
        for (tc in TestFiles.json("test-fixtures/stream-receipts.json").jsonObject["chat"]!!.jsonArray.map { it.jsonObject }) {
            val name = tc["name"]!!.jsonPrimitive.content
            val world = ClientWorld(TestCloud.Options(tee = true))
            world.cloud.script("chat/completions", listOf(TestCloud.Reply.events("data: {\"id\":\"chat-1\",\"choices\":[]}\n\n" + tc["ending"]!!.jsonPrimitive.content)))
            val client = world.client {
                e2ee = true
                e2eeVersion = E2eeVersion.V3
                maxRetries = 1
            }
            val (_, readError) = readAllEvents(client, inferenceRequest("chat/completions", STREAM_REQUEST))
            assertEquals(1, world.cloud.requests("/chat/completions").size)
            val code = tc["error"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content
            if (code != null) {
                assertEquals(code, (readError as? NearAIException)?.code?.value, "$name: $readError")
                expectCode(ErrorCode(code)) { client.verifyResponse("chat-1") }
                assertEquals(0, world.cloud.signatureCalls)
            } else {
                assertNull(readError, name)
                assertEquals("chat-1", client.verifyResponse("chat-1").id)
            }
            client.closeAndJoin()
        }
    }

    @Test fun aReplyThatDoesNotDecryptIsNeverSentAgain() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        world.cloud.script("chat/completions", listOf(TestCloud.Reply.json("""{"id":"chat-1","choices":[{"message":{"content":"00ff"}}]}""")))
        val client = world.client {
            e2ee = true
            e2eeVersion = E2eeVersion.V3
            maxRetries = 3
        }
        expectCode(ErrorCode.E2EE_DECRYPTION_FAILED) { client.send(inferenceRequest("chat/completions", PLAIN_REQUEST)) }
        assertEquals(1, world.cloud.requests("/chat/completions").size)
        client.closeAndJoin()
    }
}
