// ports: teemoonTests/CollateralDiskCacheTests.swift (iOS v1.2.1; CollateralDiskCacheTests and CollateralDiskPCSStatusTests)
//
// Backlog #52 part 2, docs/ATTEST_REUSE.md option C (pm 2026-12-12): Intel's per-FMSPC collateral is kept across
// launches so a cold launch skips the PCS round trips (~0.6–1.2 s at PERF_REPORT.md's 0.57 s per request).
// No trust change: dcap-qvl gets the same bytes from disk as from Intel and re-checks every signature on every use;
// nothing past an item's nextUpdate is served; a clock set back can't extend use; a corrupt file is a fetch; a dcap-qvl
// rejection removes the disk copy (fix/121-collateral-refetch #48) and a failed fetch stores nothing.
//
// Android divergence: iOS runs the verdicts against the real dcap-qvl, whose native library exists for Android ABIs only
// (DcapQvlDeviceTest). [KitDcapQvl] stands in on the JVM with the two rejections these tests lean on.
package ai.teemoon.confidential

import ai.teemoon.confidential.KitFixtures.s
import ai.teemoon.providers.Provider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant

/** A clock tests can move: wall, monotonic and boot. */
class TestClock(wall: Double, mono: Double = 1_000.0, boot: String? = "boot-1") {
    @Volatile private var reading = AttestationClock.Reading(boot = boot, mono = mono, wall = wall)

    @Synchronized fun set(wall: Double? = null, mono: Double? = null) {
        reading = reading.copy(wall = wall ?: reading.wall, mono = mono ?: reading.mono)
    }
    @Synchronized fun setBoot(boot: String?) { reading = reading.copy(boot = boot) }
    /** Real time passes: both clocks move together. */
    @Synchronized fun advance(seconds: Double) { reading = reading.copy(wall = reading.wall + seconds, mono = reading.mono + seconds) }
    val clock = AttestationClock { reading }
}

/**
 * dcap-qvl on the JVM, for the kit's quote: it refuses collateral that is not byte-for-byte what Intel signed (the kit's
 * assembled fields — a changed TCB body fails its signature) and a verify time outside the collateral's
 * issueDate..nextUpdate window; otherwise it answers what dcap-qvl answered for the kit's quote.
 */
object KitDcapQvl : DcapQvlEngine {
    override fun verify(rawQuote: ByteArray, collateralJson: ByteArray, nowSecs: Long): DcapVerifiedQuote {
        val fields = Json.parseToJsonElement(String(collateralJson)).jsonObject.mapValues { it.value.jsonPrimitive.content }
        for ((k, v) in KitFixtures.assembledFields) if (fields[k] != v) throw IllegalStateException("Signature is invalid for $k")
        val window = listOf("tcb_info", "qe_identity").map { k -> Json.parseToJsonElement(fields.getValue(k)).jsonObject }
        val issued = window.maxOf { Instant.parse(it["issueDate"]!!.jsonPrimitive.content).epochSecond }
        val next = window.minOf { Instant.parse(it["nextUpdate"]!!.jsonPrimitive.content).epochSecond }
        if (nowSecs < issued || nowSecs > next) throw IllegalStateException("TCBInfo expired")
        return DcapVerifiedQuote(KitFixtures.realQuote.s("tcbStatus")!!, KitFixtures.realQuote.s("dcapMrConfigIdHex")!!, KitFixtures.realQuote.s("dcapReportDataHex")!!)
    }
}

/** Counts every request a provider makes (iOS DCAPServiceTests.CountingHTTP). */
class CountingHttp(private val inner: CollateralHttpClient = KitFixtures.StubHttp()) : CollateralHttpClient {
    @Volatile var count = 0; private set
    override suspend fun get(url: String): Pair<ByteArray, Map<String, String>> { synchronized(this) { count += 1 }; return inner.get(url) }
}

