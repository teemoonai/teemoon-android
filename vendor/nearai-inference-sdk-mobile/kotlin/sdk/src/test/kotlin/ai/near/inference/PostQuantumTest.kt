package ai.near.inference

import ai.near.inference.PostQuantumCloud.Response
import ai.near.inference.PostQuantumReplica.Fault
import ai.near.inference.crypto.Bytes
import ai.near.inference.crypto.Entropy
import ai.near.inference.crypto.Hex
import ai.near.inference.crypto.XWingHpke
import ai.near.inference.json.JsonValue
import ai.near.inference.verifier.TcbStatus
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.bouncycastle.crypto.AsymmetricCipherKeyPair
import org.bouncycastle.pqc.crypto.xwing.XWingPrivateKeyParameters
import org.bouncycastle.pqc.crypto.xwing.XWingPublicKeyParameters

/** Bytes that near.ai's clients recorded, read by this one. */
class PostQuantumTest {
    private fun rows(name: String): List<JsonObject> = TestFiles.json("test-fixtures/$name").jsonArray.map { it.jsonObject }
    private fun JsonObject.text(name: String) = this[name]!!.jsonPrimitive.content
    private fun JsonObject.bytes(name: String) = Hex.decode(text(name))!!
    private fun JsonObject.flag(name: String) = this[name]!!.jsonPrimitive.boolean
    private fun algorithm(row: JsonObject) = SigningAlgorithm.entries.first { it.wireName == row.text("algorithm") }

    private fun keyPair(row: JsonObject) =
        AsymmetricCipherKeyPair(XWingPublicKeyParameters(row.bytes("public_key")), XWingPrivateKeyParameters(row.bytes("xwing_seed")))

    private fun recorded(row: JsonObject): PostQuantumExchange {
        val recipient = XWingHpke.suite().setupBaseR(row.bytes("enc"), keyPair(row), row.bytes("request_info"))
        return PostQuantumExchange(
            algorithm(row), row.bytes("signing_key"), row.bytes("pin"), ByteArray(16) { 0x42 }, row.text("path"), row.text("model"), row.flag("stream"),
            row.text("request").toByteArray(), XWingHpke.exporter(recipient),
        )
    }

    @Test fun theBindingsAndPinsAreTheirs() {
        val cases = rows("pq-v4.json")
        assertEquals(4, cases.size)
        for (row in cases) {
            val algorithm = algorithm(row)
            val model = row.text("model")
            val encryption = ByteArray(1216) { 0x11 }
            val signing = ByteArray(row["signing_size"]!!.jsonPrimitive.int) { 0x22 }
            val nonce = ByteArray(32) { 0x33 }
            val tls = if (row.flag("tls")) ByteArray(32) { 0x44 } else null
            fun pin(model: String = row.text("model"), signingKey: ByteArray = signing, encryptionKey: ByteArray = encryption, challenge: ByteArray = nonce) =
                PostQuantumBinding.modelPin(algorithm, model, encryptionKey, signingKey, challenge, row.bytes("report_data"), tls)
            assertContentEquals(row.bytes("pin"), pin())
            assertNull(pin(challenge = ByteArray(32)))
            assertNull(pin(model = "other"))
            assertNull(pin(signingKey = signing.copyOf(signing.size - 1)))
            assertNull(pin(encryptionKey = encryption.copyOf(1215)))
            assertNull(PostQuantumBinding.model(algorithm, "", encryption, signing))
            assertNull(PostQuantumBinding.model(SigningAlgorithm.ED25519, model, encryption, signing))
            assertNotNull(PostQuantumBinding.model(algorithm, model, encryption, signing))
            assertNull(PostQuantumBinding.model(algorithm, model, encryption, signing.copyOf(signing.size - 1)))
            assertNull(PostQuantumBinding.model(algorithm, model, encryption.copyOf(1215), signing))
        }
    }

    private class Refusal(
        val report: Map<String, String> = emptyMap(), val signer: SigningIdentity? = null, val binding: (ClientBinding) -> ClientBinding = { it },
        val expected: ErrorCode,
    )

