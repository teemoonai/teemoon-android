// protects (android-only,, 2026-12-19): near.ai's modules load ahead of the first verify when a near.ai setup becomes active
// (NearSdkVerifiers.warmUp, wired through ConfidentialSession.Services.warmVerifiers). The warm-up decides nothing: it produces no
// verdict, it does not stand in for a check, a failed warm-up is not kept, and after it a bad quote still fails hard and a good one
// still verifies exactly as without it.
package ai.teemoon.confidential

import ai.teemoon.confidential.KitFixtures.s
import ai.teemoon.nearai.verifier.TeemoonTestEngines
import ai.teemoon.nearai.verifier.VerifierException
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NearSdkWarmUpTest {
    @Before fun offline() {
        TestEngine.install()
        NearSdkVerifiers.resetWarmUp()
        NearAIModelCatalog.resetTierCache()
        NearAIModelCatalog.recordTiers(mapOf("nearai/tier-list-seen-by-tests" to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        ProvenanceService.default = ProvenanceService(http = { _, _ -> throw IOException("offline test") })
    }

    @After fun reset() = NearSdkVerifiers.resetWarmUp()

    /** Once per process, on a thread of its own at an ordinary priority (the first verify waits for what it builds); a second setup does not start another. */
    @Test fun itRunsOnceOffTheCallersThread() {
        val ran = CountDownLatch(1)
        var thread: Thread? = null
        assertTrue(NearSdkVerifiers.warmUp { thread = Thread.currentThread(); ran.countDown() })
        assertTrue(ran.await(10, TimeUnit.SECONDS))
        assertNotEquals(Thread.currentThread(), thread)
        assertEquals("nearai-verifier-warmup", thread!!.name)
        assertEquals(Thread.NORM_PRIORITY, thread.priority)
        assertTrue(thread.isDaemon)
        assertFalse("one per process", NearSdkVerifiers.warmUp { error("a second warm-up ran") })
    }

    /** A warm-up that fails (a pin refused, the heap gone, a class that does not link) is swallowed and may run again; nothing is kept. */
    @Test fun aFailedWarmUpIsNotKept() {
        val failed = CountDownLatch(1)
        assertTrue(NearSdkVerifiers.warmUp { try { throw VerifierException.ModuleHashMismatch("dcap.wasm", "a", "b") } finally { failed.countDown() } })
        assertTrue(failed.await(10, TimeUnit.SECONDS))
        val again = CountDownLatch(1)
        // the failing thread clears the flag after its finally block; give it the moment it needs
        val deadline = System.nanoTime() + 10_000_000_000
        var started = false
        while (!started && System.nanoTime() < deadline) { started = NearSdkVerifiers.warmUp { again.countDown() }; if (!started) Thread.sleep(5) }
        assertTrue("a later setup tries again", started)
        assertTrue(again.await(10, TimeUnit.SECONDS))
    }

    /** The warm-up is the engine's (design §4): NearSdkVerifiers.warmUp asks the installed engine once, and keeps nothing. */
    @Test fun theWarmUpIsTheEnginesAndKeepsNothing() {
        val asked = CountDownLatch(1)
        val calls = AtomicInteger()
        val previous = NearSdkVerifiers.replaceEngineForTest(TeemoonTestEngines.failing({ VerifierException.Unavailable("fake") },
            onWarmUp = { calls.incrementAndGet(); asked.countDown() }))
        try {
            assertTrue(NearSdkVerifiers.warmUp())
            assertTrue(asked.await(10, TimeUnit.SECONDS))
            assertFalse("one per process", NearSdkVerifiers.warmUp())
            assertEquals(1, calls.get())
        } finally {
            NearSdkVerifiers.replaceEngineForTest(previous)
        }
    }

    /** No engine installed (a test, or a wiring mistake) is a local fault on every call: fail closed, never a pass. */
    @Test fun noEngineIsALocalFault() {
        val previous = NearSdkVerifiers.replaceEngineForTest(null)
        try {
            val e = runCatching { NearSdkVerifiers.dcap().parseQuote(ByteArray(8)) }.exceptionOrNull()
            assertTrue("$e", e is VerifierException.Unavailable && NearSdkVerifiers.isLocalFault(e))
            assertFalse("not the phone's engine being unavailable", NearSdkVerifiers.engineUnavailable(e!!))
        } finally {
            NearSdkVerifiers.replaceEngineForTest(previous)
        }
    }

    /**
     * The engine is set once (security review of, round 3): what computes the verdict cannot be swapped after AppState installs
     * it, nor cleared. Installing the same engine again is allowed (AppState and the device tests check for null first; the JVM
     * tests install one shared engine from every class).
     */
    @Test fun theEngineIsSetOnce() {
        val previous = NearSdkVerifiers.replaceEngineForTest(null)
        fun fake() = TeemoonTestEngines.failing({ VerifierException.Unavailable("fake") })
        try {
            val first = fake()
            NearSdkVerifiers.engine = first
            NearSdkVerifiers.engine = first
            assertTrue("another engine replaced the installed one", runCatching { NearSdkVerifiers.engine = fake() }.isFailure)
            assertTrue("the installed engine was cleared", runCatching { NearSdkVerifiers.engine = null }.isFailure)
            assertTrue(NearSdkVerifiers.engine === first)
        } finally {
            NearSdkVerifiers.replaceEngineForTest(previous)
        }
    }

    /** After the real warm-up, fail-closed is unchanged: every kit negative fails hard, the kit's quote verifies with its recorded answer. */
    @Test fun afterTheWarmUpABadQuoteStillFailsAndAGoodOneStillVerifies() = runTest {
        NearSdkVerifiers.engine!!.warmUp()
        for (n in KitFixtures.quoteNegatives) {
            val v = DcapVerifier(kitQuotes(at = n["nowSecs"]!!.jsonPrimitive.long)).verify(n.s("quoteHex")!!)
            assertTrue(n.s("note"), v.isHardFailure && !v.isUnchecked)
        }
        val tcb = KitFixtures.StubHttp().responses.keys.first { "/tcb?" in it }
        val tampered = DcapVerifier(kitQuotes(KitFixtures.StubHttp(tamper = setOf(tcb)))).verify(KitFixtures.quoteHex)
        assertTrue("$tampered", tampered.isHardFailure && !tampered.isUnchecked)
        val good = DcapVerifier(kitQuotes()).verify(KitFixtures.quoteHex)
        assertTrue("$good", good is DcapVerification.Verified)
    }

    private fun session(provider: Provider, warm: () -> Unit, scope: kotlinx.coroutines.CoroutineScope) =
        ConfidentialSession(scope, { provider }, credentialFor = { "" }, warn = {}, sealedModels = SealedModels(InMemorySealedModelStore()),
            services = ConfidentialSession.Services(directBase = { "https://glm-5-1.completions.near.ai/v1" },
                fetchRecord = { _, _, _, _, _ -> delay(60_000); throw IOException("still out") },
                verifyDcap = { awaitCancellation() }, verifyNras = { _, _ -> awaitCancellation() }, verifyTls = { awaitCancellation() },
                warmVerifiers = warm))

    /**
     * The session asks for the warm-up when a near.ai setup's refresh starts its fetch, and for no other place. The warm-up is not a
     * check: with the fetch still out, the session has no record and the same state with or without it.
     */
    @Test fun aNearAiRefreshAsksForTheWarmUpAndItDecidesNothing() = runTest {
        val near = Provider(id = "p-near", name = "near.ai", endpoint = "https://completions.near.ai/v1", model = "zai-org/GLM-5.1-FP8")
        val asked = AtomicInteger()
        val warmed = session(near, { asked.incrementAndGet() }, this)
        runCurrent()
        assertEquals("the launch refresh of a near.ai setup", 1, asked.get())
        warmed.refreshAttestation(); runCurrent()
        assertEquals("each refresh asks; NearSdkVerifiers.warmUp runs once per process", 2, asked.get())
        assertNull("no record: the warm-up verified nothing", warmed.attestation)
        val cold = session(near, {}, this)
        runCurrent()
        assertEquals("the same state as a session with no warm-up", cold.attestationState, warmed.attestationState)
        assertEquals(cold.attestationFetchInFlight, warmed.attestationFetchInFlight)
        warmed.clearDerivedState(resetCounts = true); cold.clearDerivedState(resetCounts = true)

        val elsewhere = AtomicInteger()
        val local = session(Provider(id = "box", name = "box", endpoint = "http://box.local:11434/v1", model = "gemma4:e4b", requiresAPIKey = false),
            { elsewhere.incrementAndGet() }, this)
        runCurrent()
        local.refreshAttestation(); runCurrent()
        assertEquals("a place without near.ai's attestation never loads the verifier", 0, elsewhere.get())
    }
}
