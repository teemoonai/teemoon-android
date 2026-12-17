// ports: teemoonTests/NRASKeysDiskCacheTests.swift (iOS v1.2.1)
//
// Backlog #52 part 2 (docs/ATTEST_REUSE.md option C): NVIDIA's NRAS key set is kept across launches for the same
// hour it is kept in memory, and only inside the boot it was fetched in. A key from disk still has to verify the NRAS
// token's ES384 signature; an unknown kid still refetches; a damaged file is a fetch.
package ai.teemoon.confidential

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64

class NrasKeysDiskCacheTest {
    private var dir: File = Files.createTempDirectory("n52-").toFile()
    private val file get() = File(dir, "nvidia-nras-jwks.json")
    private val jwks = NrasKit.jwks.toByteArray()
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

    @After fun cleanUp() { dir.deleteRecursively() }

    class Fetches { @Volatile var count = 0 }

    /** A launch: a fresh LiveNrasKeys on the shared file, answering with [answer] (null: unreachable). */
    private fun launch(answer: ByteArray?, clock: AttestationClock): Pair<LiveNrasKeys, Fetches> {
        val fetches = Fetches()
        val keys = LiveNrasKeys(fetch = { fetches.count += 1; answer ?: throw IOException("not connected") },
            disk = NrasKeysDiskCache(AtomicFile(file), clock), clock = clock)
        return keys to fetches
    }

    private fun verify(keys: NrasKeySource, response: String = NrasKit.nrasResponse): NrasVerification = runBlocking {
        NrasService(http = { _, _ -> response.toByteArray() }, keys = keys, now = { NrasKit.verifiedAt }).verify(NrasKit.nvidiaPayload, NrasKit.requestNonce)
    }

    private fun jwksOf(keys: LiveNrasKeys) = runBlocking { keys.jwks(refresh = false) }

    @Test fun aWarmDiskSkipsTheKeyFetchAndStillChecksTheSignature() {
        val time = TestClock(1_800_000_000.0)
        val (first, firstFetches) = launch(jwks, time.clock)
        assertEquals(NrasVerification.Verified, verify(first))
        assertEquals(1, firstFetches.count)

        time.advance(1800.0)
        val (relaunch, relaunchFetches) = launch(null, time.clock)
        assertArrayEquals("the same bytes as the fetch", jwks, jwksOf(relaunch))
        assertEquals("NVIDIA unreachable, the kept keys verify the token", NrasVerification.Verified, verify(relaunch))
        assertEquals(0, relaunchFetches.count)

        // NVIDIA's own kid with a broken signature: the kept key is found and refuses it.
        val jwt = NrasService.overallJwt(NrasKit.nrasResponse.toByteArray())!!
        val parts = jwt.split('.').toMutableList()
        val sig = parts[2].toCharArray()
        sig[sig.size / 2] = if (sig[sig.size / 2] == 'A') 'B' else 'A'
        parts[2] = String(sig)
        val tampered = """[["JWT","${parts.joinToString(".")}"]]"""
        val r = verify(relaunch, response = tampered)
        assertEquals("$r", NrasVerification.Failed("NRAS token signature invalid"), r)
        assertEquals(0, relaunchFetches.count)
    }

    @Test fun theHourRuleHoldsOnDisk() {
        val time = TestClock(1_800_000_000.0)
        jwksOf(launch(jwks, time.clock).first)

        time.advance(3599.0)
        val (inside, insideFetches) = launch(jwks, time.clock)
        jwksOf(inside)
        assertEquals(0, insideFetches.count)

        time.advance(1.0)
        val (past, pastFetches) = launch(jwks, time.clock)
        jwksOf(past)
        assertEquals("an hour old is a fetch, as today", 1, pastFetches.count)
    }

    @Test fun aRebootOrAClockChangeEndsIt() {
        val cases: List<Pair<String, (TestClock) -> Unit>> = listOf(
            "reboot" to { t -> t.set(mono = 10.0); t.setBoot("boot-2") },
            "clock set back" to { t -> t.advance(60.0); t.set(wall = 1_800_000_000.0 - 3_000) },
            "clock set forward past the hour" to { t -> t.advance(60.0); t.set(wall = 1_800_000_000.0 + 4_000) },
            "boot unknown" to { t -> t.advance(60.0); t.setBoot(null) },
            "monotonic says the hour passed" to { t -> t.set(mono = 1_000.0 + 3_600) },
        )
        for ((what, change) in cases) {
            val time = TestClock(1_800_000_000.0)
            jwksOf(launch(jwks, time.clock).first)
            change(time)
            val (keys, fetches) = launch(jwks, time.clock)
            jwksOf(keys)
            assertEquals("$what: fetched", 1, fetches.count)
            dir.deleteRecursively()
        }
    }