    @Test fun theirGatewayReportsAndReceiptsVerify() = runBlocking<Unit> {
        val cases = rows("pq-gateway.json")
        assertEquals(2, cases.size)
        val world = ClientWorld()
        val verifier = AttestationVerifier.withFixed(world.environment, fixedIntel = TestCloud.fixedIntel)
        for (row in cases) {
            val algorithm = algorithm(row)
            val report = row["report"]!!.jsonObject
            val receipt = row["receipt"]!!.jsonObject
            val spki = row["tls"]?.jsonPrimitive?.contentOrNull ?: ""
            val data = row.bytes("report_data")
            val other = "ab".repeat(32)
            fun attestation(change: Map<String, String> = emptyMap(), signer: SigningIdentity? = null) = AttestationReport(
                nonce = change["nonce"] ?: report.text("request_nonce"), signer = signer ?: SigningIdentity(algorithm, report.text("signing_address")),
                intelQuote = PostQuantumQuote.quote(data), eventLog = EventLog.fromJson(TestCloud.readyLog().toString().toByteArray()),
                appCompose = TestCloud.APP_COMPOSE, reportedQuoteData = change["quoteData"] ?: hex(data),
                signingPublicKey = change["key"] ?: report.text("signing_public_key"), spkiFingerprint = spki,
            )
            val binding = ClientBinding(report.text("request_nonce"), spki.ifEmpty { null })
            val verified = verifier.verifyGatewayAttestation(attestation(), binding)
            assertEquals(report.text("signing_public_key"), verified.signingPublicKey)
            assertNull(verified.modelKeyId)

            val mismatch = ErrorCode.BINDING_REPORT_DATA_MISMATCH
            for (refusal in listOf(
                Refusal(mapOf("key" to "00"), expected = mismatch),
                Refusal(mapOf("quoteData" to ""), expected = mismatch),
                Refusal(signer = SigningIdentity(algorithm, "cd".repeat(64)), expected = mismatch),
                Refusal(binding = { ClientBinding(it.nonce, it.spkiFingerprint, signingAlgorithm = SigningAlgorithm.ED25519) }, expected = ErrorCode.SIGNATURE_SIGNER_MISMATCH),
                Refusal(binding = { ClientBinding(it.nonce, other) }, expected = ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH),
                Refusal(mapOf("nonce" to other), binding = { ClientBinding(other, it.spkiFingerprint) }, expected = mismatch),
            )) {
                expectCode(refusal.expected) { verifier.verifyGatewayAttestation(attestation(refusal.report, refusal.signer), refusal.binding(binding)) }
            }
            expectCode(ErrorCode.INPUT_INVALID) { verifier.verifyModelAttestation(attestation(), ClientBinding(binding.nonce)) }
            assertCode(ErrorCode.E2EE_MODEL_PUBLIC_KEY_REQUIRED) { verified.e2eeModelKey() }

            val good = receipt.text("signature")
            fun signature(kind: SignatureKind = SignatureKind.GATEWAY, value: String = good, signer: SigningIdentity = verified.signer) =
                CompletionSignature(kind, receipt.text("text"), value, signer)
            val request = byteArrayOf(1)
            val response = byteArrayOf(2)
            verified.verifyGatewayResponse(request, response, signature(), "id")
            assertCode(ErrorCode.INPUT_INVALID) { verified.verifyGatewayResponse(request, response, signature()) }
            assertCode(ErrorCode.INPUT_INVALID) { verified.verifyGatewayResponse(request, response, signature(), " ") }
            assertCode(ErrorCode.SIGNATURE_PAYLOAD_MISMATCH) { verified.verifyGatewayResponse(request, response, signature(), "other") }
            assertCode(ErrorCode.SIGNATURE_PAYLOAD_MISMATCH) { verified.verifyGatewayResponse(response, request, signature(), "id") }
            assertCode(ErrorCode.SIGNATURE_KIND_MISMATCH) { verified.verifyGatewayResponse(request, response, signature(SignatureKind.PROVIDER_TEE), "id") }
            val changed = good.dropLast(2) + if (good.endsWith("00")) "01" else "00"
            assertCode(ErrorCode.SIGNATURE_INVALID) { verified.verifyGatewayResponse(request, response, signature(value = changed), "id") }
            val swapped = if (algorithm == SigningAlgorithm.ML_DSA_65) SigningAlgorithm.ML_DSA_87 else SigningAlgorithm.ML_DSA_65
            assertCode(ErrorCode.SIGNATURE_SIGNER_MISMATCH) {
                verified.verifyGatewayResponse(request, response, signature(signer = SigningIdentity(swapped, verified.signer.signingAddress)), "id")
            }
            val digest = ByteArray(32) { 1 }
            assertCode(ErrorCode.INPUT_INVALID) { verified.verifyGatewayResponseDigests(digest, digest, signature()) }
        }
    }

    @Test fun theirRecordedRequestOpensWithTheModelsSeedAndIsSealedTheSameWay() {
        for (row in rows("pq-interop.json")) {
            val exchange = recorded(row)
            val info = PostQuantumExchange.requestAad(exchange.pin, exchange.endpoint, exchange.model, exchange.stream)
            assertContentEquals(row.bytes("request_info"), info)
            val recipient = XWingHpke.suite().setupBaseR(row.bytes("enc"), keyPair(row), info)
            assertContentEquals(row.bytes("request_frame"), recipient.open(info, row.bytes("request_ciphertext")))
            // With their randomness this client seals the same bytes.
            val sealed = XWingHpke.seal(row.bytes("request_frame"), row.bytes("public_key"), info, FixedEntropy(row.bytes("coins")))!!
            assertContentEquals(row.bytes("enc") + row.bytes("request_ciphertext"), sealed.bytes)
            assertNull(XWingHpke.seal(byteArrayOf(1), ByteArray(3), info, Entropy.system))
        }
    }

    @Test fun theirRecordedRepliesOpenAndTheirReceiptsVerify() {
        val kinds = mapOf("encrypted_response" to 1, "encrypted_event" to 2, "encrypted_end" to 3, "encrypted_abort" to 4)
        for (row in rows("pq-interop.json")) {
            val exchange = recorded(row)
            for (frame in row["frames"]!!.jsonArray.map { it.jsonObject }) {
                val field = frame.text("field")
                val kind = kinds.getValue(field).toByte()
                val seq = frame["seq"]!!.jsonPrimitive.long
                val salt = row.bytes("salt")
                assertContentEquals(frame.bytes("aad"), exchange.responseAad(salt, kind, seq))
                val outer = JsonValue.Obj(linkedMapOf(field to JsonValue.Str(Hex.encode(salt + frame.bytes("ciphertext")))))
                val held = PostQuantumExchange.Salt()
                val opened = exchange.open(outer, kind, seq, held)
                assertContentEquals(salt, held.bytes)
                assertContentEquals(frame.bytes("frame").copyOfRange(4, 4 + opened.inner.size), opened.inner)
                assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { exchange.open(outer, kind, seq xor 1, held) }
                assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { exchange.open(outer, kind, seq, PostQuantumExchange.Salt(ByteArray(16))) }
                assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { exchange.open(outer, kind, 0xffff_ffffL, held) }
            }

            val wire = row.text("response").toByteArray()
            if (exchange.stream) {
                val decryptor = PostQuantumStreamDecryptor(exchange)
                for (record in row.text("response").split("\n\n").dropLast(1)) decryptor.decrypt("$record\n\n".toByteArray())
                decryptor.finish()
                assertEquals("r.1", decryptor.streamId)
                assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { decryptor.decrypt("data: [DONE]\n\n".toByteArray()) }
            } else {
                assertEquals("r.1", exchange.openJson(wire).value["id"]?.stringOrNull)
                for (short in listOf(4, 16, 31)) {
                    val outer = JsonValue.Obj(linkedMapOf("encrypted_response" to JsonValue.Str("54".repeat(short))))
                    assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { exchange.open(outer, E2eeV4.FRAME_KIND_RESPONSE, 0, PostQuantumExchange.Salt()) }
                }
            }

            val receipt = row["receipt"]!!.jsonObject
            val text = PostQuantumBinding.modelReceiptText(
                exchange.algorithm, exchange.signing, exchange.pin, exchange.requestId, exchange.endpoint, exchange.model, exchange.stream,
                exchange.body, Bytes.sha512(wire),
            )
            assertEquals(receipt.text("text"), text)
            assertEquals(receipt.text("signing_address"), PostQuantumBinding.address(exchange.signing))
            val signature = receipt.bytes("signature")
            val suite = exchange.algorithm.mlDsa!!
            assertTrue(suite.verify(exchange.signing, text.toByteArray(), signature))
            signature[0] = (signature[0].toInt() xor 1).toByte()
            assertFalse(suite.verify(exchange.signing, text.toByteArray(), signature))
            assertFalse(suite.verify(ByteArray(1), text.toByteArray(), signature))
        }
    }

