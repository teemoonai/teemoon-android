package ai.near.inference

import ai.near.inference.crypto.Bytes
import ai.near.inference.crypto.Entropy
import ai.near.inference.crypto.Hex
import ai.near.inference.json.GoJson
import ai.near.inference.json.GoStruct
import ai.near.inference.json.RawJson
import ai.near.inference.json.Utf8
import ai.near.inference.testing.FixedClock
import ai.near.inference.verifier.RuntimeMeasurements
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

class AttestationClientTest {
    private val base = "https://gateway.test/v1"
    private val entropy = ByteArray(32) { it.toByte() }
    private val nonce = Hex.encode(entropy)

    private fun client(
        transport: HttpTransport, apiKey: String? = null, headers: HttpHeaders = HttpHeaders(), entropy: Entropy = FixedEntropy(this.entropy),
    ) = AttestationClient.withEntropy(apiKey, base, headers, SdkEnvironment(transport = transport, clock = FixedClock()), entropy)

    private fun thrownBy(call: suspend () -> Any?): Throwable = runBlocking {
        try {
            call().let { null }
        } catch (e: Throwable) {
            e
        }
    } ?: fail("expected a failure")

    private fun nearAIError(call: suspend () -> Any?): NearAIException = assertIs<NearAIException>(thrownBy(call))
    private fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun binding(b: ClientBinding) = buildJsonObject {
        put("nonce", b.nonce); put("spki_fingerprint", b.spkiFingerprint ?: ""); put("model_name", b.modelName ?: "")
        put("key_mode", b.keyMode?.wireName ?: ""); put("signing_algo", b.signingAlgorithm?.wireName ?: "")
    }

    private fun ohttp(a: OhttpAttestation?) = a?.let {
        buildJsonObject {
            put("signing_algo", it.signingAlgorithm?.wireName ?: ""); put("signing_key", it.signingKey); put("key_config", it.keyConfig); put("signature", it.signature)
        }
    } ?: JsonNull

    private fun identity(s: SigningIdentity) = buildJsonObject { put("signing_algo", s.signingAlgorithm.wireName); put("signing_address", s.signingAddress) }

    @Test fun crossCheckCasesGiveTheExpectedResults() = runBlocking<Unit> {
        val name = "attestation-fetch"
        val cases = CrossCheck.cases(name)
        val results = cases.map { case ->
            val id = case.getValue("id").jsonPrimitive.content
            val call = case.getValue("call").jsonPrimitive.content
            val args = case["args"]?.jsonObject ?: JsonObject(emptyMap())
            val settings = case["client"]?.jsonObject ?: JsonObject(emptyMap())
            val reply = case["reply"]?.jsonObject
            val transport = if (reply != null) {
                val text = (reply.text("body_text") ?: reply["body"]?.toString() ?: "").replace("{nonce}", nonce).replace("{NONCE_UPPER}", nonce.uppercase())
                val peer = reply.text("peer_spki_hex")?.let { Bytes.sha256(Hex.decode(it)!!) }
                val headers = HttpHeaders(reply["headers"]?.jsonObject?.map { (field, value) -> field to value.jsonPrimitive.content } ?: emptyList())
                val raw = reply.text("body_hex")?.let { Hex.decode(it)!! } ?: text.toByteArray()
                OneReplyTransport.reply(reply.getValue("status").jsonPrimitive.int, headers, peer) { raw }
            } else {
                OneReplyTransport.failure { IOException(case.text("transport_failure")) }
            }
            val headers = HttpHeaders(settings["headers"]?.jsonObject?.entries?.sortedBy { it.key }?.map { it.key to it.value.jsonPrimitive.content } ?: emptyList())
            val client = client(transport, settings.text("api_key"), headers)
            val algorithm = args.text("signing_algo")?.let(SigningAlgorithm::fromWireName)
            val record = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
            record["id"] = JsonPrimitive(id)
            try {
                record["result"] = when (call) {
                    "fetch_gateway_attestation" -> {
                        val fetched = client.fetchGatewayAttestation(algorithm, args.text("signing_address"), args["tls_binding"]?.jsonPrimitive?.boolean ?: true)
                        buildJsonObject {
                            put("attestation", attestationRecord(fetched.attestation)); put("binding", binding(fetched.clientBinding)); put("ohttp", ohttp(fetched.ohttpAttestation))
                        }
                    }
                    "fetch_model_attestations" -> {
                        val keyMode = args.text("key_mode")?.let { mode -> E2eeKeyMode.entries.first { it.wireName == mode } }
                        val fetched = client.fetchModelAttestations(args.text("model") ?: "", keyMode, algorithm, args.text("signing_address"))
                        buildJsonObject {
                            put("attestations", buildJsonArray { fetched.attestations.forEach { add(attestationRecord(it)) } })
                            put("binding", binding(fetched.clientBinding))
                        }
                    }
                    "fetch_model_metadata" -> {
                        val metadata = client.fetchModelMetadata(args.text("model") ?: "")
                        buildJsonObject {
                            put("model_id", metadata.modelId); put("provider_type", metadata.providerType)
                            put("attestation_supported", metadata.attestationSupported); put("supports_near_model_attestation", metadata.supportsNearModelAttestation)
                        }
                    }
                    "fetch_completion_signature" -> {
                        val signature = client.fetchCompletionSignature(args.text("id") ?: "", algorithm ?: fail("$id: no algorithm"))
                        buildJsonObject {
                            put("kind", signature.kind.value); put("signed_text", signature.signedText); put("signature", signature.signature)
                            put("signer", identity(signature.signer))
                        }
                    }
                    else -> fail("$id: unknown call $call")
                }
                record["ok"] = JsonPrimitive(true)
            } catch (e: NearAIException) {
                record["ok"] = JsonPrimitive(false)
                record["code"] = JsonPrimitive(e.code.value)
                record["retryable"] = JsonPrimitive(e.isRetryable)
                record["details"] = buildJsonObject {
                    for ((key, value) in e.details) {
                        when (value) {
                            is String -> put(key, value)
                            is Number -> put(key, value)
                            is Boolean -> put(key, value)
                            else -> put(key, "list")
                        }
                    }
                }
            }
            assertTrue(transport.requests.size <= 1, "$id: one attempt, never a retry")
            val request = transport.requests.firstOrNull()
            record["request"] = request?.let {
                assertTrue(it.maxResponseBytes == 16 shl 20 && it.pinnedSpkiSha256 == null && it.body == null, id)
                buildJsonObject {
                    put("method", it.method); put("url", it.url)
                    put("headers", buildJsonObject { for ((field, value) in it.headers) put(Hex.foldAscii(field), value) })
                }
            } ?: JsonNull
            val named = JsonObject(record).toString().replace(nonce.uppercase(), "{NONCE_UPPER}").replace(nonce, "{nonce}")
            Json.parseToJsonElement(named).jsonObject
        }
        CrossCheck.compare(cases, results)
        assertEquals(22, results.size)
    }

