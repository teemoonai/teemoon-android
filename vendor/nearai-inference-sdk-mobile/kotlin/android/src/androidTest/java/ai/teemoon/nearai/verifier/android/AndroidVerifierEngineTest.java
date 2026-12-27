package ai.teemoon.nearai.verifier.android;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import ai.teemoon.nearai.verifier.DcapVerifier;
import ai.teemoon.nearai.verifier.EngineUnavailableReason;
import ai.teemoon.nearai.verifier.SnpTdxVerifier;
import ai.teemoon.nearai.verifier.VerifierEngine;
import ai.teemoon.nearai.verifier.VerifierException;
import ai.teemoon.nearai.verifier.VerifierLimits;
import android.content.Context;
import android.os.SystemClock;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public class AndroidVerifierEngineTest {
    private static VerifierEngine engine() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        return AndroidVerifierEngine.create(context);
    }

    private static void failTyped(VerifierException.EngineUnavailable e) {
        EngineUnavailableReason reason = e.getReason();
        assertNotNull(reason);
        String which = e.getDetailCode() == null ? "" : ", " + e.getDetailCode().getCode();
        fail("this device's WebView cannot run the engine (" + reason.getCode() + which + ", WebView major " + e.getWebViewMajor()
                + ", floor " + e.getMinWebViewMajor() + "): " + e.getDetail());
    }

    @Test
    public void theProcessHasOneEngine() {
        assertSame(engine(), engine());
    }

    @Test
    public void thisDevicesEngineReproducesEverySelfTestVector() {
        assertEquals(6, ai.teemoon.nearai.testing.EngineSelfTest.assertReproduced(engine()).size());
    }

    @Test
    public void bothModulesAnswerOnThisDevicesWebView() throws Exception {
        VerifierEngine engine = engine();
        try {
            try {
                new SnpTdxVerifier(engine).prepare("ff");
                fail("a one-byte attestation was prepared");
            } catch (VerifierException.Rejected refused) {
                assertEquals("unsupported dstack attestation encoding", refused.getMessage());
            }
            try {
                new DcapVerifier(engine).parseQuote(new byte[] {(byte) 0xff});
                fail("a one-byte quote was parsed");
            } catch (VerifierException.Rejected refused) {
                assertTrue(refused.getMessage(), refused.getMessage().length() > 0);
            }
        } catch (VerifierException.EngineUnavailable unavailable) {
            failTyped(unavailable);
        }
    }

    private static String onMainThread(SnpTdxVerifier verifier) {
        AtomicReference<String> outcome = new AtomicReference<>("nothing");
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            try {
                verifier.prepare("ff");
                outcome.set("prepared a one-byte attestation");
            } catch (VerifierException.Rejected refused) {
                outcome.set("answered");
            } catch (VerifierException.CalledOnMainThread refused) {
                outcome.set("refused the main thread");
            } catch (VerifierException other) {
                outcome.set(other.toString());
            }
        });
        return outcome.get();
    }

    @Test
    public void aCallThatMustBuildIsRefusedOnTheMainThread() throws Exception {
        VerifierEngine engine = engine();
        long started = SystemClock.elapsedRealtime();
        assertEquals("refused the main thread", onMainThread(new SnpTdxVerifier(engine, VerifierLimits.CEILING)));
        assertTrue("the refusal took " + (SystemClock.elapsedRealtime() - started) + " ms", SystemClock.elapsedRealtime() - started < 2_000);
    }

    @Test
    public void afterAWarmUpStartedOnTheMainThreadACallThereIsAnswered() throws Exception {
        VerifierEngine engine = engine();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (int i = 0; i < 20; i++) engine.warmUp();
        });
        SnpTdxVerifier verifier = new SnpTdxVerifier(engine);
        String outcome = "nothing";
        long giveUp = SystemClock.elapsedRealtime() + 150_000;
        while (SystemClock.elapsedRealtime() < giveUp) {
            outcome = onMainThread(verifier);
            if (!outcome.equals("refused the main thread")) break;
            Thread.sleep(200);
        }
        if (!outcome.equals("answered")) {
            try {
                verifier.prepare("ff");
            } catch (VerifierException.EngineUnavailable unavailable) {
                failTyped(unavailable);
            } catch (VerifierException.Rejected answeredNow) {
                fail("the main thread saw '" + outcome + "' although a worker thread is answered");
            }
        }
        assertEquals("answered", outcome);
    }

    @Test
    public void aSecondCallReusesTheIsolateAndStillAnswers() throws Exception {
        VerifierEngine engine = engine();
        SnpTdxVerifier verifier = new SnpTdxVerifier(engine);
        try {
            for (int i = 0; i < 3; i++) {
                try {
                    verifier.prepare("ff");
                    fail("a one-byte attestation was prepared");
                } catch (VerifierException.Rejected refused) {
                    assertEquals("unsupported dstack attestation encoding", refused.getMessage());
                }
            }
        } catch (VerifierException.EngineUnavailable unavailable) {
            failTyped(unavailable);
        }
    }
}
