package ai.teemoon.nearai

import ai.teemoon.nearai.testing.FixedClock
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

class VerifiedCacheTest {
    private val clock = FixedClock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private fun cache(capacity: Int = 64) = VerifiedCache<String, String>(capacity = capacity, clock = clock, scope = scope)
    private suspend fun <T> within(block: suspend () -> T): T = withTimeout(10.seconds) { block() }

    @Test fun aDownloadNobodyWaitsForIsCancelled() = runBlocking<Unit> {
        val c = cache()
        val cancelled = AtomicInteger()
        val started = AtomicInteger()
        val caller = async(Dispatchers.Default) {
            c.get("k") {
                started.incrementAndGet()
                try { delay(600.seconds) } catch (e: CancellationException) { cancelled.incrementAndGet(); throw e }
                "v"
            }
        }
        until { started.get() == 1 }
        caller.cancel()
        assertFailsWith<CancellationException> { caller.await() }
        until { cancelled.get() == 1 }
        until { c.waiterCount("k") == null }
    }

    @Test fun aDownloadSomebodyStillWaitsForIsNotCancelled() = runBlocking<Unit> {
        val c = cache()
        val gate = CompletableDeferred<Unit>()
        val load: suspend () -> String = { gate.await(); coroutineContext.ensureActive(); "v" }
        val first = async(Dispatchers.Default) { c.get("k", load) }
        until { c.waiterCount("k") == 1 }
        val second = async(Dispatchers.Default) { c.get("k", load) }
        until { c.waiterCount("k") == 2 }
        first.cancel()
        assertFailsWith<CancellationException> { first.await() }
        gate.complete(Unit)
        assertEquals("v", within { second.await() }.value)
    }

    @Test fun aCallerThatJoinsAnAbandonedDownloadStartsItsOwnWhenThatOneFails() = runBlocking<Unit> {
        val c = cache()
        val gate = CompletableDeferred<Unit>()
        val loads = AtomicInteger()
        val first = async(Dispatchers.Default) {
            c.get("k") { loads.incrementAndGet(); withContext(NonCancellable) { gate.await() }; throw CancellationException() }
        }
        until { c.waiterCount("k") == 1 && loads.get() == 1 }
        first.cancel()
        assertFailsWith<CancellationException> { first.await() }
        val late = async(Dispatchers.Default) { c.get("k") { loads.incrementAndGet(); "mine" } }
        until { c.waiterCount("k") == 1 }
        assertEquals(1, loads.get(), "a second download started while the first was still ending")
        gate.complete(Unit)
        assertEquals("mine", within { late.await() }.value)
        assertEquals(2, loads.get())
    }

    @Test fun defaultsAreUpstreams() {
        val c = cache()
        assertEquals(30.seconds, c.ttl)
        assertEquals(64, c.capacity)
    }

    @Test fun aDownloadIsNotKeptUntilRemembered() = runBlocking<Unit> {
        val c = cache()
        val loads = AtomicInteger()
        val first = c.get("k") { "v${loads.incrementAndGet()}" }
        assertEquals("v1", first.value)
        assertNull(c.peek("k"))
        val second = c.get("k") { "v${loads.incrementAndGet()}" }
        assertEquals("v2", second.value, "an unverified download was reused")
        c.remember(second)
        assertSame(second, c.peek("k"))
        assertSame(second, c.get("k") { error("a remembered entry was downloaded again") })
        assertEquals(2, loads.get())
    }

    @Test fun oneSharedDownloadPerKey() = runBlocking<Unit> {
        val c = cache()
        val gate = CompletableDeferred<Unit>()
        val loads = AtomicInteger()
        val callers = (1..20).map { async(Dispatchers.Default) { c.get("k") { loads.incrementAndGet(); gate.await(); "v" } } }
        until { c.waiterCount("k") == 20 }
        gate.complete(Unit)
        val results = within { callers.awaitAll() }
        assertEquals(1, loads.get())
        assertTrue(results.all { it === results[0] })
    }

