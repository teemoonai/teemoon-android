// ports: teemoonTests/NRASServiceTests.swift (iOS v1.3.2) — all fourteen, over the kit's nras class (the recorded
//        near.ai nvidia_payload, its request nonce, NVIDIA's actual response, the JWKS of that moment, the instant
//        every case runs at, and the outcome production answered per case). The seven token negatives mint their
//        own ES384 key, as iOS does. nras.json re-emitted at iOS (the counts are those of
//        teemoonTests/ConformanceVectorsAttestation.swift (iOS v1.3.2): a lost nonce asks with the fault line, a
//        malformed NRAS response fails).
package ai.teemoon.confidential

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.io.IOException

object NrasKit {
    class Case(val note: String, val expectedNonceHex: String?, val response: String?, val outcome: String, val reasonContains: String?)
    private val v by lazy { Json.parseToJsonElement(NrasKit::class.java.getResourceAsStream("/nras.json")!!.readBytes().decodeToString()).jsonObject["vectors"]!!.jsonObject }
    private fun s(o: JsonObject, k: String) = o[k]?.jsonPrimitive?.takeIf { it.isString }?.content
    val nvidiaPayload get() = s(v, "nvidiaPayload")!!
    val requestNonce get() = s(v, "requestNonce")!!
    val nrasResponse get() = s(v, "nrasResponse")!!
    val overallVerdict get() = v["overallVerdict"]!!.jsonPrimitive.content.toBoolean()
    /** NVIDIA's JWKS at capture time (trimmed) and the clock every case runs at (unix seconds). */
    val jwks get() = s(v, "jwks")!!
    val verifiedAt get() = v["verifiedAt"]!!.jsonPrimitive.content.toDouble()
    val cases: List<Case> get() = (v["cases"] as JsonArray).map { it.jsonObject }.map { Case(s(it, "note")!!, s(it, "expectedNonceHex"), s(it, "response"), s(it, "outcome")!!, s(it, "reasonContains")) }
}

class NrasServiceTest {
    private fun stub(response: String?) = NrasHttpClient { _, _ -> response?.toByteArray() ?: throw IOException("unreachable") }
    private fun staticKeys(data: String?) = NrasKeySource { data?.toByteArray() ?: throw IOException("keys unreachable") }
    /** The service as it ran at capture time, against the captured key set. */
    private fun service(response: String?, jwks: String? = NrasKit.jwks, at: Double = NrasKit.verifiedAt, http: NrasHttpClient = stub(response)) =
        NrasService(http, staticKeys(jwks), now = { at })
    private fun kind(v: NrasVerification) = when (v) { NrasVerification.Verified -> "verified"; is NrasVerification.Failed, is NrasVerification.ListedFailed -> "failed"; is NrasVerification.Inconclusive, is NrasVerification.ListedInconclusive -> "inconclusive" }
    private fun reason(v: NrasVerification) = when (v) { is NrasVerification.Failed -> v.reason; is NrasVerification.Inconclusive -> v.reason; else -> null }

    /** realEvidence_verifies, nonceMismatch, missingRecordedNonce, unreachableNRAS, failVerdict, malformedResponse — each answers what production answered. */
    @Test fun everyRecordedCase_answersWhatProductionAnswered() = runBlocking {
        val cases = NrasKit.cases; assertEquals(6, cases.size)
        for (c in cases) {
            val result = service(c.response).verify(NrasKit.nvidiaPayload, c.expectedNonceHex)
            assertEquals(c.note, c.outcome, kind(result))
            c.reasonContains?.let { needle -> assertTrue("${c.note}: '${reason(result)}' should mention '$needle'", reason(result)?.contains(needle) == true) }
        }
        assertEquals("verified", cases.first().outcome)
        // The hard tier: the nonce replay, the tampered token (its ES384 signature no longer verifies) and, since
        // near-gate-nvidia-tls-split (iOS), an unrecognised NVIDIA answer — evidence. Soft: NRAS unreachable,
        // and the lost request nonce, which is teemoon's own fault and says so with the approved line.
        assertEquals(3, cases.count { it.outcome == "failed" }); assertEquals(2, cases.count { it.outcome == "inconclusive" })
    }

    /** A nonce mismatch must fail without any HTTP call. */
    @Test fun nonceMismatch_failsBeforeContactingNRAS() = runBlocking {
        var calls = 0
        val result = service(null, http = { _, _ -> calls++; NrasKit.nrasResponse.toByteArray() }).verify(NrasKit.nvidiaPayload, "00".repeat(32))
        assertTrue(result is NrasVerification.Failed); assertTrue(result.isHardFailure); assertEquals(0, calls)
    }

    /** Unreachable NRAS fails CLOSED (degrades) but is NOT hard — a network blip must never be branded tamper. */
    @Test fun unreachableNRAS_failsClosedButSoft() = runBlocking {
        val result = service(null).verify(NrasKit.nvidiaPayload, NrasKit.requestNonce)
        assertFalse(result.isVerified); assertFalse(result.isHardFailure); assertTrue(result is NrasVerification.Inconclusive)
    }

