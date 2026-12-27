package ai.teemoon.nearai

import ai.teemoon.nearai.testing.BlockingTransport
import ai.teemoon.nearai.testing.FixedClock
import ai.teemoon.nearai.testing.FixtureTransport
import ai.teemoon.nearai.testing.FixtureTransport.Exchange
import ai.teemoon.nearai.testing.FixtureTransport.Reply
import ai.teemoon.nearai.verifier.*
import java.net.SocketTimeoutException
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

class AmdKdsDownloadTest {
    private val world = KdsWorld()
    private val url = Turin.KDS + "/vcek/v1/Turin/chip?fmcSPL=1"
    private val okBytes = "ok".toByteArray()
    private fun tooMany(vararg headers: Pair<String, String>): Reply = Reply.Response(429, HttpHeaders.of(*headers))
    private val ok: Reply get() = Reply.Response(200, body = okBytes)
    private suspend fun <T> within(block: suspend () -> T): T = withTimeout(60.seconds) { block() }

    @Test fun a429WithoutAHintWaitsTenSecondsAndAsksOnceMore() = runBlocking<Unit> {
        val transport = FixtureTransport(listOf(Exchange("GET", url, tooMany(), ok, ok, ok)))
        val started = world.clock.monotonicNanos()
        assertContentEquals(okBytes, world.fetch(transport, url, verified = false))
        assertEquals(2, transport.requests.size)
        assertEquals(listOf(10.seconds), world.clock.delays)
        assertEquals(10.seconds, (world.clock.monotonicNanos() - started).nanoseconds)
        assertNull(world.caches.amdKds.peek(url))
        assertContentEquals(okBytes, world.fetch(transport, url))
        assertEquals(3, transport.requests.size, "an unverified download was reused")
        world.clock.advance(30.seconds - 1.milliseconds)
        world.fetch(transport, url)
        assertEquals(3, transport.requests.size, "early cache miss")
        world.clock.advance(1.milliseconds)
        world.fetch(transport, url)
        assertEquals(4, transport.requests.size, "an expired entry was reused")
        assertEquals(listOf(15.seconds, 5.seconds, 15.seconds, 15.seconds), transport.requests.map { it.timeout })
        assertTrue(transport.unexpected.isEmpty())
    }

