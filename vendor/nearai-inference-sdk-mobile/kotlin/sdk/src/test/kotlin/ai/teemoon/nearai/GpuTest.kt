package ai.teemoon.nearai

import ai.teemoon.nearai.testing.FixtureTransport
import ai.teemoon.nearai.testing.FixtureTransport.Exchange
import ai.teemoon.nearai.testing.FixtureTransport.Reply
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

object NrasFixture {
    const val FOLDER = "verifier-fixtures/derived/nvidia-nras/"
    val now: Instant = Instant.ofEpochSecond(1_797_724_800)
    val nonce = "5a".repeat(32)
    val payload = """{"nonce":"$nonce","evidence":"a"}"""
    const val NRAS = "https://nras.example/proxy/nras/v3/attest/gpu?route=gpu%2Fv3"
    const val JWKS = "https://nras.example/keys?route=keys"
    fun verdict(name: String): ByteArray = TestFiles.file("${FOLDER}verdict.$name.json").readBytes()
    fun keys(name: String): ByteArray = TestFiles.file("${FOLDER}jwks.$name.json").readBytes()
    fun token(name: String): String = NvidiaGpuVerifier.token(verdict(name))!!
    fun transport(verdicts: List<Reply>, keys: List<Reply>) = FixtureTransport(listOf(Exchange("POST", NRAS, verdicts), Exchange("GET", JWKS, keys)))
    fun ok(data: ByteArray): Reply = Reply.Response(200, body = data)
}

class NvidiaGpuVerifierTest {
    private fun world() = KdsWorld(start = NrasFixture.now)

    private fun verifier(world: KdsWorld, transport: HttpTransport) =
        NvidiaGpuVerifier.default(nrasUrl = NrasFixture.NRAS, jwksUrl = NrasFixture.JWKS, environment = world.environment(transport))

    @Test fun crossCheckCasesGiveTheExpectedResults() = runBlocking<Unit> {
        val name = "nvidia-gpu-verifier"
        val cases = CrossCheck.cases(name)
        val results = cases.map { case ->
            val id = case.getValue("id").jsonPrimitive.content
            val exchanges = case.getValue("http").jsonObject.map { (target, replies) ->
                Exchange(target.substringBefore(' '), target.substringAfter(' '), replies.jsonArray.map { CrossCheck.reply(it.jsonObject) })
            }
            val steps = case.getValue("steps").jsonArray.map { it.jsonObject }
            var at = steps[0].getValue("now").jsonPrimitive.long
            val world = KdsWorld(start = Instant.ofEpochSecond(at))
            val transport = FixtureTransport(exchanges)
            val verifier = NvidiaGpuVerifier.default(case["nras_url"]?.jsonPrimitive?.content, case["jwks_url"]?.jsonPrimitive?.content, world.environment(transport))
            val counted = case["count_requests"]?.jsonPrimitive?.boolean ?: true
            var seen = 0
            val outcomes = steps.map { step ->
                val now = step.getValue("now").jsonPrimitive.long
                world.clock.advance((now - at).seconds)
                at = now
                val fields = try {
                    verifier.verify(step["payload"]?.jsonPrimitive?.content ?: NrasFixture.payload)
                    mapOf("ok" to JsonPrimitive(true))
                } catch (e: NearAIException) {
                    mapOf("ok" to JsonPrimitive(false), "code" to JsonPrimitive(e.code.value), "retryable" to JsonPrimitive(e.isRetryable))
                }
                val requests = transport.requests
                val left = requests.drop(seen).map { "${it.method} ${it.url}" }.sorted().map { JsonPrimitive(it) }
                seen = requests.size
                JsonObject(if (counted) fields + ("requests" to JsonArray(left)) else fields)
            }
            if (counted) assertTrue(transport.unexpected.isEmpty(), "$id: ${transport.unexpected.map { it.url }}")
            buildJsonObject { put("id", id); put("steps", JsonArray(outcomes)) }
        }
        CrossCheck.compare(cases, results)
        CrossCheck.write(name, results)
    }

