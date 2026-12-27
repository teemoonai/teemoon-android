package ai.teemoon.nearai

import ai.teemoon.nearai.crypto.Hex
import ai.teemoon.nearai.testing.BlockingTransport
import ai.teemoon.nearai.testing.FixedClock
import ai.teemoon.nearai.testing.FixtureTransport
import ai.teemoon.nearai.testing.FixtureTransport.Exchange
import ai.teemoon.nearai.testing.FixtureTransport.Reply
import ai.teemoon.nearai.verifier.*
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

object IntelFixture {
    const val FOLDER = "verifier-fixtures/derived/intel-pcs/"
    val quote: ByteArray get() = TestFiles.file("verifier-fixtures/go/internal/dcap/testdata/tdx_quote").readBytes()
    val now: Instant = Instant.ofEpochSecond(1_751_328_000)
    const val PCCS = "https://pccs.example"
    const val PCK_CRL = "$PCCS/sgx/certification/v4/pckcrl?ca=platform&encoding=der"
    const val TCB = "$PCCS/tdx/certification/v4/tcb?fmspc=B0C06F000000"
    const val QE_IDENTITY = "$PCCS/tdx/certification/v4/qe/identity?update=standard"
    const val ROOT_CRL = "$PCCS/sgx/certification/v4/rootcacrl"
    fun file(name: String): ByteArray = TestFiles.file(FOLDER + name).readBytes()
    fun text(name: String): String = String(file(name), Charsets.UTF_8)

    fun reply(body: String, header: String? = null, chain: String? = null): Reply =
        Reply.Response(200, if (header == null) HttpHeaders() else HttpHeaders.of(header to text(chain!!)), file(body))

    fun pccs(times: Int = 1, changes: Map<String, List<Reply>> = emptyMap()): FixtureTransport {
        val good = listOf(
            PCK_CRL to reply("pck_crl.der", "SGX-PCK-CRL-Issuer-Chain", "pck_crl_issuer_chain.txt"),
            TCB to reply("tcb.json", "SGX-TCB-Info-Issuer-Chain", "tcb_info_issuer_chain.txt"),
            QE_IDENTITY to reply("qe_identity.json", "SGX-Enclave-Identity-Issuer-Chain", "qe_identity_issuer_chain.txt"),
            ROOT_CRL to reply("root_ca_crl.hex"),
        )
        val exchanges = good.map { (url, reply) -> Exchange("GET", url, changes[url] ?: List(times) { reply }) } +
            changes.filterKeys { url -> good.none { it.first == url } }.map { (url, replies) -> Exchange("GET", url, replies) }
        return FixtureTransport(exchanges)
    }

    fun machine(n: Int): ByteArray {
        if (n == 0) return quote
        val bytes = quote.toMutableList()
        fun u16(at: Int) = (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8)
        fun u32(at: Int) = u16(at) or (u16(at + 2) shl 16)
        fun grow(at: Int) = (u32(at) + n).let { size -> for (i in 0..3) bytes[at + i] = (size shr (8 * i)).toByte() }
        val signed = 632
        val outer = signed + 4 + 64 + 64
        check(u16(outer) == 6) { "certification data of another type" }
        val qeAuth = outer + 6 + 384 + 64
        val inner = qeAuth + 2 + u16(qeAuth)
        check(u16(inner) == 5) { "the quote does not carry its PCK chain" }
        val end = inner + 6 + u32(inner + 2)
        for (length in listOf(signed, outer + 2, inner + 2)) grow(length)
        val at = if (bytes[end - 1].toInt() == 0) end - 1 else end
        repeat(n) { bytes.add(at, '\n'.code.toByte()) }
        return bytes.toByteArray()
    }

    fun cacheKey(world: KdsWorld, quote: ByteArray = this.quote): String {
        val parsed = DcapVerifier(TestEngines.node(), Turin.limits).parseQuote(quote)
        return IntelPcsClient(PCCS, world.environment(BlockingTransport())).cacheKey(parsed, quote)
    }
}

fun KdsWorld.intel(transport: HttpTransport, pccs: String? = IntelFixture.PCCS): IntelCpuVerifier =
    IntelCpuVerifier.default(pccsUrl = pccs, environment = environment(transport))

class IntelCpuVerifierTest {
    private val ONE_SET = listOf(IntelFixture.PCK_CRL, IntelFixture.TCB, IntelFixture.QE_IDENTITY, IntelFixture.ROOT_CRL).sorted()