    @Test fun manyCallersForOneURLMakeOneRequestAndACancelledOneOnlyStopsWaiting() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        val transport = FixtureTransport(listOf(Exchange("GET", url, Reply.Wait(gate, ok))))
        val first = async(Dispatchers.Default) { world.fetch(transport, url, verified = false) }
        until { world.caches.amdKds.waiterCount(url) == 1 }
        val others = (0 until 19).map { async(Dispatchers.Default) { world.fetch(transport, url, verified = false) } }
        until { world.caches.amdKds.waiterCount(url) == 20 }
        first.cancel()
        assertFailsWith<CancellationException> { first.await() }
        gate.complete(Unit)
        for (other in others) assertContentEquals(okBytes, within { other.await() })
        assertEquals(1, transport.requests.size)
    }

    @Test fun aURLVerifiedDuringTheWaitIsUsedInsteadOfASecondRequest() = runBlocking<Unit> {
        val verified = world.caches.amdKds.entry(url, okBytes)
        val transport = FixtureTransport(listOf(Exchange("GET", url, tooMany("Retry-After" to "10"))))
        val remembering = RememberDuringSleep(world.clock) { world.caches.amdKds.remember(verified) }
        assertContentEquals(okBytes, world.fetch(transport, url, verified = false, clock = remembering))
        assertEquals(1, transport.requests.size)
        assertNull(world.caches.amdKdsHolds.hold(url))
    }

    @Test fun theOneRetryMustFitTheBudget() = runBlocking<Unit> {
        for ((retryAfter, requests) in listOf("0" to 2, "60" to 1, "invalid" to 1)) {
            val world = KdsWorld()
            val transport = FixtureTransport(listOf(Exchange("GET", url, tooMany("Retry-After" to retryAfter), tooMany("Retry-After" to retryAfter))))
            val error = nearAIError { unwrapped { world.fetch(transport, url) } }
            assertTrue(error.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && error.isRetryable, retryAfter)
            assertEquals(requests, transport.requests.size, retryAfter)
        }
    }

    @Test fun busyIsNotUnreachable() = runBlocking<Unit> {
        val busy = FixtureTransport(listOf(Exchange("GET", url, tooMany(), tooMany())))
        val a = nearAIError { unwrapped { world.fetch(busy, url) } }
        assertTrue(a.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && a.isRetryable)
        assertEquals(mapOf("reason" to "busy", "service" to "amd_kds", "collateral" to "crl", "status" to 429, "retryAfterMs" to 20_000), a.details)
        val other = KdsWorld()
        val down = FixtureTransport(listOf(Exchange("GET", url, Reply.Failure(java.net.UnknownHostException("no network")))))
        val b = nearAIError { unwrapped { other.fetch(down, url) } }
        assertTrue(b.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && b.isRetryable)
        assertEquals(mapOf("reason" to "unreachable", "service" to "amd_kds", "collateral" to "crl"), b.details)
        assertEquals(0, other.caches.amdKdsHolds.count)
        val third = KdsWorld()
        val broken = FixtureTransport(listOf(Exchange("GET", url, Reply.Response(503))))
        val c = nearAIError { unwrapped { third.fetch(broken, url) } }
        assertTrue(c.details["reason"] == "http_status" && c.details["status"] == 503)
        assertEquals(1, broken.requests.size, "only a 429 is retried")
    }

    @Test fun whileAURLIsOnHoldNoRequestLeaves() = runBlocking<Unit> {
        val transport = FixtureTransport(listOf(Exchange("GET", url, tooMany(), tooMany(), ok)))
        nearAIError { unwrapped { world.fetch(transport, url) } }
        assertEquals(2, transport.requests.size)
        val delays = world.clock.delays.size
        val held = nearAIError { unwrapped { world.fetch(transport, url) } }
        assertTrue(held.details["reason"] == "busy" && held.details["retryAfterMs"] == 20_000 && held.details["status"] == 429, "${held.details}")
        assertTrue(transport.requests.size == 2 && world.clock.delays.size == delays)
        world.clock.advance(10.seconds)
        assertContentEquals(okBytes, world.fetch(transport, url))
        assertEquals(3, transport.requests.size)
        assertEquals(10.seconds, world.clock.delays.last())
        assertNull(world.caches.amdKdsHolds.hold(url))
    }

    @Test fun aLongServiceDelayIsReportedAndKept() = runBlocking<Unit> {
        val transport = FixtureTransport(listOf(Exchange("GET", url, tooMany("Retry-After" to "600"), ok)))
        val first = nearAIError { unwrapped { world.fetch(transport, url) } }
        assertTrue(first.details["reason"] == "busy" && first.details["retryAfterMs"] == 600_000, "${first.details}")
        world.clock.advance(300.seconds)
        val second = nearAIError { unwrapped { world.fetch(transport, url) } }
        assertTrue(second.details["reason"] == "busy" && second.details["retryAfterMs"] == 300_000, "${second.details}")
        assertEquals(1, transport.requests.size, "a request left five minutes into a ten-minute hold")
        world.clock.advance(300.seconds)
        assertContentEquals(okBytes, world.fetch(transport, url))
    }

    @Test fun settlingADownloadIsTheOnlyThingThatClearsItsHold() = runBlocking<Unit> {
        val transport = FixtureTransport(listOf(Exchange("GET", url, tooMany("Retry-After" to "60"), Reply.Response(500), tooMany("Retry-After" to "60"), ok)))
        val holds = world.caches.amdKdsHolds
        nearAIError { unwrapped { world.fetch(transport, url) } }
        assertEquals(1, holds.hold(url)?.strikes)
        world.clock.advance(61.seconds)
        assertTrue(holds.remaining(url) == null && holds.hold(url)?.strikes == 1, "time passing cleared the hold")
        nearAIError { unwrapped { world.fetch(transport, url) } }
        assertEquals(1, holds.hold(url)?.strikes)
        val entry = world.caches.amdKds.entry(url, byteArrayOf(1))
        world.caches.amdKds.remember(entry)
        world.caches.amdKds.evict(entry)
        assertEquals(1, holds.hold(url)?.strikes)
        nearAIError { unwrapped { world.fetch(transport, url) } }
        assertEquals(2, holds.hold(url)?.strikes)
        world.clock.advance(61.seconds)
        world.fetch(transport, url)
        assertTrue(holds.hold(url) == null && holds.count == 0)
    }

    @Test fun a429ThatLandsWithACancelStillCountsAndNoRequestFollows() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        val transport = FixtureTransport(listOf(Exchange("GET", url, Reply.Wait(gate, tooMany(), ignoresCancellation = true), ok)))
        val entered = EnteredTransport(transport)
        val caller = async(Dispatchers.Default) { world.fetch(entered, url) }
        until { entered.entered == 1 }
        caller.cancel()
        assertFailsWith<CancellationException> { caller.await() }
        gate.complete(Unit)
        until { world.caches.amdKdsHolds.hold(url) != null }
        assertEquals(1, world.caches.amdKdsHolds.hold(url)?.strikes)
        until { world.caches.amdKds.waiterCount(url) == null }
        delay(50)
        assertEquals(1, transport.requests.size, "a request left after the only caller was cancelled")
        assertTrue(world.clock.delays.isEmpty())
        assertContentEquals(okBytes, world.fetch(transport, url))
        assertTrue(world.clock.delays == listOf(10.seconds) && transport.requests.size == 2)
    }

    @Test fun noRequestLeavesAfterTheLastCallerIsCancelled() = runBlocking<Unit> {
        val transport = FixtureTransport(listOf(Exchange("GET", url, tooMany("Retry-After" to "1"), ok)))
        val parked = ParkedSleep(world.clock)
        val callers = (0 until 3).map { async(Dispatchers.Default) { world.fetch(transport, url, clock = parked) } }
        until { parked.isParked }
        assertEquals(1, transport.requests.size)
        for (caller in callers) caller.cancel()
        for (caller in callers) assertFailsWith<CancellationException> { caller.await() }
        until { world.caches.amdKds.waiterCount(url) == null }
        parked.release()
        delay(50)
        assertEquals(1, transport.requests.size, "the retry left after every caller was cancelled")
        assertEquals(1, world.caches.amdKdsHolds.hold(url)?.strikes)
    }

    @Test fun aCallerThatArrivesAfterTheOthersLeftGetsItsOwnDownload() = runBlocking<Unit> {
        val gate = CompletableDeferred<Unit>()
        val transport = FixtureTransport(
            listOf(Exchange("GET", url, Reply.Wait(gate, Reply.Failure(CancellationException("stuck")), ignoresCancellation = true), ok)),
        )
        val entered = EnteredTransport(transport)
        val first = async(Dispatchers.Default) { world.fetch(entered, url) }
        until { entered.entered == 1 }
        first.cancel()
        assertFailsWith<CancellationException> { first.await() }
        assertContentEquals(okBytes, within { world.fetch(entered, url) })
        assertEquals(2, entered.entered)
        gate.complete(Unit)
    }

    @Test fun aRedirectIsNotFollowedAndABigBodyIsRefused() = runBlocking<Unit> {
        val redirect = FixtureTransport(listOf(Exchange("GET", url, Reply.Response(302, HttpHeaders.of("Location" to "https://example.invalid/x")))))
        val a = nearAIError { unwrapped { world.fetch(redirect, url) } }
        assertTrue(a.details["reason"] == "http_status" && a.details["status"] == 302)
        assertTrue(redirect.requests.size == 1 && redirect.unexpected.isEmpty())
        val big = OversizeTransport(SnpCollateralClient.MAX_BODY_BYTES + 1)
        val b = nearAIError { unwrapped { KdsWorld().fetch(big, url) } }
        assertEquals("body_too_large", b.details["reason"])
        assertEquals(listOf(1 shl 20), big.limits, "the request did not carry upstream's 1 MiB bound")
        val bounded = FixtureTransport(listOf(Exchange("GET", url, Reply.Response(200, body = ByteArray(SnpCollateralClient.MAX_BODY_BYTES + 1)))))
        val c = nearAIError { unwrapped { KdsWorld().fetch(bounded, url) } }
        assertEquals("body_too_large", c.details["reason"])
    }

    @Test fun aTransportThatNeverAnswersIsEndedByTheBudget() = runBlocking<Unit> {
        val never = CompletableDeferred<Unit>()
        val transport = FixtureTransport(listOf(Exchange("GET", url, Reply.Wait(never, ok, ignoresCancellation = true))))
        val caller = async(Dispatchers.Default) { nearAIError { unwrapped { world.fetch(transport, url) } } }
        until { world.clock.pendingWaits == 1 }
        world.clock.advance(15.seconds - 1.milliseconds)
        delay(20)
        assertEquals(1, world.caches.amdKds.waiterCount(url), "the budget ended early")
        world.clock.advance(1.milliseconds)
        val error = within { caller.await() }
        assertTrue(error.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && error.details["reason"] == "timeout" && error.isRetryable, "$error")
        never.complete(Unit)
    }

    @Test fun aDownloadOnCachesWhoseScopeWasCancelledFailsAtOnce() = runBlocking<Unit> {
        world.caches.scope.cancel()
        val transport = BlockingTransport()
        val client = SnpCollateralClient(SdkEnvironment(transport, world.clock, caches = world.caches))
        val direct = withTimeoutOrNull(60.seconds) { nearAIError { unwrapped { client.download(url, key = url, piece = "crl") } } }
        assertNotNull(direct, "the download waited for a scope that runs nothing")
        assertTrue(direct.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && direct.isRetryable && direct.couldNotCheck, "$direct")
        val shared = withTimeoutOrNull(60.seconds) { nearAIError { unwrapped { world.fetch(transport, url) } } }
        assertNotNull(shared, "the shared download waited for a scope that runs nothing")
        assertTrue(shared.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && shared.isRetryable, "$shared")
        assertTrue(transport.attempts.isEmpty())
    }

    @Test fun pathsFromAReportMustStayOnTheConfiguredService() {
        val client = SnpCollateralClient(KdsWorld().let { w -> SdkEnvironment(BlockingTransport(), w.clock, caches = w.caches) })
        fun urls(crl: String, vcek: String? = null, chain: String? = null): List<String> =
            client.requests(Turin.KDS, SnpCollateralPaths(crl, vcek, chain)).map { it.key }
        assertEquals(listOf(Turin.KDS + "/vcek/v1/Turin/crl"), urls("/vcek/v1/Turin/crl"))
        assertEquals(listOf(Turin.KDS + "/a", Turin.KDS + "/b?x=1", Turin.KDS + "/c"), urls("/a", "/b?x=1", "/c"))
        for ((crl, vcek, chain) in listOf(Triple("", null, null), Triple("/crl", "/v", null), Triple("/crl", null, "/c"), Triple("/crl", "", "/c"))) {
            val refused = assertFailsWith<CollateralUnavailable>("$crl $vcek $chain") { urls(crl, vcek, chain) }
            assertEquals(CollateralUnavailableReason.INVALID, refused.reason)
            assertEquals("invalid AMD KDS paths", refused.cause?.message)
        }
        for (hostile in listOf("//evil.example/crl", "@evil.example/crl", ".evil.example/crl", ":8443/crl", "/crl#frag", "/a b", "/a\\b", "/\u007f", "/caf\u00e9", "/a\nb", "crl")) {
            assertFailsWith<CollateralUnavailable>(hostile) { urls(hostile) }
            assertFailsWith<CollateralUnavailable>(hostile) { urls("/crl", hostile, "/chain") }
            assertFailsWith<CollateralUnavailable>(hostile) { urls("/crl", "/vcek", hostile) }
        }
        for (climbing in listOf("/..", "/../crl", "/vcek/../../crl", "/vcek/./crl", "/.", "/%2e%2e/crl", "/vcek/%2E%2e/crl", "/vcek/.%2e/crl", "/%2e/crl", "/vcek/..?x=1")) {
            assertFailsWith<CollateralUnavailable>(climbing) { urls(climbing) }
            assertFailsWith<CollateralUnavailable>(climbing) { urls("/crl", climbing, "/chain") }
        }
        assertEquals(listOf(Turin.KDS + "/v1.2/..crl", Turin.KDS + "/a..b/c.?x=../y", Turin.KDS + "/..."), urls("/v1.2/..crl", "/a..b/c.?x=../y", "/..."))
        val asCaller = CollateralUnavailable.error(assertFailsWith<CollateralUnavailable> { urls("crl") }) as ai.teemoon.nearai.NearAIException
        assertEquals(mapOf("reason" to "invalid", "service" to "amd_kds"), asCaller.details)
        assertTrue(asCaller.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && asCaller.isRetryable)
    }

    @Test fun crossCheckCasesGiveTheExpectedDownloads() = runBlocking<Unit> {
        val name = "amd-kds-download"
        val cases = CrossCheck.cases(name)
        val crl = Turin.KDS + "/vcek/v1/Turin/crl"
        val results = cases.map { case ->
            val world = KdsWorld()
            val replies = case.getValue("replies").jsonArray.map { CrossCheck.reply(it.jsonObject) { status -> if (status == 200) okBytes else ByteArray(0) } }
            val transport = FixtureTransport(listOf(Exchange("GET", crl, replies)))
            val started = world.clock.monotonicNanos()
            val value = try {
                unwrapped { world.fetch(transport, crl, verified = false) }
            } catch (e: ai.teemoon.nearai.NearAIException) {
                null
            }
            buildJsonObject {
                put("id", case.getValue("id").jsonPrimitive.content)
                put("ok", value != null)
                if (value != null) put("value", hex(value))
                put("requests", transport.requests.size)
                put("elapsed_ms", (world.clock.monotonicNanos() - started).nanoseconds.inWholeMilliseconds.toInt())
            }
        }
        CrossCheck.compare(cases, results)
        CrossCheck.write(name, results)
    }

    @Test fun theReasonsAreTheSameSixStringsAsSwifts() {
        assertEquals(listOf("busy", "unreachable", "timeout", "http_status", "body_too_large", "invalid"), CollateralUnavailableReason.entries.map { it.code })
        assertEquals("amd_kds", SnpCollateralClient.SERVICE)
        assertEquals(1 shl 20, SnpCollateralClient.MAX_BODY_BYTES)
        fun ms(wait: Duration) = CollateralUnavailable(CollateralUnavailableReason.BUSY, "amd_kds", "crl", retryAfter = wait).toNearAIException().details["retryAfterMs"]
        assertEquals(listOf<Any?>(0, 1, 1, 86_400_000), listOf(Duration.ZERO, 1.nanoseconds, 1.milliseconds, 100_000.seconds).map(::ms))
    }
}

