package ai.teemoon.confidential

import ai.near.inference.AttestationReport
import ai.near.inference.ClientBinding
import ai.near.inference.E2eeModelKey
import ai.near.inference.ErrorCode
import ai.near.inference.HttpTransport
import ai.near.inference.NearAIException
import ai.near.inference.PostQuantumBinding
import ai.near.inference.SdkEnvironment
import ai.near.inference.SigningAlgorithm
import ai.near.inference.SigningIdentity
import ai.near.inference.TransportRequest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.bouncycastle.math.ec.rfc8032.Ed25519
import org.bouncycastle.pqc.crypto.xwing.XWingKeyGenerationParameters
import org.bouncycastle.pqc.crypto.xwing.XWingKeyPairGenerator
import org.bouncycastle.pqc.crypto.xwing.XWingPublicKeyParameters
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.security.SecureRandom

class PostQuantumKeysTest {
    private companion object { const val RECORDED_AT = 1_798_777_200L }
    init { TestEngine.install() }

    private val model = "z-ai/glm"
    private val xwing = (XWingKeyPairGenerator().apply { init(XWingKeyGenerationParameters(SecureRandom())) }.generateKeyPair().public as XWingPublicKeyParameters).encoded
    private val signing = ByteArray(1952) { (it * 7).toByte() }
    private val nonce = ByteArray(32) { 9 }

    private fun entry(vararg change: Pair<String, String>) = JsonObject((mapOf("signing_algo" to "ml-dsa-65", "key_mode" to "ephemeral", "model_name" to model,
        "encryption_public_key" to xwing.toHex(), "signing_public_key" to signing.toHex()) + change).mapValues { JsonPrimitive(it.value) })

    // protects: the gateway's report is taken in ECDSA or Ed25519 only; a model's also in ML-DSA-65 and in nothing else
    @Test fun eachReportIsTakenOnlyInAnAlgorithmTheAppAsksFor() = runBlocking {
        val nobody = object : HttpTransport {
            override suspend fun stream(request: TransportRequest) = error("nothing here streams")
            override suspend fun send(request: TransportRequest): Nothing = throw java.io.IOException("offline")
        }
        val classic = setOf(SigningAlgorithm.ED25519, SigningAlgorithm.ECDSA)
        for (algorithm in SigningAlgorithm.entries) for (gateway in listOf(true, false)) {
            var read = false
            val verifier = ReportVerifier.Sdk(SdkEnvironment(nobody), over = { _, _ -> read = true; throw NearAIException(ErrorCode.API_TRANSPORT_FAILED) })
            val report = AttestationReport(signer = SigningIdentity(algorithm, "00"))
            val e = runCatching { if (gateway) verifier.gateway(report, ClientBinding("00")) else verifier.model(report, ClientBinding("00")) }.exceptionOrNull() as NearAIException
            assertEquals("$algorithm gateway=$gateway", algorithm in (if (gateway) classic else classic + SigningAlgorithm.ML_DSA_65), read)
            if (!read) assertEquals(NearSdk.Outcome.CANT, NearSdk.outcome(e, if (gateway) NearSdk.Leg.GATEWAY else NearSdk.Leg.LISTED))
        }
    }

    // protects: a message is sealed to an Ed25519 key or an ML-DSA-65 machine's X-Wing key, never to another kind
    @Test fun aMessageIsSealedOnlyToAKeyOfAKindTheAppAsksFor() {
        val ed25519 = ByteArray(32).also { Ed25519.generatePublicKey(ByteArray(32) { 1 }, 0, it, 0) }.toHex()
        assertNull(E2EEPeer.of(E2eeModelKey.of(SigningAlgorithm.ECDSA, ed25519 + ed25519)))
        assertNull(E2EEPeer.of(E2eeModelKey.of(SigningAlgorithm.ML_DSA_87, "ab".repeat(2592), xwing.toHex())))
        val sealed = E2EEPeer.of(E2eeModelKey.of(SigningAlgorithm.ML_DSA_65, signing.toHex(), xwing.toHex()))!!.seal("https://cloud-api.near.ai/v1/chat/completions", """{"model":"$model","stream":true}""".toByteArray())
        assertEquals("ml-dsa-65", sealed.headers["X-Signing-Algo"])
        assertEquals(PostQuantumKeys.of(entry(), model)!!.sealedKey.id, sealed.headers["X-Model-Pub-Key"])
        assertNotNull(sealed.responseContext)
    }

    // protects: teemoon's own reading of a machine's key id and of what its hardware report must carry is the one near.ai's SDK verifies
    @Test fun teemoonsReadingOfAMachinesKeysIsTheSdks() {
        val keys = PostQuantumKeys.of(entry(), model)!!
        val sdk = PostQuantumBinding.model(SigningAlgorithm.ML_DSA_65, model, xwing, signing)!!
        assertEquals(sdk.pin.toHex(), keys.sealedKey.id)
        assertEquals(NearEncryption.POST_QUANTUM, keys.sealedKey.encryption)
        assertArrayEquals(sdk.pin, PostQuantumBinding.modelPin(SigningAlgorithm.ML_DSA_65, model, xwing, signing, nonce, keys.reportData(nonce)))
        assertArrayEquals(keys.reportData(nonce), ModelCandidates.reportData(entry(), keys.sealedKey, model, nonce.toHex()))
    }