    @Test fun differentKeysDownloadSeparately() = runBlocking<Unit> {
        val c = cache()
        val loads = AtomicInteger()
        c.get("a") { loads.incrementAndGet(); "a" }
        c.get("b") { loads.incrementAndGet(); "b" }
        assertEquals(2, loads.get())
    }

    @Test fun aCancelledCallerStopsWaitingAndTheDownloadCarriesOnForOthers() = runBlocking<Unit> {
        val c = cache()
        val gate = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val loads = AtomicInteger()
        val load: suspend () -> String = { loads.incrementAndGet(); gate.await(); finished.complete(Unit); "v" }
        val starter = async(Dispatchers.Default) { c.get("k", load) }
        while (loads.get() == 0) delay(1)
        val other = async(Dispatchers.Default) { c.get("k", load) }
        until { c.waiterCount("k") == 2 }
        starter.cancel()
        assertFailsWith<CancellationException> { starter.await() }
        gate.complete(Unit)
        assertEquals("v", within { other.await() }.value)
        within { finished.await() }
        assertEquals(1, loads.get())
    }

    @Test fun waitersStartANewDownloadWhenTheStartersCancellationEndedTheFirst() = runBlocking<Unit> {
        val c = cache()
        val gate = CompletableDeferred<Unit>()
        val loads = AtomicInteger()
        val starter = async(Dispatchers.Default) {
            c.get("k") { loads.incrementAndGet(); gate.await(); throw CancellationException("starter's budget") }
        }
        while (loads.get() == 0) delay(1)
        val waiter = async(Dispatchers.Default) { c.get("k") { loads.incrementAndGet(); "second" } }
        until { c.waiterCount("k") == 2 }
        starter.cancel()
        gate.complete(Unit)
        assertEquals("second", within { waiter.await() }.value)
        assertEquals(2, loads.get())
    }

    @Test fun aTimeoutInsideTheSharedLoadIsCollateralUnavailableForEveryCaller() = runBlocking<Unit> {
        val c = cache()
        val gate = CompletableDeferred<Unit>()
        val loads = AtomicInteger()
        val load: suspend () -> String = {
            loads.incrementAndGet()
            gate.await()
            withTimeout(1) { delay(10_000); "never" }
        }
        val callers = (1..3).map { async(Dispatchers.Default) { runCatching { c.get("k", load) } } }
        until { c.waiterCount("k") == 3 }
        gate.complete(Unit)
        val results = within { callers.awaitAll() }
        for (result in results) {
            val e = result.exceptionOrNull()
            assertTrue(e is NearAIException && e.code == ErrorCode.QUOTE_COLLATERAL_UNAVAILABLE && e.isRetryable, "got $e")
        }
        assertEquals(1, loads.get())
    }

    @Test fun aFailedDownloadFailsEveryWaiterAndIsNotKept() = runBlocking<Unit> {
        val c = cache()
        val gate = CompletableDeferred<Unit>()
        val loads = AtomicInteger()
        val callers = (1..5).map { async(Dispatchers.Default) { runCatching { c.get("k") { loads.incrementAndGet(); gate.await(); throw IllegalStateException("429") } } } }
        until { c.waiterCount("k") == 5 }
        gate.complete(Unit)
        val results = within { callers.awaitAll() }
        assertTrue(results.all { it.exceptionOrNull()?.message == "429" })
        assertEquals(1, loads.get())
        assertEquals("v", c.get("k") { loads.incrementAndGet(); "v" }.value)
        assertEquals(2, loads.get())
    }

    @Test fun entriesExpireAfterTheTtlOnTheMonotonicClock() = runBlocking<Unit> {
        val c = cache()
        val e = c.get("k") { "v" }
        c.remember(e)
        clock.advance(29.seconds)
        assertSame(e, c.peek("k"))
        clock.setWallClock(Instant.parse("2020-01-01T00:00:00Z"))
        clock.advance(1.seconds)
        assertNull(c.peek("k"))
        assertEquals(0, c.rememberedCount(), "an expired entry is dropped on lookup")
    }