class DownloadHoldsTest {
    private val clock = FixedClock()
    private fun headers(vararg fields: Pair<String, String>) = HttpHeaders.of(*fields)

    @Test fun theDefaultHoldDoublesWithEach429InARowUpToTwoMinutes() {
        val holds = DownloadHolds(clock)
        val seen = mutableListOf<Duration>()
        repeat(7) {
            val strike = holds.strike("u", headers())
            seen += strike.hold
            assertEquals(strike.hold, strike.retryWait)
            assertEquals(strike.hold, holds.remaining("u"))
            clock.advance(strike.hold)
            assertNull(holds.remaining("u"))
        }
        assertEquals(listOf(10, 20, 40, 80, 120, 120, 120).map { it.seconds }, seen)
        assertEquals(7, holds.hold("u")?.strikes)
        holds.settle("u")
        assertEquals(10.seconds, holds.strike("u", headers()).hold)
    }

    @Test fun theServicesOwnDelayIsTheHold() {
        val holds = DownloadHolds(clock)
        assertEquals(DownloadHolds.Strike(3.seconds, 3.seconds), holds.strike("a", headers("Retry-After" to "3")))
        assertEquals(DownloadHolds.Strike(250.milliseconds, 250.milliseconds), holds.strike("b", headers("Retry-After-Ms" to "250")))
        assertEquals(DownloadHolds.Strike(120.seconds, null), holds.strike("d", headers("x-should-retry" to "false")))
        assertEquals(DownloadHolds.Strike(120.seconds, null), holds.strike("d2", headers("x-should-retry" to "false", "Retry-After" to "5")))
        assertEquals(DownloadHolds.Strike(10.seconds, null), holds.strike("e", headers("Retry-After" to "soon")))
        holds.strike("f", headers("Retry-After" to "100"))
        holds.strike("f", headers("Retry-After" to "1"))
        assertEquals(100.seconds, holds.remaining("f"))
    }

