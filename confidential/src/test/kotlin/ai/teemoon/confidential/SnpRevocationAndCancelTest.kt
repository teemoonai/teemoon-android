// protects (round 4): AMD's revocation list still outside its window after a fresh fetch is its own outcome (revocation unchecked,
// blocking, a draft line that points at the phone's date and time); verify_deployment
// runs interruptibly in the fetch's suspend path; and a cancelled coroutine's SDK call surfaces as a cancellation, not as a verdict.
package ai.teemoon.confidential

import ai.teemoon.nearai.verifier.VerifierException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SnpRevocationAndCancelTest {
    // near.ai's modules through the SDK engine over node: what the phone runs in JavaScriptEngine
    init { TestEngine.install() }

    private val capture = LiveDsv41.snpAbliterated
    private val lapsedAt = AmdFixtures.CAPTURED_AT + 90 * 86_400   // past the day's CRL's nextUpdate

    @Test fun aStaleListAfterAFreshFetchIsRevocationUncheckedUnderItsOwnLine() = runTest {
        val sdk = TestSdk(KdsFixtures(), lapsedAt)
        val outcome = sdk.amd.check(AmdFixtures.evidence(capture.list[0]), lapsedAt)
        assertEquals(SnpAuth.RevocationUnchecked("AMD CRL outside validity period"), outcome)
        assertEquals("AMD's list, chain and the chip's certificate, each once", 3, sdk.answers.asked.size)
        val why = ModelCandidates.checkSnp(capture.list[0], capture.key, capture.nonce, outcome).first
        assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.REVOCATION_UNCHECKED), why)
        assertEquals(ListedEnclaveReason.AMD_CRL_STALE, ReadEnclaveReason.snp(ModelCandidates.Why.REVOCATION_UNCHECKED))
        assertEquals("couldn't check AMD's revocation list (check this phone's date and time).", ListedEnclaveReason.AMD_CRL_STALE)
        assertEquals(FailedCheck.CHECK_UNFINISHED, FailedCheck.ofLine(ListedEnclaveReason.AMD_CRL_STALE))
        val leg = SnpLeg(outcome, ModelCandidates.Why.REVOCATION_UNCHECKED, null, null)
        assertFalse(leg.clean)
        assertEquals("snp.crl.stale", leg.dcap.row)
        assertTrue("it blocks: a hard verdict", leg.dcap.verification.isHardFailure)
        assertFalse("and it is not a verifier fault", (leg.dcap.verification as DcapVerification.Failed).localFault)
    }

    /** verify_deployment is asked once, in the suspend path, and checkSnp reads that answer: it does not call the SDK again. */
    @Test fun theDeploymentIsAskedInTheFetchAndReadByCheckSnp() = runTest {
        val evidence = AmdFixtures.evidence(capture.list[0])
        val real = (AmdFixtures.verify(evidence, AmdFixtures.CAPTURED_AT) as SnpAuth.Verified).proof
        val asks = AtomicInteger()
        val counting = object : SnpProof {
            override val attestationHex = real.attestationHex
            override fun deployment(attestationHex: String, appCompose: String): SnpDeployment { asks.incrementAndGet(); return real.deployment(attestationHex, appCompose) }
        }
        val asked = SnpAuth.Verified(counting).withDeployment(ModelCandidates.snpCompose(capture.list[0]))
        assertEquals(1, asks.get())
        assertEquals(ModelCandidates.Result.Clean, ModelCandidates.checkSnp(capture.list[0], capture.key, capture.nonce, asked).first)
        assertEquals("checkSnp read the answer the fetch asked for", 1, asks.get())
        // a refusal kept from the fetch is the launch failing, as if checkSnp had asked
        val refusing = SnpAuth.Verified(object : SnpProof {
            override val attestationHex = real.attestationHex
            override fun deployment(attestationHex: String, appCompose: String): SnpDeployment = throw VerifierException.Rejected("SNP HOST_DATA mismatch")
        }).withDeployment(ModelCandidates.snpCompose(capture.list[0]))
        assertEquals(ModelCandidates.Result.Mismatch(ModelCandidates.Why.BOOT_LOG), ModelCandidates.checkSnp(capture.list[0], capture.key, capture.nonce, refusing).first)
        // and the list path asks it too
        val answers = AttestationService.snpAnswers(capture.body, AmdFixtures.check, AmdFixtures.CAPTURED_AT)!!
        assertTrue(answers.values.all { it is SnpAuth.Verified && it.proof is AskedSnpProof })
    }

    /** A cancelled fetch stops a verify_deployment that would run on: the worker is free at once. */
    @Test fun aCancelledDeploymentFreesTheWorker() = runBlocking {
        val entered = CountDownLatch(1)
        val stuck = SnpAuth.Verified(object : SnpProof {
            override val attestationHex = "ab"
            override fun deployment(attestationHex: String, appCompose: String): SnpDeployment { entered.countDown(); Thread.sleep(60_000); error("never") }
        })
        val job = async(Dispatchers.IO) { stuck.withDeployment("compose") }
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        job.cancel()
        withTimeout(5_000) { runCatching { job.await() } }
        assertTrue(job.isCancelled)
    }

    /** The SDK's Cancelled, in a cancelled coroutine, is a cancellation (structured concurrency holds); otherwise it stays a local fault. */
    @Test fun theSdksCancelledIsACancellationOnlyWhenTheCoroutineWasCancelled() = runBlocking {
        val notCancelled = runCatching { NearSdkVerifiers.interruptible<Unit> { throw VerifierException.Cancelled() } }.exceptionOrNull()
        assertTrue("$notCancelled", notCancelled is VerifierException.Cancelled && NearSdkVerifiers.isLocalFault(notCancelled))
        val cancelled = async(Dispatchers.IO) {
            val me = coroutineContext[kotlinx.coroutines.Job]!!
            NearSdkVerifiers.interruptible<Unit> { me.cancel(); throw VerifierException.Cancelled() }
        }
        val e = runCatching { cancelled.await() }.exceptionOrNull()
        assertTrue("$e", e is CancellationException)
        assertTrue(cancelled.isCancelled)
    }
}