    @Test fun aDamagedFileIsIgnoredAndFetched() {
        val time = TestClock(1_800_000_000.0)
        jwksOf(launch(jwks, time.clock).first)
        val good = file.readBytes()
        val stored = json.decodeFromString(NrasKeysDiskCache.Stored.serializer(), String(good))
        val flippedKeys = Base64.getDecoder().decode(stored.jwks).also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x01).toByte() }
        val notAKeySet = """{"nope":[]}""".toByteArray()
        fun encode(s: NrasKeysDiskCache.Stored) = json.encodeToString(NrasKeysDiskCache.Stored.serializer(), s).toByteArray()
        val damaged = listOf(
            "garbage" to "garbage".toByteArray(),
            "empty" to ByteArray(0),
            "half a write" to good.copyOf(good.size / 2),
            "a bit flipped" to encode(stored.copy(jwks = Base64.getEncoder().encodeToString(flippedKeys))),
            "not a key set" to encode(stored.copy(jwks = Base64.getEncoder().encodeToString(notAKeySet),
                digest = MessageDigest.getInstance("SHA-256").digest(notAKeySet).toHex())),
        )
        for ((what, bytes) in damaged) {
            file.writeBytes(bytes)
            val (keys, fetches) = launch(jwks, time.clock)
            assertArrayEquals(what, jwks, jwksOf(keys))
            assertEquals("$what: fetched", 1, fetches.count)
            val (again, againFetches) = launch(null, time.clock)
            assertEquals("$what: the fetch replaced the file", NrasVerification.Verified, verify(again))
            assertEquals(0, againFetches.count)
        }
    }

    /** sendgate.json nrasTlsCases "jwks-unreachable" and "signing-key-unknown-after-refetch" keep their class. */
    @Test fun theKeyCasesKeepTheirClassWithTheDiskColdCorruptOrStale() {
        val empty = """{"keys":[]}""".toByteArray()
        for (state in listOf("cold", "corrupt", "stale")) {
            val time = TestClock(1_800_000_000.0)
            when (state) {
                "corrupt" -> { dir.mkdirs(); file.writeBytes("{".toByteArray()) }
                "stale" -> { jwksOf(launch(jwks, time.clock).first); time.advance(3600.0) }
            }
            val unreachable = verify(launch(null, time.clock).first)
            assertEquals("$state: $unreachable", NrasVerification.Inconclusive("NVIDIA signing keys unreachable"), unreachable)
            val (unknown, fetches) = launch(empty, time.clock)
            val r = verify(unknown)
            assertTrue("$state: $r", !r.isVerified && !r.isHardFailure)
            assertTrue(fetches.count >= 1)
            dir.deleteRecursively()
        }
    }

    /** A kept key set without the token's kid is asked again, as with the in-memory copy. */
    @Test fun anUnknownKidStillRefetches() {
        val time = TestClock(1_800_000_000.0)
        jwksOf(launch("""{"keys":[]}""".toByteArray(), time.clock).first)
        time.advance(60.0)
        val (keys, fetches) = launch(jwks, time.clock)
        assertEquals(NrasVerification.Verified, verify(keys))
        assertEquals(1, fetches.count)
    }

    /** The in-memory hour follows the same clocks: a clock set back after a fetch doesn't stretch it. */
    @Test fun theMemoryCopyFollowsTheSameClocks() {
        val time = TestClock(1_800_000_000.0)
        val (keys, fetches) = launch(jwks, time.clock)
        jwksOf(keys)
        time.advance(3_600.0)
        time.set(wall = 1_800_000_000.0 + 10)
        jwksOf(keys)
        assertEquals(2, fetches.count)
    }

    /** Only public signed data: the file holds the key set, its digest, the fetch reading and the version — nothing else. */
    @Test fun theFileHoldsOnlyTheKeySetAndWhenItWasFetched() {
        val time = TestClock(1_800_000_000.0)
        jwksOf(launch(jwks, time.clock).first)
        val obj = Json.parseToJsonElement(file.readText()) as kotlinx.serialization.json.JsonObject
        assertEquals(setOf("digest", "fetched", "jwks", "version"), obj.keys)
        assertFalse(file.readText().contains(NrasKit.requestNonce))
    }
}