    @Test fun aServiceDelayAboveTwoMinutesIsHonouredUpToAnHour() {
        val holds = DownloadHolds(clock)
        assertEquals(DownloadHolds.Strike(600.seconds, null), holds.strike("a", headers("Retry-After" to "600")))
        assertEquals(600.seconds, holds.remaining("a"))
        clock.advance(599.seconds)
        assertEquals(1.seconds, holds.remaining("a"), "a request could leave before the time the service named")
        assertEquals(DownloadHolds.Strike(121.seconds, null), holds.strike("b", headers("Retry-After-Ms" to "121000")))
        assertEquals(DownloadHolds.Strike(3600.seconds, null), holds.strike("c", headers("Retry-After" to "3600")))
        assertEquals(DownloadHolds.Strike(DownloadHolds.MAX_SERVICE_HOLD, null), holds.strike("d", headers("Retry-After" to "86400")))
        assertEquals(DownloadHolds.Strike(3600.seconds, null), holds.strike("e", headers("Retry-After" to "999999999999999999999")))
        assertEquals(DownloadHolds.Strike(900.seconds, null), holds.strike("f", headers("x-should-retry" to "false", "Retry-After" to "900")))
        val date = "Sun, 20 Dec 2026 00:30:00 GMT"
        assertEquals(DownloadHolds.Strike((1800 - 599).seconds, null), holds.strike("g", headers("Retry-After" to date)))
        assertEquals(DownloadHolds.Strike(120.seconds, 120.seconds), holds.strike("h", headers("Retry-After" to "120")))
        assertEquals(3600.seconds, DownloadHolds.MAX_SERVICE_HOLD)
    }

    @Test fun atMostSixtyFourURLsAreHeld() {
        val holds = DownloadHolds(clock)
        for (i in 0 until 64) holds.strike("u$i", headers("Retry-After" to "${i + 1}"))
        assertEquals(64, holds.count)
        holds.strike("new", headers())
        assertTrue(holds.count == 64 && holds.hold("u0") == null && holds.hold("u1") != null)
        assertNotNull(holds.hold("new"))
        repeat(40) { holds.strike("new", headers()) }
        assertEquals(DownloadHolds.MAX_STRIKES, holds.hold("new")?.strikes)
        assertTrue(DownloadHolds.MAX_STRIKES == 16 && DownloadHolds.MAX_HOLD == 120.seconds && DownloadHolds.DEFAULT_DELAY == 10.seconds)
    }
}

class AmdCpuVerifierTest {
    private fun kds(crl: Int = 1, vcek: Int = 1, chain: Int = 1) = FixtureTransport(
        listOf(Turin.ok(Turin.crlUrl, Turin.crl, crl), Turin.ok(Turin.vcekUrl, Turin.vcek, vcek), Turin.ok(Turin.chainUrl, Turin.chain, chain)),
    )

    private fun expectTurinClaims(claims: HardwareClaims) {
        val report = Turin.detachedReport.report.report
        assertEquals("sev-snp", claims.kind)
        assertEquals(hex(report.copyOfRange(0x50, 0x90)), claims.reportData)
        assertEquals(hex(report.copyOfRange(0x90, 0xc0)), claims.measurement)
        assertEquals(hex(report.copyOfRange(0xc0, 0xe0)), claims.hostData)
    }

    @Test fun downloadsVerifiesThenRemembers() = runBlocking<Unit> {
        val world = KdsWorld()
        val transport = kds()
        expectTurinClaims(world.verifier(transport).verify(Turin.detachedReport.report))
        assertTrue(transport.requests.size == 3 && transport.unexpected.isEmpty())
        assertTrue(transport.requests.all { it.method == "GET" && it.purpose == RequestPurpose.AMD_KDS && it.maxResponseBytes == 1 shl 20 && it.pinnedSpkiSha256 == null })
        assertContentEquals(Turin.crl, world.caches.amdKds.peek(Turin.crlUrl)?.value)
        assertContentEquals(Turin.vcek, world.caches.amdKds.peek(Turin.vcekUrl)?.value)
        assertContentEquals(Turin.chain, world.caches.amdKds.peek(Turin.chainUrl)?.value)
        val blocked = BlockingTransport()
        expectTurinClaims(world.verifier(blocked).verify(Turin.detachedReport.report))
        assertTrue(blocked.attempts.isEmpty())
    }

    @Test fun anEmbeddedChainNeedsOnlyTheCRL() = runBlocking<Unit> {
        val world = KdsWorld()
        val transport = FixtureTransport(listOf(Turin.ok(Turin.crlUrl, Turin.crl)))
        val claims = world.verifier(transport).verify(Turin.embeddedReport.report)
        assertEquals("sev-snp", claims.kind)
        assertEquals(listOf(Turin.crlUrl), transport.requests.map { it.url })
    }

    @Test fun a429ForTheChipsCertificateIsWaitedOutAndTheReportVerifies() = runBlocking<Unit> {
        val world = KdsWorld()
        val transport = FixtureTransport(
            listOf(
                Turin.ok(Turin.crlUrl, Turin.crl), Turin.ok(Turin.chainUrl, Turin.chain),
                Exchange("GET", Turin.vcekUrl, Reply.Response(429), Reply.Response(200, body = Turin.vcek)),
            ),
        )
        expectTurinClaims(world.verifier(transport).verify(Turin.detachedReport.report))
        assertTrue(transport.count("GET", Turin.vcekUrl) == 2 && transport.requests.size == 4)
        assertEquals(listOf(10.seconds), world.clock.delays)
        assertEquals(0, world.caches.amdKdsHolds.count)
    }

    @Test fun aHeldCertificateStartsNoSiblingDownload() = runBlocking<Unit> {
        val world = KdsWorld()
        world.caches.amdKdsHolds.strike(Turin.vcekUrl, HttpHeaders.of("Retry-After" to "60"))
        val transport = kds()
        val error = nearAIError { world.verifier(transport).verify(Turin.detachedReport.report) }
        assertTrue(error.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && error.isRetryable, "$error")
        assertTrue(error.details["reason"] == "busy" && error.details["collateral"] == "vcek" && error.details["retryAfterMs"] == 60_000, "${error.details}")
        assertTrue(transport.requests.isEmpty(), "a sibling download started: ${transport.requests.map { it.url }}")
        assertTrue(world.clock.delays.isEmpty())
        val crlOnly = FixtureTransport(listOf(Turin.ok(Turin.crlUrl, Turin.crl)))
        assertEquals("sev-snp", world.verifier(crlOnly).verify(Turin.embeddedReport.report).kind)
        world.clock.advance(50.seconds)
        val rest = FixtureTransport(listOf(Turin.ok(Turin.vcekUrl, Turin.vcek), Turin.ok(Turin.chainUrl, Turin.chain), Turin.ok(Turin.crlUrl, Turin.crl)))
        expectTurinClaims(world.verifier(rest).verify(Turin.detachedReport.report))
        assertTrue(world.clock.delays == listOf(10.seconds) && rest.count("GET", Turin.vcekUrl) == 1, "${world.clock.delays}")
    }