    @Test fun theSignedArrayIsWrittenAsTheirsIs() {
        val text = PostQuantumBinding.json("a<&>\u2028\"\\\n\r\t\b\u000c\u0001é", false, true)
        assertEquals("[\"a<&>\u2028\\\"\\\\\\n\\r\\t\\b\\f\\u0001é\",false,true]", String(text))
    }

    @Test fun itGoesWithNeitherOhttpNorTheEarlierProtocol() {
        for (algorithm in listOf(SigningAlgorithm.ML_DSA_65, SigningAlgorithm.ML_DSA_87)) {
            assertCode(ErrorCode.API_INVALID_INPUT) { InferenceClient(e2ee = true, e2eeVersion = E2eeVersion.V3, signingAlgorithm = algorithm) }
            assertCode(ErrorCode.API_INVALID_INPUT) { InferenceClient(e2eeVersion = E2eeVersion.V3, signingAlgorithm = algorithm) }
            assertCode(ErrorCode.API_INVALID_INPUT) { InferenceClient(ohttp = true, signingAlgorithm = algorithm) }
            InferenceClient(e2ee = true, signingAlgorithm = algorithm).close()
        }
    }

    @Test fun nothingIsPostQuantumUnlessAskedFor() {
        val engine = ClientWorld().engine { e2ee = true }
        assertTrue(engine.config.signingAlgorithm == SigningAlgorithm.ED25519 && !engine.seals)
        assertEquals(listOf("ml-dsa-65", "ml-dsa-87"), SigningAlgorithm.entries.filter { it.isPostQuantum }.map { it.wireName })
    }

    @Test fun classicalEncryptionRefusesAnMlDsaKey() {
        for (algorithm in listOf(SigningAlgorithm.ML_DSA_65, SigningAlgorithm.ML_DSA_87)) {
            assertFailsWith<NearAIException> { E2eeCipher.canonicalReplyKey(algorithm, "00") }
            assertFailsWith<NearAIException> { E2eeCipher.symmetricAead(algorithm, ByteArray(32)) }
            assertFailsWith<NearAIException> { E2eeKey.generate(algorithm, Entropy.system) }
            assertFailsWith<NearAIException> { E2eeCipher.encrypt(byteArrayOf(1), E2eeModelKey.of(algorithm, "00"), null, Entropy.system) }
        }
    }
}

/** The whole client with ML-DSA: the Gateway, the model keys, the sealed exchange and the receipts. */
class PostQuantumClientTest {
    private val algorithms = listOf(SigningAlgorithm.ML_DSA_65, SigningAlgorithm.ML_DSA_87)
    private val review = listOf(ChatMessage.user("review"))
    private val streaming = """{"model":"canonical/model","stream":true}"""
    private val done = "data: [DONE]\n\n"

    private fun replicas(vararg faults: Fault) = faults.map { PostQuantumReplica(SigningAlgorithm.ML_DSA_65, it) }
    private fun stream(body: String) = Response(body, headers = listOf("Content-Type" to "text/event-stream"))
    private fun gone(status: Int, code: String) = Response("""{"error":{"code":"$code"}}""", status)
    private suspend fun InferenceClient.ask(endpoint: String = "chat/completions") = send(inferenceRequest(endpoint))
    private suspend fun InferenceClient.ask(endpoint: String, body: String) = send(inferenceRequest(endpoint, body))

    @Test fun aSealedChatIsAnsweredAndItsReceiptVerified() = runBlocking<Unit> {
        for (algorithm in algorithms) {
            val cloud = PostQuantumCloud(algorithm)
            val client = PostQuantumWorld(cloud).client()
            val reply = client.chat.completions.create(
                TestCloud.MODEL, review, extraHeaders = HttpHeaders.of("Authorization" to "Bearer theirs", "Cookie" to "c", "X-Trace" to "t"),
            )
            assertEquals("sealed", reply.choices.first().message.content)
            val verified = client.verifyResponse(reply)
            assertTrue(verified.signatureKind == SignatureKind.PROVIDER_TEE && verified.signature.signer.signingAlgorithm == algorithm)
            assertEquals(130, verified.attestation.modelKeyId?.length)

            val stream = client.chat.completions.stream(TestCloud.MODEL, review)
            assertEquals("sealed", stream.toList().joinToString("") { it.text })
            assertEquals("chat-2", stream.receiptId)
            client.verifyResponse(stream)

            // One Gateway verification and one of the model serve both, and no catalog entry is read.
            assertTrue(cloud.gatewayReports == 1 && cloud.modelReports == 1 && cloud.requests("/model/").isEmpty())
            assertContains(cloud.requests("model=").first().url, "key_mode=ephemeral")
            val sent = cloud.requests("/chat/completions")[0]
            assertTrue(sent.headers["Authorization"] == "Bearer test" && sent.headers["Cookie"] == null && sent.headers["X-Trace"] == "t")
            assertTrue(sent.headers["X-Client-Pub-Key"] == null && sent.headers["X-Key-Mode"] == "ephemeral")
            assertTrue(sent.headers["X-Encryption-Version"] == "4" && sent.headers["X-Signing-Algo"] == algorithm.wireName)
            assertTrue(sent.headers["X-No-Aliasing"] == "true" && sent.headers["Accept-Encoding"] == "identity")
            assertNotNull(sent.pinnedSpkiSha256)
            assertFalse("review" in String(sent.body!!))
            assertContains(String(cloud.opened[0]), "review")

            val checked = client.verify(TestCloud.MODEL)
            assertTrue(checked.models.size == 1 && checked.gateway.signer.signingAlgorithm == algorithm && cloud.modelReports == 1)
            client.verify(TestCloud.MODEL, forceRefresh = true)
            assertTrue(cloud.gatewayReports == 2 && cloud.modelReports == 2)
            client.closeAndJoin()
        }
    }