class CollateralDiskCacheTest {
    companion object {
        /** 2026-07-11T22:36:22Z, the QE identity's issueDate: the latest issue date of the four items. */
        const val NOT_BEFORE = 1_783_809_382.0
        /** 2026-08-10T22:07:05Z, the PCK CRL's nextUpdate: the earliest nextUpdate of the four items. */
        const val NOT_AFTER = 1_786_399_625.0

        /** The cold-launch answer: no disk at all. */
        fun coldJson(): ByteArray = runBlocking { IntelPcsCollateralProvider(http = KitFixtures.StubHttp()).collateralJson(KitFixtures.quoteHex.hexToBytes()) }

        fun fields(json: ByteArray): Map<String, String> =
            Json.parseToJsonElement(String(json)).jsonObject.mapValues { it.value.jsonPrimitive.content } - "pck_certificate_chain"
    }

    private val dir: File = Files.createTempDirectory("c52-").toFile()
    private val file get() = File(dir, "intel-pcs-collateral.json")
    private val quote = KitFixtures.quoteHex.hexToBytes()
    private val now = KitFixtures.nowSecs.toDouble()
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

    @After fun cleanUp() { dir.deleteRecursively() }

    private fun disk(clock: AttestationClock) = CollateralDiskCache(AtomicFile(file), clock)

    /** A provider as a fresh launch makes it: empty memory, the shared disk file, a request counter. */
    private fun launch(clock: AttestationClock, http: CollateralHttpClient = KitFixtures.StubHttp()): Pair<IntelPcsCollateralProvider, CountingHttp> {
        val counting = CountingHttp(http)
        return IntelPcsCollateralProvider(http = counting, disk = disk(clock)) to counting
    }

    private fun stored(): CollateralDiskCache.Stored = json.decodeFromString(CollateralDiskCache.Stored.serializer(), file.readText())
    private fun storedEntries(): List<CollateralDiskCache.Entry> = if (file.exists()) stored().entries else emptyList()
    private fun encode(s: CollateralDiskCache.Stored) = json.encodeToString(CollateralDiskCache.Stored.serializer(), s).toByteArray()
    private fun verify(provider: CollateralProvider, at: Long = KitFixtures.nowSecs) = runBlocking { DcapVerifier(provider, KitDcapQvl).verify(KitFixtures.quoteHex, at) }

    // MARK: - The window comes from Intel's signed bytes

    @Test fun theWindowIsReadFromTheSignedItems() {
        val fields = fields(coldJson())
        val window = CollateralWindow.of(fields)
        assertNotNull(window)
        assertEquals(NOT_BEFORE, window!!.notBefore, 0.0)
        assertEquals(NOT_AFTER, window.notAfter, 0.0)
        val root = CollateralWindow.crlDates(fields.getValue("root_ca_crl").hexToBytes())!!
        assertEquals("IntelSGXRootCA.der nextUpdate 2027-02-26T13:04:00Z", 1_803_647_040.0, root.next, 0.0)
        assertNull("a CRL without dates is never kept", CollateralWindow.of(fields + ("pck_crl" to "3000")))
    }

    // MARK: - Warm from disk: no Intel request, the same bytes, the same verdict

    @Test fun aWarmDiskSkipsEveryIntelRequestAndGivesIdenticalBytes() = runBlocking {
        val time = TestClock(now)
        val (first, firstHttp) = launch(time.clock)
        val fetched = first.collateralJson(quote)
        assertEquals(4, firstHttp.count)
        assertTrue("a fetch with a disk cache gives the cold bytes", fetched.contentEquals(coldJson()))

        time.advance(3600.0)
        val (relaunch, relaunchHttp) = launch(time.clock)
        val kept = relaunch.collateralJson(quote)
        assertEquals("a cold launch inside the window asks Intel nothing", 0, relaunchHttp.count)
        assertTrue("dcap-qvl gets byte-identical collateral from disk", kept.contentEquals(fetched))

        val cold = verify(IntelPcsCollateralProvider(http = KitFixtures.StubHttp()))
        val warm = verify(launch(time.clock).first)
        assertEquals(cold, warm)
        assertTrue(warm.isVerified)
    }

    // MARK: - Corrupt or partial: ignored, fetched, then warm again