    @Test fun crossCheckCasesGiveTheExpectedResults() = runBlocking<Unit> {
        val name = "intel-cpu-verifier"
        val cases = CrossCheck.cases(name)
        val results = cases.map { case ->
            val id = case.getValue("id").jsonPrimitive.content
            val quoteHex = case["quote"]?.let { hex(CrossCheck.repoFile(it.jsonPrimitive.content)) } ?: case.getValue("quote_hex").jsonPrimitive.content.let { text ->
                if (text.startsWith("0x@")) "0x" + hex(CrossCheck.repoFile(text.removePrefix("0x"))) else text
            }
            val exchanges = case.getValue("http").jsonObject.map { (url, replies) ->
                Exchange("GET", url, replies.jsonArray.map { it.jsonObject }.map { reply ->
                    val headers = reply["headers"]?.jsonObject?.map { (header, value) ->
                        val text = value.jsonPrimitive.content
                        header to if (text.startsWith("@")) String(CrossCheck.repoFile(text), Charsets.UTF_8) else text
                    } ?: emptyList()
                    val body = reply["body"]?.let { CrossCheck.repoFile(it.jsonPrimitive.content) } ?: ByteArray(0)
                    Reply.Response(reply.getValue("status").jsonPrimitive.int, HttpHeaders(headers), body)
                })
            }
            val steps = case.getValue("steps").jsonArray.map { it.jsonObject.getValue("now").jsonPrimitive.long }
            val world = KdsWorld(start = Instant.ofEpochSecond(steps[0]))
            val transport = FixtureTransport(exchanges)
            val verifier = IntelCpuVerifier.default(case["pccs_url"]?.jsonPrimitive?.content, world.environment(transport))
            var seen = 0
            var at = steps[0]
            val expectedSteps = case.getValue("expect").jsonObject.getValue("steps").jsonArray
            val outcomes = steps.mapIndexed { stepIndex, now ->
                world.clock.advance((now - at).seconds)
                at = now
                val fields = try {
                    val claims = verifier.verify(quoteHex, TcbPolicy())
                    mapOf(
                        "ok" to JsonPrimitive(true), "report_data" to JsonPrimitive(claims.reportData),
                        "mr_config_id" to JsonPrimitive(claims.mrConfigId ?: ""), "rtmr3" to JsonPrimitive(claims.rtmr3 ?: ""),
                        "mr_td" to JsonPrimitive(claims.bootMeasurements?.mrTd ?: ""), "rtmr0" to JsonPrimitive(claims.bootMeasurements?.rtmr0 ?: ""),
                        "rtmr1" to JsonPrimitive(claims.bootMeasurements?.rtmr1 ?: ""), "rtmr2" to JsonPrimitive(claims.bootMeasurements?.rtmr2 ?: ""),
                    )
                } catch (e: NearAIException) {
                    mapOf("ok" to JsonPrimitive(false), "code" to JsonPrimitive(e.code.value), "retryable" to JsonPrimitive(e.isRetryable))
                }
                val requests = transport.requests
                val expected = expectedSteps[stepIndex].jsonObject["requests"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
                val left = CrossCheck.withoutDeclaredExtras("$id, step $stepIndex", requests.drop(seen).map { "${it.method} ${it.url}" }, expected, CrossCheck.mayAlsoAsk(case)).map { JsonPrimitive(it) }
                seen = requests.size
                JsonObject(fields + ("requests" to JsonArray(left)))
            }
            val unscripted = CrossCheck.undeclared(id, transport.unexpected, CrossCheck.mayAlsoAsk(case))
            assertTrue(unscripted.isEmpty(), "$id: $unscripted")
            buildJsonObject { put("id", id); put("steps", JsonArray(outcomes)) }
        }
        CrossCheck.write(name, results)
        CrossCheck.compare(cases, results, unorderedRequests = true)
    }

    private fun expectFixtureClaims(claims: HardwareClaims) {
        assertTrue(claims.kind == "tdx" && claims.reportData.length == 128 && claims.rtmr3?.length == 96, "$claims")
        assertTrue(claims.bootMeasurements?.mrTd?.startsWith("91eb2b44") == true, "$claims")
    }

    @Test fun verifiedCollateralIsRememberedForThirtySecondsAndNoLonger() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        val transport = IntelFixture.pccs(times = 2)
        expectFixtureClaims(world.intel(transport).verify(IntelFixture.quote))
        assertTrue(transport.requests.all { it.method == "GET" && it.purpose == RequestPurpose.INTEL_PCS && it.pinnedSpkiSha256 == null && it.timeout == 15.seconds })
        assertEquals(ONE_SET, transport.requests.map { it.url }.sorted())
        val entry = assertNotNull(world.caches.intelCollateral.peek(IntelFixture.cacheKey(world))).value
        val kept = IntelPcsClient.decode(entry)
        assertNull(kept.pckCertificateChain, "the quote's own chain was kept as collateral")
        assertTrue(kept.tcbInfo.startsWith("""{"id":"TDX"""") && kept.rootCaCrl.length == 584)
        val text = String(entry, Charsets.UTF_8)
        assertTrue(text.startsWith("""{"pck_crl":"""") && !text.contains("pck_certificate_chain"), text.take(40))
        assertContentEquals(entry, IntelPcsClient.encode(kept))
        world.clock.advance(29.seconds)
        expectFixtureClaims(world.intel(transport).verify(IntelFixture.quote))
        assertEquals(4, transport.requests.size)
        world.clock.advance(1.seconds)
        expectFixtureClaims(world.intel(transport).verify(IntelFixture.quote))
        assertEquals(8, transport.requests.size, "Intel was not asked again after 30 seconds")
    }

    @Test fun aQuoteRefusedForItselfKeepsMemoryAndAsksNothing() = runBlocking<Unit> {
        for (fixture in listOf("tdx_quote.tampered-report-data", "tdx_quote.tampered-signature")) {
            val world = KdsWorld(start = IntelFixture.now)
            world.intel(IntelFixture.pccs()).verify(IntelFixture.quote)
            val blocked = BlockingTransport()
            val error = nearAIError { world.intel(blocked).verify(IntelFixture.file(fixture)) }
            assertTrue(error.code == ErrorCode.QUOTE_VERIFICATION_FAILED && !error.couldNotCheck && !error.isRetryable, "$fixture: $error")
            assertEquals("ISV enclave report signature is invalid", assertIs<ai.teemoon.nearai.verifier.VerifierException.Rejected>(error.cause).message, fixture)
            assertNotNull(world.caches.intelCollateral.peek(IntelFixture.cacheKey(world)), "$fixture: a refused quote emptied the memory")
            expectFixtureClaims(world.intel(blocked).verify(IntelFixture.quote))
            assertTrue(blocked.attempts.isEmpty(), "$fixture: a refused quote had Intel asked")
        }
    }

    @Test fun aHeldURLStartsNoRequestAtAll() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        world.caches.intelPcsHolds.strike(IntelFixture.TCB, HttpHeaders.of("Retry-After" to "60"))
        val transport = IntelFixture.pccs()
        val error = nearAIError { world.intel(transport).verify(IntelFixture.quote) }
        assertTrue(error.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && error.isRetryable && error.couldNotCheck, "$error")
        assertTrue(error.details["reason"] == "busy" && error.details["collateral"] == "tcb_info" && error.details["service"] == "intel_pcs", "${error.details}")
        assertTrue(transport.requests.isEmpty(), "${transport.requests.map { it.url }}")
        val other = KdsWorld(start = IntelFixture.now)
        val busy = IntelFixture.pccs(changes = mapOf(IntelFixture.TCB to listOf(Reply.Response(429, HttpHeaders.of("Retry-After" to "300")))))
        val first = nearAIError { other.intel(busy).verify(IntelFixture.quote) }
        assertTrue(first.details["reason"] == "busy" && first.details["retryAfterMs"] == 300_000, "$first ${first.details}")
        val next = IntelFixture.pccs()
        val second = nearAIError { other.intel(next).verify(IntelFixture.quote) }
        assertTrue(second.details["reason"] == "busy" && next.requests.isEmpty(), "a request left while the URL was on hold: ${next.requests.map { it.url }}")
        val asked = busy.requests.map { it.url }
        assertTrue(asked.size == asked.toSet().size && IntelFixture.PCK_CRL in asked && IntelFixture.TCB in asked, "$asked")
    }

    private class HeldAtGates(private val inner: HttpTransport) : HttpTransport {
        val gates = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<Unit>>()
        val held = java.util.concurrent.atomic.AtomicInteger()
        fun gate(url: String) = gates.getOrPut(url) { kotlinx.coroutines.CompletableDeferred() }
        override suspend fun send(request: TransportRequest): TransportResponse {
            val gate = gate(request.url)
            held.incrementAndGet()
            try {
                gate.await()
            } finally {
                held.decrementAndGet()
            }
            return inner.send(request)
        }
        override suspend fun stream(request: TransportRequest): TransportStreamingResponse = throw NearAIException(ErrorCode.API_INVALID_INPUT)
    }

    @Test fun intelsDocumentsAreAskedForTogetherAndTakenInUpstreamsOrder() = runBlocking<Unit> {
        val all = listOf(IntelFixture.PCK_CRL, IntelFixture.TCB, IntelFixture.QE_IDENTITY, IntelFixture.ROOT_CRL)
        suspend fun until(what: String, condition: () -> Boolean) {
            kotlinx.coroutines.withTimeoutOrNull(10.seconds) { while (!condition()) kotlinx.coroutines.delay(2) }
            assertTrue(condition(), "never happened: $what")
        }
        val world = KdsWorld(start = IntelFixture.now)
        val held = HeldAtGates(IntelFixture.pccs())
        val verifying = async(kotlinx.coroutines.Dispatchers.Default) { world.intel(held).verify(IntelFixture.quote) }
        until("all four requests are out at once") { held.held.get() == 4 }
        assertEquals(all.sorted(), held.gates.keys.sorted())
        all.reversed().forEach { held.gate(it).complete(Unit) }
        expectFixtureClaims(kotlinx.coroutines.withTimeout(60.seconds) { verifying.await() })
        val other = KdsWorld(start = IntelFixture.now)
        val failing = HeldAtGates(
            IntelFixture.pccs(changes = mapOf(IntelFixture.PCK_CRL to listOf(Reply.Response(503)), IntelFixture.TCB to listOf(Reply.Response(500)))),
        )
        val refused = async(kotlinx.coroutines.Dispatchers.Default) { nearAIError { other.intel(failing).verify(IntelFixture.quote) } }
        until("the requests are out") { failing.held.get() == 4 }
        failing.gate(IntelFixture.TCB).complete(Unit)
        failing.gate(IntelFixture.QE_IDENTITY).complete(Unit)
        failing.gate(IntelFixture.ROOT_CRL).complete(Unit)
        until("the three that were let go have been answered") { failing.held.get() == 1 }
        kotlinx.coroutines.delay(150)
        failing.gate(IntelFixture.PCK_CRL).complete(Unit)
        val error = kotlinx.coroutines.withTimeout(60.seconds) { refused.await() }
        assertTrue(error.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && error.details["collateral"] == "pck_crl" && error.details["status"] == 503, "$error")
    }

    @Test fun aHeldRootCRLEndpointFallsBackToIntels() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        world.caches.intelPcsHolds.strike(IntelFixture.ROOT_CRL, HttpHeaders.of("Retry-After" to "600"))
        val intels = "https://certificates.trustedservices.intel.com/IntelSGXRootCA.der"
        val transport = IntelFixture.pccs(changes = mapOf(IntelFixture.ROOT_CRL to emptyList(), intels to listOf(Reply.Response(200, body = IntelFixture.file("root_ca_crl.der")))))
        expectFixtureClaims(world.intel(transport).verify(IntelFixture.quote))
        val asked = transport.requests.map { it.url }
        assertEquals(setOf(IntelFixture.PCK_CRL, IntelFixture.TCB, IntelFixture.QE_IDENTITY), asked.dropLast(1).toSet())
        assertTrue(asked.size == 4 && asked.last() == intels, "$asked")
    }

    @Test fun eightMachinesOfOnePlatformCostOneSetOfRequestsOneAfterAnother() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        val transport = IntelFixture.pccs(times = 8)
        for (n in 0 until 8) expectFixtureClaims(world.intel(transport).verify(IntelFixture.machine(n)))
        assertEquals(ONE_SET, transport.requests.map { it.url }.sorted())
        assertEquals(8, world.caches.intelCollateral.rememberedCount())
    }

    @Test fun eightMachinesOfOnePlatformCostOneSetOfRequestsSideBySide() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        val transport = IntelFixture.pccs(times = 8)
        val held = HeldAtGates(transport)
        val verifying = (0 until 8).map { n ->
            async(kotlinx.coroutines.Dispatchers.Default) { world.intel(held).verify(IntelFixture.machine(n)) }
        }
        val documents = listOf(IntelFixture.PCK_CRL, IntelFixture.TCB, IntelFixture.QE_IDENTITY, IntelFixture.ROOT_CRL)
        val limit = IntelPcsClient.maxCollateralBytes(Turin.limits)
        fun waiting() = documents.map { url -> world.caches.intelDocuments.waiterCount("${if (url == IntelFixture.PCK_CRL) limit / 2 else limit}\n$url") }
        kotlinx.coroutines.withTimeoutOrNull(30.seconds) { while (waiting() != List(4) { 8 }) kotlinx.coroutines.delay(2) }
        assertEquals(List<Int?>(4) { 8 }, waiting(), "every machine waits for the same four documents")
        documents.forEach { held.gate(it).complete(Unit) }
        for (one in verifying) kotlinx.coroutines.withTimeout(60.seconds) { one.await() }.let(::expectFixtureClaims)
        assertEquals(ONE_SET, transport.requests.map { it.url }.sorted())
    }

