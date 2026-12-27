// docs/SDK_ADOPTION.md, step 7 (android leads, 2026-12-22; iOS port pending (1.2.2)): what near.ai's shared SDK seals and opens for teemoon.
package ai.teemoon.confidential

import ai.teemoon.nearai.E2eeKey
import ai.teemoon.nearai.E2eeModelKey
import ai.teemoon.nearai.E2eeV4
import ai.teemoon.nearai.crypto.Entropy
import ai.teemoon.nearai.HttpHeaders
import ai.teemoon.nearai.PreparedE2eeChatRequest
import ai.teemoon.nearai.RequestPurpose
import ai.teemoon.nearai.SdkClockApi
import ai.teemoon.nearai.SigningAlgorithm
import ai.teemoon.nearai.TransportRequest
import ai.teemoon.nearai.crypto.Ed25519
import ai.teemoon.nearai.testing.FixedClock
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant

@OptIn(SdkClockApi::class)
class E2EESealTest {
    private val url = "https://cloud-api.near.ai/v1/chat/completions"
    private val fixture = Json.parseToJsonElement(javaClass.getResourceAsStream("/e2ee-v4.sdk.json")!!.reader().readText()).jsonObject
    private fun suite(name: String) = fixture.getValue("suites").jsonObject.getValue(name).jsonObject
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
    private fun JsonObject.hex(k: String) = s(k).hexToBytes()
    private fun JsonObject.o(k: String) = getValue(k).jsonObject

    // MARK: - The kit's v4 vectors, through what ships

    /** The kit's client key, nonce and time through the SDK's own door for them (the test source set is its friend), opened with the kit's model key. */
    @Test fun theSealMakesTheKitsFrameUnderTheKitsAad() {
        val s = suite("ed25519")
        for (which in listOf("request", "stream_request")) {
            val req = s.o(which); val inner = req.o("inner_json").toString().toByteArray()
            // in the order the SDK draws: the client's key, the request's nonce, then the envelope's own
            val drawn = ArrayDeque(listOf(s.hex("client_private_key_hex"), s.hex("request_nonce_hex"), ByteArray(32) { 7 }, ByteArray(24) { 9 }))
            val sealed = SealedChat(PreparedE2eeChatRequest.prepareV4(TransportRequest("POST", url, HttpHeaders(), inner, purpose = RequestPurpose.INFERENCE),
                E2eeModelKey.of(SigningAlgorithm.ED25519, s.s("model_public_key_hex")), "", null, FixedClock(Instant.ofEpochSecond(s.getValue("unix_secs").jsonPrimitive.long)),
                Entropy { n -> drawn.removeFirst().also { assertEquals("bytes asked for", it.size, n) } }))
            assertEquals(which, mapOf("Content-Type" to "application/json", "X-Signing-Algo" to "ed25519", "X-Client-Pub-Key" to s.s("client_public_key_header_hex"),
                "X-Model-Pub-Key" to s.s("model_public_key_hex"), "X-No-Aliasing" to "true", "X-Encryption-Version" to "4"), sealed.headers)
            val outer = Json.parseToJsonElement(String(sealed.body)).jsonObject
            assertEquals(setOf("model", "stream", "encrypted_request"), outer.keys)
            assertEquals(s.s("model"), outer.s("model")); assertEquals(req.s("stream"), outer.s("stream"))
            // the model's side, by teemoon's own reading: the kit's AAD opens it, and the frame is the kit's version, time, nonce and body
            val blob = outer.hex("encrypted_request")
            val shared = ByteArray(32).also { org.bouncycastle.math.ec.rfc7748.X25519.calculateAgreement(Ed25519ToX25519.privateKey(s.hex("model_private_key_hex")), 0, blob, 0, it, 0) }
            val frame = XChaChaPoly.open(XChaChaPoly.SealedBox.fromCombined(blob.copyOfRange(32, blob.size)), E2EEEnvelope.deriveKey(shared), req.hex("aad_hex"))
            assertArrayEquals(which, E2EEV4.requestFrame(inner, s.getValue("unix_secs").jsonPrimitive.long, s.hex("request_nonce_hex")), frame)
        }
    }

    @Test fun theKitsRepliesOpenAndItsAbortDoesNot() {
        for (name in listOf("ecdsa", "ed25519")) {
            val s = suite(name); val algo = SigningAlgorithm.fromWireName(name)!!
            val secret = s.hex("client_private_key_hex").let { if (algo == SigningAlgorithm.ED25519) Ed25519.x25519Secret(it) else it }
            fun stream() = s.o("stream_request").hex("shared_secret_hex").let { E2eeV4.StreamDecryptor(E2eeKey(algo, s.s("client_public_key_header_hex"), secret), it, s.hex("request_nonce_hex"), s.s("endpoint_path"), true) }
            fun record(key: String, hex: String) = "data: ${JsonObject(mapOf(key to JsonPrimitive(hex)))}\n\n".toByteArray()
            val sse = s.o("sse"); val events = sse.getValue("events").jsonArray.map { it.jsonObject }
            val open = stream()
            for (e in events) assertEquals(name, e["plaintext"], Json.parseToJsonElement(String(open.decrypt(record("encrypted_event", e.s("ciphertext_hex")))!!).removePrefix("data: ")))
            assertNull(open.decrypt(record("encrypted_end", sse.o("end").s("ciphertext_hex")))); assertNotNull(open.decrypt("data: [DONE]\n\n".toByteArray())); open.finish()
            val aborted = stream().also { it.decrypt(record("encrypted_event", events[0].s("ciphertext_hex"))) }
            assertTrue("$name: an abort ends the turn", runCatching { aborted.decrypt(record("encrypted_abort", sse.o("abort").s("ciphertext_hex"))) }.isFailure)
        }
    }