    @Test fun theRepliesBytesAreTheModels() = runBlocking<Unit> {
        val cloud = PostQuantumCloud()
        cloud.reply = """{ "id" : "chat-1", "n" : 1.50 }"""
        val response = PostQuantumWorld(cloud).client().ask()
        assertEquals(cloud.reply, response.text)
        assertTrue(response.headers["X-Receipt-Status"] == "available" && response.headers["Content-Type"] == "application/json")
    }

    @Test fun aReplyWithoutAnIdHasNoReceipt() = runBlocking<Unit> {
        val cloud = PostQuantumCloud()
        cloud.reply = """{"choices":[]}"""
        cloud.events = listOf("""{"choices":[]}""")
        val client = PostQuantumWorld(cloud).client()
        val reply = client.ask()
        assertEquals(200, reply.status)
        assertTrue(client.engine.snapshot.responses.isEmpty())
        val stream = client.chat.completions.stream(TestCloud.MODEL, review)
        stream.collect()
        assertTrue(stream.receiptId.isNullOrEmpty())
        for (bad in listOf("""{"id":5}""", """{"id":"a b"}""", """{"id":".."}""")) {
            cloud.reply = bad
            expectCode(ErrorCode.E2EE_DECRYPTION_FAILED) { client.ask() }
        }
    }

    @Test fun aReplyOfTheWrongShapeIsRefused() = runBlocking<Unit> {
        val cloud = PostQuantumCloud()
        val client = PostQuantumWorld(cloud).client()
        fun events(body: PostQuantumSealed.() -> String): (PostQuantumSealed) -> Response = { stream(it.body()) }
        val cases = mapOf<String, PostQuantumSealed.() -> String>(
            "no event" to { end(0) + done },
            "no end" to { event() + done },
            "no done" to { event() + end(1) },
            "wrong count" to { event() + end(2) + done },
            "out of order" to { event(seq = 1) + end(1) + done },
            "event after end" to { event() + end(1) + event(seq = 1) + done },
            "data after done" to { event() + end(1) + done + done },
            "unfinished record" to { event() + end(1) + "data: [DONE]\n" },
            "error event" to { event() + "event: error\n\n" + end(1) + done },
            "another marker after end" to { event() + end(1) + "data: x\n\n" },
            "end counts more" to { event() + end(2, seq = 1) + done },
            "end says more" to { event() + end(1, payload = """{"chunk_count":1,"x":1}""") + done },
            "abort counts wrong" to { event() + record("encrypted_abort", """{"chunk_count":2,"error":{}}""", E2eeV4.FRAME_KIND_STREAM_ABORT, 1) },
            "unsealed event" to { "data: {\"id\":\"a\"}\n\n" },
            "extra field" to { event(outer = "\"choices\":[],") + end(1) + done },
            "another id" to { event() + event("""{"id":"b"}""", 1) + end(2) + done },
            "outer id differs" to { event(outer = "\"id\":\"b\",") + end(1) + done },
            "outer id on end differs" to { event() + end(1, outer = "\"id\":\"b\",") + done },
            "unusable id" to { event("""{"id":"a b"}""") + end(1) + done },
            "salt changes" to {
                val other = seal("""{"id":"a"}""", E2eeV4.FRAME_KIND_STREAM_EVENT, 1, ByteArray(16) { 1 })
                event() + "data: {\"encrypted_event\":\"$other\"}\n\n" + end(2) + done
            },
        )
        for ((name, body) in cases) {
            cloud.answer = events(body)
            val error = assertFailsWith<NearAIException>(name) { client.ask("chat/completions", streaming) }
            assertEquals(ErrorCode.E2EE_DECRYPTION_FAILED, error.code, name)
        }
        cloud.answer = events {
            event() + record("encrypted_abort", """{"chunk_count":1,"error":{"type":"t","message":"m"}}""", E2eeV4.FRAME_KIND_STREAM_ABORT, 1)
        }
        assertEquals("m", expectCode(ErrorCode.API_STREAM_ABORTED) { client.ask("chat/completions", streaming) }.details["providerMessage"])

        cloud.answer = { Response(it.wholeReply("""{"id":"a"}""", "\"id\":\"b\",")) }
        expectCode(ErrorCode.E2EE_DECRYPTION_FAILED) { client.ask() }
        cloud.answer = { Response(it.wholeReply("""{"id":"a"}""")) }
        expectCode(ErrorCode.E2EE_DECRYPTION_FAILED) { client.ask("chat/completions", streaming) }
        cloud.answer = events { event() + end(1) + done }
        expectCode(ErrorCode.E2EE_DECRYPTION_FAILED) { client.ask() }
        cloud.answer = { Response(it.wholeReply("""{"id":"a"}"""), headers = listOf("Content-Type" to "text/plain")) }
        expectCode(ErrorCode.E2EE_DECRYPTION_FAILED) { client.ask() }

        cloud.answer = events { event(outer = "\"id\":\" \",") + end(1) + done }
        assertEquals(200, client.ask("chat/completions", streaming).status)
    }

    private class Lookup(val name: String, val answers: List<Response>, val code: ErrorCode?, val lookups: Int)

