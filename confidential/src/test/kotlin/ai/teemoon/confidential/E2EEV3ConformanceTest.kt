// ports: teemoonTests/E2EEV3ConformanceTests.swift (iOS v1.3.0; kit conformance/e2ee-v3.json 1.0.0 from 1d049468)
//
// conformance/e2ee-v3.json (teemoon-ios docs/E2EE_V3.md (iOS, not in its public tree)): near.ai's own v3 vectors (conformance/e2ee-v3.sdk.json, inference-sdk
// v0.3.0 ff591054, byte-identical) and teemoon's request, reply and negative vectors, generated independently by iOS's
// tools/conformance/gen_e2ee_v3.py. Vendored, never edited here.
//
// Android differs from the Swift suite in three spellings only: a protected request field of the wrong type is
// ReferenceE2EEError.EncryptionFailed here (Android's existing spelling of iOS's unsealableContent); the allow-list check lives in
// :inference (OpenAiTransportE2EEV3Test); the cache of the kit bytes is the classpath resource, not the source tree.
// Run against teemoon's own reading of the format (testFixtures, ReferenceE2EE.kt) until the kit retires it (docs/SDK_ADOPTION.md, Q5); what ships is near.ai's SDK, held to the kit in E2EESealTest.
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class E2EEV3ConformanceTest {
    private fun resource(name: String): ByteArray = javaClass.getResourceAsStream("/$name")!!.readBytes()
    private val rawSdk = resource("e2ee-v3.sdk.json")
    private val kit = Json.parseToJsonElement(String(resource("e2ee-v3.json"))).jsonObject
    private fun JsonElement?.obj() = this!!.jsonObject
    private fun JsonElement?.str() = this!!.jsonPrimitive.content
    private fun JsonElement?.hex() = this.str().hexToBytes()
    private fun label(raw: String) = E2EEFieldLabel.entries.single { it.label == raw }
    private fun List<JsonElement>.objs() = map { it.jsonObject }

    /** `a == b` as JSON values: numbers by value (the opener re-serializes 1.0 as 1), everything else structurally. */
    private fun same(a: JsonElement?, b: JsonElement?): Boolean = when {
        a == null || b == null -> a == b
        a is JsonObject && b is JsonObject -> a.keys == b.keys && a.keys.all { same(a[it], b[it]) }
        a is JsonArray && b is JsonArray -> a.size == b.size && a.indices.all { same(a[it], b[it]) }
        a is JsonNull || b is JsonNull -> a == b
        a is JsonPrimitive && b is JsonPrimitive ->
            if (!a.isString && !b.isString) a.content == b.content || a.content.toDoubleOrNull() == b.content.toDoubleOrNull() && a.content.toDoubleOrNull() != null
            else a.isString == b.isString && a.content == b.content
        else -> false
    }

    private fun value(pointer: String, doc: JsonElement): JsonElement? {
        var cur: JsonElement? = doc
        for (part in pointer.split("/").filter { it.isNotEmpty() }) {
            cur = when (cur) {
                is JsonArray -> part.toIntOrNull()?.let { cur.getOrNull(it) }
                is JsonObject -> cur[part]
                else -> null
            }
        }
        return cur
    }

    private fun fails(block: () -> Unit): Boolean = runCatching(block).isFailure
    private fun failsWith(block: () -> Unit): Throwable? = runCatching(block).exceptionOrNull()

    // MARK: - near.ai's fixture

    @Test fun theSDKFixtureIsThePinnedFileByteForByte() {
        val pinned = kit["sdkFixture"].obj()["sha256"].str()
        assertEquals("b7b85d93fbd2a7b33ddbb49ecc6f79c41f1ec3790ab334683d860ac111e72ef8", pinned)
        assertEquals(pinned, MessageDigest.getInstance("SHA-256").digest(rawSdk).toHex())
        assertEquals("1.0.0", kit["kitVersion"].str())
    }

    /** Suite 2 (teemoon's): the AAD, the open and the seal are byte-exact with near.ai's vector. */
    @Test fun theSDKEd25519VectorOpensAndSealsByteExact() {
        val fixture = Json.parseToJsonElement(String(rawSdk)).jsonObject
        val vector = fixture["vectors"]!!.jsonArray.objs().first { it["signing_algo"].str() == "ed25519" }
        assertEquals(2, vector["suite_id"]!!.jsonPrimitive.int)
        val replySeed = vector["reply_secret"].hex()
        val modelPublic = vector["model_public"].hex()
        val label = label(vector["field"].str())

        val aad = E2EERequestAAD(E2EESuite.ED25519, vector["reply_public"].hex()).field(label)
        assertArrayEquals(vector["aad"].hex(), aad)
        val peer = ReferencePeer(replySeed, modelPublic)
        assertEquals(vector["reply_public"].str(), peer.clientPubKeyHex)
        assertArrayEquals("the peer binds its own reply key", aad, peer.requestAAD.field(label))

        val ciphertext = vector["ciphertext"].hex()
        val modelSecret = Ed25519ToX25519.privateKey(vector["model_secret"].hex())
        val opened = E2EEEnvelope.open(ciphertext, modelSecret, aad)
        assertEquals(vector["plaintext"].str(), String(opened, Charsets.UTF_8))

        val sealed = E2EEEnvelope.sealRequestField(vector["plaintext"].str().toByteArray(), Ed25519ToX25519.publicKey(modelPublic), aad,
            ephemeral = vector["ephemeral_secret"].hex(), nonce = vector["nonce"].hex())
        assertEquals("byte-exact with near.ai's vector", ciphertext.toHex(), sealed.toHex())
        assertTrue("the v2 no-AAD open must not accept a v3 field", fails { E2EEEnvelope.open(ciphertext, modelSecret) })
    }

    /**
     * Suite 1: teemoon has no secp256k1 ECDH and never sends it; the AAD bytes, the envelope layout and AES-256-GCM with the AAD are
     * checked with the key the generator derived (kit `sdkFixture.derived`).
     */
    @Test fun theSDKEcdsaVectorsAADAndCipherMatch() {
        val fixture = Json.parseToJsonElement(String(rawSdk)).jsonObject
        val vector = fixture["vectors"]!!.jsonArray.objs().first { it["signing_algo"].str() == "ecdsa" }
        assertEquals(1, vector["suite_id"]!!.jsonPrimitive.int)
        val replyPublic = vector["reply_public"].hex()
        val label = label(vector["field"].str())
        val aad = E2EERequestAAD(E2EESuite.ECDSA, replyPublic).field(label)
        assertArrayEquals(vector["aad"].hex(), aad)
        assertArrayEquals("the 64-byte header form gets its 04 back", aad, E2EERequestAAD(E2EESuite.ECDSA, replyPublic.copyOfRange(1, replyPublic.size)).field(label))

        val derived = kit["sdkFixture"].obj()["derived"]!!.jsonArray.objs().first { it["signing_algo"].str() == "ecdsa" }
        val key = SecretKeySpec(derived["aes256gcm_key"].hex(), "AES")
        val ct = vector["ciphertext"].hex()
        val nonce = vector["nonce"].hex()
        assertTrue(ct[0] == 0x04.toByte() && ct.copyOfRange(65, 77).contentEquals(nonce))
        fun open(aad: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").also {
            it.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce)); it.updateAAD(aad)
        }.doFinal(ct.copyOfRange(77, ct.size))
        assertEquals(vector["plaintext"].str(), String(open(aad), Charsets.UTF_8))
        assertTrue(fails { open(ByteArray(0)) })
    }

    @Test fun theAADRefusesAReplyKeyOfTheWrongShape() {
        assertTrue(fails { E2EERequestAAD(E2EESuite.ED25519, ByteArray(31)) })
        assertTrue(fails { E2EERequestAAD(E2EESuite.ED25519, ByteArray(65)) })
        assertTrue(fails { E2EERequestAAD(E2EESuite.ECDSA, ByteArray(32)) })
        assertTrue(fails { E2EERequestAAD(E2EESuite.ECDSA, byteArrayOf(0x02) + ByteArray(64)) })
    }

    // MARK: - Headers and labels

    @Test fun theKitsHeadersAndLabelsAreTheCodes() {
        val peer = ReferencePeer(E2EETestSupport.Model().edPub)
        for ((name, value) in kit["headers"].obj()) assertEquals(name, value.jsonPrimitive.content, peer.headers[name])
        assertEquals(kit["headerNames"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet(), peer.headers.keys)
        assertEquals(peer.clientPubKeyHex, peer.headers["X-Client-Pub-Key"])
        assertEquals(kit["fieldLabels"]!!.jsonArray.map { it.jsonPrimitive.content }, E2EEFieldLabel.entries.map { it.label })
        assertEquals(22 + 1 + 32, peer.requestAAD.prefix.size)
        assertArrayEquals("nearai-e2ee-request-v3".toByteArray(), peer.requestAAD.prefix.copyOfRange(0, 22))
        assertEquals(2.toByte(), peer.requestAAD.prefix[22])
        assertEquals(peer.clientPubKeyHex, peer.requestAAD.prefix.copyOfRange(23, 55).toHex())
    }

    // MARK: - Request transform

    private val vector get() = kit["requestTransform"]!!.jsonArray.objs().first()

    @Test fun theRequestVectorSealsExactlyTheKitsFieldsByteExact() {
        val v = vector
        val peer = ReferencePeer(v["replySeed"].hex(), v["modelPublic"].hex())
        assertEquals(v["replyPublic"].str(), peer.clientPubKeyHex)
        assertEquals(v["requestAADPrefix"].str(), peer.requestAAD.prefix.toHex())

        val fields = v["fields"]!!.jsonArray.objs()
        val seals = fields.associate { it["pointer"].str() to (it["ephemeralSecret"].hex() to it["nonce"].hex()) }
        val asked = ArrayList<String>()
        val body = Json.encodeToString(JsonElement.serializer(), v["body"]!!).toByteArray()
        val sealed = Json.parseToJsonElement(String(peer.encryptRequestBody(body) { pointer -> asked.add(pointer); seals[pointer] }))

        assertEquals("sealed exactly the kit's fields: ${asked.toSet() - seals.keys} / ${seals.keys - asked.toSet()}", seals.keys, asked.toSet())
        assertEquals("each field once", seals.size, asked.size)
        val modelSecret = Ed25519ToX25519.privateKey(v["modelSeed"].hex())
        for (field in fields) {
            val pointer = field["pointer"].str()
            assertEquals(pointer, field["ciphertext"].str(), value(pointer, sealed)?.jsonPrimitive?.content)
            assertArrayEquals(pointer, field["aad"].hex(), peer.requestAAD.field(label(field["label"].str())))
            val opened = E2EEEnvelope.open(field["ciphertext"].hex(), modelSecret, field["aad"].hex())
            assertEquals(pointer, field["plaintext"].str(), String(opened, Charsets.UTF_8))
        }
        for (pointer in v["visiblePointers"]!!.jsonArray.map { it.jsonPrimitive.content })
            assertTrue("$pointer stays visible", same(value(pointer, sealed), value(pointer, v["body"]!!)))
        assertTrue("the whole sealed body is the kit's", same(sealed, v["sealedBody"]))
    }

    /** Without the test seam every field still opens under its own label's AAD and no other. */
    @Test fun everyFieldIsBoundToItsLabelAndTheReplyKey() {
        val v = vector
        val model = E2EETestSupport.Model()
        val peer = ReferencePeer(model.edPub)
        val other = ReferencePeer(model.edPub)
        val sealed = Json.parseToJsonElement(String(peer.encryptRequestBody(Json.encodeToString(JsonElement.serializer(), v["body"]!!).toByteArray())))
        for (field in v["fields"]!!.jsonArray.objs()) {
            val pointer = field["pointer"].str()
            val label = label(field["label"].str())
            val wire = value(pointer, sealed)!!.jsonPrimitive.content.hexToBytes()
            assertEquals(pointer, field["plaintext"].str(), String(E2EEEnvelope.open(wire, model.xPriv, peer.requestAAD.field(label)), Charsets.UTF_8))
            assertTrue("$pointer: no AAD", fails { E2EEEnvelope.open(wire, model.xPriv) })
            assertTrue("$pointer: another reply key", fails { E2EEEnvelope.open(wire, model.xPriv, other.requestAAD.field(label)) })
            for (wrong in E2EEFieldLabel.entries) if (wrong != label)
                assertTrue("$pointer under ${wrong.label}", fails { E2EEEnvelope.open(wire, model.xPriv, peer.requestAAD.field(wrong)) })
        }
    }

    /** A protected field that holds a type with no sealed form is refused, never sent in the clear. */
    @Test fun aProtectedFieldOfTheWrongTypeIsRefused() {
        val peer = ReferencePeer(E2EETestSupport.Model().edPub)
        val bodies = listOf(
            """{"messages":[{"role":"user","content":"hi","name":7}]}""",
            """{"messages":[{"role":"assistant","reasoning_content":["a"]}]}""",
            """{"messages":[{"role":"assistant","tool_calls":[{"function":{"name":"f","arguments":{"q":1}}}]}]}""",
            """{"messages":[{"role":"user","audio":{"data":1}}]}""",
            """{"messages":[],"tools":[{"type":"function","function":{"name":true}}]}""",
            """{"messages":[],"tool_choice":{"type":"function","function":{"name":3}}}""",
            """{"messages":[],"function_call":{"name":["x"]}}""",
        )
        for (body in bodies) {
            val t = failsWith { peer.encryptRequestBody(body.toByteArray()) }
            assertTrue("$body: $t", t is ReferenceE2EEError)
        }
    }

    // MARK: - Negative request cases

    @Test fun everyNegativeRequestCaseFailsToOpen() {
        val modelSecret = Ed25519ToX25519.privateKey(vector["modelSeed"].hex())
        val cases = kit["negativeRequests"]!!.jsonArray.objs()
        assertEquals(5, cases.size)
        for (c in cases) assertTrue(c["name"].str(), fails { E2EEEnvelope.open(c["ciphertext"].hex(), modelSecret, c["aad"].hex()) })
    }

    /** Audit (2): the reference keeps a no-AAD path for v2; a v3 request field can never be sealed through it. */
    @Test fun aRequestFieldIsNeverSealedWithoutTheV3AAD() {
        val model = E2EETestSupport.x25519Key().let { Ed25519ToX25519.x25519PublicKey(it) }
        val peer = ReferencePeer(E2EETestSupport.Model().edPub)
        val bads = listOf(ByteArray(0),
            "nearai-e2ee-request-v2".toByteArray() + byteArrayOf(2) + ByteArray(32) + byteArrayOf(0) + "x".toByteArray(),
            peer.requestAAD.prefix, "nearai-e2ee-request-v3".toByteArray())
        for (aad in bads) {
            val t = failsWith { E2EEEnvelope.sealRequestField("hi".toByteArray(), model, aad) }
            assertTrue("${aad.toHex()}: $t", t === ReferenceE2EEError.MissingRequestAAD)
        }
        E2EEEnvelope.sealRequestField("hi".toByteArray(), model, peer.requestAAD.field(E2EEFieldLabel.MESSAGES_CONTENT))
    }

    // MARK: - Replies

    private fun replyPeer(): ReferencePeer = ReferencePeer(vector["replySeed"].hex(), vector["modelPublic"].hex())

    @Test fun theReplyVectorsOpenInJSONAndSSE() {
        val opener = E2EEReplyOpener(replyPeer())
        val vectors = kit["responses"]!!.jsonArray.objs()
        assertEquals(2, vectors.size)
        for (v in vectors) {
            val name = v["name"].str()
            if (v["streaming"]?.jsonPrimitive?.boolean == true) {
                val wire = v["wireLines"]!!.jsonArray.map { it.jsonPrimitive.content }
                val expected = v["expectedLines"]!!.jsonArray.map { it.jsonPrimitive.content }
                assertEquals(wire.size, expected.size)
                for ((line, want) in wire.zip(expected)) {
                    val got = opener.openSSELine(line)
                    if (want.startsWith("data: {"))
                        assertTrue("$name: $want\n got $got", same(Json.parseToJsonElement(got.removePrefix("data: ")), Json.parseToJsonElement(want.removePrefix("data: "))))
                    else assertEquals(name, want, got)
                }
            } else {
                assertTrue(name, same(opener.openChat(v["wire"].obj(), streaming = false), v["expected"]))
            }
        }
    }

    @Test fun everyNegativeReplyCaseIsRefused() {
        val opener = E2EEReplyOpener(replyPeer())
        val cases = kit["negativeResponses"]!!.jsonArray.objs()
        assertEquals(30, cases.size)
        for (c in cases) {
            val name = c["name"].str()
            if (c["streaming"]?.jsonPrimitive?.boolean == true) {
                val t = failsWith { opener.openSSELine(c["line"].str()) }
                assertTrue("$name: $t", t is ReferenceE2EEError)
            } else {
                val body = c["body"].obj()
                val t = failsWith { opener.openChat(body, streaming = false) }
                assertTrue("$name: $t", t is ReferenceE2EEError)
                val line = "data: " + Json.encodeToString(JsonElement.serializer(), asChunk(body))
                val t2 = failsWith { opener.openSSELine(line) }
                assertTrue("$name (as a stream chunk): $t2", t2 is ReferenceE2EEError)
            }
        }
    }

    /** The same body as a stream chunk: `message` becomes `delta`. */
    private fun asChunk(body: JsonObject): JsonObject {
        val choices = body["choices"] as? JsonArray ?: return body
        return JsonObject(body + ("choices" to JsonArray(choices.map { choice ->
            val c = choice as? JsonObject ?: return@map choice
            JsonObject(c.entries.associate { (k, v) -> (if (k == "message") "delta" else k) to v })
        })))
    }
}