    // MARK: - Two readings of the format

    private fun chat(text: String) = ModelEnclave.obj("model" to "m", "stream" to true, "messages" to listOf(mapOf("role" to "user", "content" to text))).toString().toByteArray()
    private fun SealedChat.reply(vararg reads: String): Result<String> = runCatching { runBlocking { open(reads.toList().asFlow().let { f -> flow { f.collect { emit(it.toByteArray()) } } }).toList().joinToString("") { String(it) } } }

    /** What the SDK seals is opened by code that shares nothing with it, and what that code answers the SDK opens, however the network cuts it. */
    @Test fun theModelsOwnReadingOpensWhatIsSealedAndIsOpenedInTurn() {
        val model = ModelEnclave(); val peer = model.peer()
        val a = peer.seal(url, chat("one")); val b = peer.seal(url, chat("one"))
        assertFalse("a fresh key and nonce every time", a.body.contentEquals(b.body) || a.headers["X-Client-Pub-Key"] == b.headers["X-Client-Pub-Key"])
        assertFalse(String(a.body).contains("one"))
        val opened = model.open(a.headers["X-Client-Pub-Key"], String(a.body))
        assertEquals(String(chat("one")), opened.plaintext)
        val answer = opened.answer("Hel", "lo ✓")
        for (size in listOf(1, 7, 100, answer.length)) {
            val got = a.reply(*answer.chunked(size).toTypedArray()).getOrThrow()
            assertTrue("$size at a time", got.contains("Hel") && got.contains("lo ✓") && got.endsWith("data: [DONE]\n\n"))
        }
        assertTrue("another request's reply does not open", b.reply(answer).exceptionOrNull() === E2EEError.DecryptionFailed)
        assertTrue("nor one cut short", a.reply(answer.substringBeforeLast("data: ").substringBeforeLast("data: ")).exceptionOrNull() === E2EEError.DecryptionFailed)
        assertTrue("nor a plaintext one", a.reply("data: {\"id\":\"x\",\"choices\":[]}\n\ndata: [DONE]\n\n").exceptionOrNull() === E2EEError.DecryptionFailed)
    }

    /** A network failure stays one: it is retried and worded as such, never as a reply that would not open. */
    @Test fun aFailureOfTheNetworkIsNotADecryptFailure() {
        val sealed = ModelEnclave().peer().seal(url, chat("one")); val gone = IOException("reset")
        assertTrue(runCatching { runBlocking { sealed.open(flow { throw gone }).toList() } }.exceptionOrNull().let { it === gone || it?.cause === gone })
    }

    // MARK: - The key

    /** Only a record's own verified report gives a key that seals: not its key field alone, not another report's, not one whose check failed. */
    @Test fun onlyAVerifiedReportsKeySeals() {
        val key = ModelEnclave().edPub
        val plain = AttestationRecord.preview.copy(modelEd25519PubKey = key)
        val unverified = E2EEPeer.of(plain)
        assertNotNull("a record with a key and no check still reads as sealable (previews)", unverified)
        assertTrue("and seals nothing", runCatching { unverified!!.seal(url, chat("x")) }.exceptionOrNull() === E2EEError.EncryptionFailed)
        val failed = ReportCheck(null, NearSdk.Outcome.HARD, DcapOutcome.CrossCheck, why = ModelCandidates.Why.QUOTE_POLICY)
        assertNull("a report that failed gives no peer", E2EEPeer.of(plain.copy(modelCheck = failed)))
        assertNull("no key, no peer", E2EEPeer.of(plain.copy(modelEd25519PubKey = null)))
        // the record's own report, and another's (security review, 2026-12-23: "not another report's" was said above and held by nothing)
        fun passed(of: ByteArray) = ReportCheck(verifiedReport(ai.teemoon.nearai.SigningIdentity(SigningAlgorithm.ED25519, of.toHex()), signingPublicKey = of.toHex()), null, DcapOutcome.Verified(DcapTcbStatus.UP_TO_DATE, "", ""))
        val own = E2EEPeer.of(plain.copy(modelCheck = passed(key)))
        assertEquals("the record's verified report gives its key", key.toHex(), own?.modelPubKeyHex)
        assertTrue("and seals", runCatching { own!!.seal(url, chat("x")) }.isSuccess)
        assertNull("a verified report of another key gives no peer for this record's", E2EEPeer.of(plain.copy(modelCheck = passed(ModelEnclave().edPub))))
    }

    /** A key whose secret anyone can compute is no peer at all: low order, or the wrong length. */
    @Test fun aKeyThatGivesNoSecretIsNoPeer() {
        assertTrue(E2EEPeer.keyUsable(ModelEnclave().edPub))
        val lowOrder = listOf("0100000000000000000000000000000000000000000000000000000000000000", "0000000000000000000000000000000000000000000000000000000000000000",
            "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f", "c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac037a",
            "26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05").map { it.hexToBytes() }
        for (bad in lowOrder + listOf(ByteArray(31), ByteArray(0))) {
            assertFalse(bad.toHex(), E2EEPeer.keyUsable(bad))
            assertTrue("as teemoon's earlier conversion had it", runCatching { Ed25519ToX25519.publicKey(bad) }.isFailure)
            assertNull(bad.toHex(), E2EEPeer.of(AttestationRecord.preview.copy(modelEd25519PubKey = bad)))
        }
    }
}