    private fun gatewayReport(request: TransportRequest, fingerprint: String? = null): JsonObject {
        val nonce = request.url.substringAfter("nonce=").substringBefore("&")
        return buildJsonObject {
            put("request_nonce", nonce); put("signing_algo", "ed25519"); put("signing_address", "aa".repeat(32)); put("intel_quote", "ff")
            put("event_log", buildJsonArray { add(buildJsonObject { put("imr", 3); put("digest", "00") }) })
            put("info", buildJsonObject { put("tcb_info", buildJsonObject { put("app_compose", "{}") }) })
            put("report_data", "aa".repeat(32) + nonce)
            fingerprint?.let { put("tls_cert_fingerprint", it) }
        }
    }

    private fun gatewayBody(request: TransportRequest, fingerprint: String? = null): ByteArray =
        buildJsonObject { put("gateway_attestation", gatewayReport(request, fingerprint)) }.toString().toByteArray()

    @Test fun everyFetchHasAFreshNonce() = runBlocking<Unit> {
        val transport = OneReplyTransport.reply { gatewayBody(it) }
        val client = AttestationClient(baseUrl = base, environment = SdkEnvironment(transport = transport, clock = FixedClock()))
        val first = client.fetchGatewayAttestation(tlsBinding = false)
        val second = client.fetchGatewayAttestation(tlsBinding = false)
        assertTrue(first.clientBinding.nonce.length == 64 && Hex.decode(first.clientBinding.nonce)?.size == 32)
        assertNotEquals(first.clientBinding.nonce, second.clientBinding.nonce)
        assertTrue(transport.requests.all { it.url.contains("nonce=") })
        assertTrue(transport.requests[0].url.contains("nonce=" + first.clientBinding.nonce))
        assertTrue(transport.requests[1].url.contains("nonce=" + second.clientBinding.nonce))
    }

    @Test fun theBindingHoldsTheObservedFingerprintNotTheReportedOne() = runBlocking<Unit> {
        val observed = ByteArray(32) { 7 }
        val transport = OneReplyTransport.reply(peer = observed) { gatewayBody(it, fingerprint = "11".repeat(32)) }
        val fetched = client(transport).fetchGatewayAttestation()
        assertEquals(Hex.encode(observed), fetched.clientBinding.spkiFingerprint)
        assertEquals("11".repeat(32), fetched.attestation.spkiFingerprint)
    }

    @Test fun aBaseURLMustBePlainHTTPOrHTTPS() {
        for (bad in listOf("", "ftp://host/v1", "https://user@host/v1", "https://user:pw@host/v1", "https://host/v1?x=1", "https://host/v1#f", "https:///v1", "/v1", "host/v1")) {
            val error = assertFailsWith<NearAIException>(bad) { AttestationClient(baseUrl = bad) }
            assertEquals(ErrorCode.API_INVALID_INPUT, error.code, bad)
        }
        val client = AttestationClient(baseUrl = "http://host:8080/a/b///")
        assertEquals("http://host:8080/a/b/model/x", client.endpoint("model/x", emptyMap()))
        assertEquals("http://host:8080/a/b/model/x?a=1&b=%2F+", client.endpoint("model/x", mapOf("b" to "/ ", "a" to "1")))
        assertEquals("https://cloud-api.near.ai/v1", AttestationClient.DEFAULT_BASE_URL)
    }

