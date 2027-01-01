package ai.near.inference

import ai.near.inference.crypto.Entropy
import ai.near.inference.crypto.Hex
import ai.near.inference.json.GoJson
import ai.near.inference.json.JsonValue
import kotlin.test.*
import kotlinx.serialization.json.*

class E2eeV4Test {
    private val fixture = TestFiles.json("test-fixtures/e2ee-v4.json").jsonObject
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun JsonObject.hex(name: String) = Hex.decode(text(name))!!
    private fun JsonObject.goJson(name: String) = json(getValue(name).toString())
    private val chat = "/v1/chat/completions"
    private fun suites() = listOf("ecdsa", "ed25519").map { fixture.getValue("suites").jsonObject.getValue(it).jsonObject }

    @Test fun padmeAndFraming() {
        val cases = fixture.getValue("padme_cases").jsonArray
        assertEquals(16, cases.size)
        for (case in cases) {
            val c = case.jsonObject
            val input = c.getValue("input").jsonPrimitive.int
            assertEquals(c.getValue("padme").jsonPrimitive.int, E2eeV4.padmeLen(input))
            assertEquals(c.getValue("req_padded").jsonPrimitive.int, E2eeV4.paddedFrameLen(input, E2eeV4.REQUEST_MIN_PAD_BLOCK))
            assertEquals(c.getValue("resp_padded").jsonPrimitive.int, E2eeV4.paddedFrameLen(input, E2eeV4.RESPONSE_MIN_PAD_BLOCK))
        }
        val request = E2eeV4.encodeRequestFrame(1700000000, ByteArray(16) { 0xaa.toByte() }, """{"model":"m"}""".toByteArray())
        assertEquals(256, request.size)
        val decoded = ModelSide.decodeRequestFrame(request)
        assertEquals(1700000000, decoded.unixSeconds)
        assertContentEquals("""{"model":"m"}""".toByteArray(), decoded.inner)
        val response = ModelSide.encodeResponseFrame("{}".toByteArray())
        assertContentEquals("{}".toByteArray(), E2eeV4.decodeResponseFrame(response))
        for (bad in listOf(
            response.copyOf().also { it[it.size - 1] = 1 },
            response + 0,
            response.copyOf(response.size - 1),
            response.copyOf(3),
            ByteArray(64),
            ByteArray(64).also { it[3] = 61 },
            ByteArray(64).also { it[0] = 0x80.toByte() },
            ByteArray(128).also { it[3] = 2 },
        )) {
            assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { E2eeV4.decodeResponseFrame(bad) }
        }
    }

    @Test fun anAllZeroX25519SharedSecretIsRefused() {
        val ed = fixture.getValue("suites").jsonObject.getValue("ed25519").jsonObject
        val modelKey = ModelSide.key(SigningAlgorithm.ED25519, ed.text("model_private_key_hex"), ed.text("model_public_key_hex"))
        val bad = fixture.text("non_contributory_x25519_pub_hex") + "01".repeat(24) + "02".repeat(16)
        assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { E2eeCipher.decrypt(bad, modelKey, null) }
    }