    @Test fun aReceiptIsLookedUpThreeTimesAtMost() = runBlocking<Unit> {
        val unavailable = Response("""{"status":"unavailable"}""")
        val pending = Response("""{"error_code":"pending","message":"Try later"}""")
        val never = listOf("X-Should-Retry" to "false")
        for (row in listOf(
            Lookup("unavailable twice", listOf(unavailable, pending), null, 3),
            Lookup("not there yet", listOf(Response("{}", 404), Response("{}", 503)), null, 3),
            Lookup("never there", listOf(404, 429, 500).map { Response("{}", it) }, ErrorCode.API_COMPLETION_SIGNATURE_UNAVAILABLE, 3),
            Lookup("refused", listOf(Response("{}", 403)), ErrorCode.API_HTTP_STATUS, 1),
            Lookup("told not to", listOf(Response("{}", 429, never)), ErrorCode.API_HTTP_STATUS, 1),
            Lookup("unavailable and told not to", listOf(Response(unavailable.body, headers = never)), ErrorCode.API_COMPLETION_SIGNATURE_UNAVAILABLE, 1),
            Lookup("not a receipt", listOf(Response("{}")), ErrorCode.SIGNATURE_INVALID, 1),
        )) {
            val cloud = PostQuantumCloud()
            val client = PostQuantumWorld(cloud).client()
            client.ask()
            cloud.lookups += row.answers
            if (row.code == null) client.verifyResponse("chat-1") else expectCode(row.code) { client.verifyResponse("chat-1") }
            assertEquals(row.lookups, cloud.requests("/signature/").size, row.name)
            assertTrue(cloud.requests("/signature/").all { it.url.endsWith("?signing_algo=ml-dsa-65") })
        }
    }

    @Test fun aReceiptThatDiffersAnywhereIsRefused() = runBlocking<Unit> {
        val stranger = PostQuantumSigner(SigningAlgorithm.ML_DSA_65)
        for (change in listOf<(Map<String, String>) -> Pair<String, String>>(
            { "signature_kind" to "gateway" },
            { "text" to it.getValue("text") + " " },
            { "signature" to stranger.sign(it.getValue("text")) },
            { "signing_address" to stranger.address },
            { "signing_algo" to "ml-dsa-87" },
        )) {
            val cloud = PostQuantumCloud()
            val client = PostQuantumWorld(cloud).client()
            client.ask()
            cloud.changeReceipt = { it + change(it) }
            expectCode(ErrorCode.SIGNATURE_INVALID) { client.verifyResponse("chat-1") }
        }
    }

    @Test fun aReplicaThatIsGoneIsRetiredAndNotRetriedAlone() = runBlocking<Unit> {
        for ((status, reason) in listOf(409 to "stale_model_key", 429 to "ephemeral_replica_unavailable", 503 to "ephemeral_replica_unavailable")) {
            val cloud = PostQuantumCloud(replicas = replicas(Fault.NONE, Fault.NONE))
            val client = PostQuantumWorld(cloud).client { maxRetries = 3 }
            cloud.failures += gone(status, reason)
            val error = expectCode(ErrorCode.API_HTTP_STATUS) { client.ask() }
            assertEquals(reason, error.details["providerErrorCode"])
            // The model never opened it, so the caller may send it again.
            assertTrue(error.isRetryable)
            assertEquals(1, cloud.requests("/chat/completions").size)
            client.ask()
            client.clearResponseCache()
            assertTrue(cloud.answeredBy == listOf(1) && cloud.modelReports == 1)
            cloud.failures += gone(status, reason)
            expectCode(ErrorCode.API_HTTP_STATUS) { client.ask() }
            client.ask()
            assertTrue(cloud.modelReports == 2 && cloud.gatewayReports == 1)
        }
    }

    @Test fun aCodeUnderTheWrongStatusRetiresNothing() = runBlocking<Unit> {
        for ((status, reason) in listOf(429 to "stale_model_key", 503 to "stale_model_key", 409 to "ephemeral_replica_unavailable")) {
            val cloud = PostQuantumCloud(replicas = replicas(Fault.NONE, Fault.NONE))
            val client = PostQuantumWorld(cloud).client()
            cloud.failures += gone(status, reason)
            assertEquals(status, client.ask().status)
            client.ask()
            assertEquals(listOf(0), cloud.answeredBy.toList())
            // Without a code the status is retried as any other, by the same replica.
            cloud.failures += Response("{}", 503, listOf("retry-after-ms" to "0"))
            assertEquals(200, PostQuantumWorld(cloud).client { maxRetries = 1 }.ask().status)
            assertTrue(cloud.requests("/chat/completions").size == 4 && cloud.answeredBy == listOf(0, 0))
        }
    }

    @Test fun aReplicaRetiredDuringAVerificationStaysRetired() = runBlocking<Unit> {
        for (count in listOf(2, 1)) {
            val cloud = PostQuantumCloud(replicas = replicas(*Array(count) { Fault.NONE }))
            val client = PostQuantumWorld(cloud).client()
            client.ask()
            cloud.duringModelReport = {
                cloud.duringModelReport = null
                cloud.failures += gone(409, "stale_model_key")
                expectCode(ErrorCode.API_HTTP_STATUS) { client.ask() }
            }
            // With no other replica the verification fails, and the next request makes a new one.
            if (count == 2) client.verify(TestCloud.MODEL, forceRefresh = true)
            else expectCode(ErrorCode.API_STALE_MODEL_KEY) { client.verify(TestCloud.MODEL, forceRefresh = true) }
            client.clearResponseCache()
            client.ask()
            assertTrue(cloud.answeredBy == listOf(0, count - 1) && cloud.modelReports == 4 - count)
        }
    }