    @Test fun aSharedDocumentLivesNoLongerThanItWould() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        val transport = IntelFixture.pccs(times = 3)
        world.intel(transport).verify(IntelFixture.machine(0))
        world.clock.advance(20.seconds)
        world.intel(transport).verify(IntelFixture.machine(1))
        assertEquals(4, transport.requests.size)
        world.clock.advance(11.seconds)
        world.intel(transport).verify(IntelFixture.machine(1))
        assertEquals(8, transport.requests.size)
    }

    @Test fun documentsNoQuoteVerifiedWithAreNotShared() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        val tampered = Reply.Response(200, HttpHeaders.of("SGX-TCB-Info-Issuer-Chain" to IntelFixture.text("tcb_info_issuer_chain.txt")), IntelFixture.file("tcb.tampered.json"))
        val good = IntelFixture.reply("tcb.json", "SGX-TCB-Info-Issuer-Chain", "tcb_info_issuer_chain.txt")
        val transport = IntelFixture.pccs(times = 2, changes = mapOf(IntelFixture.TCB to listOf(tampered, good)))
        assertEquals(ErrorCode.QUOTE_VERIFICATION_FAILED, nearAIError { world.intel(transport).verify(IntelFixture.machine(0)) }.code)
        assertEquals(0, world.caches.intelDocuments.rememberedCount())
        expectFixtureClaims(world.intel(transport).verify(IntelFixture.machine(1)))
        assertEquals(8, transport.requests.size)
        assertEquals(4, world.caches.intelDocuments.rememberedCount())
        val other = KdsWorld(start = IntelFixture.now)
        val intels = "https://certificates.trustedservices.intel.com/IntelSGXRootCA.der"
        val odd = IntelFixture.pccs(
            changes = mapOf(IntelFixture.ROOT_CRL to listOf(Reply.Response(200, body = "not hex".toByteArray())), intels to listOf(Reply.Response(200, body = IntelFixture.file("root_ca_crl.der")))),
        )
        expectFixtureClaims(other.intel(odd).verify(IntelFixture.quote))
        assertEquals(4, other.caches.intelDocuments.rememberedCount())
        assertNull(other.caches.intelDocuments.peek("${IntelPcsClient.maxCollateralBytes(Turin.limits)}\n${IntelFixture.ROOT_CRL}"))
    }

    @Test fun anExpiredRefusalForgetsTheSharedDocuments() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        val transport = IntelFixture.pccs(times = 2)
        world.intel(transport).verify(IntelFixture.machine(0))
        assertEquals(4, world.caches.intelDocuments.rememberedCount())
        world.clock.setWallClock(IntelFixture.now.plusSeconds(400L * 86_400))
        val error = nearAIError { world.intel(transport).verify(IntelFixture.machine(1)) }
        assertTrue(error.code == ErrorCode.QUOTE_VERIFICATION_FAILED && IntelRefusal.saysExpired(assertNotNull(error.cause)), "$error ${error.cause}")
        assertEquals(0, world.caches.intelDocuments.rememberedCount())
    }

    @Test fun aHeldURLWhoseDocumentIsInMemoryRefusesNothing() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        val transport = IntelFixture.pccs()
        world.intel(transport).verify(IntelFixture.machine(0))
        world.caches.intelPcsHolds.strike(IntelFixture.TCB, HttpHeaders.of("Retry-After" to "600"))
        world.intel(transport).verify(IntelFixture.machine(1))
        assertEquals(4, transport.requests.size)
    }

    @Test fun collateralPastTheTotalIsRefusedWhenItIsTaken() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        val transport = IntelFixture.pccs()
        val limits = VerifierLimits(maxInputBytes = 12_000, deadline = 600.seconds)
        val environment = SdkEnvironment(transport, world.clock, caches = world.caches, verifierLimits = limits, verifierEngine = TestEngines.node())
        assertEquals(12_000, IntelPcsClient.maxCollateralBytes(limits))
        assertEquals(16 shl 20, IntelPcsClient.maxCollateralBytes(VerifierLimits(maxInputBytes = 64 shl 20)))
        val verifier = IntelCpuVerifier.default(IntelFixture.PCCS, environment)
        val error = nearAIError { verifier.verify(IntelFixture.quote) }
        assertTrue(error.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && error.details["reason"] == "body_too_large" && error.details["collateral"] == "qe_identity", "$error")
        fun limit(url: String) = transport.requests.single { it.url == url }.maxResponseBytes
        assertEquals(listOf(6000, 12_000, 12_000), listOf(limit(IntelFixture.PCK_CRL), limit(IntelFixture.TCB), limit(IntelFixture.QE_IDENTITY)))
    }

    @Test fun collateralThatFitsPieceByPieceAndNotAsAWholeIsRefused() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        val engine = TestEngines.node()
        val parsed = DcapVerifier(engine, VerifierLimits()).parseQuote(IntelFixture.quote)
        fun client(transport: HttpTransport, maxInputBytes: Int) = IntelPcsClient(
            IntelFixture.PCCS,
            SdkEnvironment(transport, world.clock, caches = world.caches, verifierLimits = VerifierLimits(maxInputBytes = maxInputBytes), verifierEngine = engine),
        )
        val whole = client(IntelFixture.pccs(), 1 shl 20).getCollateral(parsed) { error("no PCK certificate is fetched for this quote") }.size
        val transport = IntelFixture.pccs()
        val refused = assertFailsWith<CollateralUnavailable> { client(transport, whole - 1).getCollateral(parsed) { error("not asked") } }
        assertTrue(refused.reason == CollateralUnavailableReason.BODY_TOO_LARGE && refused.collateral == null, "${refused.reason} ${refused.collateral}")
        assertEquals(4, transport.requests.size, "a piece was refused, not the whole")
        assertEquals(whole, client(IntelFixture.pccs(), whole).getCollateral(parsed) { error("not asked") }.size)
    }

    @Test fun valuesFromAQuoteGoIntoAURLOnlyAsHexOrACAName() {
        val engine = TestEngines.node()
        val client = IntelPcsClient(IntelFixture.PCCS, KdsWorld(start = IntelFixture.now).environment(BlockingTransport()))
        val embedded = DcapVerifier(engine, VerifierLimits()).parseQuote(IntelFixture.quote)
        assertEquals(4, client.plan(embedded).known.size)
        for (hostile in listOf(
            embedded.copy(fmspc = "B0C06F00000/"), embedded.copy(fmspc = "B0C06F0000"), embedded.copy(fmspc = "B0C06F000000&x=1"), embedded.copy(fmspc = null),
            embedded.copy(ca = "platform&encoding=pem"), embedded.copy(ca = "Platform"), embedded.copy(ca = ""), embedded.copy(ca = null),
        )) {
            assertEquals(CollateralUnavailableReason.INVALID, assertFailsWith<CollateralUnavailable>("${hostile.fmspc} ${hostile.ca}") { client.plan(hostile) }.reason)
        }
        val encrypted = DcapVerifier(engine, VerifierLimits()).parseQuote(TestFiles.file("test-fixtures/tdx-quote-encrypted-ppid").readBytes())
        assertTrue(client.plan(encrypted).pckCertificate!!.contains("&pcesvn=1234&"))
        for (hostile in listOf(
            encrypted.copy(qeId = "00/../00"), encrypted.copy(encryptedPpid = "00&qeid=11"), encrypted.copy(certCpuSvn = "0g"), encrypted.copy(certPceId = "000"),
            encrypted.copy(certPceId = "00 00"), encrypted.copy(certPceSvn = 0x10000), encrypted.copy(certPceSvn = -1),
        )) {
            assertEquals(CollateralUnavailableReason.INVALID, assertFailsWith<CollateralUnavailable> { client.plan(hostile) }.reason)
        }
    }

    @Test fun theFMSPCOfAFetchedCertificateGoesIntoAURLOnlyAsHex() = runBlocking<Unit> {
        val engine = TestEngines.node()
        val core = DcapVerifier(engine, VerifierLimits())
        val encrypted = core.parseQuote(TestFiles.file("test-fixtures/tdx-quote-encrypted-ppid").readBytes())
        val world = KdsWorld(start = IntelFixture.now)
        val url = IntelPcsClient(IntelFixture.PCCS, world.environment(BlockingTransport())).plan(encrypted).pckCertificate!!
        val certificate = Reply.Response(200, HttpHeaders.of("SGX-PCK-Certificate-Issuer-Chain" to IntelFixture.text("pck_issuer_chain.txt")), IntelFixture.file("pck_leaf.pem"))
        val real = core.parsePckExtension(IntelFixture.file("pck_leaf.pem"))
        for (fmspc in listOf("B0C06F00000/", "B0C06F0000", "B0C06F000000&x=1", "")) {
            val transport = FixtureTransport(listOf(Exchange("GET", url, certificate)))
            val refused = assertFailsWith<CollateralUnavailable>(fmspc) {
                IntelPcsClient(IntelFixture.PCCS, world.environment(transport)).getCollateral(encrypted) { real.copy(fmspc = fmspc) }
            }
            assertTrue(refused.reason == CollateralUnavailableReason.INVALID && refused.collateral == "pck_certificate", "$fmspc: ${refused.reason} ${refused.collateral}")
            assertEquals(listOf(url), transport.requests.map { it.url }, "a request left for an FMSPC that is not one")
        }
    }

    @Test fun aBodyLargerThanWhatIsLeftIsBodyTooLarge() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        val transport = IntelFixture.pccs()
        val limits = VerifierLimits(maxInputBytes = 5_000, deadline = 600.seconds)
        val environment = SdkEnvironment(transport, world.clock, caches = world.caches, verifierLimits = limits, verifierEngine = TestEngines.node())
        val parsed = DcapVerifier(TestEngines.node(), Turin.limits).parseQuote(IntelFixture.quote)
        val failure = assertFailsWith<CollateralUnavailable> { IntelPcsClient(IntelFixture.PCCS, environment).getCollateral(parsed) { error("not asked") } }
        assertTrue(failure.reason == CollateralUnavailableReason.BODY_TOO_LARGE && failure.collateral == "pck_crl" && failure.service == "intel_pcs", "$failure")
        assertEquals(2500, transport.requests.single { it.url == IntelFixture.PCK_CRL }.maxResponseBytes)
        assertTrue(transport.requests.all { it.maxResponseBytes <= 5000 })
    }

    @Test fun theRootCRLIsFetchedOnlyFromIntelsCertificateService() {
        fun url(named: String): String? = IntelPcsClient.trustedRootCrlUrl(named)
        val host = "certificates.trustedservices.intel.com"
        assertEquals("https://$host/IntelSGXRootCA.der", url("https://$host/IntelSGXRootCA.der"))
        assertEquals("https://$host/IntelSGXRootCA.der", url("http://$host/IntelSGXRootCA.der"), "not fetched over https")
        assertEquals("https://$host:443/a?b=c", url("https://$host:443/a?b=c"))
        assertEquals("https://$host:80/a", url("http://$host:80/a"))
        assertEquals("https://$host", url("https://$host"))
        assertEquals("https://$host:80", url("https://$host:80"))
        val hostile = listOf(
            "https://api.trustedservices.intel.com/sgx/certification/v4/pckcrl?ca=platform&encoding=der", "https://$host.evil.example/x",
            "https://$host@evil.example/x", "https://user@$host/x", "https://evil.example/$host/x", "https://$host:8080/x", "https://$host:4430/x",
            "ftp://$host/x", "HTTPS://$host/x", "https://CERTIFICATES.trustedservices.intel.com/x", "//$host/x", "$host/x",
            "https://$host/x#frag", "https://$host/a\\b", "https://$host/a b", "https://$host/../x", "https://$host/a/%2e%2e/x", "https://$host/a/./x",
            "https://$host//evil.example/x", "https://$host/\u007f", "https://$host/\u00e9", "https://$host:80evil/x", "https://$host:/x", "", "https://",
        )
        for (named in hostile) assertNull(url(named), named)
    }

    @Test fun certificateFieldsAreReadFromTheFixturesCertificates() {
        val leaf = CertificateFields.pemCertificates(IntelFixture.text("pck_leaf.pem")).first()
        assertEquals(true, CertificateFields.issuerNamesThePlatformCa(leaf))
        assertEquals("https://api.trustedservices.intel.com/sgx/certification/v4/pckcrl?ca=platform&encoding=der", CertificateFields.firstCrlDistributionPoint(leaf))
        val chain = assertNotNull(IntelPcsClient.pathUnescape(IntelFixture.text("qe_identity_issuer_chain.txt")))
        val certificates = CertificateFields.pemCertificates(chain)
        assertEquals(2, certificates.size)
        val root = certificates.last()
        assertEquals("https://certificates.trustedservices.intel.com/IntelSGXRootCA.der", CertificateFields.firstCrlDistributionPoint(root))
        assertEquals(false, CertificateFields.issuerNamesThePlatformCa(root))
        val factory = java.security.cert.CertificateFactory.getInstance("X.509")
        for (der in certificates + listOf(leaf)) {
            val parsed = factory.generateCertificate(der.inputStream()) as java.security.cert.X509Certificate
            assertEquals("Platform" in parsed.issuerX500Principal.name, CertificateFields.issuerNamesThePlatformCa(der))
        }
        assertTrue(CertificateFields.pemCertificates("-----BEGIN CERTIFICATE-----\n!!!\n-----END CERTIFICATE-----").isEmpty())
        assertTrue(CertificateFields.pemCertificates("-----BEGIN CERTIFICATE-----\nAAAA").isEmpty())
        for (cut in 0 until root.size step 7) {
            val piece = root.copyOf(cut)
            CertificateFields.firstCrlDistributionPoint(piece)
            assertTrue(CertificateFields.issuerNamesThePlatformCa(piece) != true)
        }
        assertNull(CertificateFields.firstCrlDistributionPoint(byteArrayOf(0x30, 0x84.toByte(), -1, -1, -1, -1)))
        assertNull(CertificateFields.issuerNamesThePlatformCa(ByteArray(0)))
    }

    @Test fun aSignedDocumentIsTheExactBytesOfItsMember() {
        fun read(text: String) = IntelPcsClient.signedDocument(text.toByteArray(), "tcbInfo")
        val spaced = """{ "tcbInfo" : { "b" : 1 ,  "a":[ 2 ] } , "signature":"0aFF" }"""
        assertEquals("""{ "b" : 1 ,  "a":[ 2 ] }""", read(spaced)?.document)
        assertContentEquals(byteArrayOf(0x0a, 0xff.toByte()), read(spaced)?.signature)
        assertEquals("\"second\"", read("""{"TCBINFO":1,"tcbinfo":"second","Signature":"00"}""")?.document, "a later member replaces an earlier one")
        assertTrue(read("{}")?.document == "" && read("{}")?.signature?.isEmpty() == true)
        assertTrue(read("null")?.document == "" && read("""{"tcbInfo":null}""")?.document == "null")
        assertEquals("", read("""{"enclaveIdentity":{}}""")?.document)
        assertContentEquals(byteArrayOf(1), read("""{"signature":"01","SIGNATURE":null}""")?.signature, "a null leaves what was read")
        for (bad in listOf("", "[]", "7", """{"tcbInfo":{},"signature":"0"}""", """{"tcbInfo":{},"signature":"zz"}""", """{"tcbInfo":{},"signature":7}""", """{"tcbInfo":{}} x""")) {
            assertNull(read(bad), bad)
        }
        val tcb = assertNotNull(IntelPcsClient.signedDocument(IntelFixture.file("tcb.json"), "tcbInfo"))
        assertTrue(tcb.document.toByteArray().size == 2934 && tcb.signature.size == 64)
    }

    @Test fun issuerChainsAreDecodedAsUpstreamDecodesThem() {
        assertEquals("a b+c+d", IntelPcsClient.issuerChain(HttpHeaders.of("sgx-pck-crl-issuer-chain" to "a%20b%2Bc+d"), listOf("SGX-PCK-CRL-Issuer-Chain")))
        assertEquals(
            "-----BEGIN CERTIFICATE-----\nMA+B\n-----END CERTIFICATE-----",
            IntelPcsClient.issuerChain(HttpHeaders.of("A" to "-----BEGIN+CERTIFICATE-----%0AMA+B%0A-----END+CERTIFICATE-----"), listOf("A")),
        )
        assertEquals("x", IntelPcsClient.issuerChain(HttpHeaders.of("First" to "", "Second" to "x"), listOf("First", "Second")))
        assertNull(IntelPcsClient.issuerChain(HttpHeaders.of("Other" to "x"), listOf("First")))
        assertFailsWith<CollateralUnavailable> { IntelPcsClient.issuerChain(HttpHeaders.of("A" to "%zz"), listOf("A")) }
        assertFailsWith<CollateralUnavailable> { IntelPcsClient.issuerChain(HttpHeaders.of("A" to "%4"), listOf("A")) }
        assertNull(IntelPcsClient.pathUnescape("%ff"), "bytes that are not text were carried into the module's JSON")
        assertEquals("%", IntelPcsClient.pathUnescape("%25"))
        assertNull(IntelPcsClient.pathUnescape("%0x"))
    }

    @Test fun refusalsBeforeAnythingIsFetched() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        val blocked = BlockingTransport()
        for (url in listOf("https://pccs.example/p?x=1", "https://pccs.example/p#f", "pccs.example", "not a url")) {
            val error = nearAIError { world.intel(blocked, pccs = url).verify(IntelFixture.quote) }
            assertTrue(error.code == ErrorCode.INPUT_INVALID && error.details == mapOf("field" to "pccsURL", "reason" to "invalid_url"), "$url: $error")
        }
        val error = nearAIError { world.intel(blocked).verify(byteArrayOf(-1, -1)) }
        assertTrue(error.code == ErrorCode.QUOTE_VERIFICATION_FAILED && !error.couldNotCheck, "$error")
        assertTrue(blocked.attempts.isEmpty())
    }

    @Test fun withoutAnEngineAVerificationFailsBeforeAnythingIsFetched() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        val blocked = BlockingTransport()
        val environment = SdkEnvironment(blocked, world.clock, caches = world.caches)
        val error = nearAIError { IntelCpuVerifier.default(IntelFixture.PCCS, environment).verify(IntelFixture.quote) }
        assertEquals(ErrorCode.API_INVALID_INPUT, error.code)
        assertEquals(mapOf("field" to "verifierEngine"), error.details)
        assertFalse(error.isRetryable)
        assertTrue(blocked.attempts.isEmpty())
    }

    @Test fun verifiedCollateralIsRememberedWithoutTheQuotesOwnChain() = runBlocking<Unit> {
        val world = KdsWorld(start = IntelFixture.now)
        world.intel(IntelFixture.pccs()).verify(IntelFixture.quote)
        val key = IntelFixture.cacheKey(world)
        val kept = IntelPcsClient.decode(assertNotNull(world.caches.intelCollateral.peek(key)).value)
        val other = kept.copy(pckCertificateChain = assertNotNull(IntelPcsClient.pathUnescape(IntelFixture.text("tcb_info_issuer_chain.txt"))))
        val another = KdsWorld(start = IntelFixture.now)
        another.caches.intelCollateral.run { remember(entry(key, IntelPcsClient.encode(other))) }
        val blocked = BlockingTransport()
        expectFixtureClaims(another.intel(blocked).verify(IntelFixture.quote))
        assertTrue(blocked.attempts.isEmpty())
    }

    @Test fun theCacheKeyIsTheSameStringInBothBindings() {
        val world = KdsWorld(start = IntelFixture.now)
        val dcap = DcapVerifier(TestEngines.node(), Turin.limits)
        val parsed = dcap.parseQuote(IntelFixture.quote)
        val chain = assertNotNull(parsed.certChainPem)
        val digest = hex(java.security.MessageDigest.getInstance("SHA-256").digest(chain.toByteArray()))
        val client = IntelPcsClient("https://pccs.example/", world.environment(BlockingTransport()))
        assertEquals("intel-collateral-v1\nhttps://pccs.example/\n129\ntrue\n$digest", client.cacheKey(parsed, IntelFixture.quote))
        assertEquals("https://pccs.example", client.base)
        val raw = TestFiles.file("test-fixtures/tdx-quote-encrypted-ppid").readBytes()
        val whole = hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
        assertEquals("intel-collateral-v1\nhttps://pccs.example/\n129\nfalse\n$whole", client.cacheKey(dcap.parseQuote(raw), raw))
        assertEquals("https://pccs.example/x", IntelPcsClient("https://pccs.example/x/tdx/certification/v4//", world.environment(BlockingTransport())).base)
        assertTrue(IntelPcsClient("https://api.trustedservices.intel.com", world.environment(BlockingTransport())).isPcs && !client.isPcs)
    }

    @Test fun aRefusalThatSaysExpiredIsRead() {
        assertTrue(IntelRefusal.saysExpired(VerifierException.Rejected("TCBInfo expired")) && IntelRefusal.saysExpired(VerifierException.Rejected("x: CrlExpired { .. }")))
        assertTrue(!IntelRefusal.saysExpired(VerifierException.Rejected("Fmspc mismatch")) && !IntelRefusal.saysExpired(VerifierException.DeadlineExceeded()))
    }

    @Test fun aQuoteAsHexIsReadAsUpstreamReadsIt() {
        assertContentEquals(byteArrayOf(0x0a, 0xff.toByte()), IntelCpuVerifier.unhex("0x0aFF"))
        assertContentEquals(byteArrayOf(0x0a), IntelCpuVerifier.unhex("0X0a"))
        for (bad in listOf("", "0x", "0", "zz", " 0a", "0x0xab")) assertNull(IntelCpuVerifier.unhex(bad), bad)
        assertContentEquals(ByteArray(0), Hex.decodePlain(""))
        assertContentEquals(byteArrayOf(0x0a), Hex.decodePlain("0A"))
        assertNull(Hex.decodePlain("0x0a"))
        assertNull(IntelPcsClient.signedDocument("""{"tcbInfo":{},"signature":"0x0a"}""".toByteArray(), "tcbInfo"))
        assertEquals(0, IntelPcsClient.signedDocument("{\"tcbInfo\":1,\"\u017fignature\":\"zz\"}".toByteArray(), "tcbInfo")?.signature?.size)
    }
}

