package ai.near.inference

import kotlin.test.*
import kotlinx.coroutines.runBlocking

class EmbeddingsTest {
    private val list =
        """{"object":"list","id":"emb-1","model":"m","data":[{"index":0,"embedding":[1,-2.5]},{"index":1,"embedding":"AACAPw=="}],"usage":{"total_tokens":2}}"""

    private suspend fun InferenceClient.embed() =
        embeddings.create(TestCloud.MODEL, JsonNode.arr(JsonNode.of("a"), JsonNode.of("b")), dimensions = 2, encodingFormat = "float")

    @Test fun aPlainReplyIsReadAndTheGatewaysReceiptVerified() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script("embeddings", listOf(TestCloud.Reply.json(list)))
        val client = world.client()
        val reply = client.embed()
        assertTrue(reply.id == "emb-1" && reply.model == "m" && reply.usage?.totalTokens == 2L)
        assertEquals(listOf<Int?>(0, 1), reply.embeddings.map { it.index })
        assertTrue(reply.embeddings[0].vector == listOf(1.0, -2.5) && reply.embeddings[0].encoded == null)
        assertTrue(reply.embeddings[1].vector == null && reply.embeddings[1].encoded == "AACAPw==")
        assertEquals(SignatureKind.GATEWAY, client.verifyResponse(reply).signatureKind)
        assertEquals(
            """{"dimensions":2,"encoding_format":"float","input":["a","b"],"model":"canonical/model"}""", String(world.cloud.requests("/embeddings")[0].body),
        )
    }

    @Test fun aReplyWithoutAnIdHasNoReceipt() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script("embeddings", listOf(TestCloud.Reply.json("""{"data":[{"embedding":[1]}]}""")))
        val client = world.client()
        val reply = client.embed()
        assertTrue(reply.id == null && reply.embeddings.size == 1)
        expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse(reply) }
        assertTrue(client.engine.snapshot.responses.isEmpty())
    }

    @Test fun aReplyThatIsNoListOfEmbeddingsIsRefused() = runBlocking<Unit> {
        val bodies = listOf(
            "[]", "{}", """{"data":[]}""", """{"data":[null]}""", """{"data":[{}]}""", """{"data":[{"embedding":[]}]}""", """{"data":[{"embedding":" "}]}""",
            """{"data":[{"embedding":true}]}""", """{"data":[{"embedding":[1,"2"]}]}""", """{"data":[{"embedding":[1]},{}]}""",
            """{"id":"","data":[{"embedding":[1]}]}""", """{"id":5,"data":[{"embedding":[1]}]}""", """{"id":null,"data":[{"embedding":[1]}]}""",
        )
        val replies = bodies.map { TestCloud.Reply.json(it) } + TestCloud.Reply(headers = listOf("Content-Type" to "text/plain"), body = list.toByteArray()) +
            TestCloud.Reply.events("data: [DONE]\n\n")
        for (reply in replies) {
            val world = ClientWorld()
            world.cloud.script("embeddings", listOf(reply))
            val client = world.client()
            expectCode(ErrorCode.API_INVALID_RESPONSE) { client.embed() }
            assertTrue(client.engine.snapshot.responses.isEmpty())
        }
    }

    @Test fun whatCannotBeSentIsRefusedBeforeAnythingIsFetched() = runBlocking<Unit> {
        for (change in listOf<InferenceConfig.() -> Unit>({ e2eeVersion = E2eeVersion.V3 }, { modelKeyMode = E2eeKeyMode.EPHEMERAL })) {
            val world = ClientWorld(TestCloud.Options(tee = true))
            val client = world.client {
                e2ee = true
                change()
            }
            expectCode(ErrorCode.API_INVALID_INPUT) { client.embed() }
            assertTrue(world.cloud.requests.isEmpty())
        }
        val world = ClientWorld()
        expectCode(ErrorCode.API_INVALID_INPUT) { world.client().send(inferenceRequest("embeddings", """{"model":"m","input":"a","stream":true}""")) }
        assertTrue(world.cloud.requests.isEmpty())
    }

    @Test fun aSealedRequestIsAnsweredAndTheModelsReceiptVerified() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        val cloud = world.cloud
        val model = E2eeModel(cloud.options.signer)
        cloud.respond("embeddings") { seen ->
            val opened = model.openV4(seen, "/v1/embeddings")
            assertEquals(2, json(opened.inner)["input"]?.arrayOrNull?.items?.size)
            assertTrue(seen.headers["X-Key-Mode"] == null && seen.headers["X-Model-Pub-Key"] == model.signer.address)
            model.replyV4(list, opened, "emb-1")
        }
        val client = world.client { e2ee = true }
        val reply = client.embed()
        assertTrue(reply.id == "emb-1" && reply.embeddings.size == 2)
        assertFalse("\"input\"" in String(cloud.requests("/embeddings")[0].body))
        assertEquals(SignatureKind.PROVIDER_TEE, client.verifyResponse(reply).signatureKind)
    }

    @Test fun aListMayBeFourTimesAsLargeAsAnOrdinaryReply() = runBlocking<Unit> {
        fun client(size: Int): InferenceClient {
            val world = ClientWorld()
            world.cloud.script("embeddings", listOf(TestCloud.Reply.json("""{"data":[{"embedding":"${"A".repeat(size)}"}]}""")))
            return world.client { maxResponseBytes = 1000 }
        }
        assertEquals(1, client(3000).embed().embeddings.size)
        expectCode(ErrorCode.API_BODY_TOO_LARGE) { client(5000).embed() }
        // The product stays an Int.
        assertEquals(Int.MAX_VALUE, ClientWorld().engine { maxResponseBytes = 1 shl 30 }.sizeLimit(InferenceEndpoint.EMBEDDINGS))
    }

    @Test fun withMlDsaTheGatewayOrTheModelSigns() = runBlocking<Unit> {
        for (e2ee in listOf(false, true)) {
            val cloud = PostQuantumCloud()
            cloud.reply = list
            val client = PostQuantumWorld(cloud).client(e2ee)
            val reply = client.embed()
            // Without encryption the Gateway's header names the receipt.
            assertTrue(reply.id == (if (e2ee) "emb-1" else "header-1") && reply.embeddings.size == 2)
            assertEquals(if (e2ee) SignatureKind.PROVIDER_TEE else SignatureKind.GATEWAY, client.verifyResponse(reply).signatureKind)
            if (!e2ee) {
                expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("emb-1") }
                cloud.failures += PostQuantumCloud.Response(list)
                expectCode(ErrorCode.API_INVALID_RESPONSE) { client.embed() }
                continue
            }
            client.clearResponseCache()
            // The envelope has no stream flag, so one that says false is left out.
            client.send(inferenceRequest("embeddings", """{"model":"canonical/model","input":"a","stream":false}"""))
            assertNull(json(String(cloud.opened.last()))["stream"])
            assertNull(json(String(cloud.requests("/embeddings").last().body!!))["stream"])
            client.clearResponseCache()
            cloud.reply = """{"data":[]}"""
            expectCode(ErrorCode.API_INVALID_RESPONSE) { client.embed() }
            cloud.reply = """{"data":[{"embedding":[1]}]}"""
            assertNull(client.embed().id)
        }
    }
}