    @Test fun anExpiredDownloadIsNotRemembered() = runBlocking<Unit> {
        val c = cache()
        val e = c.get("k") { "v" }
        clock.advance(30.seconds)
        c.remember(e)
        assertNull(c.peek("k"))
    }

    @Test fun aLiveRememberedEntryIsKeptOverANewerOne() = runBlocking<Unit> {
        val c = cache()
        val first = c.get("k") { "first" }
        c.remember(first)
        clock.advance(1.seconds)
        val second = c.entry("k", "second")
        c.remember(second)
        assertSame(first, c.peek("k"))
    }

    @Test fun atCapacityTheEntryClosestToExpiryIsDropped() = runBlocking<Unit> {
        val c = cache(capacity = 3)
        val entries = listOf("a", "b", "c").map { key -> c.entry(key, key).also { clock.advance(1.seconds) } }
        c.remember(entries[1]); c.remember(entries[0]); c.remember(entries[2])
        val d = c.entry("d", "d")
        c.remember(d)
        assertNull(c.peek("a"), "the oldest expiry was kept")
        assertSame(entries[1], c.peek("b"))
        assertSame(entries[2], c.peek("c"))
        assertSame(d, c.peek("d"))
        assertEquals(3, c.rememberedCount())
    }

    @Test fun aCostBoundDropsTheEntriesClosestToExpiryUntilTheRestFit() = runBlocking<Unit> {
        val c = VerifiedCache<String, String>(maxCost = 10, cost = { it.length }, clock = clock, scope = scope)
        assertEquals(10, c.maxCost)
        val entries = listOf("a" to "1234", "b" to "123", "c" to "123").map { (key, value) -> c.entry(key, value).also { clock.advance(1.seconds) } }
        entries.forEach(c::remember)
        assertEquals(3, c.rememberedCount())
        val d = c.entry("d", "12345")
        c.remember(d)
        assertNull(c.peek("a"))
        assertNull(c.peek("b"))
        assertSame(entries[2], c.peek("c"))
        assertSame(d, c.peek("d"))
        c.remember(c.entry("e", "12345678901"))
        assertNull(c.peek("e"))
        assertEquals(2, c.rememberedCount())
        val f = c.entry("f", "1234567890")
        c.remember(f)
        assertSame(f, c.peek("f"))
        assertEquals(1, c.rememberedCount())
    }

    @Test fun withoutACostBoundOnlyTheCapacityCounts() = runBlocking<Unit> {
        val c = VerifiedCache<String, String>(cost = { it.length }, clock = clock, scope = scope)
        assertNull(c.maxCost)
        repeat(5) { i -> c.remember(c.entry("k$i", "x".repeat(1000))) }
        assertEquals(5, c.rememberedCount())
    }

    @Test fun evictRemovesOnlyTheStoredEntry() = runBlocking<Unit> {
        val c = cache()
        val stored = c.entry("k", "v")
        c.remember(stored)
        val other = c.entry("k", "v")
        c.evict(other)
        assertSame(stored, c.peek("k"))
        c.evict(stored)
        assertNull(c.peek("k"))
    }

    @Test fun peekNeverStartsADownload() {
        val c = cache()
        assertNull(c.peek("k"))
    }