    @Test fun transportErrorsKeepTheirMeaning() {
        val pinned = OneReplyTransport.failure { NearAIException(ErrorCode.API_BODY_TOO_LARGE) }
        assertEquals(ErrorCode.API_BODY_TOO_LARGE, nearAIError { client(pinned).fetchModelMetadata("m") }.code)
        val cancelled = OneReplyTransport.failure { CancellationException("cancelled") }
        assertIs<CancellationException>(thrownBy { client(cancelled).fetchModelMetadata("m") })
        val closed = OneReplyTransport.failure {
            currentCoroutineContext().cancel()
            IOException("the connection was closed")
        }
        val seen = CompletableDeferred<Throwable?>()
        runBlocking {
            launch {
                try {
                    client(closed).fetchModelMetadata("m")
                    seen.complete(null)
                } catch (e: Throwable) {
                    seen.complete(e)
                }
            }.join()
        }
        assertIs<CancellationException>(runBlocking { seen.await() })
        val reset = OneReplyTransport.failure { IOException("reset") }
        val error = nearAIError { client(reset).fetchModelMetadata("m") }
        assertTrue(error.code == ErrorCode.API_TRANSPORT_FAILED && error.isRetryable && error.cause is IOException && error.details.isEmpty(), "$error")
        assertEquals(1, reset.requests.size)
    }

    @Test fun aBodyPastSixteenMebibytesIsRefused() {
        val big = ByteArray((16 shl 20) + 1) { ' '.code.toByte() }
        val transport = OneReplyTransport.reply { big }
        assertEquals(ErrorCode.API_BODY_TOO_LARGE, nearAIError { client(transport).fetchModelMetadata("m") }.code)
    }

    @Test fun aGzipBodyIsDecodedUpToItsBoundAndNoFurther() {
        fun gzip(data: ByteArray): ByteArray = java.io.ByteArrayOutputStream().also { out -> java.util.zip.GZIPOutputStream(out).use { it.write(data) } }.toByteArray()
        val data = ByteArray(100_000) { (it % 7).toByte() }
        val packed = gzip(data)
        assertTrue(packed.size < 2_000 && Gzip.looksLikeGzip(packed))
        assertContentEquals(data, Gzip.decode(packed, 100_000))
        assertContentEquals(data, Gzip.decode(packed, 1 shl 30))
        assertFailsWith<Gzip.TooLarge> { Gzip.decode(packed, 99_999) }
        assertFailsWith<Gzip.TooLarge> { Gzip.decode(packed, 0) }
        assertContentEquals(ByteArray(0), Gzip.decode(gzip(ByteArray(0)), 0))
        assertFailsWith<Gzip.TooLarge> { Gzip.decode(packed + packed, 150_000) }
        assertEquals(200_000, Gzip.decode(packed + packed, 200_000).size)
        for (bad in listOf(ByteArray(0), byteArrayOf(0x1f), byteArrayOf(0x1f, 0x8b.toByte(), 8), packed.copyOf(packed.size - 1), packed.copyOf(12), packed + 0, byteArrayOf(0x1f, 0x8b.toByte(), 9) + packed.drop(3))) {
            assertFailsWith<Gzip.Invalid>(Hex.encode(bad.copyOf(minOf(bad.size, 12)))) { Gzip.decode(bad, 1 shl 20) }
        }
        val json = "[" + " ".repeat((16 shl 20) - 2) + "]"
        val atTheBound = OneReplyTransport.reply(headers = HttpHeaders.of("Content-Encoding" to "gzip")) { gzip(json.toByteArray()) }
        assertEquals(ErrorCode.API_INVALID_RESPONSE, nearAIError { client(atTheBound).fetchModelMetadata("m") }.code)
        val past = OneReplyTransport.reply(headers = HttpHeaders.of("Content-Encoding" to "gzip")) { gzip((json + " ").toByteArray()) }
        assertEquals(ErrorCode.API_BODY_TOO_LARGE, nearAIError { client(past).fetchModelMetadata("m") }.code)
    }

    @Test fun theRequestUsesTheAttestationTimeLimit() {
        val transport = OneReplyTransport.reply(status = 500) { ByteArray(0) }
        val environment = SdkEnvironment(transport = transport, clock = FixedClock(), timeouts = SdkTimeouts(attestation = 7.seconds), caches = VerifiedCaches())
        val client = AttestationClient.withEntropy(null, base, HttpHeaders(), environment, FixedEntropy(entropy))
        assertEquals(ErrorCode.API_HTTP_STATUS, nearAIError { client.fetchModelMetadata("m") }.code)
        assertEquals(7.seconds, transport.requests.first().timeout)
    }

    @Test fun headerNamesAreCanonicalAndAGatewayReportRequestCarriesNoCredentials() = runBlocking<Unit> {
        val headers = HttpHeaders.of("authorization" to "Bearer custom", "api-key" to "k", "x-api-KEY" to "x", "x-tenant" to "t", "x-no-aliasing" to "false")
        val transport = OneReplyTransport.reply(status = 500) { ByteArray(0) }
        val client = client(transport, apiKey = "secret", headers = headers, entropy = Entropy.system)
        assertEquals(ErrorCode.API_HTTP_STATUS, nearAIError { client.fetchModelMetadata("m") }.code)
        assertEquals(ErrorCode.API_HTTP_STATUS, nearAIError { client.fetchModelAttestations("m") }.code)
        assertEquals(ErrorCode.API_HTTP_STATUS, nearAIError { client.fetchGatewayAttestation() }.code)
        val sent = transport.requests.map { request -> request.headers.map { (field, value) -> "$field: $value" }.sorted() }
        val withCredentials = listOf("Authorization: Bearer secret", "X-Api-Key: x", "X-No-Aliasing: true", "X-Tenant: t")
        assertEquals(listOf(withCredentials, withCredentials, listOf("X-No-Aliasing: true", "X-Tenant: t")), sent)
    }