class CollateralLoaderTest {
    private val clock = FixedClock()
    private val cache = VerifiedCache<String, ByteArray>(clock = clock, scope = CoroutineScope(SupervisorJob() + Dispatchers.Default))
    private val loader = CollateralLoader(cache)
    private val crlUrl = "https://kdsintf.amd.com/vcek/v1/Turin/crl"
    private val vcekUrl = "https://kdsintf.amd.com/vcek/v1/Turin/vcek"
    private val downloads = AtomicInteger()
    private val verifies = AtomicInteger()

    private fun request(url: String = crlUrl, bytes: ByteArray = GOOD) =
        CollateralRequest(url) { downloads.incrementAndGet(); bytes }

    private val accept: suspend (List<Download<String, ByteArray>>) -> String = { entries ->
        verifies.incrementAndGet()
        check(entries.all { it.value.contentEquals(GOOD) }) { "rejected" }
        "verified"
    }

    @Test fun aCacheHitNeverSkipsVerification() = runBlocking<Unit> {
        repeat(5) {
            val result = loader.run(listOf(request()), verify = accept)
            assertEquals("verified", result)
        }
        assertEquals(5, verifies.get())
        assertEquals(1, downloads.get())
    }

    @Test fun nothingIsKeptWhenVerificationFails() = runBlocking<Unit> {
        assertFailsWith<IllegalStateException> { loader.run(listOf(request(bytes = BAD)), verify = accept) }
        assertNull(cache.peek(crlUrl))
        assertEquals(1, downloads.get())
    }

