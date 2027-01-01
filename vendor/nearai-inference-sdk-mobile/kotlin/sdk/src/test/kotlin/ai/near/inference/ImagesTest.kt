package ai.near.inference

import kotlin.test.*
import kotlinx.coroutines.runBlocking

class ImagesTest {
    private val list =
        """{"id":"img-1","created":1700000000,"data":[{"b64_json":"AQID","revised_prompt":"a boat"},{"url":"https://images.test/1.png"}]}"""

    private suspend fun InferenceClient.draw() = images.generate(TestCloud.MODEL, "A small sailboat", n = 2, size = "1024x1024")

    @Test fun aPlainReplyIsReadAndTheGatewaysReceiptVerified() = runBlocking<Unit> {
        val world = ClientWorld()
        world.cloud.script("images/generations", listOf(TestCloud.Reply.json(list)))
        val client = world.client()
        val reply = client.draw()
        assertTrue(reply.id == "img-1" && reply.created == 1_700_000_000L && reply.images.size == 2)
        assertTrue(reply.images[0].base64 == "AQID" && reply.images[0].revisedPrompt == "a boat" && reply.images[0].url == null)
        assertTrue(reply.images[1].url == "https://images.test/1.png" && reply.images[1].base64 == null)
        assertEquals(SignatureKind.GATEWAY, client.verifyResponse(reply).signatureKind)
        assertEquals(
            """{"model":"canonical/model","n":2,"prompt":"A small sailboat","size":"1024x1024"}""",
            String(world.cloud.requests("/images/generations")[0].body),
        )
    }

    @Test fun aReplyThatIsNoListOfImagesIsRefused() = runBlocking<Unit> {
        for (body in listOf(
            "{}", """{"data":[]}""", """{"data":[null]}""", """{"data":[{}]}""", """{"data":[{"url":" "}]}""", """{"data":[{"b64_json":1}]}""",
            """{"data":[{"b64_json":"AQID"},{"url":""}]}""", """{"id":" ","data":[{"url":"u"}]}""", """{"data":[{"embedding":[1]}]}""",
        )) {
            val world = ClientWorld()
            world.cloud.script("images/generations", listOf(TestCloud.Reply.json(body)))
            assertEquals("images/generations", expectCode(ErrorCode.API_INVALID_RESPONSE) { world.client().draw() }.details["path"])
        }
        val world = ClientWorld()
        expectCode(ErrorCode.API_INVALID_INPUT) {
            world.client().send(inferenceRequest("images/generations", """{"model":"m","prompt":"p","stream":true}"""))
        }
        val old = world.client {
            e2ee = true
            e2eeVersion = E2eeVersion.V3
        }
        expectCode(ErrorCode.API_INVALID_INPUT) { old.draw() }
        assertTrue(world.cloud.requests.isEmpty())
    }

    @Test fun aSealedRequestIsAnsweredAndTheModelsReceiptVerified() = runBlocking<Unit> {
        val world = ClientWorld(TestCloud.Options(tee = true))
        val cloud = world.cloud
        val model = E2eeModel(cloud.options.signer)
        cloud.respond("images/generations") { seen ->
            val opened = model.openV4(seen, "/v1/images/generations")
            assertEquals("A small sailboat", json(opened.inner)["prompt"]?.stringOrNull)
            model.replyV4(list, opened, "img-1")
        }
        val client = world.client { e2ee = true }
        val reply = client.draw()
        assertTrue(reply.id == "img-1" && reply.images.size == 2)
        assertFalse("sailboat" in String(cloud.requests("/images/generations")[0].body))
        assertEquals(SignatureKind.PROVIDER_TEE, client.verifyResponse(reply).signatureKind)
    }

    @Test fun withMlDsaTheGatewayOrTheModelSigns() = runBlocking<Unit> {
        for (e2ee in listOf(false, true)) {
            val cloud = PostQuantumCloud(SigningAlgorithm.ML_DSA_87)
            cloud.reply = list
            val client = PostQuantumWorld(cloud).client(e2ee)
            val reply = client.draw()
            assertEquals(if (e2ee) "img-1" else "header-1", reply.id)
            assertEquals(if (e2ee) SignatureKind.PROVIDER_TEE else SignatureKind.GATEWAY, client.verifyResponse(reply).signatureKind)
            client.clearResponseCache()
            client.send(inferenceRequest("images/generations", """{"model":"canonical/model","prompt":"p","stream":false}"""))
            if (e2ee) assertNull(json(String(cloud.opened.last()))["stream"])
        }
    }
}