    // protects: an entry offers a post-quantum key only as an ML-DSA-65 machine with a new key of its own, for the model asked for
    @Test fun anEntryThatIsNotAPostQuantumMachineOfThisModelOffersNoKey() {
        for (change in listOf("signing_algo" to "ed25519", "signing_algo" to "ml-dsa-87", "key_mode" to "", "model_name" to "another/model", "model_name" to model.uppercase(),
            "encryption_public_key" to "ab".repeat(32), "signing_public_key" to "ab".repeat(32), "encryption_public_key" to "zz"))
            assertNull("$change", ModelCandidates.offered(entry(change), NearEncryption.POST_QUANTUM, model))
        assertNull(ModelCandidates.offered(entry(), NearEncryption.TODAY, model))
        assertNull(ModelCandidates.sealedKey(listOf(entry(), entry("model_name" to "another/model")), model, NearEncryption.POST_QUANTUM))
    }

    // protects: a post-quantum entry whose hardware report carries anything but the digest of its keys, this model and this nonce is never clean
    @Test fun aPostQuantumEntryIsHeldToTheWholeReportData() {
        val keys = PostQuantumKeys.of(entry(), model)!!
        assertNull(ModelCandidates.reportData(entry(), keys.sealedKey, "another/model", nonce.toHex()))
        assertNull(ModelCandidates.reportData(entry(), keys.sealedKey, model, "00"))
        assertEquals(false, keys.reportData(nonce).contentEquals(keys.reportData(ByteArray(32) { 8 })))
        val other = PostQuantumKeys.of(entry("signing_public_key" to ByteArray(1952) { 1 }.toHex()), model)!!
        assertEquals(false, keys.sealedKey == other.sealedKey)
        assertNull(ModelCandidates.reportData(entry(), other.sealedKey, model, nonce.toHex()))
    }

    private class Recorded(name: String) {
        private val whole = Json.parseToJsonElement(PostQuantumKeysTest::class.java.getResource("/fixtures/nearai-live-20270101/nearai_live_${name}_post_quantum_20270101.json")!!.readText()).jsonObject
        val nonce = (whole.getValue("nonce") as JsonPrimitive).content
        val entries = ModelCandidates.list(whole.getValue("report").toString().toByteArray())
        val model = (entries.first().getValue("model_name") as JsonPrimitive).content
    }

