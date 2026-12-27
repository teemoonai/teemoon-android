package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Ed25519
import ai.teemoon.nearai.crypto.Entropy
import ai.teemoon.nearai.crypto.Hex
import ai.teemoon.nearai.json.GoJson
import ai.teemoon.nearai.json.JsonValue
import kotlin.test.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class E2eeV3Test {
    private val algos = listOf(SigningAlgorithm.ED25519, SigningAlgorithm.ECDSA)
    private fun newKey(algo: SigningAlgorithm) = E2eeKey.generate(algo, Entropy.system)
    private fun modelKey(key: E2eeKey) = E2eeModelKey.of(key.algo, key.public)
    private fun encryptText(text: String, key: E2eeModelKey, aad: ByteArray? = null) = E2eeCipher.encryptText(text, key, aad, Entropy.system)

    @Test fun protocolVectorsAndRoundTrip() {
        val ecdsaSecret = ByteArray(32).also { it[31] = 1 }
        val vectors = listOf(
            Triple(
                E2eeKey(SigningAlgorithm.ED25519, "", Ed25519.x25519Secret(ByteArray(32) { 11 })),
                "07a37cbc142093c8b755dc1b10e86cb426374ad16aa853ed0bdfc0b2b86d1c7ca0a1a2a3a4a5a6a7a8a9aaabacadaeafb0b1b2b3b4b5b6b743d22a6968fbbdf88cd066c79b3dacd53a6991f06ce8c564e03b7eb60e2376",
                "fixed v2 vector",
            ),
            Triple(
                E2eeKey(SigningAlgorithm.ECDSA, "", ecdsaSecret),
                "04c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee51ae168fea63dc339a3c58419466ceaeef7f632653266d0e1236431a950cfe52a000102030405060708090a0bb70c17944e668fbe04a547595e40927c708a34b9e7c4cb5b9917a6fb2240653b2a142b86",
                "near-ai ecdsa vector",
            ),
        )
        for ((key, ciphertext, want) in vectors) assertEquals(want, E2eeCipher.decryptText(ciphertext, key))
        for (algo in algos) {
            val key = newKey(algo)
            val encrypted = encryptText("UTF-8: A é € 🌍", modelKey(key))
            assertEquals("UTF-8: A é € 🌍", E2eeCipher.decryptText(encrypted, key))
            val raw = Hex.decode(encrypted)!!
            for (i in raw.indices) {
                val tampered = raw.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
                assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { E2eeCipher.decryptText(Hex.encode(tampered), key) }
            }
            assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { E2eeCipher.decryptText(encrypted.dropLast(2), key) }
            assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { E2eeCipher.decryptText(encrypted + "00", key) }
            assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { E2eeCipher.decryptText("zz", key) }
            assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { E2eeCipher.decryptText(encrypted, newKey(algo)) }
            assertEquals("", E2eeCipher.decryptText("", key))
            assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { E2eeCipher.decrypt("", key, null) }
        }
    }

    @Test fun plaintextThatIsNotUtf8IsRefused() {
        for (algo in algos) {
            val key = newKey(algo)
            val sealed = E2eeCipher.encrypt(byteArrayOf(0xff.toByte(), 0xfe.toByte()), modelKey(key), null, Entropy.system).hex
            assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { E2eeCipher.decryptText(sealed, key) }
        }
    }

    @Test fun modelKeysThatAreNotKeysAreRefused() {
        val ed = modelKey(newKey(SigningAlgorithm.ED25519)).publicKey
        val ec = modelKey(newKey(SigningAlgorithm.ECDSA)).publicKey
        val bad = listOf(
            E2eeModelKey.of(SigningAlgorithm.ED25519, ""), E2eeModelKey.of(SigningAlgorithm.ED25519, "zz"), E2eeModelKey.of(SigningAlgorithm.ED25519, ed.dropLast(2)),
            E2eeModelKey.of(SigningAlgorithm.ED25519, ed + "00"),
            E2eeModelKey.of(SigningAlgorithm.ED25519, "02" + "00".repeat(31)),
            E2eeModelKey.of(SigningAlgorithm.ED25519, "01" + "00".repeat(31)), E2eeModelKey.of(SigningAlgorithm.ED25519, "00".repeat(32)),
            E2eeModelKey.of(SigningAlgorithm.ED25519, "ec" + "ff".repeat(30) + "7f"),
            E2eeModelKey.of(SigningAlgorithm.ECDSA, ""), E2eeModelKey.of(SigningAlgorithm.ECDSA, ec.dropLast(2)), E2eeModelKey.of(SigningAlgorithm.ECDSA, "00".repeat(64)),
            E2eeModelKey.of(SigningAlgorithm.ECDSA, "05$ec"), E2eeModelKey.of(SigningAlgorithm.ECDSA, ed),
            E2eeModelKey.of(SigningAlgorithm.ECDSA, "02" + ec.take(64)),
        )
        for (key in bad) {
            assertCode(ErrorCode.E2EE_MODEL_PUBLIC_KEY_INVALID) { encryptText("x", key) }
            assertCode(ErrorCode.E2EE_MODEL_PUBLIC_KEY_INVALID) {
                PreparedE2eeChatRequest.prepare(chatRequest("""{"model":"m","messages":[{"role":"user","content":"x"}]}"""), key, E2eeVersion.V3)
            }
            assertCode(ErrorCode.E2EE_MODEL_PUBLIC_KEY_INVALID) { PreparedE2eeChatRequest.prepare(chatRequest("""{"model":"m"}"""), key) }
        }
        val model = newKey(SigningAlgorithm.ECDSA)
        assertEquals("x", E2eeCipher.decryptText(encryptText("x", E2eeModelKey.of(SigningAlgorithm.ECDSA, "0X04" + model.public.uppercase())), model))
        val edModel = newKey(SigningAlgorithm.ED25519)
        assertEquals("x", E2eeCipher.decryptText(encryptText("x", E2eeModelKey.of(SigningAlgorithm.ED25519, "0x" + edModel.public.uppercase())), edModel))
    }

    @Test fun richContentParts() {
        for (algo in algos) {
            val key = newKey(algo)
            val cipher = encryptText("answer", modelKey(key))
            for ((field, streaming) in listOf("message" to false, "delta" to true)) {
                fun body(parts: String) = json("""{"choices":[{"$field":{"content":$parts}}]}""")
                val part = """{"type":"text","text":"$cipher"}"""
                val ok = body("[$part]")
                E2eeV3.decryptChat(ok, key, streaming)
                assertEquals("""{"choices":[{"$field":{"content":[{"text":"answer","type":"text"}]}}]}""", String(GoJson.encode(ok)))
                E2eeV3.decryptChat(body("[]"), key, streaming)
                for (invalid in listOf("\"plaintext\"", "0", "true", "null", "[\"nested\"]")) {
                    assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { E2eeV3.decryptChat(body("[$part,$invalid]"), key, streaming) }
                }
            }
        }
    }

    @Test fun fixtureVectors() {
        val vectors = TestFiles.json("test-fixtures/e2ee-v3.json").jsonObject.getValue("vectors").jsonArray
        assertEquals(2, vectors.size)
        for (raw in vectors) {
            val v = raw.jsonObject
            fun text(name: String) = v.getValue(name).jsonPrimitive.content
            val algo = SigningAlgorithm.fromWireName(text("signing_algo"))!!
            val key = ModelSide.key(algo, text("model_secret"), text("model_public"))
            val model = E2eeModelKey.of(algo, text("model_public"))
            val replyAad = E2eeV3.requestAad(algo, text("reply_public"))
            val aad = E2eeV3.fieldAad(replyAad, text("field"))!!
            assertEquals(text("aad"), Hex.encode(aad))
            assertEquals(text("plaintext"), E2eeCipher.decryptText(text("ciphertext"), key, aad))
            if (algo == SigningAlgorithm.ECDSA) {
                assertContentEquals(aad, E2eeV3.fieldAad(E2eeV3.requestAad(algo, text("reply_public").substring(2)), text("field")))
            }
            val sealed = E2eeCipher.encryptText(
                text("plaintext"), model, aad, FixedEntropy(Hex.decode(text("ephemeral_secret"))!! + Hex.decode(text("nonce"))!!),
            )
            assertEquals(text("ciphertext"), sealed)
            assertEquals(text("plaintext"), E2eeCipher.decryptText(encryptText(text("plaintext"), model, aad), key, aad))
            val wrongKey = E2eeV3.requestAad(algo, text("model_public"))
            val wrongSuite = aad.copyOf().also { it[22] = 255.toByte() }
            for (wrong in listOf(null, E2eeV3.fieldAad(wrongKey, text("field")), E2eeV3.fieldAad(replyAad, "tool_choice.function.name"), wrongSuite)) {
                assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { E2eeCipher.decryptText(text("ciphertext"), key, wrong) }
            }
            val prepared = PreparedE2eeChatRequest.prepare(
                chatRequest("""{"model":"test","messages":[{"role":"user","content":"private prompt"}],"tools":[{"type":"function","function":{"name":"private_tool","parameters":{"type":"object"}}}]}"""),
                model, E2eeVersion.V3,
            )
            assertEquals("3", prepared.request.headers["X-Encryption-Version"])
            val preparedAad = E2eeV3.requestAad(algo, prepared.request.headers["X-Client-Pub-Key"]!!)
            val body = GoJson.parseObject(prepared.request.body!!)!!
            val message = body["messages"]!!.arrayOrNull!!.items[0].objectOrNull!!
            val tool = body["tools"]!!.arrayOrNull!!.items[0].objectOrNull!!["function"]!!.objectOrNull!!
            for ((cipher, label, expected) in listOf(
                Triple(message["content"]!!.stringOrNull!!, "messages[].content", "private prompt"),
                Triple(tool["name"]!!.stringOrNull!!, "tools[].function.name", "private_tool"),
                Triple(tool["parameters"]!!.stringOrNull!!, "tools[].function.parameters", """{"type":"object"}"""),
            )) {
                assertEquals(expected, E2eeCipher.decryptText(cipher, key, E2eeV3.fieldAad(preparedAad, label)))
                assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { E2eeCipher.decryptText(cipher, key) }
                assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { E2eeCipher.decryptText(cipher, key, E2eeV3.fieldAad(preparedAad, "tool_choice.function.name")) }
            }
            for (clear in listOf(
                """{"choices":[{"message":{},"logprobs":{"content":[{"bytes":[115]}]}}]}""",
                """{"choices":[{"message":{"tool_calls":[{"function":{"arguments":"{}"}}]}}]}""",
                """{"choices":[{"message":{"tool_calls":[{"function":{"arguments":{"secret":true}}}]}}]}""",
                """{"choices":[{"message":{"content":"plaintext answer"}}]}""",
                """{"choices":[{"message":{"content":5}}]}""",
            )) {
                assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { E2eeV3.decryptChat(json(clear), key, false) }
            }
        }
    }

    @Test fun rejectsMalformedResponseContainers() {
        for (algo in algos) {
            val prepared = PreparedE2eeChatRequest.prepare(chatRequest("""{"model":"m"}"""), modelKey(newKey(algo)), E2eeVersion.V3)
            for (choice in listOf(
                """{"message":{"tool_calls":{"function":{"arguments":"plaintext"}}}}""",
                """{"message":{"tool_calls":[null]}}""",
                """{"message":{"tool_calls":[{"function":["plaintext"]}]}}""",
                """{"message":{"audio":[{"data":"plaintext"}]}}""",
                """{"message":{"function_call":["plaintext"]}}""",
                """{"logprobs":[]}""",
                """{"logprobs":{"content":{"token":"plaintext"}}}""",
                """{"logprobs":{"content":[null]}}""",
                """{"logprobs":{"content":[{"top_logprobs":{"token":"plaintext"}}]}}""",
                """{"message":"plaintext"}""",
            )) {
                val body = """{"id":"chat-containers","choices":[$choice]}"""
                assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { prepared.decryptJson(body.toByteArray()) }
                val chunk = body.replaceFirst("\"message\":", "\"delta\":")
                assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { prepared.decryptSseAll("data: $chunk\n\n".toByteArray()) }
            }
            assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { prepared.decryptJson("""{"choices":{}}""".toByteArray()) }
            assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { prepared.decryptJson("""{"choices":["x"]}""".toByteArray()) }
            val valid = """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call-1"}],"audio":null},"logprobs":null}]}"""
            assertEquals("data: " + String(GoJson.encode(json(valid))) + "\n\n", String(prepared.decryptSseAll("data: $valid\n\n".toByteArray())))
            for (notObject in listOf("", "[]", "null", "{", "{}x", "\"s\"")) {
                assertCode(ErrorCode.API_INVALID_RESPONSE) { prepared.decryptJson(notObject.toByteArray()) }
            }
            assertCode(ErrorCode.API_INVALID_RESPONSE) { prepared.decryptSseAll("data: {\n\n".toByteArray()) }
            assertCode(ErrorCode.API_INVALID_RESPONSE) { prepared.decryptJson(byteArrayOf('{'.code.toByte(), '"'.code.toByte(), 0xff.toByte(), '"'.code.toByte(), ':'.code.toByte(), '1'.code.toByte(), '}'.code.toByte())) }
        }
    }

    @Test fun aSourceThatEndsQuietlyWhenCancelledNeverCompletesTheFlow() = kotlinx.coroutines.runBlocking<Unit> {
        val prepared = PreparedE2eeChatRequest.prepare(chatRequest("""{"model":"m","messages":[]}"""), modelKey(newKey(SigningAlgorithm.ED25519)), E2eeVersion.V3)
        val first = kotlinx.coroutines.CompletableDeferred<Unit>()
        val quiet = kotlinx.coroutines.flow.flow {
            emit(": one\n\n".toByteArray())
            try {
                kotlinx.coroutines.awaitCancellation()
            } catch (e: kotlinx.coroutines.CancellationException) {
            }
        }
        var completed = false
        val seen = ArrayList<String>()
        val collecting = launch(kotlinx.coroutines.Dispatchers.Default) {
            prepared.decryptSse(quiet).collect { seen += String(it); first.complete(Unit) }
            completed = true
        }
        first.await()
        collecting.cancel()
        collecting.join()
        assertEquals(listOf(": one\n\n"), seen)
        assertTrue(!completed, "a cancelled stream ended as a complete one does")
        assertEquals(": one\n\n", String(prepared.decryptSseAll(": one\n\n".toByteArray())))
    }

    @Test fun chatFieldContract() {
        val input = """{"model":"model","messages":[{"role":"assistant","content":[{"type":"text","text":"私密问题"}],"reasoning":"reason","reasoning_content":"thought","name":"helper","refusal":"refused","audio":{"data":"audio-bytes","format":"wav"},"tool_calls":[{"id":"call-1","function":{"name":"search","arguments":"{}"}}],"function_call":{"name":"legacy","arguments":"{}"}}],"tools":[{"type":"function","function":{"name":"search","description":"lookup","parameters":{}}}],"tool_choice":{"type":"function","function":{"name":"search"}},"function_call":{"name":"legacy"},"future_option":{"enabled":true}}"""
        val requestFields = mapOf(
            "messages.0.content" to """[{"text":"私密问题","type":"text"}]""",
            "messages.0.reasoning" to "reason", "messages.0.reasoning_content" to "thought",
            "messages.0.name" to "helper", "messages.0.refusal" to "refused", "messages.0.audio.data" to "audio-bytes",
            "messages.0.tool_calls.0.function.name" to "search", "messages.0.tool_calls.0.function.arguments" to "{}",
            "messages.0.function_call.name" to "legacy", "messages.0.function_call.arguments" to "{}",
            "tools.0.function.name" to "search", "tools.0.function.description" to "lookup", "tools.0.function.parameters" to "{}",
            "tool_choice.function.name" to "search", "function_call.name" to "legacy",
        )
        fun field(body: JsonValue, path: String): Pair<JsonValue.Obj, String> {
            val parts = path.split(".")
            var current: JsonValue = body
            for (part in parts.dropLast(1)) {
                current = current.arrayOrNull?.items?.get(part.toInt()) ?: current.objectOrNull!![part]!!
            }
            return current.objectOrNull!! to parts.last()
        }
        for (algo in algos) {
            val model = newKey(algo)
            val headers = HttpHeaders.of("Authorization" to "Bearer caller", "Content-Digest" to "stale", "x-encryption-version" to "stale", "Content-Length" to "1")
            val request = chatRequest(input, "https://gateway.test/v1/chat/completions", headers)
            val prepared = PreparedE2eeChatRequest.prepare(request, modelKey(model), E2eeVersion.V3)
            val other = PreparedE2eeChatRequest.prepare(chatRequest(input), modelKey(model), E2eeVersion.V3)
            assertNotEquals(prepared.request.headers["X-Client-Pub-Key"], other.request.headers["X-Client-Pub-Key"], "requests reused a response decryption key")
            val wire = prepared.request.body!!
            val encrypted = GoJson.parseObject(wire)!!
            val aad = E2eeV3.requestAad(algo, prepared.request.headers["X-Client-Pub-Key"]!!)
            for ((path, expected) in requestFields) {
                val (parent, name) = field(encrypted, path)
                val ciphertext = parent[name]!!.stringOrNull!!
                assertNotEquals(expected, ciphertext, "$path was not encrypted")
                val plain = E2eeCipher.decryptText(ciphertext, model, E2eeV3.fieldAad(aad, path.replace(".0", "[]")))
                assertEquals(expected, plain, path)
                parent[name] = if (path == "messages.0.content" || path == "tools.0.function.parameters") GoJson.parse(plain.toByteArray())!! else JsonValue.Str(plain)
            }
            assertEquals(json(input), encrypted, "non-encrypted fields or structured content changed")
            val h = prepared.request.headers
            assertEquals("Bearer caller", h["Authorization"])
            assertNull(h["Content-Digest"])
            assertNull(h["Content-Length"])
            assertEquals(algo.wireName, h["X-Signing-Algo"])
            assertEquals(model.public, h["X-Model-Pub-Key"])
            assertEquals("true", h["X-Encrypt-All-Fields"])
            assertEquals("true", h["X-No-Aliasing"])
            assertEquals(listOf("3"), h.values("X-Encryption-Version"))
            assertEquals("application/json", h["Content-Type"])
            assertEquals(request.url, prepared.request.url)
            assertEquals("POST", prepared.request.method)
            for (stream in listOf(false, true)) {
                val name = if (stream) "delta" else "message"
                val plain = """{"id":"completion","choices":[{"FIELD":{"content":"answer","reasoning":"reason","reasoning_content":"thought","refusal":"no","audio":{"data":"audio","format":"wav"},"tool_calls":[{"id":"call-1","function":{"name":"search","arguments":"{}"}}],"function_call":{"name":"legacy","arguments":"{}"}},"logprobs":{"content":[{"token":"a","bytes":[97],"top_logprobs":[{"token":"b","bytes":[98]}]}]}},{"FIELD":{"content":[{"type":"text","text":"part"}]}}],"future_option":true}""".replace("FIELD", name)
                val expected = json(plain)
                val payload = json(plain)
                val paths = mutableListOf(
                    "choices.0.FIELD.content", "choices.0.FIELD.reasoning", "choices.0.FIELD.reasoning_content", "choices.0.FIELD.refusal",
                    "choices.0.FIELD.audio.data", "choices.0.FIELD.tool_calls.0.function.name", "choices.0.FIELD.tool_calls.0.function.arguments",
                    "choices.0.FIELD.function_call.name", "choices.0.FIELD.function_call.arguments", "choices.1.FIELD.content.0.text",
                    "choices.0.logprobs.content.0.token", "choices.0.logprobs.content.0.bytes",
                    "choices.0.logprobs.content.0.top_logprobs.0.token", "choices.0.logprobs.content.0.top_logprobs.0.bytes",
                )
                if (stream) {
                    for (o in listOf(expected, payload)) field(o, "choices.0.delta.content").first["nearai_tool_result"] = json("""{"output":"tool output"}""")
                    paths += "choices.0.delta.nearai_tool_result.output"
                }
                val replyKey = E2eeModelKey.of(algo, h["X-Client-Pub-Key"]!!)
                for (path in paths) {
                    val (parent, leaf) = field(payload, path.replace("FIELD", name))
                    val value = parent[leaf]!!.stringOrNull ?: String(GoJson.encode(parent[leaf]!!))
                    parent[leaf] = JsonValue.Str(encryptText(value, replyKey))
                }
                val encoded = GoJson.encode(payload)
                if (stream) {
                    val tail = "\n\ndata: [DONE]\n\ndata: ignored after [DONE]\n\n".toByteArray() + byteArrayOf(0xff.toByte(), 0xfe.toByte())
                    val sse = "\uFEFFevent: error\nevent: message\nid: event-1\ndata: ".toByteArray() + encoded + tail
                    for (chunk in listOf(Int.MAX_VALUE, 1, 7)) {
                        val visible = prepared.decryptSseAll(sse, chunk)
                        val prefix = "event: error\nevent: message\nid: event-1\n".toByteArray()
                        assertContentEquals(prefix, visible.copyOf(prefix.size), "SSE controls changed")
                        assertContentEquals(tail, visible.copyOfRange(visible.size - tail.size, visible.size), "the tail after [DONE] changed")
                        val record = String(visible.copyOfRange(0, visible.size - tail.size))
                        assertEquals(expected, json(Sse.fields(record).data))
                    }
                } else {
                    assertEquals(expected, GoJson.parseObject(prepared.decryptJson(encoded)))
                    assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { other.decryptJson(encoded) }
                }
            }
        }
    }

    @Test fun logprobsOfARefusalAreDecrypted() {
        for (algo in algos) {
            val key = newKey(algo)
            fun sealed(text: String) = encryptText(text, modelKey(key))
            for ((field, streaming) in listOf("message" to false, "delta" to true)) {
                val body = json(
                    """{"choices":[{"$field":{"refusal":"${sealed("no")}"},"logprobs":{"content":null,"refusal":[{"token":"${sealed("n")}","bytes":"${sealed("[110]")}","top_logprobs":[{"token":"${sealed("o")}"}]}]}}]}""",
                )
                E2eeV3.decryptChat(body, key, streaming)
                assertEquals(
                    json("""{"choices":[{"$field":{"refusal":"no"},"logprobs":{"content":null,"refusal":[{"token":"n","bytes":[110],"top_logprobs":[{"token":"o"}]}]}}]}"""),
                    body,
                )
                val clear = json("""{"choices":[{"$field":{},"logprobs":{"refusal":[{"token":"plain"}]}}]}""")
                assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) { E2eeV3.decryptChat(clear, key, streaming) }
            }
        }
    }

    @Test fun prepareRefusesRequestsUpstreamRefuses() {
        val key = modelKey(newKey(SigningAlgorithm.ED25519))
        for (version in E2eeVersion.entries) {
            for (body in listOf("""{}""", """{"model":""}""", """{"model":1}""", """{"model":null}""")) {
                assertCode(ErrorCode.API_INVALID_INPUT) { PreparedE2eeChatRequest.prepare(chatRequest(body), key, version) }
            }
            for (body in listOf("", "[]", "{", "null", """{"model":"m"} x""")) {
                assertCode(ErrorCode.API_INVALID_RESPONSE) { PreparedE2eeChatRequest.prepare(chatRequest(body), key, version) }
            }
            val get = ai.teemoon.nearai.TransportRequest("GET", "https://example.test/v1/chat/completions", body = """{"model":"m"}""".toByteArray(), purpose = ai.teemoon.nearai.RequestPurpose.INFERENCE)
            assertCode(ErrorCode.API_INVALID_INPUT) { PreparedE2eeChatRequest.prepare(get, key, version) }
            val noBody = ai.teemoon.nearai.TransportRequest("POST", "https://example.test/v1/chat/completions", purpose = ai.teemoon.nearai.RequestPurpose.INFERENCE)
            assertCode(ErrorCode.API_INVALID_INPUT) { PreparedE2eeChatRequest.prepare(noBody, key, version) }
            assertCode(ErrorCode.API_INVALID_INPUT) { PreparedE2eeChatRequest.prepare(chatRequest("""{"model":"m"}"""), key, version, "static", ai.teemoon.nearai.SystemClock(), Entropy.system) }
        }
        assertCode(ErrorCode.E2EE_DECRYPTION_FAILED) {
            PreparedE2eeChatRequest.prepare(chatRequest("""{"model":"m","messages":[{"role":"user","content":5}]}"""), key, E2eeVersion.V3)
        }
    }
}
