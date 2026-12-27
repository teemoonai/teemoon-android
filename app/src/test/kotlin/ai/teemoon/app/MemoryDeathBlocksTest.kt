// protects (security review of the engine plan, 2026-12-20, and round 3): a heap-limit hit in Jetpack JavaScriptEngine ends the
// one sandbox process the app has, and the platform can report it as a sandbox death (SandboxDeadException) rather than a memory
// limit. Either way, a death while the real request runs is not retried (the same request would kill the next sandbox too): the
// engine ends the check as a local fault, and here that fault blocks the send hard: no "send anyway", no sealed-unconfirmed send.
// The ask's "retry check" is a new check, which reconnects the sandbox lazily. Driven for real: near.ai's dcap.wasm in the
// SDK's engine over node, whose process is killed while it evaluates the quote's verify (NodeEngine.dieWhileEvaluating), through
// teemoon's DCAP check. iOS port pending (1.2.2).
package ai.teemoon.app

import ai.teemoon.confidential.DcapOutcome
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.DcapVerifier
import ai.teemoon.confidential.KeptDocuments
import ai.teemoon.confidential.NearSdkVerifiers
import ai.teemoon.confidential.hardwareAt
import ai.teemoon.nearai.verifier.TeemoonTestEngines
import ai.teemoon.nearai.verifier.VerifierException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MemoryDeathBlocksTest {
    private val fixtures = File("../vendor/nearai-inference-sdk-mobile/verifier-fixtures/go/internal/dcap/testdata")
    private val quote = File(fixtures, "tdx_quote").readBytes()
    private val pcs = File("../vendor/nearai-inference-sdk-mobile/verifier-fixtures/derived/intel-pcs")
    // inside the collateral's window, one second before the SDK's Fixtures.TDX_NOW (the CRL's nextUpdate is the second after it): the
    // engine's two DCAP self-test requests verify this same quote at TDX_NOW, so the real request is told apart by its time
    private val now = 1_752_919_233L

    /** Intel's documents already kept, the fixture's: the quote is verified with them and Intel is not asked. */
    private val kept = object : KeptDocuments.Shelf {
        private fun document(body: String, header: String? = null, chain: String = "") = KeptDocuments.Kept(listOfNotNull(header?.let { it to File(pcs, chain).readText() }), File(pcs, body).readBytes(), java.time.Instant.ofEpochSecond(now))
        override suspend fun load(url: String) = when {
            "/pckcrl?" in url -> document("pck_crl.der", "SGX-PCK-CRL-Issuer-Chain", "pck_crl_issuer_chain.txt")
            "/tcb?" in url -> document("tcb.json", "TCB-Info-Issuer-Chain", "tcb_info_issuer_chain.txt")
            "/qe/identity" in url -> document("qe_identity.json", "SGX-Enclave-Identity-Issuer-Chain", "qe_identity_issuer_chain.txt")
            else -> document("root_ca_crl.der")
        }
        override suspend fun save(url: String, kept: KeptDocuments.Kept) {}
        override suspend fun remove(url: String) {}
    }

    /** teemoon's DCAP check over [engine]: near.ai's dcap.wasm through the SDK, with the fixture's collateral. */
    private fun check(engine: TeemoonTestEngines.Dying): DcapOutcome {
        val hardware = hardwareAt({ url -> throw AssertionError("asked for $url") }, now, shelf = kept, engine = { engine.engine })
        return runBlocking { DcapVerifier(hardware.tdx).check(quote.joinToString("") { "%02x".format(it) }) }
    }

    @Test fun aSandboxDeathWhileTheQuoteVerifiesIsALocalFaultThatBlocksWithNoSendAnyway() {
        val engine = TeemoonTestEngines.Dying()
        try {
            // only the real request, never a self-test one (they are made ready first, and a death there is retried)
            engine.dieWhileEvaluating { request -> String(request).contains("\"now\":$now") }
            val outcome = check(engine)
            assertEquals("the request ran once: a death while it runs is not retried", 1, engine.deathsWhileEvaluating)
            assertTrue("$outcome", outcome is DcapOutcome.LocalFault)
            val failed = outcome.verification as DcapVerification.Failed
            assertTrue("$outcome blocks", failed.isHardFailure && failed.localFault)
            assertFalse("not the phone's permanent state: the next check may pass", (outcome as DcapOutcome.LocalFault).engineUnavailable)
            val ask = E2EEAsk.make(hardFailure = failed.isHardFailure, pendingAsk = null, softButSealed = false, cause = failed.reason)
            assertFalse("$outcome: no send of any kind", ask.offersSend)
            assertEquals(E2EESendChoice.RETRY_OR_DONT_SEND, ask.choices)
            // "retry check": the next check reconnects and verifies
            engine.dieWhileEvaluating(null)
            val next = check(engine)
            assertTrue("the next check verifies: $next", next is DcapOutcome.Verified)
        } finally {
            engine.close()
        }
    }

    /** The memory limit as the platform names it (MemoryLimitExceededException): the same local fault, both vendors' outcomes. */
    @Test fun aHeapLimitIsALocalFaultThatBlocksWithNoSendAnyway() {
        val death = VerifierException.MemoryLimitExceeded()
        assertTrue(NearSdkVerifiers.isLocalFault(death))
        assertFalse("not the phone's permanent state: the next check may pass", NearSdkVerifiers.engineUnavailable(death))
        for (outcome in listOf(DcapOutcome.LocalFault(death.message!!), DcapOutcome.SnpLocalFault(death.message!!))) {
            val failed = outcome.verification as DcapVerification.Failed
            assertTrue("$outcome blocks", failed.isHardFailure && failed.localFault)
            val ask = E2EEAsk.make(hardFailure = failed.isHardFailure, pendingAsk = null, softButSealed = false, cause = failed.reason)
            assertFalse("$outcome: no send of any kind", ask.offersSend)
            assertEquals(E2EESendChoice.RETRY_OR_DONT_SEND, ask.choices)
        }
    }
}