    @Test fun keysFetchedThroughACustomTransportArePrivateToTheVerifier() = runBlocking<Unit> {
        val world = world()
        val transport = NrasFixture.transport(List(3) { NrasFixture.ok(NrasFixture.verdict("ok")) }, List(2) { NrasFixture.ok(NrasFixture.keys("test")) })
        val one = verifier(world, transport)
        one.verify(NrasFixture.payload)
        one.verify(NrasFixture.payload)
        assertEquals(1, transport.count("GET", NrasFixture.JWKS))
        assertNull(world.caches.nvidiaJwks.peek(NrasFixture.JWKS), "keys from a custom transport reached the shared cache")
        verifier(world, transport).verify(NrasFixture.payload)
        assertEquals(2, transport.count("GET", NrasFixture.JWKS), "another verifier used keys it did not fetch")
        val own = NvidiaGpuVerifier.default(environment = SdkEnvironment(caches = world.caches))
        assertSame(world.caches.nvidiaJwks, own.own!!.keys)
    }

    @Test fun keysFetchedUnderOtherTrustRootsArePrivateToTheVerifier() {
        val caches = VerifiedCaches()
        val roots = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType()).apply { load(null, null) }
        val other = NvidiaGpuVerifier.default(environment = SdkEnvironment(transport = UrlConnectionTransport(roots), caches = caches))
        assertNotSame(caches.nvidiaJwks, other.own!!.keys, "keys fetched under other trust roots would be shared")
        val platform = NvidiaGpuVerifier.default(environment = SdkEnvironment(transport = UrlConnectionTransport(), caches = caches))
        assertSame(caches.nvidiaJwks, platform.own!!.keys)
    }

    @Test fun keysAreRememberedOnlyAfterAVerdictVerifiedWithThem() = runBlocking<Unit> {
        val world = world()
        val transport = NrasFixture.transport(
            listOf(NrasFixture.ok(NrasFixture.verdict("wrong-signature")), NrasFixture.ok(NrasFixture.verdict("ok"))),
            List(2) { NrasFixture.ok(NrasFixture.keys("test")) },
        )
        val gpu = verifier(world, transport)
        assertEquals(ErrorCode.GPU_JWT_VERIFICATION_FAILED, nearAIError { gpu.verify(NrasFixture.payload) }.code)
        assertNull(gpu.own!!.keys.peek(NrasFixture.JWKS), "keys were remembered without a verdict that verified")
        gpu.verify(NrasFixture.payload)
        assertEquals(2, transport.count("GET", NrasFixture.JWKS))
        assertNotNull(gpu.own!!.keys.peek(NrasFixture.JWKS))
    }

    @Test fun aHeldNRASStartsNoRequest() = runBlocking<Unit> {
        val world = world()
        val refusal = CompletableDeferred<Unit>()
        val late = CompletableDeferred<Unit>()
        val transport = NrasFixture.transport(
            listOf(Reply.Wait(refusal, Reply.Response(429, HttpHeaders.of("Retry-After" to "600"))), NrasFixture.ok(NrasFixture.verdict("ok"))),
            listOf(Reply.Wait(late, NrasFixture.ok(NrasFixture.keys("test")), ignoresCancellation = true), NrasFixture.ok(NrasFixture.keys("test"))),
        )
        val entered = EnteredTransport(transport)
        val gpu = verifier(world, entered)
        val calling = async(Dispatchers.Default) { nearAIError { gpu.verify(NrasFixture.payload) } }
        until { entered.entered == 2 }
        refusal.complete(Unit)
        val first = calling.await()
        assertTrue(first.code == ErrorCode.GPU_NRAS_REQUEST_FAILED && first.isRetryable && first.details["status"] == 429, "$first")
        assertTrue(first.details["reason"] == "busy" && first.details["retryAfterMs"] == 600_000 && first.details["service"] == "nvidia_nras", "${first.details}")
        late.complete(Unit)
        until { transport.count("GET", NrasFixture.JWKS) == 1 }
        val next = NrasFixture.transport(listOf(NrasFixture.ok(NrasFixture.verdict("ok"))), listOf(NrasFixture.ok(NrasFixture.keys("test"))))
        val held = nearAIError { verifier(world, next).verify(NrasFixture.payload) }
        assertTrue(held.code == ErrorCode.GPU_NRAS_REQUEST_FAILED && held.details["reason"] == "busy" && held.details["collateral"] == "verdict", "$held")
        assertTrue(next.requests.isEmpty(), "a request left while NRAS was on hold: ${next.requests.map { it.url }}")
        world.clock.advance(600.seconds)
        val again = nearAIError { gpu.verify(NrasFixture.payload) }
        assertTrue(again.code == ErrorCode.GPU_JWT_VERIFICATION_FAILED && transport.count("POST", NrasFixture.NRAS) == 2, "$again")
    }

    @Test fun aHeldKeyServiceStartsNoRequest() = runBlocking<Unit> {
        val world = world()
        world.caches.nvidiaHolds.strike(NrasFixture.JWKS, HttpHeaders.of("Retry-After" to "600"))
        val transport = NrasFixture.transport(listOf(NrasFixture.ok(NrasFixture.verdict("ok"))), listOf(NrasFixture.ok(NrasFixture.keys("test"))))
        val held = nearAIError { verifier(world, transport).verify(NrasFixture.payload) }
        assertTrue(held.code == ErrorCode.GPU_NRAS_REQUEST_FAILED && held.isRetryable && held.details["reason"] == "busy" && held.details["collateral"] == "jwks", "$held")
        assertTrue(transport.requests.isEmpty(), "${transport.requests.map { it.url }}")
    }

    @Test fun aVerdictIsHeldToTheNonceItIsGiven() = runBlocking<Unit> {
        fun own() = verifier(world(), NrasFixture.transport(listOf(NrasFixture.ok(NrasFixture.verdict("ok"))), listOf(NrasFixture.ok(NrasFixture.keys("test"))))).own!!
        val other = "22".repeat(32)
        own().verify("""{"nonce":"$other"}""", NrasFixture.nonce)
        val refused = nearAIError { own().verify(NrasFixture.payload, other) }
        assertTrue(refused.code == ErrorCode.GPU_JWT_VERIFICATION_FAILED && refused.details["reason"] == "nonce_mismatch", "$refused")
    }

    @Test fun requestsCarryThePayloadAsItIsAndNothingElse() = runBlocking<Unit> {
        val world = world()
        val transport = NrasFixture.transport(listOf(NrasFixture.ok(NrasFixture.verdict("ok"))), listOf(NrasFixture.ok(NrasFixture.keys("test"))))
        val payload = "{ \"evidence\" : \"a\",\n \"nonce\":\"${NrasFixture.nonce}\" }"
        verifier(world, transport).verify(payload)
        val post = transport.requests.first { it.method == "POST" }
        assertContentEquals(payload.toByteArray(), post.body, "the evidence was re-encoded")
        assertTrue(post.headers["content-type"] == "application/json" && post.purpose == RequestPurpose.NVIDIA_NRAS && post.maxResponseBytes == 8 shl 20)
        assertTrue(post.timeout == 20.seconds && post.pinnedSpkiSha256 == null)
        assertTrue(transport.requests.all { it.purpose == RequestPurpose.NVIDIA_NRAS })
        val get = transport.requests.first { it.method == "GET" }
        assertTrue(get.body == null && get.headers["content-type"] == "application/json" && get.maxResponseBytes == 8 shl 20)
    }

    @Test fun anOversizeReplyIsBodyTooLarge() = runBlocking<Unit> {
        val big = OversizeTransport((8 shl 20) + 1)
        val error = nearAIError { verifier(world(), big).verify(NrasFixture.payload) }
        assertEquals(ErrorCode.API_BODY_TOO_LARGE, error.code)
    }

    @Test fun noKeyIsLookedUpForATokenThatFailsBeforeItsKeyIsNeeded() = runBlocking<Unit> {
        for (name in listOf("four-segments", "padded-segments", "alg-none", "alg-unknown", "hs384-keyed-with-the-public-key", "no-kid")) {
            val asked = AtomicInteger()
            val error = nearAIError {
                NvidiaGpuVerifier.verifyVerdict(NrasFixture.token(name), NrasFixture.nonce, NrasFixture.now) {
                    asked.incrementAndGet()
                    emptyList()
                }
            }
            assertEquals(ErrorCode.GPU_JWT_VERIFICATION_FAILED, error.code, name)
            assertEquals(0, asked.get(), "$name: the key set was asked for")
        }
        val asked = AtomicInteger()
        val keys = assertNotNull(NvidiaJwks.parse(NrasFixture.keys("test")))
        NvidiaGpuVerifier.verifyVerdict(NrasFixture.token("ok"), NrasFixture.nonce, NrasFixture.now) { kid ->
            asked.incrementAndGet()
            assertEquals("test", kid)
            keys
        }
        assertEquals(1, asked.get())
        val failed = nearAIError {
            NvidiaGpuVerifier.verifyVerdict(NrasFixture.token("ok"), NrasFixture.nonce, NrasFixture.now) {
                throw NearAIException(ErrorCode.GPU_NRAS_REQUEST_FAILED, isRetryable = true)
            }
        }
        assertTrue(failed.code == ErrorCode.GPU_NRAS_REQUEST_FAILED && failed.isRetryable)
        for ((claims, reason) in listOf("bnVsbA" to NvidiaVerdictFailure.UNSUPPORTED_ALGORITHM, "W10" to NvidiaVerdictFailure.CLAIMS)) {
            val error = nearAIError { NvidiaGpuVerifier.verifyVerdict("eyJhbGciOiJub25lIn0.$claims.", NrasFixture.nonce, NrasFixture.now) { keys } }
            assertEquals(reason.code, error.details["reason"], "null claims are none; a list is not claims")
        }
    }

    @Test fun whatAnAuthenticTokenSaysIsCheckedAfterItsSignature() = runBlocking<Unit> {
        val keys = assertNotNull(NvidiaJwks.parse(NrasFixture.keys("test")))
        suspend fun code(name: String, at: Instant = NrasFixture.now, nonce: String = NrasFixture.nonce): ErrorCode? =
            try {
                NvidiaGpuVerifier.verifyVerdict(NrasFixture.token(name), nonce, at) { keys }
                null
            } catch (e: NearAIException) {
                e.code
            }
        assertNull(code("ok"))
        assertNull(code("ok", at = NrasFixture.now.plusMillis(59_999)))
        assertEquals(ErrorCode.GPU_JWT_VERIFICATION_FAILED, code("ok", at = NrasFixture.now.plusSeconds(60)))
        assertEquals(ErrorCode.GPU_JWT_VERIFICATION_FAILED, code("ok", at = NrasFixture.now.minusMillis(1_001)))
        assertNull(code("ok", nonce = "5A".repeat(32)))
        assertEquals(ErrorCode.GPU_JWT_VERIFICATION_FAILED, code("ok", nonce = ""))
        assertEquals(ErrorCode.GPU_ATTESTATION_REJECTED, code("rejected"))
        assertEquals(ErrorCode.GPU_JWT_VERIFICATION_FAILED, code("rejected", nonce = "22".repeat(32)))
        assertEquals(ErrorCode.GPU_JWT_VERIFICATION_FAILED, code("tampered-claims"))
        for (set in listOf("empty", "off-curve", "short-coordinate", "same-kid-twice", "other-key-under-the-kid", "alg-es256", "use-enc", "wrong-curve-name")) {
            val other = assertNotNull(NvidiaJwks.parse(NrasFixture.keys(set)), set)
            val refused = nearAIError { NvidiaGpuVerifier.verifyVerdict(NrasFixture.token("ok"), NrasFixture.nonce, NrasFixture.now) { other } }
            assertEquals(ErrorCode.GPU_JWT_VERIFICATION_FAILED, refused.code, set)
        }
    }

    @Test fun base64URLIsGosRawURLEncoding() {
        assertContentEquals(ByteArray(0), Base64Url.decode(""))
        assertContentEquals(byteArrayOf(1, 2, 3), Base64Url.decode("AQID"))
        assertContentEquals(byteArrayOf(1, 2), Base64Url.decode("AQI"))
        assertContentEquals(byteArrayOf(1), Base64Url.decode("AQ"))
        assertNull(Base64Url.decode("A"))
        assertNull(Base64Url.decode("AQ=="), "padding is not part of the encoding")
        assertContentEquals(byteArrayOf(0xfb.toByte(), 0xff.toByte()), Base64Url.decode("-_8"))
        assertNull(Base64Url.decode("+/8"), "the standard alphabet is not the URL one")
        assertContentEquals(byteArrayOf(1), Base64Url.decode("AR"))
        assertNull(Base64Url.decode("AQ\nID"))
        assertNull(Base64Url.decode("AQ\rID"))
        assertContentEquals(byteArrayOf(1, 2, 3), Base64Url.decode("AQ\r\nID", ignoringLineBreaks = true))
        assertNull(Base64Url.decode("AQ ID", ignoringLineBreaks = true))
        assertNull(Base64Url.decode("AQI\u00e9"))
        assertNull(Base64Url.decode("A\nQID\nA", ignoringLineBreaks = true), "five characters after the line breaks are taken out")
    }

    @Test fun aKeySetIsReadAsGoReadsIt() {
        fun parse(text: String) = NvidiaJwks.parse(text.toByteArray())
        assertEquals(emptyList(), parse("null"))
        assertEquals(emptyList(), parse("{}"))
        assertEquals(emptyList(), parse("""{"keys":null}"""))
        assertEquals(listOf(NvidiaJwks.Key()), parse("""{"keys":[null]}"""))
        assertEquals("b", parse("""{"keys":[{"kid":"a","KID":"b","x":null}]}""")?.first()?.kid, "a later member replaces an earlier one")
        assertNull(parse("""{"keys":[{"kid":"a","alg":"RS256"}],"Keys":[{"kid":"b"},{"kid":"c"}]}"""))
        assertNull(parse("""{"keys":[{"kid":"a"}],"Keys":null}"""))
        assertNull(parse("""{"keys":null,"keys":[{"kid":"a"}]}"""))
        assertEquals("a", parse("""{"keys":[{"kid":"a","other":{"deep":[1,2]}}]}""")?.first()?.kid)
        assertEquals(
            NvidiaJwks.Key(kty = "EC", crv = "P-384", x = "1", y = "2", kid = "k", alg = "ES384", use = "sig"),
            parse("""{"keys":[{"Kty":"EC","CRV":"P-384","X":"1","y":"2","kid":"k","alg":"ES384","use":"sig"}]}""")?.single(),
        )
        for (bad in listOf("", "[]", "7", """{"keys":{}}""", """{"keys":[7]}""", """{"keys":[{"kid":7}]}""", """{"keys":[{"use":true}]}""", """{"keys":[]} x""")) {
            assertNull(parse(bad), bad)
        }
    }

    @Test fun thePayloadsNonceAndTheReplysTokenAreReadAsUpstreamReadsThem() {
        fun nonce(text: String) = NvidiaGpuVerifier.nonce(text.toByteArray())
        assertEquals("ab", nonce("""{"nonce":"ab"}"""))
        assertEquals("cd", nonce("""{"NONCE":"ab","nonce":"cd"}"""))
        assertTrue(nonce("{}") == "" && nonce("null") == "" && nonce("""{"nonce":null}""") == "")
        assertTrue(nonce("[]") == null && nonce("""{"nonce":5}""") == null && nonce("") == null)
        fun token(text: String) = NvidiaGpuVerifier.token(text.toByteArray())
        assertTrue(token("""[["JWT","t"]]""") == "t" && token("""[["JWT","t","more"],{}]""") == "t")
        for (bad in listOf("[]", "null", """[["JWT"]]""", """[["JWT",""]]""", """[["jwt","t"]]""", """[{"JWT":"t"}]""", """[["JWT",5]]""", """{"JWT":"t"}""")) {
            assertNull(token(bad), bad)
        }
    }

    @Test fun refusalsBeforeAnyRequest() = runBlocking<Unit> {
        val world = world()
        val transport = NrasFixture.transport(emptyList(), emptyList())
        for ((nras, jwks, field) in listOf(
            Triple("https://nras.example/attest#f", NrasFixture.JWKS, "NRASURL"), Triple(NrasFixture.NRAS, "https://nras.example/keys#f", "JWKSURL"),
            Triple("nras.example", NrasFixture.JWKS, "NRASURL"), Triple(NrasFixture.NRAS, "not a url", "JWKSURL"),
        )) {
            val error = nearAIError { NvidiaGpuVerifier.default(nras, jwks, world.environment(transport)).verify(NrasFixture.payload) }
            assertTrue(error.code == ErrorCode.INPUT_INVALID && error.details == mapOf("field" to field, "reason" to "invalid_url"), "$nras $jwks: $error")
        }
        assertEquals(ErrorCode.GPU_NRAS_RESPONSE_INVALID, nearAIError { verifier(world, transport).verify("not json") }.code)
        assertEquals(ErrorCode.INPUT_INVALID, nearAIError { verifier(world, transport).verify("""{"nonce":"5a"}""") }.code)
        assertTrue(transport.requests.isEmpty() && transport.unexpected.isEmpty())
        val plain = SdkEnvironment(NrasFixture.transport(listOf(NrasFixture.ok(NrasFixture.verdict("ok"))), listOf(NrasFixture.ok(NrasFixture.keys("test")))), world.clock, caches = world.caches)
        NvidiaGpuVerifier.default(NrasFixture.NRAS, NrasFixture.JWKS, plain).verify(NrasFixture.payload)
    }
}