    @Test fun theGatewayAndModelFetchesCanRunTogetherAndTheModelRequestCarriesTheKeyUnverified() = runBlocking<Unit> {
        fun together(): OneReplyTransport {
            val arrived = java.util.concurrent.atomic.AtomicInteger()
            val both = CompletableDeferred<Unit>()
            return OneReplyTransport.failure {
                if (arrived.incrementAndGet() == 2) both.complete(Unit)
                kotlinx.coroutines.withTimeout(60.seconds) { both.await() }
                IOException("no answer")
            }
        }
        suspend fun bothAtOnce(client: AttestationClient) = kotlinx.coroutines.coroutineScope {
            val gateway = launch { runCatching { client.fetchGatewayAttestation() } }
            val model = launch { runCatching { client.fetchModelAttestations("m") } }
            gateway.join()
            model.join()
        }
        fun authorization(request: TransportRequest) = request.headers["Authorization"]
        fun TransportRequest.isModel() = "model=m" in url
        val open = together()
        bothAtOnce(client(open, apiKey = "secret", entropy = Entropy.system))
        assertEquals(2, open.requests.size)
        val gateway = open.requests.single { !it.isModel() }
        val model = open.requests.single { it.isModel() }
        assertNull(authorization(gateway), "a gateway report request carried the key")
        assertEquals("Bearer secret", authorization(model), "the step-by-step layer sends the key with a model reports request")
        assertNull(model.pinnedSpkiSha256, "nothing pinned that request: no gateway had been verified")
        val keyless = together()
        bothAtOnce(client(keyless, entropy = Entropy.system))
        assertTrue(keyless.requests.size == 2 && keyless.requests.all { authorization(it) == null })
        val pin = ByteArray(32) { 9 }
        val after = OneReplyTransport.failure { IOException("no answer") }
        runCatching { client(PinnedTransport(after, pin), apiKey = "secret", entropy = Entropy.system).fetchModelAttestations("m") }
        val pinned = after.requests.single()
        assertEquals("Bearer secret", authorization(pinned))
        assertContentEquals(pin, pinned.pinnedSpkiSha256)
    }

    private fun raw(json: String): RawJson? = GoJson.read(json.toByteArray())

    @Test fun goStructRules() {
        fun fields(json: String): Map<String, String>? {
            val out = LinkedHashMap<String, String>()
            val read = GoStruct.decode(raw(json), listOf("nonce", "Other")) { field, value -> true.also { out[field] = String(value.bytes()) } }
            return out.takeIf { read }
        }
        assertEquals(mapOf("nonce" to "3"), fields("""{"NONCE":1,"nonce":2,"Nonce":3}"""))
        assertEquals(mapOf("Other" to "1"), fields("""{"other":1}"""))
        assertEquals(emptyMap(), fields("""{"unknown":1}"""))
        assertEquals("keys", GoStruct.fold("\u212aEY\u017f"))
        assertEquals(mapOf("Other" to "2"), fields("""{"OTHER":1,"other":2}"""))
        assertEquals(emptyMap(), fields("""{"N\u0130once":2,"n\u00f6nce":3,"\u212anonce":4}"""))
        val folded = LinkedHashMap<String, String>()
        assertTrue(GoStruct.decode(raw("""{"\u212aey\u017f":1,"a\u017f":2,"A\u017F":3}"""), listOf("keys", "as")) { field, value -> true.also { folded[field] = String(value.bytes()) } })
        assertEquals(mapOf("keys" to "1", "as" to "3"), folded)
        assertEquals(emptyMap(), fields("null"))
        for (notAnObject in listOf("[]", "1", "\"x\"", "", "{", "{} {}")) assertNull(fields(notAnObject), notAnObject)
        val seen = mutableListOf<String>()
        assertFalse(GoStruct.decode(raw("""{"a":1,"b":2,"c":3}"""), listOf("a", "b", "c")) { field, _ -> seen.add(field) && field != "b" })
        assertEquals(listOf("a", "b"), seen)
        var number = 9L
        for (bad in listOf("-1", "1.0", "1e2", "4294967296", "\"3\"", "true", "99999999999999999999999")) {
            assertFalse(GoStruct.uint32(raw(bad)!!) { number = it }, bad)
            assertEquals(9L, number, bad)
        }
        assertTrue(GoStruct.uint32(raw("4294967295")!!) { number = it })
        assertEquals(0xffff_ffffL, number)
        assertTrue(GoStruct.uint32(raw("null")!!) { number = it })
        assertEquals(0xffff_ffffL, number)
        var optional: Long? = 1
        assertTrue(GoStruct.optionalUInt32(raw("null")!!) { optional = it })
        assertNull(optional)
        var text: String? = "set"
        assertTrue(GoStruct.string(raw("null")!!) { text = it })
        assertEquals("set", text)
        assertTrue(GoStruct.optionalString(raw("null")!!) { text = it })
        assertNull(text)
        assertFalse(GoStruct.optionalString(raw("1")!!) { text = it })
        var flag: Boolean? = null
        assertTrue(GoStruct.optionalBool(raw("true")!!) { flag = it })
        assertEquals(true, flag)
        assertFalse(GoStruct.optionalBool(raw("\"true\"")!!) { flag = it })
    }