    @Test fun networkOrMemoryFailuresAreNotRefetchedWithinTheCall() = runBlocking<Unit> {
        assertFailsWith<IllegalStateException> { loader.run(listOf(request(bytes = BAD)), verify = accept) }
        assertEquals(1, downloads.get())
        assertEquals(1, verifies.get())
        loader.run(listOf(request()), verify = accept)
        assertFailsWith<IllegalStateException> {
            loader.run(listOf(request())) { verifies.incrementAndGet(); error("report refused") }
        }
        assertEquals(2, downloads.get())
        assertNotNull(cache.peek(crlUrl), "a refusal that names no collateral evicts nothing (upstream)")
    }

    @Test fun evictOnRemovesTheNamedEntryFromMemory() = runBlocking<Unit> {
        loader.run(listOf(request()), verify = accept)
        assertNotNull(cache.peek(crlUrl))
        assertFailsWith<IllegalStateException> {
            loader.run(listOf(request()), evictOn = { setOf(0) }) { error("AMD CRL outside validity period") }
        }
        assertNull(cache.peek(crlUrl))
    }

    @Test fun downloadFailureKeepsNothing() = runBlocking<Unit> {
        val failing = CollateralRequest(crlUrl) { downloads.incrementAndGet(); error("429") }
        assertFailsWith<IllegalStateException> { loader.run(listOf(failing), verify = accept) }
        assertEquals(0, verifies.get())
        assertNull(cache.peek(crlUrl))
    }