    @Test fun onlyReportsThatPassAreUsedAndMissingCollateralHidesNoRefusal() = runBlocking<Unit> {
        val good = PostQuantumCloud(replicas = replicas(Fault.WRONG_BINDING, Fault.NONE))
        PostQuantumWorld(good).client().ask()
        assertEquals(listOf(1), good.answeredBy.toList())

        val refused = ErrorCode.BINDING_MODEL_PUBLIC_KEY_MISMATCH
        val missing = ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE
        for ((faults, expected) in listOf(
            replicas(Fault.WRONG_BINDING) to refused,
            replicas(Fault.WRONG_ADDRESS) to refused,
            replicas(Fault.MISSING_COLLATERAL, Fault.MISSING_COLLATERAL) to missing,
            replicas(Fault.MISSING_COLLATERAL, Fault.WRONG_BINDING) to refused,
            replicas(Fault.WRONG_BINDING, Fault.MISSING_COLLATERAL) to refused,
            // A report for another model is neither used nor a refusal.
            replicas(Fault.MISSING_COLLATERAL, Fault.OTHER_MODEL) to missing,
            replicas() to refused,
        )) {
            val cloud = PostQuantumCloud(replicas = faults)
            expectCode(expected) { PostQuantumWorld(cloud).client().ask() }
            assertTrue(cloud.requests("/chat/completions").isEmpty())
        }
    }

    @Test fun theOrderOfTheReplicasIsDrawnOncePerVerification() = runBlocking<Unit> {
        val cloud = PostQuantumCloud(replicas = replicas(Fault.NONE, Fault.NONE, Fault.NONE))
        val client = PostQuantumWorld(cloud).client(choose = { it - 1 })
        client.ask()
        client.clearResponseCache()
        client.ask()
        assertEquals(listOf(2, 2), cloud.answeredBy.toList())
    }

    @Test fun settingsAboutTheModelAreMetOrNothingIsSent() = runBlocking<Unit> {
        for (setting in listOf<InferenceConfig.() -> Unit>(
            { requireGpuEvidence = true }, { modelDeploymentVerifier = DeploymentVerifier { throw NearAIException(ErrorCode.API_INVALID_INPUT) } },
            { deploymentPolicy = { _, _ -> } }, { modelAcceptedTcbStatuses = listOf(TcbStatus.UP_TO_DATE) },
        )) {
            // Without encryption no model report is verified, so none of these could be met.
            val plain = PostQuantumCloud()
            expectCode(ErrorCode.POLICY_MODEL_ATTESTATION_REQUIRED) { PostQuantumWorld(plain).client(e2ee = false, change = setting).ask() }
            assertTrue(plain.requests("/chat/completions").isEmpty())
        }
        val cloud = PostQuantumCloud()
        val error = expectCode(ErrorCode.BINDING_MODEL_PUBLIC_KEY_MISMATCH) { PostQuantumWorld(cloud).client { requireGpuEvidence = true }.ask() }
        assertEquals(ErrorCode.POLICY_GPU_EVIDENCE_REQUIRED, (error.cause as? NearAIException)?.code)
        assertTrue(cloud.requests("/chat/completions").isEmpty())
    }

    @Test fun withoutEncryptionTheGatewayAloneIsVerifiedAndSigns() = runBlocking<Unit> {
        val cloud = PostQuantumCloud()
        val client = PostQuantumWorld(cloud).client(e2ee = false)
        assertEquals(200, client.ask().status)
        val verified = client.verifyResponse("chat-1")
        assertTrue(verified.signatureKind == SignatureKind.GATEWAY && verified.attestation.signer.signingAlgorithm == SigningAlgorithm.ML_DSA_65)
        assertTrue(cloud.modelReports == 0 && cloud.requests("/model/").isEmpty())
        val sent = cloud.requests("/chat/completions")[0]
        assertTrue(sent.headers["X-Signing-Algo"] == "ml-dsa-65" && sent.headers["X-Model-Pub-Key"] == null && sent.headers["X-No-Aliasing"] == "true")

        for (endpoint in listOf("rerank", "score", "completions")) {
            val other = PostQuantumWorld().client(e2ee = false)
            other.ask(endpoint)
            assertEquals(SignatureKind.GATEWAY, other.verifyResponse(if (endpoint == "completions") "chat-1" else "header-1").signatureKind, endpoint)
            // Not offered with a classical algorithm.
            expectCode(ErrorCode.API_INVALID_INPUT) { ClientWorld().client().ask(endpoint) }
        }
        val sealed = PostQuantumWorld().client()
        for (endpoint in listOf("completions", "responses", "messages")) expectCode(ErrorCode.API_INVALID_INPUT) { sealed.ask(endpoint) }
        for (endpoint in listOf("rerank", "score")) {
            val otherCloud = PostQuantumCloud()
            val other = PostQuantumWorld(otherCloud).client()
            other.ask(endpoint)
            assertEquals(SignatureKind.PROVIDER_TEE, other.verifyResponse("chat-1").signatureKind, endpoint)
            assertTrue(otherCloud.requests("/$endpoint").size == 1 && otherCloud.requests("/signature/").size == 1, endpoint)
        }
        val asked = cloud.seen.size
        expectCode(ErrorCode.API_INVALID_INPUT) { client.ask("chat/completions?x=1") }
        val questions = mapOf("q" to SystemOneDecisionQuestion.Noul(JsonNode.of("Is this a greeting?")))
        expectCode(ErrorCode.API_INVALID_INPUT) { client.systemOne(TestCloud.MODEL, JsonNode.of("x"), questions) }
        assertEquals(asked, cloud.seen.size)
        cloud.failures += Response("{}")
        expectCode(ErrorCode.API_INVALID_RESPONSE) { client.ask("rerank") }
        for (body in listOf("", "data: {\"id\":\"s\"}\n\n")) {
            cloud.failures += Response(body, headers = listOf("Content-Type" to "text/event-stream", "Inference-Id" to "h"))
            expectCode(ErrorCode.API_INVALID_RESPONSE) { client.ask("score") }
        }
    }

    @Test fun theGatewaySignsResponsesAndMessages() = runBlocking<Unit> {
        for (algorithm in algorithms) {
            val cloud = PostQuantumCloud(algorithm)
            cloud.reply = """{"id":"resp-1","type":"message"}"""
            val client = PostQuantumWorld(cloud).client(e2ee = false)
            val response = client.responses.create(TestCloud.MODEL, JsonNode.of("hi"))
            assertEquals(SignatureKind.GATEWAY, client.verifyResponse(response).signatureKind)
            client.clearResponseCache()
            assertEquals(200, client.ask("messages").status)
            assertEquals(SignatureKind.GATEWAY, client.verifyResponse("resp-1").signatureKind)
            assertEquals(200, client.ask("messages", streaming).status)
            assertEquals(algorithm, client.verifyResponse("msg-2").signature.signer.signingAlgorithm)
            assertTrue(cloud.requests("/messages").all { it.headers["X-Signing-Algo"] == algorithm.wireName })
        }
    }