    @Test fun goEscapes() {
        assertEquals("a%2Fb%20c%3F&%23%25$+:=@~%C3%A9", AttestationClient.pathEscape("a/b c?&#%$+:=@~é"))
        assertEquals("a%2Fb+c%3F%26%23%25%24%2B%3A%3D%40~%C3%A9", AttestationClient.queryEscape("a/b c?&#%$+:=@~é"))
        assertEquals("X-Api-Key", AttestationClient.canonicalName("x-api-KEY"))
        assertEquals("bad name", AttestationClient.canonicalName("bad name"))
        assertEquals("x-\u0131d", AttestationClient.canonicalName("x-\u0131d"))
        assertEquals("a%EF%BF%BDb", AttestationClient.pathEscape("a\ud800b"))
        assertContentEquals(byteArrayOf(0x61, 0xef.toByte(), 0xbf.toByte(), 0xbd.toByte(), 0xf0.toByte(), 0x9f.toByte(), 0x98.toByte(), 0x80.toByte()), Utf8.encode("a\udc00\ud83d\ude00"))
    }

    @Test fun eventLogsAreReadByGoRules() {
        fun entries(json: String) = EventLog.fromJson(json.toByteArray()).entries
        assertEquals(emptyList(), entries("[]"))
        assertNull(entries("null"))
        assertEquals(emptyList(), entries("\"[]\""))
        assertNull(entries("\"null\""))
        assertEquals(listOf(EventLog.Entry(imr = 3)), entries("""[{"imr":3,"digest":"aa","digest":null}]"""))
        assertEquals(listOf(EventLog.Entry(imr = 3, event = "a")), entries("""[{"imr":3,"event":"a","event":null}]"""))
        assertEquals(listOf(EventLog.Entry(imr = 3, eventType = 0x0800_0001, event = "e", eventPayload = "p", digest = "d")), entries("""[{"IMR":3,"Event_Type":134217729,"EVENT":"e","event_Payload":"p","Digest":"d"}]"""))
        assertEquals(listOf(EventLog.Entry()), entries("[null]"))
        assertNull(entries("[1]"))
        assertNull(entries("""[{"event_type":"x"}]"""))
        assertNull(entries(""))
        val given = mutableListOf(EventLog.Entry(imr = 3, digest = "00"))
        val log = EventLog(given)
        given.clear()
        assertEquals(EventLog(listOf(EventLog.Entry(imr = 3, digest = "00"))), log)
        assertNotEquals(EventLog.fromJson("null".toByteArray()), EventLog(emptyList()))
        assertFailsWith<IllegalArgumentException> { EventLog.Entry(imr = -1) }
        assertFailsWith<IllegalArgumentException> { EventLog.Entry(eventType = 1L shl 32) }
    }

    @Test fun anEventLogIsReplayedAsUpstreamReplaysIt() {
        val compose = Bytes.sha256("{}".toByteArray())
        fun runtime(event: String, payload: String = "", stated: String? = ""): EventLog.Entry = EventLog.Entry(3, 0x0800_0001, event, payload, stated)
        fun digest(e: EventLog.Entry): ByteArray =
            Bytes.sha384(byteArrayOf((e.eventType and 255).toByte(), 0, 0, (e.eventType shr 24).toByte()), ":${e.event}:".toByteArray(), Hex.decode(e.eventPayload) ?: ByteArray(0))
        fun rtmr3(entries: List<EventLog.Entry>): ByteArray = entries.filter { it.imr == 3L }.fold(ByteArray(48)) { register, e -> Bytes.sha384(register, digest(e)) }
        fun replay(entries: List<EventLog.Entry>) = EventLog.replay(EventLog(entries), rtmr3(entries), compose)
        fun refusal(entries: List<EventLog.Entry>?, expected: ByteArray? = null) = assertFailsWith<NearAIException>("$entries") {
            EventLog.replay(entries?.let { EventLog(it) }, expected ?: rtmr3(entries ?: emptyList()), compose)
        }
        fun mismatch(reason: String, entries: List<EventLog.Entry>, expected: ByteArray? = null) = refusal(entries, expected).let {
            assertTrue(it.code == ErrorCode.MEASUREMENT_RTMR3_MISMATCH && it.details == mapOf("reason" to reason) && !it.isRetryable, "$it ${it.details}")
        }
        val ready = runtime("system-ready")
        val boot = listOf(
            EventLog.Entry(0, 1, "", "", "11".repeat(48)), runtime("boot-mode", "ab"),
            runtime("app-id", "a1".repeat(20)), runtime("compose-hash", Hex.encode(compose)), runtime("instance-id", "0x" + "1D".repeat(20)),
            runtime("mr-kms", "aa".repeat(32)), runtime("os-image-hash", "05".repeat(32)), ready,
            runtime("app-id", "ff".repeat(20)), runtime("compose-hash", "ee".repeat(32)),
        )
        val stated = boot.map { if (it.eventType == 0x0800_0001L) EventLog.Entry(it.imr, it.eventType, it.event, it.eventPayload, "0X" + Hex.encode(digest(it)).uppercase()) else it }
        for (log in listOf(boot, stated)) {
            assertEquals(
                RuntimeMeasurements(appId = "a1".repeat(20), mrKms = "aa".repeat(32), instanceId = "1d".repeat(20), osImageHash = "05".repeat(32), composeHash = Hex.encode(compose)),
                replay(log),
            )
        }
        mismatch("replay_mismatch", boot, ByteArray(48))
        mismatch("no_events", listOf(EventLog.Entry(0, 1, "", "", "11".repeat(48))), ByteArray(48))
        mismatch("no_events", emptyList())
        mismatch("missing_system_ready", boot.subList(0, 7))
        assertEquals(ErrorCode.MEASUREMENT_APP_COMPOSE_MRCONFIGID_MISMATCH, refusal(listOf(runtime("compose-hash", "c0".repeat(32)), ready)).code)
        assertEquals(ErrorCode.MEASUREMENT_EVENT_LOG_INVALID, refusal(null).code)
        assertEquals(ErrorCode.MEASUREMENT_EVENT_LOG_INVALID, assertFailsWith<NearAIException> { EventLog.replay(EventLog.fromJson("null".toByteArray()), ByteArray(48), compose) }.code)
        for (bad in listOf(
            EventLog.Entry(null, 1, "", "", "ab".repeat(48)), EventLog.Entry(0, 1, "", "", null), EventLog.Entry(3, 1, "", "", "ab".repeat(48)),
            EventLog.Entry(3, 1, "system-ready", "", ""), runtime("app-id", "zz"), runtime("app-id", "a1".repeat(20), "00".repeat(48)), runtime("app-id", "a1".repeat(20), null),
            runtime("app:id"), runtime(":"), runtime("app-id", "0x0x11"),
        )) {
            for (log in listOf(listOf(bad, ready), listOf(ready, bad))) assertEquals(ErrorCode.MEASUREMENT_EVENT_LOG_INVALID, refusal(log).code, "$bad")
        }
        for (twice in listOf("app-id", "mr-kms", "os-image-hash", "compose-hash", "instance-id")) {
            for (second in listOf("", "01")) assertEquals(ErrorCode.MEASUREMENT_EVENT_LOG_INVALID, refusal(listOf(runtime(twice), runtime(twice, second), ready)).code, twice)
        }
        assertNull(replay(listOf(runtime("instance-id", "1d".repeat(19)), ready)).instanceId)
        val empty = replay(listOf(runtime("mr-kms"), runtime("app-id", "0x"), runtime("os-image-hash"), ready))
        assertEquals(listOf("", "0x", ""), listOf(empty.mrKms, empty.appId, empty.osImageHash))
        assertEquals(RuntimeMeasurements(appId = "0x"), empty.absentAsNull())
        assertEquals(RuntimeMeasurements(), replay(listOf(ready)))
    }