    @Test fun aCorruptOrPartialFileIsIgnoredAndFetched() = runBlocking {
        val time = TestClock(now)
        val cold = coldJson()
        launch(time.clock).first.collateralJson(quote)
        val good = file.readBytes()
        val original = stored()
        val e = original.entries[0]
        val flippedFields = e.fields + ("tcb_info_signature" to e.fields.getValue("tcb_info_signature").reversed())
        val flipped = original.copy(entries = listOf(e.copy(fields = flippedFields)))
        val otherVersion = original.copy(version = 2)
        val damaged = listOf(
            "garbage" to "not json at all".toByteArray(),
            "empty" to ByteArray(0),
            "half a write" to good.copyOf(good.size / 2),
            "a bit flipped inside an entry" to encode(flipped),
            "another version" to encode(otherVersion),
        )
        for ((what, bytes) in damaged) {
            file.writeBytes(bytes)
            val (provider, http) = launch(time.clock)
            val json = provider.collateralJson(quote)
            assertEquals("$what: fetched", 4, http.count)
            assertTrue("$what: the fetched bytes, not the damaged ones", json.contentEquals(cold))
            val verdict = verify(launch(time.clock).first)
            assertTrue("$what: $verdict", verdict.isVerified)
            val (again, againHttp) = launch(time.clock)
            again.collateralJson(quote)
            assertEquals("$what: the fetch replaced the damaged file", 0, againHttp.count)
        }
    }

    // MARK: - Expiry and the clock

    @Test fun nothingIsServedAtOrPastNextUpdate() = runBlocking {
        val time = TestClock(now)
        launch(time.clock).first.collateralJson(quote)

        time.set(wall = NOT_AFTER - 1, mono = 1_000 + NOT_AFTER - 1 - now)
        val (before, beforeHttp) = launch(time.clock)
        before.collateralJson(quote)
        assertEquals("one second before nextUpdate it is still Intel's answer", 0, beforeHttp.count)

        time.advance(1.0)
        val (at, atHttp) = launch(time.clock)
        at.collateralJson(quote)
        assertEquals("at nextUpdate it is a fetch, as today", 4, atHttp.count)
    }

    /** Read from disk into one launch's memory, the copy still runs out at nextUpdate, even with the clock set back. */
    @Test fun aDiskCopyInMemoryRunsOutAtNextUpdateToo() = runBlocking {
        val time = TestClock(NOT_AFTER - 120)
        launch(time.clock).first.collateralJson(quote)

        time.advance(60.0)
        val (provider, http) = launch(time.clock)
        provider.collateralJson(quote)
        assertEquals("from disk", 0, http.count)
        time.advance(30.0)
        time.set(wall = now)
        provider.collateralJson(quote)
        assertEquals("from memory, 30 s left", 0, http.count)
        time.advance(30.0)
        provider.collateralJson(quote)
        assertEquals("nextUpdate passed by the monotonic clock: Intel again", 4, http.count)
    }

    /** A clock set back inside one boot is caught by the monotonic clock. */
    @Test fun aClockSetBackDoesNotExtendUse() = runBlocking {
        val time = TestClock(NOT_AFTER - 600)
        launch(time.clock).first.collateralJson(quote)
        assertEquals(1, storedEntries().size)

        time.advance(60.0)
        time.set(wall = now)
        val (soon, soonHttp) = launch(time.clock)
        soon.collateralJson(quote)
        assertEquals("540 s of window left by the monotonic clock", 0, soonHttp.count)

        time.advance(541.0)
        val (late, lateHttp) = launch(time.clock)
        late.collateralJson(quote)
        assertEquals("the wall clock says July, but nextUpdate passed: fetch", 4, lateHttp.count)
    }

    /** After a reboot nothing carries elapsed time, so the floor is the last launch's time, and it runs from there. */
    @Test fun afterARebootTheFloorIsTheLastLaunch() = runBlocking {
        val time = TestClock(now)
        launch(time.clock).first.collateralJson(quote)

        time.advance(NOT_AFTER - 30 - now)
        launch(time.clock).first.collateralJson(quote)

        time.set(wall = now, mono = 5.0); time.setBoot("boot-2")
        val (rebooted, rebootedHttp) = launch(time.clock)
        rebooted.collateralJson(quote)
        assertEquals("the floor is 30 s before nextUpdate", 0, rebootedHttp.count)

        time.advance(31.0)
        val (later, laterHttp) = launch(time.clock)
        later.collateralJson(quote)
        assertEquals("a clock set back to July across a reboot still runs out at nextUpdate", 4, laterHttp.count)
    }