    @Test fun onlyACompleteStreamHasAReceipt() = runBlocking<Unit> {
        for (algorithm in algorithms) {
            val cloud = PostQuantumCloud(algorithm)
            val client = PostQuantumWorld(cloud).client()
            cloud.answer = { stream(it.streamReply(listOf("""{"id":"chat-2"}""")).dropLast(done.length)) }
            expectCode(ErrorCode.E2EE_DECRYPTION_FAILED) { client.chat.completions.stream(TestCloud.MODEL, review).collect() }
            expectCode(ErrorCode.API_COMPLETION_NOT_FOUND) { client.verifyResponse("chat-2") }
            assertTrue(cloud.requests("/signature/").isEmpty())

            cloud.answer = null
            val whole = client.chat.completions.stream(TestCloud.MODEL, review)
            whole.collect()
            assertEquals("chat-2", client.verifyResponse(whole).id)
            assertEquals(1, cloud.requests("/signature/").size)
        }
    }

    @Test fun aPreparedRequestOpensItsStream() = runBlocking<Unit> {
        for (algorithm in algorithms) {
            val cloud = PostQuantumCloud(algorithm)
            val key = PostQuantumWorld(cloud).client().verify(TestCloud.MODEL).models[0].e2eeModelKey()
            val prepared = PreparedE2eeChatRequest.prepare(inferenceRequest(body = streaming), key)
            val wire = cloud.replicas[0].open(prepared.request.body!!, "/v1/chat/completions").streamReply(listOf("""{"delta":"金","id":"r.1"}"""))
            for (chunk in listOf(Int.MAX_VALUE, 1, 7)) {
                assertEquals("data: {\"delta\":\"金\",\"id\":\"r.1\"}\n\n$done", String(prepared.decryptSseAll(wire.toByteArray(), chunk)))
            }
            expectCode(ErrorCode.E2EE_DECRYPTION_FAILED) { prepared.decryptSseAll(wire.dropLast(done.length).toByteArray()) }
        }
    }

    @Test fun aGatewayThatAnswersWithAnotherAlgorithmIsRefused() = runBlocking<Unit> {
        val cloud = PostQuantumCloud(SigningAlgorithm.ML_DSA_87)
        val client = PostQuantumWorld(cloud).client { signingAlgorithm = SigningAlgorithm.ML_DSA_65 }
        expectCode(ErrorCode.SIGNATURE_SIGNER_MISMATCH) { client.ask() }
        assertEquals(0, cloud.modelReports)
    }

    @Test fun aChangedTlsKeyEndsTheGatewaySession() = runBlocking<Unit> {
        for (call in listOf<suspend (InferenceClient) -> Unit>({ it.ask() }, { it.verify("another") })) {
            val cloud = PostQuantumCloud()
            val client = PostQuantumWorld(cloud).client()
            client.ask()
            cloud.spki = ByteArray(32) { 0x11 }
            expectCode(ErrorCode.BINDING_SPKI_FINGERPRINT_MISMATCH) { call(client) }
            client.clearResponseCache()
            call(client)
            assertEquals(2, cloud.gatewayReports)
        }
    }

    @Test fun modelEvidenceAgesFromTheRequestForIt() = runBlocking<Unit> {
        val cloud = PostQuantumCloud()
        val world = PostQuantumWorld(cloud)
        val client = world.client { attestationTtl = 100.seconds }
        client.verify(TestCloud.MODEL)
        cloud.duringModelReport = {
            cloud.duringModelReport = null
            world.clock.advance(60.seconds)
        }
        client.verify("another")
        world.clock.advance(50.seconds)
        client.verify("another")
        assertEquals(3, cloud.modelReports)
    }

    @Test fun withoutTlsBindingOrATimeToLiveEveryRequestIsVerified() = runBlocking<Unit> {
        for ((binding, ttl, models) in listOf(Triple(false, 600.seconds, 1), Triple(true, Duration.ZERO, 2))) {
            val cloud = PostQuantumCloud()
            val client = PostQuantumWorld(cloud).client {
                tlsBinding = binding
                attestationTtl = ttl
            }
            client.ask()
            client.clearResponseCache()
            client.ask()
            assertTrue(cloud.gatewayReports == 2 && cloud.modelReports == models)
            assertEquals(binding, cloud.requests("/chat/completions")[0].pinnedSpkiSha256 != null)
        }
    }

    @Test fun theFetchCallsKeepToTheAlgorithmAsked() = runBlocking<Unit> {
        val world = PostQuantumWorld(PostQuantumCloud(SigningAlgorithm.ML_DSA_87))
        val api = AttestationClient("test", TestCloud.BASE, environment = world.environment)
        expectCode(ErrorCode.SIGNATURE_SIGNER_MISMATCH) { api.fetchGatewayAttestation(signingAlgorithm = SigningAlgorithm.ML_DSA_65) }
        val fetched = api.fetchGatewayAttestation(signingAlgorithm = SigningAlgorithm.ML_DSA_87, tlsBinding = false)
        assertNull(fetched.clientBinding.spkiFingerprint)
        val models = api.fetchModelAttestations("m", signingAlgorithm = SigningAlgorithm.ML_DSA_87)
        assertTrue(models.clientBinding.keyMode == E2eeKeyMode.EPHEMERAL && models.clientBinding.signingAlgorithm == SigningAlgorithm.ML_DSA_87)
    }