    @Test fun aPersistent429IsReportedAsBusyAndKeepsNothing() = runBlocking<Unit> {
        val world = KdsWorld()
        val transport = FixtureTransport(
            listOf(
                Turin.ok(Turin.crlUrl, Turin.crl), Turin.ok(Turin.chainUrl, Turin.chain),
                Exchange("GET", Turin.vcekUrl, Reply.Response(429), Reply.Response(429)),
            ),
        )
        val error = nearAIError { world.verifier(transport).verify(Turin.detachedReport.report) }
        assertTrue(error.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && error.isRetryable)
        assertTrue(error.details["reason"] == "busy" && error.details["collateral"] == "vcek" && error.details["status"] == 429, "${error.details}")
        assertEquals("amd_kds", error.details["service"])
        assertTrue(error.couldNotCheck, "a busy KDS decided nothing about the report")
        assertEquals(0, world.caches.amdKds.rememberedCount())
    }

    @Test fun aReportRefusedForItsOwnSignatureKeepsMemoryAndAsksNothing() = runBlocking<Unit> {
        val world = KdsWorld()
        world.verifier(kds()).verify(Turin.detachedReport.report)
        val bytes = Turin.detachedReport.report.report
        bytes[0x50] = (bytes[0x50].toInt() xor 1).toByte()
        val forged = SnpReport(bytes, Turin.detachedReport.report.certChain)
        val blocked = BlockingTransport()
        val error = nearAIError { world.verifier(blocked).verify(forged) }
        assertTrue(error.code == ErrorCode.QUOTE_VERIFICATION_FAILED && !error.isRetryable, "$error")
        assertEquals("amd.report_signature_invalid", error.details["rejectionCode"])
        assertFalse(error.couldNotCheck)
        assertEquals(3, world.caches.amdKds.rememberedCount())
        expectTurinClaims(world.verifier(blocked).verify(Turin.detachedReport.report))
        assertTrue(blocked.attempts.isEmpty(), "a refused report sent ${blocked.attempts.size} requests")
    }

    @Test fun anExpiredCRLIsAskedForOnceAndNotRemembered() = runBlocking<Unit> {
        val world = KdsWorld(start = Turin.crlNextUpdate)
        val transport = FixtureTransport(listOf(Turin.ok(Turin.crlUrl, Turin.crl, times = 3)))
        val error = nearAIError { world.verifier(transport).verify(Turin.embeddedReport.report) }
        assertTrue(error.code == ErrorCode.QUOTE_VERIFICATION_FAILED && !error.isRetryable, "$error")
        assertTrue(error.details["rejectionCode"] == "amd.crl_outside_validity" && !error.couldNotCheck)
        assertEquals(1, transport.requests.size)
        assertEquals(0, world.caches.amdKds.rememberedCount())
    }

    @Test fun aRememberedCRLThatExpiredIsEvictedFromMemory() = runBlocking<Unit> {
        val world = KdsWorld(start = Turin.crlNextUpdate.minusSeconds(1))
        val transport = FixtureTransport(listOf(Turin.ok(Turin.crlUrl, Turin.crl, times = 2)))
        world.verifier(transport).verify(Turin.embeddedReport.report)
        assertNotNull(world.caches.amdKds.peek(Turin.crlUrl))
        world.clock.advance(1.seconds)
        val error = nearAIError { world.verifier(transport).verify(Turin.embeddedReport.report) }
        assertEquals("amd.crl_outside_validity", error.details["rejectionCode"])
        assertNull(world.caches.amdKds.peek(Turin.crlUrl), "the expired CRL stayed in memory")
        assertEquals(1, transport.requests.size, "a remembered entry is not refetched within the call")
    }

    @Test fun refusalsBeforeAnythingIsFetched() = runBlocking<Unit> {
        val world = KdsWorld()
        val blocked = BlockingTransport()
        val policy = nearAIError { world.verifier(blocked).verify(Turin.detachedReport.report, TcbPolicy(TcbStatus.listOf("OutOfDate"))) }
        assertTrue(policy.code == ErrorCode.POLICY_TCB_STATUS_NOT_ALLOWED && policy.details["actual"] == "UpToDate")
        for (bad in listOf("https://kds.example/?x=1", "https://kds.example/#f", "kds.example", "https:///crl", "not a url")) {
            val verifier = AmdCpuVerifier.default(kdsUrl = bad, environment = world.environment(blocked))
            val error = nearAIError { verifier.verify(Turin.detachedReport.report) }
            assertTrue(error.code == ErrorCode.INPUT_INVALID && error.details == mapOf("field" to "kdsURL", "reason" to "invalid_url"), "$bad: $error")
        }
        val milan = SnpTdxVerifier(TestEngines.node(), Turin.limits).prepare(hex(TestFiles.file(Turin.MILAN).readBytes())).snpReport!!
        val refused = nearAIError { world.verifier(blocked).verify(milan) }
        assertTrue(refused.code == ErrorCode.QUOTE_VERIFICATION_FAILED && !refused.couldNotCheck, "$refused")
        assertTrue(blocked.attempts.isEmpty())
    }

    @Test fun withoutAnEngineAVerificationFailsBeforeAnythingIsFetched() = runBlocking<Unit> {
        val world = KdsWorld()
        val blocked = BlockingTransport()
        val environment = SdkEnvironment(blocked, world.clock, caches = world.caches)
        val error = nearAIError { AmdCpuVerifier.default(environment = environment).verify(Turin.embeddedReport.report) }
        assertEquals(ErrorCode.API_INVALID_INPUT, error.code)
        assertEquals(mapOf("field" to "verifierEngine"), error.details)
        assertFalse(error.isRetryable)
        assertTrue(blocked.attempts.isEmpty())
    }

    @Test fun crossCheckCasesGiveTheExpectedResults() = runBlocking<Unit> {
        val name = "amd-cpu-verifier"
        val cases = CrossCheck.cases(name)
        val core = SnpTdxVerifier(TestEngines.node(), Turin.limits)
        val results = cases.map { answer(it, core).result }
        CrossCheck.compare(cases, results)
        CrossCheck.write(name, results)
    }