    @Test fun cachesAreSharedByDefaultAndIsolatedOnRequest() {
        assertSame(VerifiedCaches.shared, VerifiedCaches.shared)
        val a = VerifiedCaches(clock)
        val b = VerifiedCaches(clock)
        assertNotSame(a.amdKds, b.amdKds)
        assertNotSame(a.amdKds, a.intelCollateral)
        assertNotSame(a.intelCollateral, a.nvidiaJwks)
        assertNotSame(a.amdKdsHolds, a.intelPcsHolds)
        assertNotSame(a.intelPcsHolds, a.nvidiaHolds)
        assertNotSame(a.nvidiaHolds, b.nvidiaHolds)
        assertEquals(16 shl 20, VerifiedCaches.INTEL_COLLATERAL_MAX_BYTES)
        assertEquals(16 shl 20, a.intelCollateral.maxCost)
        assertNull(a.amdKds.maxCost)
        a.intelCollateral.remember(a.intelCollateral.entry("small", ByteArray(1024)))
        a.intelCollateral.remember(a.intelCollateral.entry("largest", ByteArray(16 shl 20)))
        assertNull(a.intelCollateral.peek("small"))
        assertEquals(1, a.intelCollateral.rememberedCount())
        val e = a.amdKds.entry("https://kdsintf.amd.com/x", byteArrayOf(1))
        a.amdKds.remember(e)
        assertNull(b.amdKds.peek("https://kdsintf.amd.com/x"))
        assertNull(a.intelCollateral.peek("https://kdsintf.amd.com/x"))
    }

    @Test fun anEntryLivesThirtySecondsFromWhenItArrived() {
        val c = cache()
        assertEquals(clock.monotonicNanos() + 30.seconds.inWholeNanoseconds, c.entry("k", "v").expiresNanos)
        assertEquals(clock.monotonicNanos() - 5.seconds.inWholeNanoseconds + 30.seconds.inWholeNanoseconds, c.entry("k", "v", since = clock.monotonicNanos() - 5.seconds.inWholeNanoseconds).expiresNanos)
    }

    @Test fun crossCheckCasesGiveTheExpectedSteps() = runBlocking<Unit> {
        val doc = ai.teemoon.nearai.TestFiles.json("verifier-fixtures/high-level/cases/verified-cache.json").jsonObject
        val results = mutableListOf<JsonElement>()
        for (case in doc["cases"]!!.jsonArray.map { it.jsonObject }) {
            val id = case["id"]!!.jsonPrimitive.content
            val clock = FixedClock()
            val c = VerifiedCache<String, String>(clock = clock, scope = scope)
            var loads = 0
            val returned = HashMap<Int, Download<String, String>>()
            val steps = case["steps"]!!.jsonArray.mapIndexed { i, element ->
                val step = element.jsonObject
                val key = step["key"]?.jsonPrimitive?.content
                when (val op = step["op"]!!.jsonPrimitive.content) {
                    "get" -> {
                        val fail = step["fail"]?.jsonPrimitive?.boolean == true
                        try {
                            val entry = c.get(key!!) { loads++; if (fail) throw IllegalStateException("download failed"); "v$loads" }
                            returned[i] = entry
                            buildJsonObject { put("value", entry.value); put("loads", loads) }
                        } catch (e: IllegalStateException) {
                            buildJsonObject { put("error", true); put("loads", loads) }
                        }
                    }
                    "peek" -> buildJsonObject { put("value", c.peek(key!!)?.value) }
                    "remember" -> { c.remember(returned.getValue(step["entry"]!!.jsonPrimitive.int)); JsonObject(emptyMap()) }
                    "evict" -> { c.evict(returned.getValue(step["entry"]!!.jsonPrimitive.int)); JsonObject(emptyMap()) }
                    "advance" -> { clock.advance(step["ms"]!!.jsonPrimitive.long.milliseconds); JsonObject(emptyMap()) }
                    else -> error("$id: unknown step $op")
                }
            }
            assertEquals(case["expect"]!!.jsonObject["steps"], JsonArray(steps), id)
            results += buildJsonObject { put("id", id); put("steps", JsonArray(steps)) }
        }
        System.getenv("CROSS_CHECK_HIGH_LEVEL_OUT")?.let { out ->
            val dir = java.io.File(out, "kotlin").apply { mkdirs() }
            java.io.File(dir, "verified-cache.json").writeText(buildJsonObject { put("name", "verified-cache"); put("results", JsonArray(results)) }.toString())
        }
    }
}