class NvidiaVerdictTimeTest {
    private fun table(name: String): JsonObject = TestFiles.json("verifier-fixtures/high-level/bindings/$name.json").jsonObject
    private fun JsonObject.text(name: String): String? = get(name)?.jsonPrimitive?.content

    @Test fun nvidiaVerdictTimeTableGivesTheExpectedReasons() = runBlocking<Unit> {
        val table = table("nvidia-verdict-time")
        val now = table.getValue("now").jsonPrimitive.long
        val cases = table.getValue("cases").jsonArray.map { it.jsonObject }
        assertEquals(73, cases.size)
        for (case in cases) {
            val id = case.text("id")!!
            val expect = case.getValue("expect").jsonObject
            val world = KdsWorld(start = Instant.ofEpochSecond(now).plusMillis(case.getValue("at_ms").jsonPrimitive.long))
            val keys = NrasFixture.ok(NrasFixture.keys("test"))
            val transport = NrasFixture.transport(listOf(NrasFixture.ok(NrasFixture.verdict(case.text("verdict")!!))), listOf(keys, keys))
            val verifier = NvidiaGpuVerifier.default(
                NrasFixture.NRAS, NrasFixture.JWKS, world.environment(transport), clockLeeway = case.getValue("leeway_s").jsonPrimitive.long.seconds,
            )
            val error = try {
                verifier.verify(NrasFixture.payload)
                null
            } catch (e: NearAIException) {
                e
            }
            assertEquals(expect.getValue("ok").jsonPrimitive.boolean, error == null, "$id: $error")
            assertEquals(expect.text("code"), error?.code?.value, id)
            assertEquals(expect.text("reason"), error?.details?.get("reason")?.takeIf { error.code == ErrorCode.GPU_JWT_VERIFICATION_FAILED }, id)
            assertEquals(expect.text("kid"), error?.details?.get("kid"), id)
            if (error != null) assertFalse(error.isRetryable || error.couldNotCheck, id)
            expect.text("field")?.let { assertEquals(it, error?.details?.get("field"), id) }
            expect["requests"]?.let { assertEquals(it.jsonPrimitive.int, transport.requests.size, "$id: requests left for an option that is refused") }
        }
    }