    @Test fun aFailedDownloadGivesTheSameAnswerWhetherItsSiblingsWereSentOrNot() = runBlocking<Unit> {
        val core = SnpTdxVerifier(TestEngines.node(), Turin.limits)
        val cases = CrossCheck.cases("amd-cpu-verifier").filter { mayNotAsk(it).isNotEmpty() }
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val siblings = mayNotAsk(case)
            val shut = TestGate()
            val held = withTimeout(180.seconds) { answer(case, core) { inner -> Before(inner) { if (it in siblings) shut.wait() } } }
            assertTrue(siblings.all { held.counts[it] == 0 }, "${held.counts}")
            CrossCheck.compare(listOf(case), listOf(held.result))
            val sent = answer(case, core) { inner -> Before(inner) { if (it !in siblings) until { inner.requests.map(::piece).containsAll(siblings) } } }
            assertTrue(siblings.all { sent.counts[it] == 1 }, "${sent.counts}")
            CrossCheck.compare(listOf(case), listOf(sent.result))
        }
    }

    private fun mayNotAsk(case: JsonObject): List<String> = case["may_not_ask"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()

    private fun piece(request: TransportRequest): String {
        val path = java.net.URI(request.url).path
        return if (path.endsWith("/crl")) "crl" else if (path.endsWith("/cert_chain")) "chain" else "vcek"
    }

    private inner class Before(private val inner: HttpTransport, private val before: suspend (String) -> Unit) : HttpTransport {
        override suspend fun send(request: TransportRequest): TransportResponse {
            before(piece(request))
            return inner.send(request)
        }
        override suspend fun stream(request: TransportRequest): TransportStreamingResponse = inner.stream(request)
    }

    private class Answer(val result: JsonObject, val counts: Map<String, Int>)

    private suspend fun answer(case: JsonObject, core: SnpTdxVerifier, wrapped: (FixtureTransport) -> HttpTransport = { it }): Answer {
        val id = case.getValue("id").jsonPrimitive.content
        val report = core.prepare(hex(CrossCheck.repoFile(case.getValue("attestation").jsonPrimitive.content))).snpReport ?: error("$id: not an SEV-SNP attestation")
        val kdsUrl = case["kds_url"]?.jsonPrimitive?.content
        val base = (kdsUrl ?: Turin.KDS).trimEnd('/')
        val paths = try {
            core.snpCollateralPaths(report)
        } catch (e: VerifierException) {
            null
        }
        val http = case["http"]?.jsonObject ?: JsonObject(emptyMap())
        val exchanges = listOf("crl" to paths?.crlPath, "vcek" to paths?.vcekPath, "chain" to paths?.chainPath).mapNotNull { (piece, path) ->
            val replies = http[piece]?.jsonArray ?: return@mapNotNull null
            if (path == null) return@mapNotNull null
            Exchange("GET", base + path, replies.map { CrossCheck.reply(it.jsonObject) })
        }
        val world = KdsWorld(start = Instant.ofEpochSecond(case.getValue("now").jsonPrimitive.long))
        val transport = FixtureTransport(exchanges)
        val fields = try {
            val claims = AmdCpuVerifier.default(kdsUrl, world.environment(wrapped(transport))).verify(report)
            buildJsonObject {
                put("ok", true)
                put("report_data", claims.reportData); put("host_data", claims.hostData); put("measurement", claims.measurement)
            }
        } catch (e: NearAIException) {
            buildJsonObject { put("ok", false); put("code", e.code.value); put("retryable", e.isRetryable) }
        }
        val asked = transport.requests.map(::piece)
        val counts = listOf("crl", "vcek", "chain").associateWith { piece -> asked.count { it == piece } }
        assertTrue(transport.unexpected.isEmpty(), "$id: ${transport.unexpected.map { it.url }}")
        val compared = counts - mayNotAsk(case).toSet()
        val requests = JsonObject(compared.mapValues { JsonPrimitive(it.value) })
        return Answer(JsonObject(mapOf("id" to JsonPrimitive(id)) + fields + ("requests" to requests)), counts)
    }

    @Test fun aCustomKDSURLIsUsedWithItsTrailingSlashesRemoved() = runBlocking<Unit> {
        val world = KdsWorld()
        val base = "https://kds.example/mirror"
        val transport = FixtureTransport(listOf(Exchange("GET", base + Turin.embeddedReport.paths.crlPath, Reply.Response(404))))
        val verifier = AmdCpuVerifier.default(kdsUrl = "$base//", environment = world.environment(transport))
        val error = nearAIError { verifier.verify(Turin.embeddedReport.report) }
        assertTrue(error.details["status"] == 404 && transport.unexpected.isEmpty() && transport.requests.size == 1, "$error")
    }
}

class ServiceDownloadsTest {
    private val clock = FixedClock()
    private val caches = VerifiedCaches(clock)
    private val url = "https://service.example/v1/thing?x=1"
    private val key = url
    private val okBytes = "ok".toByteArray()

    private fun downloads(
        transport: HttpTransport,
        holds: DownloadHolds,
        retry: ServiceDownloads.RetryRule = ServiceDownloads.RetryRule.NEVER,
        budget: Duration = 20.seconds,
        maxBodyBytes: Int = 64,
    ) = ServiceDownloads(
        service = "example", holds = holds, budget = budget, maxBodyBytes = maxBodyBytes, retry = retry,
        purpose = RequestPurpose.NVIDIA_NRAS, accepts = { it in 200 until 300 }, transport = transport, clock = clock, scope = caches.scope,
    )

    @Test fun aServiceThatNeverRetriesSendsOneRequestAndHoldsTheURL() = runBlocking<Unit> {
        val holds = DownloadHolds(clock)
        val transport = FixtureTransport(
            listOf(Exchange("GET", url, Reply.Response(429, HttpHeaders.of("Retry-After" to "1")), Reply.Response(200, body = okBytes))),
        )
        val busy = assertFailsWith<CollateralUnavailable> { downloads(transport, holds).download(url, key = key, piece = "thing") }
        assertTrue(busy.reason == CollateralUnavailableReason.BUSY && busy.status == 429 && busy.retryAfter == 1.seconds, "${busy.reason} ${busy.status} ${busy.retryAfter}")
        assertTrue(busy.service == "example" && busy.collateral == "thing")
        assertTrue(transport.requests.size == 1 && clock.delays.isEmpty())
        assertEquals(1, holds.hold(key)?.strikes)
        val response = downloads(transport, holds).download(url, key = key, piece = "thing")
        assertContentEquals(okBytes, response.body)
        assertTrue(clock.delays == listOf(1.seconds) && transport.requests.size == 2)
        assertNull(holds.hold(key))
    }

    @Test fun theRetryRuleIsAParameter() = runBlocking<Unit> {
        val holds = DownloadHolds(clock)
        val transport = FixtureTransport(listOf(Exchange("GET", url, Reply.Response(429, HttpHeaders.of("Retry-After" to "1")), Reply.Response(204))))
        val response = downloads(transport, holds, retry = ServiceDownloads.RetryRule.ONCE_WITHIN_BUDGET).download(url, key = key, piece = "thing")
        assertEquals(204, response.status, "a status the service accepts is an answer")
        assertTrue(transport.requests.size == 2 && clock.delays == listOf(1.seconds))
    }

