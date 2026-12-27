// ports: teemoonTests/E2EEV4ConformanceTests.swift (iOS v1.3.0; teemoon-ios release/1.1.2, merge 2a5bc4f7; red commit 52260799)
//
// conformance/e2ee-v4.sdk.json: near.ai's v4 vectors, byte-identical to inference-proxy tests/fixtures/e2ee-v4.json
// (provenance in e2ee-v4.sdk.source.json, inference-proxy 71ab6d13). Both suites' request AADs, request frames, response keys,
// JSON reply, SSE events, end and abort must reproduce; the rejection cases are the proxy's and the SDK's.
// The ECDSA request is opened with the vector's shared secret: the app has no secp256k1 and seals only Ed25519.
//
// Android differs from the Swift suite in spelling only: the classpath resource instead of the source tree (so the fixture-pin
// test always runs), and `ReferenceE2EEError.LowOrderPublicKey` where Swift's non-contributory ECDH throws CryptoKit's own error.
// Run against teemoon's own reading of the format (testFixtures, ReferenceE2EE.kt) until the kit retires it (docs/SDK_ADOPTION.md, Q5); what ships is near.ai's SDK, held to the kit in E2EESealTest.
package ai.teemoon.confidential

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.bouncycastle.math.ec.rfc7748.X25519
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class E2EEV4ConformanceTest {
    private fun resource(name: String): ByteArray = javaClass.getResourceAsStream("/$name")!!.readBytes()
    private val raw = resource("e2ee-v4.sdk.json")
    private val fixture = Json.parseToJsonElement(String(raw)).jsonObject

    private fun JsonElement?.obj() = this!!.jsonObject
    private fun JsonElement?.str() = this!!.jsonPrimitive.content
    private fun JsonElement?.hex() = this.str().hexToBytes()
    private fun suiteJson(name: String) = fixture["suites"].obj()[name].obj()
    private val suites = listOf("ecdsa" to E2EESuite.ECDSA, "ed25519" to E2EESuite.ED25519)

    /** `a == b` as JSON values; the vectors' numbers are integers, so structural equality is enough. */
    private fun same(a: JsonElement?, b: JsonElement?) = a == b

    private fun session(s: JsonObject, suite: E2EESuite, request: String, stream: Boolean): E2EEV4Session {
        val reply = E2EEV4.canonicalReplyKey(s["client_public_key_header_hex"].hex(), suite)
        return E2EEV4Session(suite, reply, s[request].obj()["shared_secret_hex"].hex(), s["request_nonce_hex"].hex(), s["endpoint_path"].str(), stream)
    }

    /** Model side of a request: HKDF(shared, suite label) then the suite's AEAD under the request AAD. */
    private fun openRequest(blob: ByteArray, suite: E2EESuite, sharedSecret: ByteArray, aad: ByteArray): ByteArray {
        val info = if (suite == E2EESuite.ED25519) "ed25519_encryption" else "ecdsa_encryption"
        val key = Hkdf.sha256(sharedSecret, ByteArray(0), info.toByteArray(), 32)
        return when (suite) {
            E2EESuite.ED25519 -> XChaChaPoly.open(XChaChaPoly.SealedBox.fromCombined(blob.copyOfRange(32, blob.size)), key, aad)
            E2EESuite.ECDSA -> gcmOpen(blob.copyOfRange(65, blob.size), key, aad)
        }
    }

    private fun gcmOpen(combined: ByteArray, key: ByteArray, aad: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, combined, 0, 12))
            updateAAD(aad)
            doFinal(combined, 12, combined.size - 12)
        }

    /** The proxy's `unpad_request_frame`: version, time, nonce, inner JSON; canonical length and zero padding. */
    private class ParsedRequest(val secs: Long, val nonce: ByteArray, val inner: ByteArray)

    private fun parseRequestFrame(b: ByteArray): ParsedRequest {
        assertTrue(b.size >= 29 && b[0] == 4.toByte())
        val secs = b.copyOfRange(1, 9).fold(0L) { acc, x -> acc shl 8 or (x.toLong() and 0xff) }
        val length = b.copyOfRange(25, 29).fold(0) { acc, x -> acc shl 8 or (x.toInt() and 0xff) }
        assertEquals(E2EEV4.paddedLength(29 + length, 256), b.size)
        assertTrue(b.copyOfRange(29 + length, b.size).all { it == 0.toByte() })
        return ParsedRequest(secs, b.copyOfRange(9, 25), b.copyOfRange(29, 29 + length))
    }

    /** Seals a reply frame the way the proxy does, for rejection cases the fixture does not carry. */
    private fun sealReply(obj: JsonObject, session: E2EEV4Session, salt: ByteArray, kind: E2EEV4.FrameKind, seq: Long, isFinal: Boolean): String {
        val json = obj.toString().toByteArray()
        var frame = byteArrayOf(0, 0, (json.size shr 8).toByte(), json.size.toByte()) + json
        frame += ByteArray(E2EEV4.paddedLength(frame.size, 64) - frame.size)
        val key = E2EEV4.responseKey(session.sharedSecret, salt, session.suite, session.replyKey, session.requestNonce)
        val aad = E2EEV4.responseAAD(session.suite, session.replyKey, session.requestNonce, salt, session.path, session.stream, kind, seq, isFinal)
        return (salt + XChaChaPoly.seal(frame, key, null, aad).combined).toHex()
    }

    private fun line(key: String, hex: String, extra: Map<String, JsonElement> = emptyMap()): String =
        JsonObject(extra + (key to JsonPrimitive(hex))).toString()

    private fun expect(error: E2EEV4Error, what: String = "", block: () -> Unit) {
        try { block() } catch (e: E2EEV4Error) { assertEquals(what, error, e); return }
        fail("expected $error $what")
    }

    // MARK: - The fixture itself

    @Test fun theFixtureIsThePinnedFileByteForByte() {
        val source = Json.parseToJsonElement(String(resource("e2ee-v4.sdk.source.json"))).jsonObject
        assertEquals("abaa9f06069c0cb9a79f7f9c7256b164d3f4bde18c14009205fe9ce541723210", source["sha256"].str())
        assertEquals(source["sha256"].str(), MessageDigest.getInstance("SHA-256").digest(raw).toHex())
        assertEquals(4, fixture["version"]!!.jsonPrimitive.int)
    }

    @Test fun padmeBucketsMatchEveryCase() {
        val cases = fixture["padme_cases"]!!.jsonArray
        assertEquals(16, cases.size)
        for (c in cases.map { it.jsonObject }) {
            val n = c["input"]!!.jsonPrimitive.int
            assertEquals("padme($n)", c["padme"]!!.jsonPrimitive.int, E2EEV4.padme(n))
            assertEquals("request bucket($n)", c["req_padded"]!!.jsonPrimitive.int, E2EEV4.paddedLength(n, 256))
            assertEquals("response bucket($n)", c["resp_padded"]!!.jsonPrimitive.int, E2EEV4.paddedLength(n, 64))
        }
    }

    // MARK: - Requests

    @Test fun requestAADAndFrameReproduce() {
        for ((name, suite) in suites) {
            val s = suiteJson(name)
            assertEquals(suite.id, s["suite_id"]!!.jsonPrimitive.int)
            val reply = E2EEV4.canonicalReplyKey(s["client_public_key_header_hex"].hex(), suite)
            assertArrayEquals(s["canonical_reply_public_key_hex"].hex(), reply)
            val model = s["model"].str()
            val path = s["endpoint_path"].str()
            assertEquals(E2EEV4.CHAT_PATH, path)
            for ((key, stream) in listOf("request" to false, "stream_request" to true)) {
                val req = s[key].obj()
                assertEquals(stream, req["stream"]!!.jsonPrimitive.content.toBoolean())
                val aad = E2EEV4.requestAAD(suite, reply, path, model, stream)
                assertArrayEquals("$name $key AAD", req["aad_hex"].hex(), aad)
                val frame = openRequest(req["ciphertext_hex"].hex(), suite, req["shared_secret_hex"].hex(), aad)
                val parsed = parseRequestFrame(frame)
                assertEquals(s["unix_secs"]!!.jsonPrimitive.long, parsed.secs)
                assertArrayEquals(s["request_nonce_hex"].hex(), parsed.nonce)
                assertTrue("$name $key inner JSON", same(Json.parseToJsonElement(String(parsed.inner)), req["inner_json"]))
                assertArrayEquals("$name $key frame rebuilt byte-exact", frame, E2EEV4.requestFrame(parsed.inner, parsed.secs, parsed.nonce))
            }
        }
    }

    @Test fun theEd25519SharedSecretIsTheModelSideECDH() {
        val s = suiteJson("ed25519")
        val seed = s["model_private_key_hex"].hex()
        val modelX = Ed25519ToX25519.privateKey(seed)
        val modelEdPub = ByteArray(32).also { org.bouncycastle.math.ec.rfc8032.Ed25519.generatePublicKey(seed, 0, it, 0) }
        assertArrayEquals(s["model_public_key_hex"].hex(), modelEdPub)
        for (key in listOf("request", "stream_request")) {
            val req = s[key].obj()
            val eph = req["ciphertext_hex"].hex().copyOfRange(0, 32)
            val shared = ByteArray(32).also { assertTrue(X25519.calculateAgreement(modelX, 0, eph, 0, it, 0)) }
            assertArrayEquals(key, req["shared_secret_hex"].hex(), shared)
        }
    }

    /** Our seal, opened model-side with the vector's model key: same AAD, same frame, the session keeps the secret. */
    @Test fun ourSealOpensModelSide() {
        for (key in listOf("request", "stream_request")) {
            val s = suiteJson("ed25519")
            val peer = ReferencePeer(s["client_private_key_hex"].hex(), s["model_public_key_hex"].hex())
            assertEquals(s["client_public_key_header_hex"].str(), peer.clientPubKeyHex)
            val req = s[key].obj()
            val inner = req["inner_json"].obj()
            val secs = s["unix_secs"]!!.jsonPrimitive.long
            val nonce = s["request_nonce_hex"].hex()
            val sealed = E2EEV4.sealChat(inner, peer, nowSecs = secs, nonce = nonce)

            assertEquals("4", sealed.headers["X-Encryption-Version"])
            assertEquals("ed25519", sealed.headers["X-Signing-Algo"])
            assertEquals(s["client_public_key_header_hex"].str(), sealed.headers["X-Client-Pub-Key"])
            assertEquals(s["model_public_key_hex"].str(), sealed.headers["X-Model-Pub-Key"])
            val outer = Json.parseToJsonElement(String(sealed.body)).jsonObject
            assertEquals(setOf("model", "stream", "encrypted_request"), outer.keys)
            assertEquals(s["model"].str(), outer["model"].str())
            assertEquals(req["stream"].str(), outer["stream"].str())

            val blob = outer["encrypted_request"].hex()
            val modelX = Ed25519ToX25519.privateKey(s["model_private_key_hex"].hex())
            val shared = ByteArray(32).also { assertTrue(X25519.calculateAgreement(modelX, 0, blob.copyOfRange(0, 32), 0, it, 0)) }
            assertArrayEquals(shared, sealed.session.sharedSecret)
            val frame = openRequest(blob, E2EESuite.ED25519, shared, req["aad_hex"].hex())
            val parsed = parseRequestFrame(frame)
            assertEquals(secs, parsed.secs)
            assertArrayEquals(nonce, parsed.nonce)
            assertTrue(same(Json.parseToJsonElement(String(parsed.inner)), inner))
            assertEquals(req["stream"].str().toBoolean(), sealed.session.stream)
            assertArrayEquals(nonce, sealed.session.requestNonce)
        }
    }

    @Test fun aFreshSealDrawsAFreshNonceEachTime() {
        val s = suiteJson("ed25519")
        val peer = ReferencePeer(s["model_public_key_hex"].hex())
        val inner = Json.parseToJsonElement("""{"model":"m","messages":[{"role":"user","content":"x"}]}""").jsonObject
        val a = E2EEV4.sealChat(inner, peer)
        val b = E2EEV4.sealChat(inner, peer)
        assertEquals(16, a.session.requestNonce.size)
        assertTrue(!a.session.requestNonce.contentEquals(b.session.requestNonce))
        assertTrue(!a.session.sharedSecret.contentEquals(b.session.sharedSecret))
        assertEquals("no inner stream -> no outer stream", setOf("model", "encrypted_request"), Json.parseToJsonElement(String(a.body)).jsonObject.keys)
    }

    @Test fun aNonContributoryModelKeyNeverSeals() {
        val peer = ReferencePeer.bypassingConversion(fixture["non_contributory_x25519_pub_hex"].hex(), "0".repeat(64))
        try {
            E2EEV4.sealChat(Json.parseToJsonElement("""{"model":"m","messages":[]}""").jsonObject, peer)
            fail("sealed to a non-contributory key")
        } catch (_: ReferenceE2EEError) {
        }
    }

    @Test fun aBodyWithoutAModelOrWithANonBoolStreamIsNotSealed() {
        val peer = ReferencePeer(suiteJson("ed25519")["model_public_key_hex"].hex())
        for (body in listOf("""{"messages":[]}""", """{"model":"m","stream":"yes"}""", """{"model":"m","stream":1}""")) {
            try {
                E2EEV4.sealChat(Json.parseToJsonElement(body).jsonObject, peer)
                fail("sealed $body")
            } catch (e: ReferenceE2EEError) {
                assertEquals(ReferenceE2EEError.EncryptionFailed, e)
            }
        }
    }

    // MARK: - Replies

    @Test fun theJSONReplyOpens() {
        for ((name, suite) in suites) {
            val s = suiteJson(name)
            val session = session(s, suite, "request", stream = false)
            val resp = s["json_response"].obj()
            val salt = s["response_salt_hex"].hex()
            val key = E2EEV4.responseKey(session.sharedSecret, salt, suite, session.replyKey, session.requestNonce)
            assertArrayEquals(name, resp["response_key_hex"].hex(), key)
            val aad = E2EEV4.responseAAD(suite, session.replyKey, session.requestNonce, salt, session.path, false, E2EEV4.FrameKind.RESPONSE, 0, true)
            assertArrayEquals(name, resp["aad_hex"].hex(), aad)
            val outer = JsonObject(mapOf(
                "id" to JsonPrimitive("chatcmpl-v4-vec"), "object" to JsonPrimitive("chat.completion"), "model" to JsonPrimitive("outer-model"),
                "usage" to JsonObject(mapOf("total_tokens" to JsonPrimitive(12))), "encrypted_response" to resp["ciphertext_hex"]!!))
            val opened = E2EEV4.openResponse(outer, session)
            assertTrue(name, same(opened, resp["plaintext"]))
            assertEquals("the sealed model, never the outer one", s["model"].str(), opened["model"].str())
        }
    }

    @Test fun theStreamOpensInOrderAndEndsOnItsCount() {
        for ((name, suite) in suites) {
            val s = suiteJson(name)
            val session = session(s, suite, "stream_request", stream = true)
            val sse = s["sse"].obj()
            val salt = s["response_salt_hex"].hex()
            val key = E2EEV4.responseKey(session.sharedSecret, salt, suite, session.replyKey, session.requestNonce)
            assertArrayEquals(name, sse["response_key_hex"].hex(), key)
            val events = sse["events"]!!.jsonArray.map { it.jsonObject }
            val opener = E2EEV4StreamOpener(session)
            for ((i, ev) in events.withIndex()) {
                assertEquals(i, ev["chunk_seq"]!!.jsonPrimitive.int)
                val aad = E2EEV4.responseAAD(suite, session.replyKey, session.requestNonce, salt, session.path, true, E2EEV4.FrameKind.STREAM_EVENT, i.toLong(), false)
                assertArrayEquals("$name event $i AAD", ev["aad_hex"].hex(), aad)
                val frame = opener.open(line("encrypted_event", ev["ciphertext_hex"].str(), mapOf("id" to JsonPrimitive("chatcmpl-v4-sse"))))
                assertTrue("event $i did not open as an event", frame is E2EEV4StreamOpener.Frame.Event)
                assertTrue(same((frame as E2EEV4StreamOpener.Frame.Event).chunk, ev["plaintext"]))
            }
            assertArrayEquals(salt, opener.pinnedSalt)
            val end = sse["end"].obj()
            val endAAD = E2EEV4.responseAAD(suite, session.replyKey, session.requestNonce, salt, session.path, true, E2EEV4.FrameKind.STREAM_END, 2, true)
            assertArrayEquals(end["aad_hex"].hex(), endAAD)
            val ended = opener.open(line("encrypted_end", end["ciphertext_hex"].str()))
            assertTrue("end did not open", ended is E2EEV4StreamOpener.Frame.End)
            assertEquals(2L, (ended as E2EEV4StreamOpener.Frame.End).chunkCount)
            assertNull(opener.open("[DONE]"))
            opener.finish()
        }
    }

    @Test fun theAbortFrameOpensAsAnAbort() {
        for ((name, suite) in suites) {
            val s = suiteJson(name)
            val session = session(s, suite, "stream_request", stream = true)
            val sse = s["sse"].obj()
            val events = sse["events"]!!.jsonArray.map { it.jsonObject }
            val abort = sse["abort"].obj()
            val salt = s["response_salt_hex"].hex()
            val aad = E2EEV4.responseAAD(suite, session.replyKey, session.requestNonce, salt, session.path, true, E2EEV4.FrameKind.STREAM_ABORT, 1, true)
            assertArrayEquals(name, abort["aad_hex"].hex(), aad)
            val opener = E2EEV4StreamOpener(session)
            opener.open(line("encrypted_event", events[0]["ciphertext_hex"].str()))
            expect(E2EEV4Error.Aborted("upstream_error", "502")) { opener.open(line("encrypted_abort", abort["ciphertext_hex"].str())) }
        }
    }

    // MARK: - Rejections

    @Test fun aStreamThatSkipsReordersOrTruncatesIsRefused() {
        val s = suiteJson("ed25519")
        val session = session(s, E2EESuite.ED25519, "stream_request", stream = true)
        val sse = s["sse"].obj()
        val ev = sse["events"]!!.jsonArray.map { line("encrypted_event", it.obj()["ciphertext_hex"].str()) }
        val end = line("encrypted_end", sse["end"].obj()["ciphertext_hex"].str())

        expect(E2EEV4Error.AuthenticationFailed, "frame 1 first") { E2EEV4StreamOpener(session).open(ev[1]) }
        val short = E2EEV4StreamOpener(session)
        short.open(ev[0])
        expect(E2EEV4Error.AuthenticationFailed, "end at seq 1 is not the vector's end") { short.open(end) }

        val early = E2EEV4StreamOpener(session)
        early.open(ev[0]); early.open(ev[1])
        expect(E2EEV4Error.Truncated) { early.open("[DONE]") }
        expect(E2EEV4Error.Truncated) { early.finish() }

        val after = E2EEV4StreamOpener(session)
        after.open(ev[0]); after.open(ev[1]); after.open(end)
        expect(E2EEV4Error.AfterEnd) { after.open(ev[0]) }

        val plain = session(s, E2EESuite.ED25519, "stream_request", stream = false)
        expect(E2EEV4Error.AuthenticationFailed, "a stream event is not a JSON reply") { E2EEV4StreamOpener(plain).open(ev[0]) }
    }

    @Test fun plaintextChunksErrorsAndExtraOuterKeysAreRefused() {
        val s = suiteJson("ed25519")
        val session = session(s, E2EESuite.ED25519, "stream_request", stream = true)
        val sse = s["sse"].obj()
        val hex0 = sse["events"]!!.jsonArray[0].obj()["ciphertext_hex"].str()
        val o = { E2EEV4StreamOpener(session) }
        expect(E2EEV4Error.UnexpectedOuter("choices")) { o().open("""{"choices":[{"delta":{"content":"hi"}}]}""") }
        expect(E2EEV4Error.UnexpectedOuter("error")) { o().open("""{"error":{"message":"x"}}""") }
        expect(E2EEV4Error.UnexpectedOuter("choices")) { o().open(line("encrypted_event", hex0, mapOf("choices" to JsonArray(emptyList())))) }
        expect(E2EEV4Error.UnexpectedOuter("ciphertext")) { o().open(line("encrypted_event", hex0, mapOf("encrypted_end" to JsonPrimitive(hex0)))) }
        expect(E2EEV4Error.UnexpectedOuter("ciphertext")) { o().open("""{"id":"x"}""") }
        val tampered = hex0.hexToBytes().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        expect(E2EEV4Error.AuthenticationFailed) { o().open(line("encrypted_event", tampered.toHex())) }
        val json = session(s, E2EESuite.ED25519, "request", stream = false)
        val resp = s["json_response"].obj()["ciphertext_hex"]!!
        expect(E2EEV4Error.UnexpectedOuter("choices")) {
            E2EEV4.openResponse(JsonObject(mapOf("encrypted_response" to resp, "choices" to JsonArray(emptyList()))), json)
        }
        expect(E2EEV4Error.UnexpectedOuter("id")) {
            E2EEV4.openResponse(JsonObject(mapOf("encrypted_response" to resp, "id" to JsonPrimitive("someone-else"))), json)
        }
    }

    @Test fun aChangedSaltAndAWrongEndCountAreRefused() {
        val s = suiteJson("ed25519")
        val session = session(s, E2EESuite.ED25519, "stream_request", stream = true)
        val salt = s["response_salt_hex"].hex()
        val other = ByteArray(16) { 0x42 }
        val chunk = Json.parseToJsonElement("""{"choices":[{"index":0,"delta":{"content":"x"}}]}""").jsonObject
        fun event(salt: ByteArray, seq: Long) = line("encrypted_event", sealReply(chunk, session, salt, E2EEV4.FrameKind.STREAM_EVENT, seq, false))

        val swapped = E2EEV4StreamOpener(session)
        swapped.open(event(salt, 0))
        expect(E2EEV4Error.SaltChanged) { swapped.open(event(other, 1)) }

        val counted = E2EEV4StreamOpener(session)
        counted.open(event(salt, 0))
        expect(E2EEV4Error.ChunkCountMismatch(1, 2)) {
            counted.open(line("encrypted_end", sealReply(Json.parseToJsonElement("""{"chunk_count":2}""").jsonObject, session, salt, E2EEV4.FrameKind.STREAM_END, 1, true)))
        }
        val extra = E2EEV4StreamOpener(session)
        expect(E2EEV4Error.ChunkCountMismatch(0, 0)) {
            extra.open(line("encrypted_end", sealReply(Json.parseToJsonElement("""{"chunk_count":0,"more":1}""").jsonObject, session, salt, E2EEV4.FrameKind.STREAM_END, 0, true)))
        }
    }

    @Test fun nonZeroPaddingAndNonCanonicalLengthsAreRefused() {
        val frame = byteArrayOf(0, 0, 0, 2) + "{}".toByteArray() + ByteArray(58)
        assertArrayEquals("{}".toByteArray(), E2EEV4.unpadResponseFrame(frame))
        val dirty = frame.copyOf().also { it[63] = 1 }
        expect(E2EEV4Error.BadFrame) { E2EEV4.unpadResponseFrame(dirty) }
        expect(E2EEV4Error.BadFrame) { E2EEV4.unpadResponseFrame(byteArrayOf(0, 0, 0, 2) + "{}".toByteArray() + ByteArray(122)) }
        expect(E2EEV4Error.BadFrame) { E2EEV4.unpadResponseFrame(byteArrayOf(0, 0, 0, 99) + ByteArray(60)) }
        expect(E2EEV4Error.BadFrame) { E2EEV4.unpadResponseFrame(byteArrayOf(0, 0)) }
    }
}