    @Test fun everyReasonHasItsCodeAndTheLeewayItsCap() {
        assertEquals(
            setOf("invalid_signature", "invalid_claims", "expired", "not_yet_valid", "nonce_mismatch", "key_not_found", "unsupported_algorithm"),
            NvidiaVerdictFailure.entries.map { it.code }.toSet(),
        )
        assertEquals(7, NvidiaVerdictFailure.entries.size)
        assertEquals(NvidiaVerdictFailure.NOT_YET_VALID, NvidiaVerdictFailure.ISSUED_IN_FUTURE)
        assertEquals(NvidiaVerdictFailure.CLAIMS, NvidiaVerdictFailure.SHAPE)
        assertEquals(120.seconds, NvidiaGpuVerifier.MAX_CLOCK_LEEWAY)
    }

    @Test fun theLeewayWidensTheThreeTimesAndNothingElse() = runBlocking<Unit> {
        val keys = NvidiaJwks.parse(NrasFixture.keys("test"))!!
        suspend fun refused(name: String, at: Instant, leeway: Double, nonce: String = NrasFixture.nonce): NearAIException? = try {
            NvidiaGpuVerifier.verifyVerdict(NrasFixture.token(name), nonce, at, leeway) { keys }
            null
        } catch (e: NearAIException) {
            e
        }
        assertNull(refused("ok", NrasFixture.now.plusMillis(59_999), 0.0))
        assertEquals("expired", refused("ok", NrasFixture.now.plusSeconds(60), 0.0)?.details?.get("reason"))
        assertNull(refused("ok", NrasFixture.now.plusMillis(179_999), 120.0))
        assertEquals("expired", refused("ok", NrasFixture.now.plusSeconds(180), 120.0)?.details?.get("reason"))
        for ((name, reason) in listOf("wrong-signature" to "invalid_signature", "tampered-claims" to "invalid_signature", "wrong-issuer" to "invalid_claims", "wrong-nonce" to "nonce_mismatch", "no-iat" to "invalid_claims")) {
            assertEquals(reason, refused(name, NrasFixture.now, 120.0)?.details?.get("reason"), name)
        }
        assertEquals(ErrorCode.GPU_ATTESTATION_REJECTED, refused("rejected", NrasFixture.now, 120.0)?.code)
        assertEquals("nonce_mismatch", refused("ok", NrasFixture.now, 120.0, nonce = "22".repeat(32))?.details?.get("reason"))
    }
}