    @Test fun aValueVerifiedDuringAWaitIsReturnedInsteadOfAResponse() = runBlocking<Unit> {
        val holds = DownloadHolds(clock)
        holds.strike(key, HttpHeaders.of("Retry-After" to "3"))
        val transport = BlockingTransport()
        val outcome = downloads(transport, holds).download(url, key = key, piece = "thing", verified = { "verified meanwhile" })
        assertEquals("verified meanwhile", assertIs<ServiceDownloads.Outcome.Verified<String>>(outcome).value)
        assertTrue(transport.attempts.isEmpty() && clock.delays == listOf(3.seconds))
        assertNull(holds.hold(key))
    }

    @Test fun aHoldThatGrewDuringAWaitIsWaitedOutAgain() = runBlocking<Unit> {
        val holds = DownloadHolds(clock)
        holds.strike(key, HttpHeaders.of("Retry-After" to "1"))
        val transport = FixtureTransport(listOf(Exchange("GET", url, Reply.Response(200, body = okBytes))))
        var waits = 0
        val outcome = downloads(transport, holds).download<String>(url, key = key, piece = "thing", verified = {
            if (waits++ == 0) holds.strike(key, HttpHeaders.of("Retry-After" to "5"))
            null
        })
        assertIs<ServiceDownloads.Outcome.Response>(outcome)
        assertEquals(listOf(1.seconds, 5.seconds), clock.delays, "the request left while its URL was on hold")
        assertTrue(transport.requests.size == 1 && waits == 2)
    }

    @Test fun aHoldThatGrewPastTheBudgetDuringAWaitSendsNothing() = runBlocking<Unit> {
        val holds = DownloadHolds(clock)
        holds.strike(key, HttpHeaders.of("Retry-After" to "1"))
        val transport = BlockingTransport()
        val busy = assertFailsWith<CollateralUnavailable> {
            downloads(transport, holds).download<String>(url, key = key, piece = "thing", verified = {
                holds.strike(key, HttpHeaders.of("Retry-After" to "60"))
                null
            })
        }
        assertTrue(busy.reason == CollateralUnavailableReason.BUSY && busy.retryAfter == 60.seconds, "${busy.reason} ${busy.retryAfter}")
        assertTrue(transport.attempts.isEmpty() && clock.delays == listOf(1.seconds))
    }

    @Test fun whatAnotherCallerVerifiedIsLookedAtBeforeGivingUpAsBusy() = runBlocking<Unit> {
        fun tooMany(seconds: String) = Reply.Response(429, HttpHeaders.of("Retry-After" to seconds))
        for ((name, replies) in listOf("the retry is refused too" to listOf(tooMany("1"), tooMany("1")), "the wait is too long for the budget" to listOf(tooMany("60")))) {
            val holds = DownloadHolds(clock)
            val transport = FixtureTransport(listOf(Exchange("GET", url, *replies.toTypedArray())))
            val outcome = downloads(transport, holds, retry = ServiceDownloads.RetryRule.ONCE_WITHIN_BUDGET).download(url, key = key, piece = "thing", verified = {
                if (transport.requests.size == replies.size) "verified meanwhile" else null
            })
            assertEquals("verified meanwhile", assertIs<ServiceDownloads.Outcome.Verified<String>>(outcome, name).value)
            assertTrue(transport.requests.size == replies.size && holds.hold(key) != null, "$name: the service's wait still holds for the next request")
        }
        val holds = DownloadHolds(clock)
        holds.strike(key, HttpHeaders.of("Retry-After" to "60"))
        val transport = BlockingTransport()
        assertIs<ServiceDownloads.Outcome.Verified<String>>(downloads(transport, holds).download(url, key = key, piece = "thing", verified = { "verified meanwhile" }))
        assertTrue(transport.attempts.isEmpty())
    }

    @Test fun onlyFourVerifierCallsRunAtOnceAndOneWhoseCallerLeftNeverBegins() = runBlocking<Unit> {
        val gate = java.util.concurrent.CountDownLatch(1)
        val begun = java.util.concurrent.atomic.AtomicInteger()
        val calls = List(12) { launch(kotlinx.coroutines.Dispatchers.Default) { VerifierCall.run { begun.incrementAndGet(); gate.await() } } }
        val left = java.util.concurrent.atomic.AtomicBoolean()
        withTimeout(10_000) { while (begun.get() < 4) delay(5) }
        val leaver = launch(kotlinx.coroutines.Dispatchers.Default) { VerifierCall.run { left.set(true) } }
        delay(300)
        assertEquals(4, begun.get())
        withTimeout(10_000) { leaver.cancelAndJoin() }
        gate.countDown()
        calls.joinAll()
        assertTrue(begun.get() == 12 && !left.get())
    }

    @Test fun theRetryDoesNotLeaveWhileItsURLIsStillHeld() = runBlocking<Unit> {
        val holds = DownloadHolds(clock)
        val transport = FixtureTransport(listOf(Exchange("GET", url, Reply.Response(429, HttpHeaders.of("Retry-After" to "1")), Reply.Response(200, body = okBytes))))
        var waits = 0
        downloads(transport, holds, retry = ServiceDownloads.RetryRule.ONCE_WITHIN_BUDGET).download<String>(url, key = key, piece = "thing", verified = {
            if (waits++ == 0) holds.strike(key, HttpHeaders.of("Retry-After" to "4"))
            null
        })
        assertEquals(listOf(1.seconds, 4.seconds), clock.delays, "the retry left while its URL was on hold")
        assertEquals(2, transport.requests.size)
    }

    @Test fun theBudgetTheBodyLimitTheMethodAndTheBodyAreTheCallers() = runBlocking<Unit> {
        val holds = DownloadHolds(clock)
        val transport = FixtureTransport(listOf(Exchange("POST", url, Reply.Response(200, body = ByteArray(64)), Reply.Response(200, body = ByteArray(33)))))
        val service = downloads(transport, holds, budget = 7.seconds)
        service.download(url, key = key, piece = "verdict", method = "POST", headers = HttpHeaders.of("Content-Type" to "application/json"), body = "{}".toByteArray())
        val sent = transport.requests.first()
        assertTrue(sent.method == "POST" && sent.headers["content-type"] == "application/json")
        assertContentEquals("{}".toByteArray(), sent.body)
        assertTrue(sent.timeout == 7.seconds && sent.maxResponseBytes == 64 && sent.purpose == RequestPurpose.NVIDIA_NRAS && sent.pinnedSpkiSha256 == null)
        val tooBig = assertFailsWith<CollateralUnavailable> { service.download(url, key = key, piece = "verdict", method = "POST", maxBodyBytes = 32) }
        assertEquals(CollateralUnavailableReason.BODY_TOO_LARGE, tooBig.reason)
        assertEquals(32, transport.requests.last().maxResponseBytes)
        val raised = FixtureTransport(listOf(Exchange("GET", url, Reply.Response(200))))
        downloads(raised, holds).download(url, key = key, piece = "thing", maxBodyBytes = 1 shl 30)
        assertEquals(64, raised.requests.first().maxResponseBytes)
    }