    // MARK: token checks (1.0.6)

    private fun b64url(d: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(d)

    /** JDK DER ECDSA → JOSE r||s, 48 bytes each. */
    private fun derToJose(der: ByteArray): ByteArray {
        var i = 2
        fun int(): ByteArray { check(der[i] == 0x02.toByte()); val n = der[i + 1].toInt(); val v = der.copyOfRange(i + 2, i + 2 + n); i += 2 + n; return v }
        fun fixed(v: ByteArray) = BigInteger(1, v).toByteArray().let { b -> ByteArray(48).also { out -> val t = b.takeLast(48).toByteArray(); t.copyInto(out, 48 - t.size) } }
        return fixed(int()) + fixed(int())
    }

    private fun coord(n: BigInteger) = b64url(n.toByteArray().let { b -> ByteArray(48).also { out -> val t = b.takeLast(48).toByteArray(); t.copyInto(out, 48 - t.size) } })

    /** A token signed by a throwaway key, with that key as the only JWKS entry. */
    private fun minted(claims: JsonObject, alg: String = "ES384", kid: String? = "test-kid"): Pair<String, String> {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp384r1")) }.generateKeyPair()
        val header = b64url("""{"alg":"$alg"${kid?.let { ""","kid":"$it"""" } ?: ""}}""".toByteArray())
        val body = b64url(claims.toString().toByteArray())
        val der = Signature.getInstance("SHA384withECDSA").run { initSign(pair.private); update("$header.$body".toByteArray()); sign() }
        val w = (pair.public as ECPublicKey).w
        val jwks = """{"keys":[{"kty":"EC","crv":"P-384","kid":"test-kid","x":"${coord(w.affineX)}","y":"${coord(w.affineY)}"}]}"""
        return """[["JWT","$header.$body.${b64url(derToJose(der))}"]]""" to jwks
    }

    private fun claims(nonce: String = NrasKit.requestNonce, iss: String = "https://nras.attestation.nvidia.com"): JsonObject {
        val t = NrasKit.verifiedAt.toLong()
        return buildJsonObject {
            put("iss", iss); put("eat_nonce", nonce); put("iat", t - 60); put("nbf", t - 60); put("exp", t + 3600)
            put("x-nvidia-overall-att-result", true)
        }
    }

    private fun run(m: Pair<String, String>) = runBlocking { service(m.first, jwks = m.second).verify(NrasKit.nvidiaPayload, NrasKit.requestNonce) }

    @Test fun mintedToken_verifies() {
        assertEquals(NrasVerification.Verified, run(minted(claims())))
    }

    /** The SDK's "claims": a token for other evidence, or from another issuer, is evidence, whatever its signature says. */
    @Test fun tokenForAnotherNonceOrFromAnotherIssuer_failsHard() {
        for (m in listOf(minted(claims(nonce = "ab".repeat(32))), minted(claims(iss = "https://evil.example")))) run(m).let { r -> assertTrue("$r", r.isHardFailure && !r.blocksUnchecked) }
    }

    @Test fun nonES384Token_failsHard() {
        val r = run(minted(claims(), alg = "none"))
        assertTrue("$r", r.isHardFailure)
    }

    /** protects: only a key NVIDIA is changing asks. A token that names none has the SDK's same reason (`key_not_found`) and is no token of NVIDIA's: it blocks. */
    @Test fun aTokenThatNamesNoKeyFailsHard() {
        for (kid in listOf(null, "")) run(minted(claims(), kid = kid)).let { r -> assertTrue("$kid: $r", r.isHardFailure && !r.blocksUnchecked) }
        run(minted(claims(), kid = "another")).let { r -> assertTrue("a key that is not in the set: $r", r is NrasVerification.Inconclusive) }
    }

    /**
     * protects: a phone's clock that is off is never said as "NVIDIA rejected this hardware": two minutes
     * are allowed either way, as since 1.0; beyond them the check couldn't be done, which blocks, with the line a listed check has for it.
     */
    @Test fun aClockThatIsOffIsACheckThatCouldntBeDone() = runBlocking {
        val m = minted(claims()); val from = NrasKit.verifiedAt.toLong() - 60; val until = NrasKit.verifiedAt.toLong() + 3600
        suspend fun at(t: Long) = service(m.first, jwks = m.second, at = t.toDouble()).check(NrasKit.nvidiaPayload, NrasKit.requestNonce)
        for (t in listOf(from - 119, until + 119)) assertEquals("$t", NrasOutcome.Verified, at(t))
        for (t in listOf(from - 122, until + 122)) {
            assertEquals("$t", NrasOutcome.Token(NrasOutcome.TokenProblem.OUTSIDE_WINDOW), at(t))
            val v = at(t).verification
            assertTrue(v.isHardFailure && v.blocksUnchecked)
            val s = SendGateRuleTest().also { it.offline() }.baselineSession(AttestationRecord.preview).also { it.gpuAttestation = v }
            assertEquals(TrustSendPolicy.BLOCK, s.sendPolicy)
            assertEquals(CheckFailure(FailedCheck.CHECK_UNFINISHED, "this phone's clock doesn't match NVIDIA's timestamp. the GPU check couldn't finish. check date and time in settings."), s.e2eeDegradedBlock)
            // Intel out beside it only asks: the check that blocks is the one named
            s.dcapVerification = RecordDcapVerification(model = DcapVerification.Unchecked("collateral: pcs unreachable"))
            assertEquals(NrasVerification.CLOCK, s.e2eeDegradedReason); assertEquals(BlockFraming.COULDNT_CHECK, s.blockFraming)
            val page = AttestationSummary(attestation = AttestationRecord.preview.copy(nvidiaPayload = "evidence"), nrasVerification = v, state = AttestationState.DEGRADED, timedOut = false,
                provider = ai.teemoon.providers.Provider.nearAI, lastRequestUsedE2EE = null, lastE2EEFailReason = null, verifiedResponseCount = 0, mismatchedResponseCount = 0,
                gatewayTrustResponseCount = 0, attestationFetchFailed = false)
            assertEquals(StepState.UNCHECKED, page.nrasState); assertEquals(NrasVerification.CLOCK, page.nrasDetail); assertEquals("couldn't complete — ${NrasVerification.CLOCK}", page.nrasEvidence)
            assertEquals("a listed enclave's reads the same", s.e2eeDegradedReason, NrasVerification.listed(v, readInstance = false).reason)
        }
        // a clock that is off does not hide a "no": the evidence is what is said
        val no = minted(kotlinx.serialization.json.JsonObject(claims() + ("x-nvidia-overall-att-result" to kotlinx.serialization.json.JsonPrimitive(false))))
        assertFalse(service(no.first, jwks = no.second, at = until + 500.0).check(NrasKit.nvidiaPayload, NrasKit.requestNonce).verification.blocksUnchecked)
        assertEquals("NVIDIA's own no first", false, NrasVerification.worst(listOf(NrasOutcome.NotChecked.verification, NrasOutcome.VerdictFail.verification))!!.blocksUnchecked)
    }

    @Test fun realToken_unknownKeyIsInconclusive() = runBlocking {
        val r = service(NrasKit.nrasResponse, jwks = """{"keys":[]}""").verify(NrasKit.nvidiaPayload, NrasKit.requestNonce)
        assertTrue("$r", r is NrasVerification.Inconclusive)
    }

    @Test fun realToken_keysUnreachableIsInconclusive() = runBlocking {
        val r = service(NrasKit.nrasResponse, jwks = null).verify(NrasKit.nvidiaPayload, NrasKit.requestNonce)
        assertTrue("$r", r is NrasVerification.Inconclusive)
    }

    /** The live source refetches on an unknown kid (NVIDIA rotates keys several times a day) before calling it inconclusive. */
    @Test fun unknownKid_refetchesOnceBeforeGivingUp() = runBlocking {
        val asked = mutableListOf<Boolean>()
        val keys = NrasKeySource { refresh -> asked += refresh; (if (refresh) NrasKit.jwks else """{"keys":[]}""").toByteArray() }
        val r = NrasService(stub(NrasKit.nrasResponse), keys, now = { NrasKit.verifiedAt }).verify(NrasKit.nvidiaPayload, NrasKit.requestNonce)
        assertEquals(NrasVerification.Verified, r); assertEquals(listOf(false, true), asked)
    }

    /** protects (docs/SDK_ADOPTION.md step 4): a record's GPU evidence is several payloads, checked at once; NVIDIA's key set is asked for once. */
    @Test fun eightPayloadsCostOneKeyRequest() = runBlocking {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val posted = java.util.concurrent.atomic.AtomicInteger(); val allPosted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val http = NrasHttpClient { _, _ -> if (posted.incrementAndGet() == 8) allPosted.complete(Unit); NrasKit.nrasResponse.toByteArray() }
        val keys = NrasKeySource { asked.incrementAndGet(); allPosted.await(); kotlinx.coroutines.delay(200); NrasKit.jwks.toByteArray() }
        val nvidia = NrasService(http, keys, now = { NrasKit.verifiedAt })
        val verdicts = kotlinx.coroutines.coroutineScope { List(8) { async(kotlinx.coroutines.Dispatchers.Default) { nvidia.verify(NrasKit.nvidiaPayload, NrasKit.requestNonce) } }.awaitAll() }
        assertEquals(List(8) { NrasVerification.Verified }, verdicts)
        assertEquals(1, asked.get())
    }
}