    // MARK: - #48: a rejection evicts the disk copy, a failed fetch stores nothing

    @Test fun aDcapQvlRejectionRemovesTheDiskCopy() = runBlocking {
        val time = TestClock(now)
        launch(time.clock).first.collateralJson(quote)

        // Someone rewrote the entry and its digest: the integrity check passes, Intel's signature does not.
        val s = stored()
        val entry = s.entries[0]
        val tcb = entry.fields.getValue("tcb_info")
        val fields = entry.fields + ("tcb_info" to tcb.replace("\"tcbType\":0", "\"tcbType\":1"))
        assertNotEquals(tcb, fields["tcb_info"])
        file.writeBytes(encode(s.copy(entries = listOf(entry.copy(fields = fields, digest = CollateralDiskCache.digest(entry.key, fields))))))

        val rejected = verify(launch(time.clock).first)
        assertFalse(rejected.isVerified)
        assertTrue("the rejected collateral left the disk too", storedEntries().isEmpty())

        val (next, nextHttp) = launch(time.clock)
        val reverify = verify(next)
        assertEquals("the next verify asks Intel", 4, nextHttp.count)
        assertTrue(reverify.isVerified)
    }

    @Test fun aRejectionOfFreshCollateralLeavesNothingOnDisk() {
        val time = TestClock(now)
        val result = verify(launch(time.clock).first, at = KitFixtures.nowSecs + 2L * 365 * 86400)
        assertFalse(result.isVerified)
        assertTrue(storedEntries().isEmpty())
    }

    @Test fun aFailedFetchStoresNothing() {
        val ok = KitFixtures.StubHttp()
        val rootDown = CollateralHttpClient { url -> if ("RootCA.der" in url) throw CollateralHttpException(-1, "certificates.trustedservices.intel.com", "/IntelSGXRootCA.der") else ok.get(url) }
        val time = TestClock(now)
        val result = verify(launch(time.clock, http = rootDown).first)
        assertTrue("$result", result.isUnchecked)
        assertFalse("three of four answers are not kept", file.exists())
    }

    // MARK: - Size cap and clearing

    @Test fun theFileKeepsTheNewest32Entries() {
        val fields = fields(coldJson())
        for (i in 0 until 40) disk(AttestationClock.fixed(now + i)).store(fields, "tdx|fmspc$i|platform")
        val keys = storedEntries().map { it.key }
        assertEquals(CollateralDiskCache.MAX_ENTRIES, keys.size)
        assertEquals("oldest dropped first", "tdx|fmspc8|platform", keys.first())
        assertEquals("tdx|fmspc39|platform", keys.last())
        assertTrue(file.length() <= CollateralDiskCache.MAX_BYTES)
        assertEquals(fields, disk(AttestationClock.fixed(now + 60)).fields("tdx|fmspc39|platform")?.fields)
        disk(AttestationClock.fixed(now)).clear()
        assertFalse(file.exists())
    }

    /**
     * iOS deletingTheLastNearAIProviderClearsBothFiles over ProviderStore; Android's removal is AppState.remove, which hands
     * the rule to [PublicAttestationCache.providerRemoved] (and motion/AppStateClearsAttestationCacheTest in :app runs it end to end).
     */
    @Test fun deletingTheLastNearAIProviderClearsBothFiles() {
        val jwks = File(dir, "nvidia-nras-jwks.json")
        val cache = PublicAttestationCache(disk(AttestationClock.fixed(now)), NrasKeysDiskCache(AtomicFile(jwks)))
        fun seed() { AtomicFile(file).write("{}".toByteArray()); AtomicFile(jwks).write("{}".toByteArray()) }
        val direct = Provider.nearAI.copy(id = "direct", endpoint = "https://glm-5-3-flash.completions.near.ai/v1/chat/completions")
        val other = Provider.openRouter
        assertTrue(direct.isNearAI)
        seed()

        cache.providerRemoved(direct, listOf(Provider.nearAI, other))
        assertTrue("another near.ai provider is still there", file.exists())
        assertTrue(jwks.exists())

        cache.providerRemoved(other, listOf(Provider.nearAI))
        assertTrue("not a near.ai provider", file.exists())

        cache.providerRemoved(Provider.nearAI, listOf(other))
        assertFalse("the last near.ai provider took the collateral", file.exists())
        assertFalse("and NVIDIA's key set", jwks.exists())
    }
}