    @Test fun composeManagerActionsAreReadAndWrittenAsUpstreamDoes() {
        fun decode(json: String) = ComposeManagerAction.decode(raw(json)!!)
        val action = decode("""{"timestamp":"t","action":"deploy","services":["b","a"],"extra":"x<\u2028>&","image":"i","image":"j","file_sha256":"00"}""")!!
        assertTrue(action.action == "deploy" && action.timestamp == "t" && action.image == "j" && action.services == listOf("b", "a") && action.fileSha256 == "00")
        assertTrue(action.commit == null && action.file == null && action["extra"] == ComposeManagerAction.Value.Text("x<\u2028>&") && action["none"] == null)
        for (bad in listOf(
            "null", "[]", "1", "{}", """{"action":"a"}""", """{"timestamp":"t"}""", """{"action":"a","timestamp":"t","services":"s"}""",
            """{"action":["a"],"timestamp":"t"}""", """{"action":"a","timestamp":"t","commit":["c"]}""", """{"action":"a","timestamp":"t","n":1}""",
            """{"action":"a","timestamp":"t","list":["a",1]}""", """{"action":"a","timestamp":"t","o":{}}""", """{"action":"a","timestamp":"t","z":null}""",
            """{"Action":"a","timestamp":"t"}""",
        )) {
            assertNull(decode(bad), bad)
        }
        assertEquals("a", decode("""{"action":7,"timestamp":"t","action":"a"}""")?.action)
        assertNull(decode("""{"action":"a","timestamp":"t","action":7}"""))
        val canonical = ComposeManagerAction.canonical(listOf(action, decode("""{"action":"a\"\\\b\f\n\r\t\u0001","timestamp":""}""")!!))!!
        assertEquals(
            """[{"action":"deploy","extra":"x<""" + "\u2028" + """>&","file_sha256":"00","image":"j","services":["b","a"],"timestamp":"t"},""" +
                """{"action":"a\"\\\b\f\n\r\t\u0001","timestamp":""}]""",
            String(canonical),
        )
        assertEquals("[]", String(ComposeManagerAction.canonical(emptyList())!!))
        val ordered = ComposeManagerAction(
            mapOf("action" to text("a"), "timestamp" to text("t"), "\uff5e" to text("1"), "\ud83d\ude00" to text("2")),
        )
        assertTrue(String(ComposeManagerAction.canonical(listOf(ordered))!!).indexOf("\uff5e") < String(ComposeManagerAction.canonical(listOf(ordered))!!).indexOf("\ud83d\ude00"))
        val twins = decode("""{"action":"a","timestamp":"t","\u00e9":"1","e\u0301":"2"}""")!!
        assertEquals(setOf("action", "timestamp", "\u00e9", "e\u0301"), twins.fields.keys)
        assertEquals("""[{"action":"a","e""" + "\u0301" + """":"2","timestamp":"t","""" + "\u00e9" + """":"1"}]""", String(ComposeManagerAction.canonical(listOf(twins))!!))
        assertNull(ComposeManagerAction.canonical(listOf(ComposeManagerAction(mapOf("action" to text("a"))))))
        assertNull(ComposeManagerAction.canonical(listOf(ComposeManagerAction(mapOf("action" to text("a"), "timestamp" to text("t"), "services" to text("s"))))))
        assertNull(ComposeManagerAction.canonical(listOf(ComposeManagerAction(mapOf("action" to text("a"), "timestamp" to ComposeManagerAction.Value.TextList(listOf("t")))))))
        val out = ByteArrayOutputStream()
        ComposeManagerAction.canonicalString("\ud800", out)
        assertContentEquals(byteArrayOf(0x22, 0xef.toByte(), 0xbf.toByte(), 0xbd.toByte(), 0x22), out.toByteArray())
        assertEquals(action, decode("""{"action":"deploy","timestamp":"t","services":["b","a"],"extra":"x<\u2028>&","image":"j","file_sha256":"00"}"""))
        assertFailsWith<UnsupportedOperationException> { (action.fields as MutableMap<String, ComposeManagerAction.Value>).clear() }
    }

