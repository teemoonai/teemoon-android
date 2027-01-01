package ai.near.inference

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class EphemeralModelKeyTest {
    private fun expectSealed(seen: TestCloud.Seen) = assertFalse(String(seen.body).contains("review"), "the plaintext left the device")

    @Test fun anEphemeralKeyIsAskedForBoundToTheModelAndNamedOnTheRequest() = runBlocking<Unit> {
        val other = TestCloud.Signer(ByteArray(32) { 4 })
        val world = ClientWorld(TestCloud.Options(tee = true, extraSigners = listOf(other)))
        val model = E2eeModel(world.cloud.options.signer)
        world.cloud.respond("chat/completions") { seen -> model.replyV4("""{"id":"chat-1","choices":[]}""", model.openV4(seen), "chat-1") }
        val client = InferenceClient.of(
            world.engine(choose = { count -> count - 1 }) {
                e2ee = true
                modelKeyMode = E2eeKeyMode.EPHEMERAL
            },
        )
        client.send(inferenceRequest("chat/completions", PLAIN_REQUEST))
        val report = world.cloud.requests.first { "model" in it.query }
        assertTrue(report.query["key_mode"] == "ephemeral" && report.query["signing_algo"] == "ed25519")
        val seen = world.cloud.requests("/chat/completions")[0]
        assertTrue(seen.headers["X-Key-Mode"] == "ephemeral" && seen.headers["X-Model-Pub-Key"] == world.cloud.options.signer.address)
        assertEquals(SignatureKind.PROVIDER_TEE, client.verifyResponse("chat-1").signatureKind)
        client.clearResponseCache()
        world.cloud.options = world.cloud.options.copy(signatureKind = "gateway")
        client.send(inferenceRequest("chat/completions", PLAIN_REQUEST))
        expectCode(ErrorCode.SIGNATURE_KIND_MISMATCH) { client.verifyResponse("chat-1") }
        client.closeAndJoin()
    }

    @Test fun aStaleKeyIsRetiredAndTheRetryGoesToAnotherVerifiedKeyThenToANewVerification() = runBlocking<Unit> {
        val first = TestCloud.Signer(ByteArray(32) { 4 })
        val world = ClientWorld(TestCloud.Options(tee = true, extraSigners = listOf(first)))
        val second = world.cloud.options.signer
        val wait = listOf("Retry-After" to "0")
        val stale = TestCloud.Reply.json("""{"error":{"code":"stale_model_key"}}""", status = 409, headers = wait)
        val unavailable = TestCloud.Reply.json("""{"error":{"code":"ephemeral_replica_unavailable"}}""", status = 503, headers = wait)
        val busy = TestCloud.Reply.json("""{"error":{"code":"rate_limited"}}""", status = 429, headers = wait)
        world.cloud.script("chat/completions", listOf(busy, stale, unavailable, TestCloud.Reply.json("{}", status = 400)))
        val client = world.client {
            e2ee = true
            modelKeyMode = E2eeKeyMode.EPHEMERAL
            maxRetries = 3
        }
        val reply = client.send(inferenceRequest("chat/completions", PLAIN_REQUEST))
        assertEquals(400, reply.status)
        val keys = world.cloud.requests("/chat/completions").map { it.headers["X-Model-Pub-Key"] ?: "" }
        assertEquals(listOf(first.address, first.address, second.address, first.address), keys)
        assertTrue(world.cloud.gatewayReports == 2 && world.cloud.modelReports == 2)
        for (seen in world.cloud.requests("/chat/completions")) expectSealed(seen)
        client.closeAndJoin()
    }

    @Test fun outsideEphemeralModeAStaleKeyAnswerChangesNothing() = runBlocking<Unit> {
        val first = TestCloud.Signer(ByteArray(32) { 4 })
        val world = ClientWorld(TestCloud.Options(tee = true, extraSigners = listOf(first)))
        world.cloud.script(
            "chat/completions", listOf(TestCloud.Reply.json("""{"error":{"code":"stale_model_key"}}""", status = 409, headers = listOf("Retry-After" to "0"))),
        )
        val client = world.client { maxRetries = 1 }
        client.send(inferenceRequest("chat/completions", PLAIN_REQUEST))
        assertEquals(listOf(first.address, first.address), world.cloud.requests("/chat/completions").map { it.headers["X-Model-Pub-Key"] ?: "" })
        assertEquals(1, world.cloud.gatewayReports)
        client.closeAndJoin()
    }

    @Test fun aStaleAnswerFromAnOlderSessionRetiresNoKeyOfTheNewerOne() = runBlocking<Unit> {
        val first = TestCloud.Signer(ByteArray(32) { 4 })
        val world = ClientWorld(TestCloud.Options(tee = true, extraSigners = listOf(first)))
        val gate = TestGate()
        val stale = TestCloud.Reply.json("""{"error":{"code":"stale_model_key"}}""", status = 409, headers = listOf("Retry-After" to "0"))
        world.cloud.script("chat/completions", listOf(stale.copy(gate = gate), TestCloud.Reply.json("{}", status = 400)))
        val client = world.client {
            e2ee = true
            modelKeyMode = E2eeKeyMode.EPHEMERAL
            maxRetries = 1
        }
        val pending = async(Dispatchers.Default) { client.send(inferenceRequest()) }
        until { world.cloud.requests("/chat/completions").size == 1 }
        client.verify(TestCloud.MODEL, forceRefresh = true)
        gate.open()
        assertEquals(400, pending.await().status)
        assertEquals(listOf(first.address, first.address), world.cloud.requests("/chat/completions").map { it.headers["X-Model-Pub-Key"] ?: "" })
        assertEquals(2, world.cloud.gatewayReports)
        val held = client.engine.snapshot.sessions[TestCloud.MODEL]
        assertTrue(held != null && held.retiredKeys.isEmpty())
        client.closeAndJoin()
    }
}