    @Test fun aStatusTheServiceDoesNotAcceptAndATransportFailureAreToldApart() = runBlocking<Unit> {
        val holds = DownloadHolds(clock)
        val transport = FixtureTransport(
            listOf(
                Exchange(
                    "GET", url,
                    Reply.Response(302, HttpHeaders.of("Location" to "https://elsewhere.example/")), Reply.Failure(SocketTimeoutException("timed out")),
                ),
            ),
        )
        val redirect = assertFailsWith<CollateralUnavailable> { downloads(transport, holds).download(url, key = key, piece = "thing") }
        assertTrue(redirect.reason == CollateralUnavailableReason.HTTP_STATUS && redirect.status == 302)
        val down = assertFailsWith<CollateralUnavailable> { downloads(transport, holds).download(url, key = key, piece = "thing") }
        assertTrue(down.reason == CollateralUnavailableReason.UNREACHABLE && down.status == null && down.cause is SocketTimeoutException)
        assertTrue(transport.requests.size == 2 && transport.unexpected.isEmpty() && holds.count == 0)
    }

    @Test fun preFlightSaysWhetherADownloadCouldStart() {
        val holds = DownloadHolds(clock)
        val service = downloads(BlockingTransport(), holds, budget = 15.seconds)
        assertNull(service.heldPastBudget(key, piece = "thing"))
        holds.strike(key, HttpHeaders.of("Retry-After" to "14"))
        assertNull(service.heldPastBudget(key, piece = "thing"))
        holds.strike(key, HttpHeaders.of("Retry-After" to "15"))
        val held = service.heldPastBudget(key, piece = "thing")
        assertTrue(held?.reason == CollateralUnavailableReason.BUSY && held.status == 429 && held.retryAfter == 15.seconds && held.collateral == "thing")
        clock.advance(1.seconds)
        assertNull(service.heldPastBudget(key, piece = "thing"))
    }
}

class BudgetTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private fun FixedClock.after(duration: Duration) = monotonicNanos() + duration.inWholeNanoseconds

    @Test fun theWorkWinsWhenItFinishesInTime() = runBlocking<Unit> {
        val clock = FixedClock()
        assertEquals(7, withBudget(clock, clock.after(1.seconds), scope) { 7 })
        until { clock.pendingWaits == 0 }
    }

    @Test fun workThatIgnoresCancellationIsStillLeftAtTheDeadline() = runBlocking<Unit> {
        val clock = FixedClock()
        val gate = CompletableDeferred<Unit>()
        val task = async(Dispatchers.Default) {
            runCatching { withBudget(clock, clock.after(5.seconds), scope) { withContext(NonCancellable) { gate.await() }; 1 } }
        }
        until { clock.pendingWaits == 1 }
        clock.advance(5.seconds)
        val outcome = withTimeout(10.seconds) { task.await() }
        assertFailsWith<BudgetExceeded> { outcome.getOrThrow() }
        gate.complete(Unit)
    }

    @Test fun theCallersCancellationEndsTheWaitAtOnce() = runBlocking<Unit> {
        val clock = FixedClock()
        val gate = CompletableDeferred<Unit>()
        val task = async(Dispatchers.Default) { withBudget(clock, clock.after(5.seconds), scope) { withContext(NonCancellable) { gate.await() }; 1 } }
        until { clock.pendingWaits == 1 }
        task.cancel()
        assertFailsWith<CancellationException> { withTimeout(10.seconds) { task.await() } }
        until { clock.pendingWaits == 0 }
        gate.complete(Unit)
    }

    @Test fun aCancelledScopeFailsTheCallerAtOnceInsteadOfHanging() = runBlocking<Unit> {
        val clock = FixedClock()
        val ended = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { it.cancel() }
        val ran = AtomicInteger()
        val thrown = withTimeoutOrNull(5.seconds) {
            try {
                withBudget(clock, clock.after(1.seconds), ended) { ran.incrementAndGet() }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e
            }
        }
        assertNotNull(thrown, "withBudget waited for a scope that runs nothing")
        assertEquals(0, ran.get())
        assertEquals(0, clock.pendingWaits)
        assertIs<BudgetScopeCancelled>(thrown)
        val mapped = assertIs<NearAIException>(CollateralUnavailable.error(thrown))
        assertTrue(mapped.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && mapped.isRetryable, "$mapped")
    }

    @Test fun aScopeCancelledDuringTheWorkIsNotTheCallersCancellation() = runBlocking<Unit> {
        for (ignoresCancellation in listOf(false, true)) {
            val clock = FixedClock()
            val ending = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val gate = CompletableDeferred<Unit>()
            val task = async(Dispatchers.Default) {
                runCatching {
                    withBudget(clock, clock.after(5.seconds), ending) {
                        if (ignoresCancellation) withContext(NonCancellable) { gate.await() } else gate.await()
                    }
                }
            }
            until { clock.pendingWaits == 1 }
            ending.cancel()
            val outcome = withTimeoutOrNull(5.seconds) { task.await() }
            assertNotNull(outcome, "the caller kept waiting though the scope had ended (ignoresCancellation=$ignoresCancellation)")
            assertIs<BudgetScopeCancelled>(outcome.exceptionOrNull(), "ignoresCancellation=$ignoresCancellation")
            gate.complete(Unit)
        }
    }

    @Test fun aBlockingVerifierCallIsLeftWhenItsCallerIsCancelled() = runBlocking<Unit> {
        val release = CountDownLatch(1)
        val started = AtomicInteger()
        val task = async(Dispatchers.Default) { VerifierCall.run { started.incrementAndGet(); release.await(); 1 } }
        until { started.get() == 1 }
        task.cancel()
        assertFailsWith<CancellationException> { withTimeout(10.seconds) { task.await() } }
        release.countDown()
        assertEquals(2, VerifierCall.run { 2 })
        assertFailsWith<CancellationException> { VerifierCall.run { throw VerifierException.Cancelled() } }
        assertFailsWith<VerifierException.Trap> { VerifierCall.run { throw VerifierException.Trap("x") } }
    }

    @Test fun aClockWithoutAWatchdogOfItsOwnWaitsBySleeping() = runBlocking<Unit> {
        class Plain : SdkClock {
            val inner = FixedClock()
            override fun now(): Instant = inner.now()
            override fun monotonicNanos(): Long = inner.monotonicNanos()
            override suspend fun delay(duration: Duration) = inner.delay(duration)
        }
        val clock = Plain()
        val start = clock.monotonicNanos()
        clock.awaitMonotonic(start + 3.seconds.inWholeNanoseconds)
        assertEquals(listOf(3.seconds), clock.inner.delays)
        assertEquals(start + 3.seconds.inWholeNanoseconds, clock.monotonicNanos())
    }
}