    private fun text(value: String) = ComposeManagerAction.Value.Text(value)

    @Test fun aReportIsDecodedFieldForFieldAsUpstreamDecodesIt() {
        fun report(extra: String, model: Boolean = false): AttestationReport = AttestationDecoding.decode(
            raw(
                """{"request_nonce":"${"ab".repeat(32)}","signing_algo":"ecdsa","signing_address":"${"11".repeat(20)}","intel_quote":"ff",""" +
                    """"event_log":[],"info":{"tcb_info":{"app_compose":"c"}}$extra}""",
            ),
            model,
        )
        fun refused(extra: String, model: Boolean = false) {
            assertEquals(ErrorCode.API_INVALID_RESPONSE, assertFailsWith<NearAIException>(extra) { report(extra, model) }.code, extra)
        }
        val plain = report("")
        assertTrue(plain.signer == SigningIdentity(SigningAlgorithm.ECDSA, "11".repeat(20)) && plain.appCompose == "c" && plain.eventLog == EventLog(emptyList()) && plain.nvidiaPayload == null)
        val merged = report(""","info":{"instance_id":"i","vm_config":"v"},"info":null,"INFO":{"vm_config":null}""")
        assertTrue(merged.appCompose == "c" && merged.instanceId == "i" && merged.vmConfig == "", "$merged ${merged.vmConfig}")
        assertEquals("", report(""","info":{"vm_config":7}""").vmConfig)
        assertEquals("d", report(""","info":{"tcb_info":"{\"app_compose\":\"d\"}"}""").appCompose)
        refused(""","info":{"tcb_info":{}}""")
        refused(""","info":{"tcb_info":null}""")
        refused(""","info":{"tcb_info":"null"}""")
        refused(""","info":{"tcb_info":{"app_compose":1}}""")
        refused(""","info":[]""")
        assertNull(report(""","nvidia_payload":"{}","nvidia_payload":null""").nvidiaPayload)
        assertEquals("{}", report(""","nvidia_payload":null,"Nvidia_Payload":"{}"""").nvidiaPayload)
        refused(""","nvidia_payload":{}""")
        assertEquals("k", report(""","key_mode":"k","key_mode":null""").keyMode)
        refused(""","signing_algo":"rsa"""")
        refused(""","signing_address":"${"11".repeat(32)}"""")
        refused(""","request_nonce":"ab"""")
        refused(""","intel_quote":""""")
        val nullLog = report(""","event_log":null""")
        assertTrue(nullLog.eventLog?.let { it.entries == null } == true)
        assertEquals("", report(""","dstack_attestation":"dd"""").dstackAttestation)
        assertEquals("dd", report(""","dstack_attestation":"dd"""", model = true).dstackAttestation)
        refused(""","dstack_attestation":null""", model = true)
        refused(""","dstack_attestation":""""", model = true)
        refused(""","dstack_attestation":7""", model = true)
        val manager = """{"actions":[{"action":"a","timestamp":"t"}],"actions_hash":"h","nonce":"n","quote":"q","event_log":[]}"""
        val whole = report(""","compose_manager_attestation":$manager""").composeManagerAttestation
        assertEquals(
            ComposeManagerAttestation(listOf(ComposeManagerAction(mapOf("action" to text("a"), "timestamp" to text("t")))), "h", "n", "q", EventLog(emptyList()), ""),
            whole,
        )
        val halves = report(""","compose_manager_attestation":{"actions":[],"nonce":"n","report_data":"r"},"compose_manager_attestation":{"actions_hash":"h","quote":"q","event_log":"[]"}""")
        assertEquals(ComposeManagerAttestation(emptyList(), "h", "n", "q", EventLog(emptyList()), "r"), halves.composeManagerAttestation)
        assertNull(report(""","compose_manager_attestation":$manager,"compose_manager_attestation":null""").composeManagerAttestation)
        refused(""","compose_manager_attestation":{}""")
        refused(""","compose_manager_attestation":$manager,"compose_manager_attestation":{"actions":null}""")
        refused(""","compose_manager_attestation":null,"compose_manager_attestation":{"actions_hash":"h","quote":"q","event_log":"[]","nonce":"n"}""")
        refused(""","compose_manager_attestation":${manager.replace("\"timestamp\":\"t\"", "\"timestamp\":1")}""")
        refused(""","compose_manager_attestation":[]""")
    }
}

class ReportReadingTest {
    private val entropy = ByteArray(32) { it.toByte() }
    private val nonce = Hex.encode(entropy)
    private val tcb = """{"app_compose":"{\"docker_compose_file\":\"services: {}\"}","event_log":[{"imr":0}]}"""
    private val log = """[{"imr":3,"event_type":1,"event":"e","event_payload":"","digest":"${"ab".repeat(48)}"}]"""
    private val managerLog = """[{"imr":3,"event_type":1,"event":"manager","event_payload":"","digest":"${"cd".repeat(48)}"}]"""
    private fun quoted(text: String) = JsonPrimitive(text).toString()

    private fun report(signer: String, manager: Boolean = true) =
        """{"model_name":"m","request_nonce":"$nonce","signing_algo":"ecdsa","signing_address":"${signer.repeat(20)}","intel_quote":"ff","report_data":"00",""" +
            """"nvidia_payload":${quoted("""{"nonce":"$nonce","evidence_list":[]}""")},"unknown":{"deep":[[[[{"deeper":[1,2,3]}]]]]},""" +
            """"event_log":${quoted(log)},"info":{"vm_config":"{}","tcb_info":${quoted(tcb)},"instance_id":"i"}""" +
            (if (manager) ""","compose_manager_attestation":{"actions":[{"action":"a","timestamp":"t","services":["s"]}],"actions_hash":"00","nonce":"$nonce","quote":"ff","event_log":${quoted(managerLog)}}}""" else "}")

    private fun read(body: String, fetch: suspend (AttestationClient) -> Unit): List<Int> {
        val environment = SdkEnvironment(transport = OneReplyTransport.reply { body.toByteArray() }, clock = FixedClock())
        fun client() = AttestationClient.withEntropy(null, "https://gateway.test/v1", HttpHeaders(), environment, FixedEntropy(entropy))
        val texts = ArrayList<Int>()
        runBlocking { fetch(client()) }
        GoJson.onRead.set { texts.add(it) }
        try {
            runBlocking { fetch(client()) }
        } finally {
            GoJson.onRead.remove()
        }
        return texts.sortedDescending()
    }

    private fun lengths(vararg texts: String) = texts.map { it.toByteArray().size }.sortedDescending()

    @Test fun aListOfModelReportsIsReadOnce() {
        val body = """{"model_attestations":[${report("11")},${report("22")},${report("33")}]}"""
        val inside = arrayOf(tcb, log, managerLog)
        assertEquals(lengths(body, *inside, *inside, *inside), read(body) { assertEquals(3, it.fetchModelAttestations("m").attestations.size) })
    }

    @Test fun aGatewayReportIsReadOnce() {
        val body = """{"gateway_attestation":${report("11", manager = false)},"ohttp_attestation":{"signing_algo":"ecdsa","signing_key":"k","key_config":"c","signature":"s"}}"""
        assertEquals(lengths(body, tcb, log), read(body) { assertNotNull(it.fetchGatewayAttestation(tlsBinding = false).ohttpAttestation) })
    }

    @Test fun nestingAddsNoReading() {
        val levels = 400
        val deep = "[".repeat(levels) + "]".repeat(levels)
        val body = """{"model_attestations":[${report("11").dropLast(1)},"info":{"other":$deep},"deep":$deep}]}"""
        assertEquals(lengths(body, tcb, log, managerLog), read(body) { it.fetchModelAttestations("m") })
    }
}

/** Blank IDs, unavailable receipts and exact bytes, as near.ai's Rust has them. */
class ReplyDetailTest {
    @Test fun aWholeReplyWithABlankIdIsRefused() = runBlocking<Unit> {
        for (body in listOf("""{"id":" "}""", """{"id":""}""", "{}")) {
            val world = ClientWorld()
            world.cloud.script("chat/completions", listOf(TestCloud.Reply.json(body)))
            expectCode(ErrorCode.API_INVALID_RESPONSE) { world.client().send(inferenceRequest()) }
        }
    }

    @Test fun aReceiptThatIsNotThereYetCanBeAskedForAgain() {
        val api = AttestationClient("test", TestCloud.BASE)
        for ((text, code) in listOf(
            """{"status":"unavailable"}""" to ErrorCode.API_COMPLETION_SIGNATURE_UNAVAILABLE,
            """{"status":"pending"}""" to ErrorCode.API_INVALID_RESPONSE,
            """{"status":"unavailable","text":"t"}""" to ErrorCode.API_INVALID_RESPONSE,
            "{}" to ErrorCode.API_INVALID_RESPONSE,
        )) {
            assertCode(code) { api.receipt(GoJson.read(text.toByteArray())!!) }
        }
    }

    @Test fun aSealedListComesOutByteForByte() = runBlocking<Unit> {
        val exact = """{ "id" : "emb-1" , "data" : [ { "embedding" : [ 1.50 ] } ] }"""
        val world = ClientWorld(TestCloud.Options(tee = true))
        val model = E2eeModel(world.cloud.options.signer)
        world.cloud.respond("embeddings") { seen ->
            val o = model.openV4(seen, "/v1/embeddings")
            // Sealed as written, where the other tests' model rewrites it.
            val sealed = ModelSide.sealFrame(
                ModelSide.encodeResponseFrame(exact.toByteArray()), SigningAlgorithm.ED25519, o.client, o.shared, o.nonce, ByteArray(16) { 0x33 },
                o.endpoint, false, E2eeV4.FRAME_KIND_RESPONSE, 0, true,
            )
            TestCloud.Reply.json("""{"id":"emb-1","encrypted_response":"$sealed"}""")
        }
        val response = world.client { e2ee = true }.send(inferenceRequest("embeddings", """{"model":"canonical/model","input":"a"}"""))
        assertEquals(exact, response.text)
    }
}