    @Test fun aPieceThatCannotBeDownloadedStartsNoSiblingDownload() = runBlocking<Unit> {
        class Held : Exception()
        val held = CollateralRequest(vcekUrl, preflight = { throw Held() }) { downloads.incrementAndGet(); GOOD }
        assertFailsWith<Held> { loader.run(listOf(request(), held), verify = accept) }
        assertEquals(0, downloads.get(), "a sibling was downloaded though the call could not complete")
        assertEquals(0, verifies.get())
        loader.run(listOf(request(vcekUrl)), verify = accept)
        loader.run(listOf(request(), held), verify = accept)
        assertEquals(2, downloads.get(), "the piece in memory was not downloaded again")
    }

    @Test fun anUnexpectedVerifyErrorIsNotCollateralUnavailable() = runBlocking<Unit> {
        class Boom : Exception()
        val noEviction: (Throwable) -> Set<Int> = { emptySet() }
        val thrown = assertFailsWith<CollateralLoader.VerifyFailure> {
            loader.verifyWith(listOf(request()), evictOn = noEviction) { throw Boom() }
        }
        val verify = assertIs<NearAIException>(CollateralLoader.callerError(thrown))
        assertTrue(verify.code == ErrorCode.QUOTE_VERIFICATION_FAILED && !verify.isRetryable, "$verify")
        assertTrue(verify.verifierFailure == VerifierFailure.UNAVAILABLE && verify.details[NearAIException.VERIFIER_DETAIL_KEY] == "unavailable", "$verify")
        assertIs<Boom>(verify.cause)
        val failing = CollateralRequest(vcekUrl) { throw Boom() }
        val failed = assertFailsWith<Boom> { loader.verifyWith(listOf(failing), evictOn = noEviction, verify = accept) }
        val download = assertIs<NearAIException>(CollateralLoader.callerError(failed))
        assertTrue(download.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && download.isRetryable, "$download")
        val refusal = VerifierException.Rejected("AMD report signature is invalid")
        val refused = assertIs<NearAIException>(CollateralLoader.callerError(CollateralLoader.VerifyFailure(refusal)))
        assertTrue(refused.code == ErrorCode.QUOTE_VERIFICATION_FAILED && refused.verifierFailure == null, "$refused")
        assertIs<CancellationException>(CollateralLoader.callerError(CancellationException("cancelled")))
    }