    // protects: near.ai's real post-quantum lists pass teemoon's own reading, each machine with a key of its own, and fail it for another nonce, model or key
    @Test fun nearAisRecordedPostQuantumListsPassTeemoonsOwnReading() {
        val intel = Recorded("glm53flash")
        val listKey = ModelCandidates.sealedKey(intel.entries, intel.model, NearEncryption.POST_QUANTUM)!!
        assertEquals(intel.entries.size, intel.entries.map { ModelCandidates.offered(it, NearEncryption.POST_QUANTUM, intel.model)!! }.toSet().size)
        for (entry in intel.entries) {
            assertEquals(ModelCandidates.Result.Clean, ModelCandidates.check(entry, listKey, intel.model, intel.nonce, null, null))
            assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.KEY_NOT_IN_QUOTE), ModelCandidates.check(entry, listKey, intel.model, "00".repeat(32), null, null))
            assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.KEY_DIFFERS), ModelCandidates.check(entry, listKey, "another/model", intel.nonce, null, null))
            val swapped = JsonObject(entry + ("encryption_public_key" to JsonPrimitive("07".repeat(1216))))
            assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.KEY_NOT_IN_QUOTE), ModelCandidates.check(swapped, listKey, intel.model, intel.nonce, null, null))
            assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.KEY_DIFFERS), ModelCandidates.check(entry, NearSealedKey.today(ByteArray(32) { 1 }), intel.model, intel.nonce, null, null))
        }
        val amd = Recorded("dsv41_1214")
        for (entry in amd.entries) {
            val key = ModelCandidates.offered(entry, NearEncryption.POST_QUANTUM, amd.model)!!
            val signed = SnpEvidence.decode(ModelCandidates.snpEvidenceHex(entry)!!).report.reportData
            assertArrayEquals(signed, ModelCandidates.reportData(entry, key, amd.model, amd.nonce))
        }
        val amdKey = ModelCandidates.sealedKey(amd.entries, amd.model, NearEncryption.POST_QUANTUM)!!
        val body = JsonObject(mapOf("model_attestations" to JsonArray(amd.entries))).toString().toByteArray()
        val chips = runBlocking { AttestationService.snpAnswers(body, AmdFixtures.check, RECORDED_AT) }
        val judged = ModelCandidates.enclaves(amd.entries, amd.nonce, amdKey, amd.model, chips, null)!!
        assertEquals("AMD's own chain and teemoon's own rules pass both machines under post-quantum keys", listOf(ModelCandidates.Result.Clean, ModelCandidates.Result.Clean), judged.enclaves.map { it.result })
        assertEquals(2, judged.enclaves.map { it.sealedKey }.toSet().size)
        val replayed = ModelCandidates.enclaves(amd.entries, "00".repeat(32), amdKey, amd.model, chips, null)!!
        assertEquals(listOf(false, false), replayed.enclaves.map { it.result == ModelCandidates.Result.Clean })
    }

    // protects: near.ai's recorded post-quantum list passes the SDK's checks as the app asks, and a message is sealed to each machine's own key
    @Test fun aRecordedPostQuantumListIsVerifiedAndSealedToEachMachinesOwnKey() = runBlocking {
        val intel = Recorded("glm53flash")
        val body = JsonObject(mapOf("model_attestations" to JsonArray(intel.entries))).toString().toByteArray()
        val asked = mutableListOf<String>()
        val reports = NearKit.reports(listNonce = intel.nonce, env = TestSdk(KdsFixtures(), RECORDED_AT).env)
        val list = reports.list("https://gw.invalid/v1", intel.model, "", SeamTransport { url, _ -> asked += url; Triple(200, body, null) }) { null } as NearReports.Listed.Given
        assertEquals(NearEncryption.POST_QUANTUM, list.encryption)
        assertEquals("the post-quantum list is enough: today's is never asked", 1, asked.size)
        val checks = list.reports.map { reports.check(it, list.binding) }
        val listKey = ModelCandidates.sealedKey(list.entries, intel.model, list.encryption)!!
        val listed = ModelCandidates.enclaves(list.entries, list.nonce, listKey, intel.model, emptyMap(), checks)!!
        assertEquals(List(5) { ModelCandidates.Result.Clean }, listed.enclaves.map { it.result })
        assertEquals(5, listed.enclaves.map { it.sealedKey }.toSet().size)
        for ((at, check) in checks.withIndex()) {
            val key = listed.enclaves[at].sealedKey!!
            assertEquals(key, check.sealedKey)
            val sealed = E2EEPeer.of(check, key)!!.seal("https://gw.invalid/v1/chat/completions", """{"model":"${intel.model}","messages":[{"role":"user","content":"hi"}],"stream":true}""".toByteArray())
            assertEquals(key.id, sealed.headers["X-Model-Pub-Key"])
            assertEquals("ml-dsa-65", sealed.headers["X-Signing-Algo"])
            assertNull("no other machine's key opens it", E2EEPeer.of(check, listed.enclaves[(at + 1) % 5].sealedKey!!))
        }
        assertNull(reports.check(list.reports[0], ClientBinding("5a".repeat(32))).verified)

        val record = AttestationRecord(composeHash = "", mrtd = "", osImageHash = "", intelQuote = "", composeManifest = null, gpuArch = null, gpuNodeComposeHash = null,
            modelFileHash = null, signingAddress = null, gpuSigningAddress = null, sealedKey = listed.enclaves[0].sealedKey, quoteVerification = null, gpuQuoteVerification = null,
            modelQuoteVerification = null, fetchedAt = java.time.Instant.now(), providerID = "p", model = intel.model, modelCheck = checks[0], modelCandidates = listed)
        val stale = StaleKeys()
        var peer = E2EEPeer.of(record)!!
        val sealedTo = mutableListOf(peer.sealedKey)
        repeat(4) {
            assertEquals(false, stale.holdsEveryKeyOf(record))
            stale.note(peer.sealedKey, record)
            peer = stale.current(peer, record)!!
            sealedTo += peer.sealedKey
        }
        assertEquals("each machine once, the record's own first", listed.enclaves.map { it.sealedKey }, sealedTo)
        stale.note(peer.sealedKey, record)
        assertNull("no key is left: nothing is sealed, and never with today's encryption", stale.current(peer, record))
        assertEquals("the record is spent and is checked again", true, stale.holdsEveryKeyOf(record))
        val next = record.copy(fetchedAt = record.fetchedAt.plusSeconds(60))
        assertEquals("a new record starts clean, whatever keys it names", false, stale.holdsAny(next))
        assertEquals(record.sealedKey, stale.current(E2EEPeer.of(next)!!, next)?.sealedKey)
    }

    // protects: only near.ai's own answer for a stale key moves a sealed message to the next machine
    @Test fun onlyNearAisStaleKeyAnswersAreStale() {
        fun body(code: String) = """{"error":{"message":"x","code":"$code"}}"""
        assertEquals(true, StaleModelKey.says(409, body("stale_model_key")))
        assertEquals(true, StaleModelKey.says(429, body("ephemeral_replica_unavailable")))
        assertEquals(true, StaleModelKey.says(503, body("ephemeral_replica_unavailable")))
        for ((status, text) in listOf(409 to body("ephemeral_replica_unavailable"), 429 to body("stale_model_key"), 500 to body("stale_model_key"), 409 to body("conflict"),
            429 to body("rate_limited"), 409 to "", 409 to "stale_model_key", 200 to body("stale_model_key"), 409 to """{"error":"stale_model_key"}"""))
            assertEquals("$status $text", false, StaleModelKey.says(status, text))
        assertEquals(false, StaleModelKey.says(409, null))
    }
}