    @Test fun atMostThirtyTwoModelsAreKept() = runBlocking<Unit> {
        val cloud = PostQuantumCloud()
        val engine = PostQuantumWorld(cloud).engine()
        for (i in 0 until 33) engine.verify("m$i", forceRefresh = false)
        assertTrue(synchronized(engine.lock) { engine.evidence.size } == 32 && cloud.modelReports == 33)
        engine.close()
        assertTrue(engine.evidence.isEmpty())
    }

    @Test fun aSecondStreamCannotTakeAnIdThatIsBeingRead() = runBlocking<Unit> {
        val cloud = PostQuantumCloud()
        val client = PostQuantumWorld(cloud).client()
        val first = client.stream(inferenceRequest(body = streaming))
        val reading = first.body.buffer(Channel.RENDEZVOUS).produceIn(this)
        assertTrue(reading.receive().isNotEmpty())
        var delivered = 0
        expectCode(ErrorCode.API_DUPLICATE_COMPLETION_ID) { client.chat.completions.stream(TestCloud.MODEL, review).collect { delivered++ } }
        cloud.reply = """{"id":"chat-2"}"""
        expectCode(ErrorCode.API_DUPLICATE_COMPLETION_ID) { client.ask() }
        for (record in reading) assertTrue(record.isNotEmpty())
        assertEquals(SignatureKind.PROVIDER_TEE, client.verifyResponse("chat-2").signatureKind)
        expectCode(ErrorCode.API_DUPLICATE_COMPLETION_ID) { client.chat.completions.stream(TestCloud.MODEL, review).collect { delivered++ } }
        assertEquals(0, delivered)
        client.clearResponseCache()
        val dropped = client.stream(inferenceRequest(body = streaming))
        dropped.body.first()
        dropped.close()
        assertTrue(synchronized(client.engine.lock) { client.engine.reserved.isEmpty() })
        client.ask("chat/completions", streaming)
        assertTrue(synchronized(client.engine.lock) { client.engine.reserved.isEmpty() })
    }

    @Test fun aRequestThatCannotBeSealedIsNotSent() = runBlocking<Unit> {
        val cloud = PostQuantumCloud()
        val client = PostQuantumWorld(cloud).client()
        for (body in listOf("""{"model":" "}""", """{"model":"canonical/model","stream":1}""", """{"model":"canonical/model","stream":null}""")) {
            expectCode(ErrorCode.API_INVALID_INPUT) { client.ask("chat/completions", body) }
        }
        expectCode(ErrorCode.API_INVALID_INPUT) { client.ask("rerank", """{"model":"canonical/model","stream":false}""") }
        assertTrue(cloud.seen.isEmpty())
    }

    @Test fun aPreparedRequestVerifiesItsOwnReceipt() = runBlocking<Unit> {
        val cloud = PostQuantumCloud()
        val attestation = PostQuantumWorld(cloud).client().verify(TestCloud.MODEL).models[0]
        val key = attestation.e2eeModelKey()
        assertEquals(2432, key.encryptionPublicKey?.length)
        val request = inferenceRequest()
        val prepared = PreparedE2eeChatRequest.prepare(request, key)
        assertContains(prepared.toString(), "ml-dsa-65")
        val body = prepared.request.body!!
        val sealed = cloud.replicas[0].open(body, "/v1/chat/completions")
        assertContentEquals(request.body, sealed.inner)
        val wire = sealed.wholeReply("""{"id":"chat-1"}""").toByteArray()
        assertEquals("""{"id":"chat-1"}""", String(prepared.decryptJson(wire)))
        val receipt = sealed.receipt(cloud.replicas[0].signer, wire)
        fun signature(signer: SigningIdentity = attestation.signer) =
            CompletionSignature(SignatureKind.PROVIDER_TEE, receipt.getValue("text"), receipt.getValue("signature"), signer)
        val context = prepared.responseContext!!
        attestation.verifyModelResponse(body, wire, signature(), context)
        // The frame counter ends before its 32 bits do.
        for ((seq, opens) in listOf(0xffff_fffeL to true, 0xffff_ffffL to false)) {
            val outer = JsonValue.Obj(linkedMapOf("encrypted_response" to JsonValue.Str(sealed.seal("{}", E2eeV4.FRAME_KIND_RESPONSE, seq))))
            val opened = runCatching { prepared.postQuantum!!.open(outer, E2eeV4.FRAME_KIND_RESPONSE, seq, PostQuantumExchange.Salt()) }
            assertEquals(opens, opened.isSuccess)
        }

        fun refused(code: ErrorCode, context: ModelResponseContext?, response: ByteArray = wire) =
            assertCode(code) { attestation.verifyModelResponse(body, response, signature(), context) }
        refused(ErrorCode.INPUT_INVALID, null)
        refused(ErrorCode.INPUT_INVALID, ModelResponseContext(context.endpointPath, byteArrayOf(1)))
        refused(ErrorCode.INPUT_INVALID, ModelResponseContext("/chat/completions", context.requestNonce))
        refused(ErrorCode.SIGNATURE_PAYLOAD_MISMATCH, ModelResponseContext("/v1/rerank", context.requestNonce))
        refused(ErrorCode.SIGNATURE_PAYLOAD_MISMATCH, context, wire + 0x20)
        val digest = ByteArray(32) { 1 }
        assertCode(ErrorCode.INPUT_INVALID) { attestation.verifyModelResponseDigests(TestCloud.MODEL, digest, digest, signature()) }

        // The other protocol version and a key without its pair seal nothing.
        assertCode(ErrorCode.API_INVALID_INPUT) { PreparedE2eeChatRequest.prepare(request, key, E2eeVersion.V3) }
        assertCode(ErrorCode.API_INVALID_INPUT) { PreparedE2eeChatRequest.prepare(request, E2eeModelKey.of(SigningAlgorithm.ML_DSA_65, key.publicKey)) }
        // A receipt of the other algorithm never passes as this signer's.
        val other = SigningIdentity(SigningAlgorithm.ED25519, "a".repeat(64))
        assertCode(ErrorCode.SIGNATURE_SIGNER_MISMATCH) { attestation.verifyModelResponse(body, wire, signature(other), context) }
        assertNotNull(Hex.decode(attestation.modelKeyId!!))
    }
}