    companion object {
        val GOOD = "good collateral".toByteArray()
        val BAD = "tampered".toByteArray()
    }
}

class CollateralParsersTest {
    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    @Test fun crossCheckCasesGiveTheExpectedResults() {
        val name = "collateral-parsers"
        val cases = CrossCheck.cases(name)
        assertTrue(cases.size >= 150)
        val results = cases.map { case ->
            fun string(field: String): String = case.getValue(field).jsonPrimitive.content
            fun text(field: String): ByteArray = string(field).let { if (it.startsWith("@")) CrossCheck.repoFile(it) else it.toByteArray(Charsets.UTF_8) }
            val no: Map<String, JsonElement> = mapOf("ok" to JsonPrimitive(false))
            fun yes(vararg fields: Pair<String, JsonElement>): Map<String, JsonElement> = mapOf("ok" to JsonPrimitive(true)) + fields
            val answer: Map<String, JsonElement> = when (val call = string("call")) {
                "signed_document" -> IntelPcsClient.signedDocument(text("body"), string("field"))
                    ?.let { yes("document" to JsonPrimitive(it.document), "signature" to JsonPrimitive(hex(it.signature))) } ?: no
                "issuer_chain" -> try {
                    val headers = HttpHeaders(case.getValue("headers").jsonObject.map { (header, value) -> header to value.jsonPrimitive.content })
                    IntelPcsClient.issuerChain(headers, case.getValue("names").jsonArray.map { it.jsonPrimitive.content })
                        ?.let { yes("chain" to JsonPrimitive(it)) } ?: no
                } catch (e: CollateralUnavailable) {
                    no
                }
                "root_crl_url" -> IntelPcsClient.trustedRootCrlUrl(string("named"))?.let { yes("url" to JsonPrimitive(it)) } ?: no
                "pem_certificates" -> {
                    val sums = CertificateFields.pemCertificates(String(text("pem"), Charsets.UTF_8))
                        .map { JsonPrimitive(hex(MessageDigest.getInstance("SHA-256").digest(it))) }
                    yes("sha256" to JsonArray(sums))
                }
                "crl_distribution_point" -> CertificateFields.pemCertificates(String(text("pem"), Charsets.UTF_8)).lastOrNull()
                    ?.let(CertificateFields::firstCrlDistributionPoint)?.let { yes("url" to JsonPrimitive(it)) } ?: no
                "platform_ca" -> CertificateFields.pemCertificates(String(text("pem"), Charsets.UTF_8)).firstOrNull()
                    ?.let(CertificateFields::issuerNamesThePlatformCa)?.let { yes("ca" to JsonPrimitive(if (it) "platform" else "processor")) } ?: no
                "nvidia_nonce" -> NvidiaGpuVerifier.nonce(text("body"))?.let { yes("nonce" to JsonPrimitive(it)) } ?: no
                "nvidia_token" -> NvidiaGpuVerifier.token(text("body"))?.let { yes("token" to JsonPrimitive(it)) } ?: no
                "nvidia_jwks" -> NvidiaJwks.parse(text("body"))?.let { keys ->
                    yes(
                        "keys" to JsonArray(
                            keys.map { k ->
                                buildJsonObject {
                                    put("kty", k.kty); put("crv", k.crv); put("x", k.x); put("y", k.y); put("kid", k.kid); put("alg", k.alg); put("use", k.use)
                                }
                            },
                        ),
                    )
                } ?: no
                "base64url" -> Base64Url.decode(string("text"), ignoringLineBreaks = case.getValue("lines").jsonPrimitive.boolean)
                    ?.let { yes("hex" to JsonPrimitive(hex(it))) } ?: no
                else -> error("unknown call $call")
            }
            JsonObject(mapOf("id" to case.getValue("id")) + answer)
        }
        CrossCheck.write(name, results)
        CrossCheck.compare(cases, results)
    }
}