// MARK: - sendgate.json pcsStatus with the disk cold, corrupt, expired and warm

class CollateralDiskPcsStatusTest {
    private val lenient = Json { ignoreUnknownKeys = true }
    private val kit = Json.parseToJsonElement(javaClass.getResourceAsStream("/sendgate.json")!!.reader().readText()).jsonObject

    /** The kit's endpoints, as the URLs the snapshot answers name them (SendGateRuleTest.endpointOf). */
    private fun endpointOf(url: String) = when {
        "/tcb?" in url -> "tcb"; "/pckcrl" in url -> "pckcrl"; "/qe/identity" in url -> "qeIdentity"; "RootCA" in url || "rootcacrl" in url -> "rootCrl"; else -> "?"
    }

    private enum class State { COLD, CORRUPT, EXPIRED, WARM }

    @Test fun everyIntelStatusKeepsItsClassWithTheDiskColdCorruptExpiredOrWarm() = runBlocking {
        val rows = kit.getValue("pcsStatus").jsonArray.map { it.jsonObject }
        assertEquals(52, rows.size)
        val quote = KitFixtures.quoteHex.hexToBytes()
        val dir = Files.createTempDirectory("c52p-").toFile()
        try {
            val file = File(dir, "intel-pcs-collateral.json")
            val now = KitFixtures.nowSecs.toDouble()

            // A warm file, written by a launch that fetched everything.
            IntelPcsCollateralProvider(http = KitFixtures.StubHttp(), disk = CollateralDiskCache(AtomicFile(file), AttestationClock.fixed(now))).collateralJson(quote)
            val warm = file.readBytes()

            val wrong = mutableListOf<String>()
            for (state in State.values()) for (r in rows) {
                val endpoint = r.getValue("endpoint").jsonPrimitive.content
                val status = r.getValue("status").jsonPrimitive.content.toInt()
                var clock = AttestationClock.fixed(now)
                when (state) {
                    State.COLD -> file.delete()
                    State.CORRUPT -> file.writeBytes(warm.copyOf(warm.size / 3))
                    State.EXPIRED -> { file.writeBytes(warm); clock = AttestationClock.fixed(CollateralDiskCacheTest.NOT_AFTER) }
                    State.WARM -> file.writeBytes(warm)
                }
                val snapshot = KitFixtures.StubHttp()
                val http = CollateralHttpClient { url ->
                    if (endpointOf(url) == endpoint) { val u = java.net.URI(url); throw CollateralHttpException(status, u.host, u.path) }
                    snapshot.get(url)
                }
                val provider = IntelPcsCollateralProvider(http = http, disk = CollateralDiskCache(AtomicFile(file), clock))
                val result = DcapVerifier(provider, KitDcapQvl).verify(KitFixtures.quoteHex, KitFixtures.nowSecs)
                val got = when { result.isUnchecked -> "unchecked"; result.isHardFailure -> "hard"; result.isVerified -> "verified"; else -> "$result" }
                // Warm: no request is made, so the outage never happens and the verdict is the all-answered one.
                val want = if (state == State.WARM) "verified" else r.getValue("class").jsonPrimitive.content
                if (got != want) wrong += "$state $endpoint $status: $got, want $want"
                if (state != State.WARM) {
                    val kept = runCatching {
                        lenient.decodeFromString(CollateralDiskCache.Stored.serializer(), file.readText())
                    }.getOrNull()
                    val ok = if (state == State.EXPIRED) kept?.entries?.size == 1 else kept?.entries.orEmpty().isEmpty()
                    if (!ok) wrong += "$state $endpoint $status: a failed fetch stores nothing"
                }
            }
            assertTrue("${wrong.size} rows wrong:\n" + wrong.joinToString("\n"), wrong.isEmpty())
        } finally { dir.deleteRecursively() }
    }
}