    @Test fun sharedVectors() {
        for (suite in suites()) {
            val algo = SigningAlgorithm.fromWireName(suite.text("signing_algo"))!!
            val modelKey = ModelSide.key(algo, suite.text("model_private_key_hex"), suite.text("model_public_key_hex"))
            val client = suite.text("client_public_key_header_hex")
            val endpoint = suite.text("endpoint_path")
            val nonce = suite.hex("request_nonce_hex")
            val salt = suite.hex("response_salt_hex")
            assertContentEquals(suite.hex("canonical_reply_public_key_hex"), E2eeCipher.canonicalReplyKey(algo, client).second)
            assertEquals(suite.getValue("suite_id").jsonPrimitive.int, E2eeCipher.canonicalReplyKey(algo, client).first.toInt())
            val request = suite.getValue("request").jsonObject
            val aad = E2eeV4.requestAad(algo, client, endpoint, suite.text("model"), request.getValue("stream").jsonPrimitive.boolean)
            assertEquals(request.text("aad_hex"), Hex.encode(aad))
            val opened = E2eeCipher.decrypt(request.text("ciphertext_hex"), modelKey, aad)
            assertEquals(request.text("shared_secret_hex"), Hex.encode(opened.sharedSecret))
            val frame = ModelSide.decodeRequestFrame(opened.plaintext)
            assertEquals(suite.getValue("unix_secs").jsonPrimitive.long, frame.unixSeconds)
            assertContentEquals(nonce, frame.nonce)
            assertEquals(request.goJson("inner_json"), GoJson.parseObject(frame.inner))
            val jr = suite.getValue("json_response").jsonObject
            fun kind(f: JsonObject) = f.getValue("frame_kind").jsonPrimitive.int.toByte()
            fun seq(f: JsonObject) = f.getValue("chunk_seq").jsonPrimitive.long
            fun final(f: JsonObject) = f.getValue("is_final").jsonPrimitive.boolean
            assertEquals(jr.text("response_key_hex"), Hex.encode(E2eeV4.deriveResponseKey(opened.sharedSecret, salt, algo, client, nonce)))
            assertEquals(jr.text("aad_hex"), Hex.encode(E2eeV4.responseAad(algo, client, nonce, salt, endpoint, false, kind(jr), seq(jr), final(jr))))
            val payload = E2eeV4.decryptPayload(jr.text("ciphertext_hex"), algo, client, opened.sharedSecret, nonce, endpoint, false, kind(jr), seq(jr), final(jr), null)
            assertContentEquals(salt, payload.salt)
            assertEquals(jr.goJson("plaintext"), payload.body)
            fun refused(
                endpointPath: String = endpoint, stream: Boolean = false, frameKind: Byte = kind(jr), chunkSeq: Long = seq(jr), isFinal: Boolean = final(jr),
                reply: String = client, shared: ByteArray = opened.sharedSecret, requestNonce: ByteArray = nonce, expectedSalt: ByteArray? = null,
            ) = assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) {
                E2eeV4.decryptPayload(jr.text("ciphertext_hex"), algo, reply, shared, requestNonce, endpointPath, stream, frameKind, chunkSeq, isFinal, expectedSalt)
            }
            refused(endpointPath = "/v1/embeddings")
            refused(stream = true)
            refused(frameKind = E2eeV4.FRAME_KIND_STREAM_EVENT)
            refused(chunkSeq = 1)
            refused(isFinal = false)
            refused(reply = suite.text("model_public_key_hex"))
            refused(shared = opened.sharedSecret.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() })
            refused(requestNonce = nonce.copyOf().also { it[15] = (it[15].toInt() xor 1).toByte() })
            refused(expectedSalt = salt.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() })
            val streamRequest = suite.getValue("stream_request").jsonObject
            val streamAad = E2eeV4.requestAad(algo, client, endpoint, suite.text("model"), true)
            assertEquals(streamRequest.text("aad_hex"), Hex.encode(streamAad))
            val streamOpened = E2eeCipher.decrypt(streamRequest.text("ciphertext_hex"), modelKey, streamAad)
            assertEquals(streamRequest.text("shared_secret_hex"), Hex.encode(streamOpened.sharedSecret))
            val sse = suite.getValue("sse").jsonObject
            assertEquals(sse.text("response_key_hex"), Hex.encode(E2eeV4.deriveResponseKey(streamOpened.sharedSecret, salt, algo, client, nonce)))
            val frames = sse.getValue("events").jsonArray.map { it.jsonObject } + sse.getValue("end").jsonObject + sse.getValue("abort").jsonObject
            assertEquals(4, frames.size)
            for (f in frames) {
                assertEquals(f.text("aad_hex"), Hex.encode(E2eeV4.responseAad(algo, client, nonce, salt, endpoint, true, kind(f), seq(f), final(f))))
                val got = E2eeV4.decryptPayload(f.text("ciphertext_hex"), algo, client, streamOpened.sharedSecret, nonce, endpoint, true, kind(f), seq(f), final(f), salt)
                assertEquals(f.goJson("plaintext"), got.body)
            }
        }
    }

    private class Exchange(val prepared: PreparedE2eeChatRequest, val reply: String, val shared: ByteArray, val nonce: ByteArray)

    private fun exchange(algo: SigningAlgorithm, model: E2eeKey, body: String, url: String = "https://example.test$chat", endpointPath: String? = null, stream: Boolean): Exchange {
        val key = E2eeModelKey.of(algo, model.public)
        val prepared = if (endpointPath != null) {
            PreparedE2eeChatRequest.prepareV4(chatRequest(body, url), key, endpointPath, clock = ClockAt(1796050000))
        } else {
            PreparedE2eeChatRequest.prepare(chatRequest(body, url), key, clock = ClockAt(1796050000))
        }
        val wire = GoJson.parseObject(prepared.request.body!!)!!
        val reply = prepared.request.headers["X-Client-Pub-Key"]!!
        val opened = E2eeCipher.decrypt(wire["encrypted_request"]!!.stringOrNull!!, model, E2eeV4.requestAad(algo, reply, chat, "test-model", stream))
        val frame = ModelSide.decodeRequestFrame(opened.plaintext)
        assertEquals(1796050000, frame.unixSeconds)
        assertContentEquals(body.toByteArray(), frame.inner)
        return Exchange(prepared, reply, opened.sharedSecret, frame.nonce)
    }

    @Test fun jsonRoundTripAndMaliciousResponses() {
        for (algo in listOf(SigningAlgorithm.ED25519, SigningAlgorithm.ECDSA)) {
            val model = E2eeKey.generate(algo, Entropy.system)
            val body = """{"model":"test-model","stream":null,"messages":[{"role":"user","content":"secret"}]}"""
            val x = exchange(algo, model, body, "https://example.test/api$chat", "/api$chat", stream = false)
            val wire = GoJson.parseObject(x.prepared.request.body!!)!!
            assertEquals(setOf("encrypted_request", "model", "stream"), wire.fields.keys)
            assertEquals(JsonValue.Bool(false), wire["stream"])
            assertFalse(String(x.prepared.request.body!!).contains("secret"))
            val h = x.prepared.request.headers
            assertEquals("4", h["X-Encryption-Version"])
            assertNull(h["X-Encrypt-All-Fields"])
            assertNull(h["X-Key-Mode"])
            assertEquals("true", h["X-No-Aliasing"])
            assertEquals(model.public, h["X-Model-Pub-Key"])
            val salt = Entropy.system.bytes(16)
            val inner = """{"id":"chatcmpl-real","object":"chat.completion","model":"test-model","choices":[{"index":0,"message":{"role":"assistant","content":"ok"}}]}"""
            fun seal(payload: String, kind: Byte = E2eeV4.FRAME_KIND_RESPONSE, seq: Long = 0, final: Boolean = true, stream: Boolean = false, endpoint: String = chat, s: ByteArray = salt) =
                ModelSide.seal(payload, algo, x.reply, x.shared, x.nonce, s, endpoint, stream, kind, seq, final)
            val enc = seal(inner)
            val plain = GoJson.parseObject(x.prepared.decryptJson("""{"id":"chatcmpl-real","model":"outer-model-override","encrypted_response":"$enc"}""".toByteArray()))!!
            assertEquals(json(inner), plain, "outer metadata must not reach the decrypted JSON")
            x.prepared.decryptJson("""{"encrypted_response":"$enc"}""".toByteArray())
            x.prepared.decryptJson("""{"id":null,"created":1700000000,"usage":{},"object":"x","service_tier":null,"encrypted_response":"$enc"}""".toByteArray())
            for (bad in listOf(
                """{"encrypted_response":"$enc","choices":[]}""",
                """{"choices":[{"index":0,"message":{"content":"forged"}}]}""",
                """{"encrypted_response":"$enc","error":{"message":"forged"}}""",
                """{"id":"chatcmpl-real"}""",
                """{"id":"tampered-outer","encrypted_response":"$enc"}""",
                """{"untrusted_extra":"evil","encrypted_response":"$enc"}""",
                """{"id":"","encrypted_response":"$enc"}""",
                """{"id":5,"encrypted_response":"$enc"}""",
                """{"created":1.5,"encrypted_response":"$enc"}""",
                """{"created":"now","encrypted_response":"$enc"}""",
                """{"usage":[],"encrypted_response":"$enc"}""",
                """{"model":5,"encrypted_response":"$enc"}""",
                """{"encrypted_response":""}""",
                """{"encrypted_response":null}""",
                """{"encrypted_response":["$enc"]}""",
                """{"encrypted_response":"${enc.dropLast(2)}"}""",
                """{"encrypted_response":"${enc}00"}""",
                """{"encrypted_response":"zz"}""",
                """{"encrypted_event":"$enc"}""",
                """{"encrypted_response":"${seal(inner, kind = E2eeV4.FRAME_KIND_STREAM_EVENT)}"}""",
                """{"encrypted_response":"${seal(inner, seq = 1)}"}""",
                """{"encrypted_response":"${seal(inner, final = false)}"}""",
                """{"encrypted_response":"${seal(inner, stream = true)}"}""",
                """{"encrypted_response":"${seal(inner, endpoint = "/v1/embeddings")}"}""",
                """{"id":"chatcmpl-real","encrypted_response":"${seal("""{"object":"chat.completion"}""")}"}""",
            )) {
                assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { x.prepared.decryptJson(bad.toByteArray()) }
            }
            for (frame in listOf(
                ModelSide.encodeResponseFrame("[]".toByteArray()), ModelSide.encodeResponseFrame("{}x".toByteArray()),
                ModelSide.encodeResponseFrame(byteArrayOf('{'.code.toByte(), '"'.code.toByte(), 0xff.toByte(), '"'.code.toByte(), ':'.code.toByte(), '1'.code.toByte(), '}'.code.toByte())),
                ModelSide.encodeResponseFrame("{}".toByteArray()) + 0, ModelSide.encodeResponseFrame("{}".toByteArray()).also { it[63] = 1 },
                "{}".toByteArray(), ByteArray(0),
            )) {
                val sealed = ModelSide.sealFrame(frame, algo, x.reply, x.shared, x.nonce, salt, chat, false, E2eeV4.FRAME_KIND_RESPONSE, 0, true)
                assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { x.prepared.decryptJson("""{"encrypted_response":"$sealed"}""".toByteArray()) }
            }
            val other = exchange(algo, model, body, stream = false)
            assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { other.prepared.decryptJson("""{"encrypted_response":"$enc"}""".toByteArray()) }
            assertCode(ErrorCode.API_INVALID_RESPONSE) { x.prepared.decryptJson("[]".toByteArray()) }
            assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { x.prepared.decryptSseAll("data: [DONE]\n\n".toByteArray()) }
        }
    }

    @Test fun sseRoundTripAndMaliciousStreams() {
        for (algo in listOf(SigningAlgorithm.ED25519, SigningAlgorithm.ECDSA)) {
            val model = E2eeKey.generate(algo, Entropy.system)
            val x = exchange(algo, model, """{"model":"test-model","stream":true,"messages":[{"role":"user","content":"hi"}]}""", stream = true)
            assertEquals(JsonValue.Bool(true), GoJson.parseObject(x.prepared.request.body!!)!!["stream"])
            assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { x.prepared.decryptJson("""{"encrypted_response":"00"}""".toByteArray()) }
            val salt = Entropy.system.bytes(16)
            fun seal(payload: String, kind: Byte, seq: Long, final: Boolean, s: ByteArray = salt) =
                ModelSide.seal(payload, algo, x.reply, x.shared, x.nonce, s, chat, true, kind, seq, final)
            val event = E2eeV4.FRAME_KIND_STREAM_EVENT
            val end = E2eeV4.FRAME_KIND_STREAM_END
            val abort = E2eeV4.FRAME_KIND_STREAM_ABORT
            val ev0 = seal("""{"id":"c1","object":"chat.completion.chunk","choices":[{"index":0,"delta":{"content":"Hi"}}]}""", event, 0, false)
            val ev1 = seal("""{"id":"c1","object":"chat.completion.chunk","choices":[{"index":0,"delta":{"content":" there"}}]}""", event, 1, false)
            val end1 = seal("""{"chunk_count":1}""", end, 1, true)
            val end2 = seal("""{"chunk_count":2}""", end, 2, true)
            fun data(body: String) = "data: $body\n\n"
            val done = "data: [DONE]\n\n"
            val full = ": keep-alive\n\n" + data("""{"id":"c1","model":"outer-model","encrypted_event":"$ev0"}""") + data("""{"id":"c1","encrypted_end":"$end1"}""") + done
            for (chunk in listOf(Int.MAX_VALUE, 1, 5, 64)) {
                val text = String(x.prepared.decryptSseAll(full.toByteArray(), chunk))
                assertEquals("data: " + """{"choices":[{"delta":{"content":"Hi"},"index":0}],"id":"c1","object":"chat.completion.chunk"}""" + "\n\n" + done, text)
            }
            val two = "\uFEFF" + (data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_event":"$ev1"}""") + data("""{"encrypted_end":"$end2"}""") + done).replace("\n", "\r\n") + " \r\n\u00a0\u2028"
            for (chunk in listOf(Int.MAX_VALUE, 1, 3)) {
                val text = String(x.prepared.decryptSseAll(two.toByteArray(), chunk))
                assertTrue(text.contains("\"content\":\"Hi\"") && text.contains("\"content\":\" there\"") && text.endsWith(done), text)
            }
            val wrongCountEnd = seal("""{"chunk_count":99}""", end, 1, true)
            val incompleteAbort = seal("""{"chunk_count":1,"error":{"message":"boom","type":"upstream_error"}}""", abort, 1, true)
            val otherSalt = Entropy.system.bytes(16)
            val splicedEnd = seal("""{"chunk_count":1}""", end, 1, true, otherSalt)
            val otherId = seal("""{"id":"c2","choices":[]}""", event, 1, false)
            val emptyId = seal("""{"id":"","choices":[]}""", event, 0, false)
            val numericId = seal("""{"id":7,"choices":[]}""", event, 0, false)
            val bad = listOf(
                data("""{"encrypted_event":"$ev0"}""") + done,
                data("""{"encrypted_event":"$ev0"}"""),
                data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_end":"$end1"}"""),
                data("""{"id":"outer-tamper","encrypted_event":"$ev0"}""") + data("""{"encrypted_end":"$end1"}""") + done,
                data("""{"encrypted_event":"$ev0","untrusted_extra":1}""") + data("""{"encrypted_end":"$end1"}""") + done,
                data("""{"encrypted_event":"$ev0"}""") + "event: error\n" + data("""{"error":{"message":"forged"}}"""),
                data("""{"encrypted_event":"$ev0"}""") + data("""{"error":{"message":"forged"}}"""),
                data("""{"encrypted_event":"$ev0","choices":[]}""") + data("""{"encrypted_end":"$end1"}""") + done,
                data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_end":"$wrongCountEnd"}""") + done,
                data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_abort":"$incompleteAbort"}""") + done,
                data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_end":"$splicedEnd"}""") + done,
                data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_end":"$end1"}""") + done + "trailing garbage",
                data("""{"encrypted_event":"$ev1"}""") + data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_end":"$end2"}""") + done,
                data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_end":"$end2"}""") + done,
                data("""{"encrypted_event":"$ev1"}""") + data("""{"encrypted_end":"$end2"}""") + done,
                data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_end":"$end2"}""") + done,
                data("""{"encrypted_end":"$ev0"}""") + done,
                data("""{"encrypted_event":"$end1"}""") + done,
                data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_end":"$end1"}""") + data("""{"encrypted_end":"$end1"}""") + done,
                data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_end":"$end1"}""") + data("""{"encrypted_event":"$ev1"}""") + done,
                data("""{"encrypted_event":"$ev0","encrypted_end":"$end1"}""") + done,
                data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_event":"$otherId"}""") + data("""{"encrypted_end":"$end2"}""") + done,
                data("""{"encrypted_event":"$emptyId"}""") + data("""{"encrypted_end":"$end1"}""") + done,
                data("""{"encrypted_event":"$numericId"}""") + data("""{"encrypted_end":"$end1"}""") + done,
                data("""{"encrypted_event":""}""") + done,
                data("""{"encrypted_event":null}""") + done,
                data("""{}""") + done,
                data("""[]""") + done,
                data("""not json""") + done,
                "data\n\n" + done,
                done,
                "",
                ": only a comment\n\n",
                data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_end":"$end1"}""") + done + done,
                data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_end":"$end1"}""") + done + "\u200b",
                data("""{"id":"other","encrypted_event":"$ev0"}""") + data("""{"encrypted_end":"$end1"}""") + done,
                data("""{"encrypted_event":"$ev0"}""") + data("""{"id":"other","encrypted_end":"$end1"}""") + done,
            )
            bad.forEachIndexed { i, sse ->
                for (chunk in listOf(Int.MAX_VALUE, 1)) {
                    val e = kotlin.runCatching { x.prepared.decryptSseAll(sse.toByteArray(), chunk) }.exceptionOrNull()
                    assertEquals(ErrorCode.E2EE_DECRYPTION_FAILED, (e as? ai.near.inference.NearAIException)?.code, "stream $i: $sse")
                }
            }
            assertCode(ErrorCode.API_INVALID_RESPONSE) { x.prepared.decryptSseAll(byteArrayOf(0xff.toByte(), '\n'.code.toByte(), '\n'.code.toByte())) }
            assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) {
                x.prepared.decryptSseAll((data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_end":"$end1"}""") + done).toByteArray() + byteArrayOf(0xc2.toByte()))
            }
            val abort1 = seal("""{"chunk_count":1,"error":{"message":"Upstream request failed","type":"upstream_error","code":502}}""", abort, 1, true)
            val aborted = assertCode(ErrorCode.API_STREAM_ABORTED) {
                x.prepared.decryptSseAll((data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_abort":"$abort1"}""") + done).toByteArray())
            }
            assertEquals(mapOf("providerErrorType" to "upstream_error", "providerErrorCode" to "502", "providerMessage" to "Upstream request failed"), aborted.details)
            val abortNull = seal("""{"chunk_count":0,"error":{"message":"m","type":"t","code":null}}""", abort, 0, true)
            assertEquals("", assertCode(ErrorCode.API_STREAM_ABORTED) { x.prepared.decryptSseAll(data("""{"encrypted_abort":"$abortNull"}""").toByteArray()) }.details["providerErrorCode"])
            val abortText = seal("""{"chunk_count":0,"error":{"message":"m","type":"t","code":"rate_limited"}}""", abort, 0, true)
            assertEquals("rate_limited", assertCode(ErrorCode.API_STREAM_ABORTED) { x.prepared.decryptSseAll(data("""{"encrypted_abort":"$abortText"}""").toByteArray()) }.details["providerErrorCode"])
            for (payload in listOf(
                """{"chunk_count":0,"error":{"message":"m","type":"t","code":1.5}}""",
                """{"chunk_count":0,"error":{"message":"","type":"t","code":1}}""",
                """{"chunk_count":0,"error":{"message":"m","type":"t","code":1},"extra":1}""",
                """{"chunk_count":1,"error":{"message":"m","type":"t","code":1}}""",
                """{"chunk_count":-0,"error":{"message":"m","type":"t","code":1}}""",
                """{"chunk_count":0,"error":"boom"}""",
            )) {
                val sealed = seal(payload, abort, 0, true)
                assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { x.prepared.decryptSseAll(data("""{"encrypted_abort":"$sealed"}""").toByteArray()) }
            }
            for (count in listOf("1.0", "1e0", "-1", "\"1\"")) {
                val sealed = seal("""{"chunk_count":$count}""", end, 1, true)
                assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) {
                    x.prepared.decryptSseAll((data("""{"encrypted_event":"$ev0"}""") + data("""{"encrypted_end":"$sealed"}""") + done).toByteArray())
                }
            }
        }
    }

    @Test fun eventsAreHandedOnBeforeTheEndButAnIncompleteStreamAlwaysFails() {
        val algo = SigningAlgorithm.ED25519
        val model = E2eeKey.generate(algo, Entropy.system)
        val x = exchange(algo, model, """{"model":"test-model","stream":true}""", stream = true)
        val salt = ByteArray(16) { 3 }
        val ev0 = ModelSide.seal("""{"id":"c1"}""", algo, x.reply, x.shared, x.nonce, salt, chat, true, E2eeV4.FRAME_KIND_STREAM_EVENT, 0, false)
        val end1 = ModelSide.seal("""{"chunk_count":1}""", algo, x.reply, x.shared, x.nonce, salt, chat, true, E2eeV4.FRAME_KIND_STREAM_END, 1, true)
        val core = x.prepared.newSseCore()
        assertEquals(listOf("data: {\"id\":\"c1\"}\n\n"), core.feed("data: {\"encrypted_event\":\"$ev0\"}\n\n".toByteArray()).map { String(it) })
        assertTrue(core.feed("data: {\"encrypted_end\":\"$end1\"}\n\n".toByteArray()).isEmpty())
        assertTrue(core.feed("data: [DONE]\n\n".toByteArray()).isEmpty())
        assertTrue(core.feed(" \n".toByteArray()).isEmpty())
        assertEquals(listOf("data: [DONE]\n\n"), core.end().map { String(it) })
        val cut = x.prepared.newSseCore()
        cut.feed("data: {\"encrypted_event\":\"$ev0\"}\n\n".toByteArray())
        assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { cut.end() }
        val mixed = x.prepared.newSseCore()
        assertEquals(listOf("data: {\"id\":\"c1\"}\n\n"), mixed.feed("data: {\"encrypted_event\":\"$ev0\"}\n\ndata: {}\n\n".toByteArray()).map { String(it) })
        assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { mixed.throwIfFailed() }
        assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { mixed.feed(ByteArray(0)) }
        assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { mixed.end() }
        val bounded = x.prepared.newSseCore(maxRecordBytes = 64)
        assertCode(ErrorCode.API_BODY_TOO_LARGE) { bounded.feed(ByteArray(65) { 'a'.code.toByte() }) }
    }

    @Test fun aStreamIsRefusedAtTheRecordThatIsWrong() {
        for (algo in listOf(SigningAlgorithm.ED25519, SigningAlgorithm.ECDSA)) {
            val model = E2eeKey.generate(algo, Entropy.system)
            val x = exchange(algo, model, """{"model":"test-model","stream":true,"messages":[]}""", stream = true)
            val salt = Entropy.system.bytes(16)
            fun seal(payload: String, kind: Byte, seq: Long, final: Boolean, of: Exchange = x) =
                ModelSide.seal(payload, algo, of.reply, of.shared, of.nonce, salt, chat, true, kind, seq, final)
            val ev0 = seal("""{"id":"c1","choices":[]}""", E2eeV4.FRAME_KIND_STREAM_EVENT, 0, false)
            val end1 = seal("""{"chunk_count":1}""", E2eeV4.FRAME_KIND_STREAM_END, 1, true)
            val endWithMore = seal("""{"chunk_count":1,"usage":{}}""", E2eeV4.FRAME_KIND_STREAM_END, 1, true)
            val abort1 = seal("""{"chunk_count":1,"error":{"message":"m","type":"t","code":1}}""", E2eeV4.FRAME_KIND_STREAM_ABORT, 1, true)
            fun data(body: String) = "data: $body\n\n"
            val done = "data: [DONE]\n\n"
            val e0 = data("""{"encrypted_event":"$ev0"}""")
            val end = data("""{"encrypted_end":"$end1"}""")
            val first = """data: {"choices":[],"id":"c1"}""" + "\n\n"
            assertEquals(first + done, String(x.prepared.decryptSseAll((e0 + end + done).toByteArray())))
            val bad = listOf(
                e0 + "data\n\n" + end + done,
                e0 + "data:\n\n" + end + done,
                e0 + "data: \n\n" + end + done,
                data("""{"id":7,"encrypted_event":"$ev0"}""") + end + done,
                data("""{"id":"","encrypted_event":"$ev0"}""") + end + done,
                e0 + data("""{"id":["c1"],"encrypted_end":"$end1"}""") + done,
                e0 + data("""{"encrypted_end":"$endWithMore"}""") + done,
                e0 + data("""{"id":"other","encrypted_abort":"$abort1"}"""),
            )
            bad.forEachIndexed { i, sse ->
                for (chunk in listOf(Int.MAX_VALUE, 1)) {
                    val e = kotlin.runCatching { x.prepared.decryptSseAll(sse.toByteArray(), chunk) }.exceptionOrNull()
                    assertEquals(ErrorCode.E2EE_DECRYPTION_FAILED, (e as? ai.near.inference.NearAIException)?.code, "stream $i: $sse")
                }
            }
            for (outer in listOf(""""id":"c1",""", "")) {
                assertCode(ErrorCode.API_STREAM_ABORTED) { x.prepared.decryptSseAll((e0 + data("""{$outer"encrypted_abort":"$abort1"}""")).toByteArray()) }
            }
            for (cut in listOf(e0.dropLast(2), e0.dropLast(1), e0 + end.dropLast(2), e0 + end + done.dropLast(2) + "x")) {
                for (chunk in listOf(Int.MAX_VALUE, 1)) {
                    val received = ArrayList<String>()
                    val failure = kotlin.runCatching {
                        kotlinx.coroutines.runBlocking {
                            val chunks = cut.toByteArray().asList().chunked(minOf(chunk, cut.length)).map { it.toByteArray() }
                            x.prepared.decryptSse(kotlinx.coroutines.flow.flow { chunks.forEach { emit(it) } }).collect { received += String(it) }
                        }
                    }.exceptionOrNull()
                    assertEquals(ErrorCode.E2EE_DECRYPTION_FAILED, (failure as? ai.near.inference.NearAIException)?.code, "cut: $cut")
                    assertEquals(listOf(first), received, "cut: $cut")
                }
            }
            val plain = exchange(algo, model, """{"model":"test-model","messages":[]}""", stream = false)
            val theirs = seal("""{"id":"c1","choices":[]}""", E2eeV4.FRAME_KIND_STREAM_EVENT, 0, false, of = plain)
            val core = plain.prepared.newSseCore()
            assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { core.feed(data("""{"encrypted_event":"$theirs"}""").toByteArray()) }
        }
    }

    @Test fun requestsUpstreamRefuses() {
        val key = E2eeModelKey.of(SigningAlgorithm.ED25519, E2eeKey.generate(SigningAlgorithm.ED25519, Entropy.system).public)
        for (body in listOf("""{"model":" \t\u00a0"}""", """{"model":"m","stream":"yes"}""", """{"model":"m","stream":1}""")) {
            assertCode(ErrorCode.API_INVALID_INPUT) { PreparedE2eeChatRequest.prepare(chatRequest(body), key) }
        }
        for (endpoint in E2eeV4.SUPPORTED_ENDPOINTS) {
            val prepared = PreparedE2eeChatRequest.prepareV4(chatRequest("""{"model":"m","stream":true}""", "https://example.test/prefix$endpoint?x=1"), key)
            val outer = GoJson.parseObject(prepared.request.body!!)!!
            assertEquals(E2eeV4.supportsStream(endpoint), "stream" in outer.fields, endpoint)
        }
        for (url in listOf("https://example.test/v1/messages", "https://example.test/v1/responses", "https://example.test/", "https://example.test/v1/chat/completions/x")) {
            assertCode(ErrorCode.API_INVALID_INPUT) { PreparedE2eeChatRequest.prepareV4(chatRequest("""{"model":"m"}""", url), key) }
        }
        assertCode(ErrorCode.API_INVALID_INPUT) { PreparedE2eeChatRequest.prepareV4(chatRequest("""{"model":"m"}"""), key, "/v1/unknown") }
        PreparedE2eeChatRequest.prepareV4(chatRequest("""{"model":"m","stream":"x"}""", "https://example.test/v1/embeddings"), key)
    }

    @Test fun ephemeralKeyMode() {
        val ed = E2eeModelKey.of(SigningAlgorithm.ED25519, E2eeKey.generate(SigningAlgorithm.ED25519, Entropy.system).public)
        val body = """{"model":"canonical/model","messages":[]}"""
        assertCode(ErrorCode.API_INVALID_INPUT) { PreparedE2eeChatRequest.prepare(chatRequest(body), ed, E2eeVersion.V3, E2eeKeyMode.EPHEMERAL) }
        assertEquals("ephemeral", PreparedE2eeChatRequest.prepare(chatRequest(body), ed, E2eeVersion.V4, E2eeKeyMode.EPHEMERAL).request.headers["X-Key-Mode"])
        assertEquals("ephemeral", PreparedE2eeChatRequest.prepare(chatRequest(body), ed, keyMode = E2eeKeyMode.EPHEMERAL).request.headers["X-Key-Mode"])
        assertNull(PreparedE2eeChatRequest.prepare(chatRequest(body), ed, keyMode = null).request.headers["X-Key-Mode"])
        assertEquals(listOf("ephemeral"), E2eeKeyMode.entries.map { it.wireName }, "upstream accepts no other key mode")
        assertNull(PreparedE2eeChatRequest.prepare(chatRequest(body), ed, E2eeVersion.V4, "", ai.near.inference.SystemClock(), Entropy.system).request.headers["X-Key-Mode"])
        assertCode(ErrorCode.API_INVALID_INPUT) { PreparedE2eeChatRequest.prepare(chatRequest(body), ed, E2eeVersion.V4, "Ephemeral", ai.near.inference.SystemClock(), Entropy.system) }
        assertCode(ErrorCode.API_INVALID_INPUT) { PreparedE2eeChatRequest.prepareV4(chatRequest(body), ed, "", "static", ai.near.inference.SystemClock(), Entropy.system) }
        val vectors = TestFiles.json("test-fixtures/ephemeral-model-key.json").jsonObject.getValue("vectors").jsonArray
        val public = vectors.first { it.jsonObject.text("algorithm") == "ecdsa" }.jsonObject.text("public_key")
        for (encoded in listOf(public, "04$public", "0x04" + public.uppercase())) {
            val key = E2eeModelKey.of(SigningAlgorithm.ECDSA, encoded)
            for (endpoint in listOf("/v1/chat/completions", "/v1/embeddings", "/v1/messages", "/v1/responses", "/v1/rerank", "/v1/score")) {
                val request = chatRequest("""{"model":"model","messages":[]}""", "https://example.test$endpoint")
                if (endpoint != chat) {
                    assertCode(ErrorCode.API_INVALID_INPUT) { PreparedE2eeChatRequest.prepareV4(request, key, "", E2eeKeyMode.EPHEMERAL) }
                    continue
                }
                assertEquals(public, PreparedE2eeChatRequest.prepareV4(request, key, "", E2eeKeyMode.EPHEMERAL).request.headers["X-Model-Pub-Key"], "noncanonical pin")
            }
        }
        assertEquals("04$public", PreparedE2eeChatRequest.prepare(chatRequest(body), E2eeModelKey.of(SigningAlgorithm.ECDSA, "04$public")).request.headers["X-Model-Pub-Key"])
        assertCode(ErrorCode.E2EE_MODEL_PUBLIC_KEY_INVALID) {
            PreparedE2eeChatRequest.prepare(chatRequest(body), E2eeModelKey.of(SigningAlgorithm.ED25519, "zz"), keyMode = E2eeKeyMode.EPHEMERAL)
        }
        val y = Hex.decode(public)!![63].toInt() and 1
        val hybrid = "0${6 + y}$public"
        assertEquals(hybrid, PreparedE2eeChatRequest.prepare(chatRequest(body), E2eeModelKey.of(SigningAlgorithm.ECDSA, hybrid)).request.headers["X-Model-Pub-Key"])
        assertCode(ErrorCode.E2EE_MODEL_PUBLIC_KEY_INVALID) {
            PreparedE2eeChatRequest.prepare(chatRequest(body), E2eeModelKey.of(SigningAlgorithm.ECDSA, hybrid), keyMode = E2eeKeyMode.EPHEMERAL)
        }
    }

    @Test fun staleHeaderFieldsDoNotSurvive() {
        val key = E2eeModelKey.of(SigningAlgorithm.ED25519, E2eeKey.generate(SigningAlgorithm.ED25519, Entropy.system).public)
        val stale = ai.near.inference.HttpHeaders.of(
            "x-key-mode" to "ephemeral", "X-ENCRYPT-ALL-FIELDS" to "true", "x-signing-algo" to "ecdsa", "X-Client-Pub-Key" to "00",
            "x-model-pub-key" to "00", "X-Encryption-Version" to "9", "content-length" to "3", "Content-MD5" to "x", "digest" to "x",
            "Content-Digest" to "x", "Repr-Digest" to "x", "content-encoding" to "gzip", "ETag" to "x", "Last-Modified" to "x",
            "Transfer-Encoding" to "chunked", "Trailer" to "x", "content-type" to "text/plain", "X-No-Aliasing" to "false", "Authorization" to "Bearer k",
        )
        for (version in E2eeVersion.entries) {
            val h = PreparedE2eeChatRequest.prepare(chatRequest("""{"model":"m","messages":[]}""", headers = stale), key, version).request.headers
            val names = h.map { it.first.lowercase() }
            assertEquals(names.distinct(), names, "a field is there twice")
            val expected = mutableMapOf(
                "authorization" to "Bearer k", "content-type" to "application/json", "x-signing-algo" to "ed25519", "x-model-pub-key" to key.publicKey,
                "x-no-aliasing" to "true", "x-encryption-version" to version.number.toString(), "x-client-pub-key" to h["X-Client-Pub-Key"]!!,
            )
            if (version == E2eeVersion.V3) expected["x-encrypt-all-fields"] = "true"
            assertEquals(expected, h.associate { it.first.lowercase() to it.second })
            assertEquals(64, h["X-Client-Pub-Key"]!!.length)
        }
    }

    @Test fun ephemeralModelKeyBindingVectors() {
        val f = TestFiles.json("test-fixtures/ephemeral-model-key.json").jsonObject
        val signer = f.hex("signer")
        val got = EphemeralModelKey.binding(signer, f.text("model"), SigningAlgorithm.ED25519)
        assertContentEquals(f.hex("report_data").copyOf(32), got)
        assertFalse(got.contentEquals(EphemeralModelKey.binding(signer, "different-model", SigningAlgorithm.ED25519)))
        assertFalse(got.contentEquals(EphemeralModelKey.binding(ByteArray(32) { 0x11 }, f.text("model"), SigningAlgorithm.ED25519)))
        assertFalse(got.contentEquals(signer))
        val ecdsaKey = f.hex("ecdsa_public_key")
        assertEquals(f.text("ecdsa_report_data"), Hex.encode(EphemeralModelKey.binding(ecdsaKey, f.text("model"), SigningAlgorithm.ECDSA)) + f.text("nonce"))
        assertFalse(EphemeralModelKey.binding(ecdsaKey, f.text("model"), SigningAlgorithm.ECDSA).contentEquals(EphemeralModelKey.binding(ecdsaKey, f.text("model"), SigningAlgorithm.ED25519)))
        val vectors = f.getValue("vectors").jsonArray
        assertEquals(8, vectors.size)
        for (raw in vectors) {
            val v = raw.jsonObject
            val algo = SigningAlgorithm.fromWireName(v.text("algorithm"))!!
            val digest = EphemeralModelKey.binding(v.hex("public_key"), v.text("model"), algo)
            assertEquals(v.getValue("tls_fingerprint") is kotlinx.serialization.json.JsonNull, Hex.encode(digest) + f.text("nonce") == v.text("report_data"))
            assertFalse(digest.contentEquals(EphemeralModelKey.binding(v.hex("public_key"), "other-model", algo)), "model not bound")
        }
    }
}
