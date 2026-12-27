package ai.teemoon.nearai.conformance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;
import static org.junit.Assume.assumeTrue;

import ai.teemoon.nearai.UrlConnectionTransport;
import ai.teemoon.nearai.testing.ResumingTransport;
import ai.teemoon.nearai.testing.TestCertificate;
import ai.teemoon.nearai.testing.TransportConformance;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public class UrlConnectionTransportConformanceTest {
    private static TestCertificate load(String name) throws Exception {
        try (InputStream in = InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("conformance/" + name + ".p12")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int n;
            while ((n = in.read(buffer)) >= 0) out.write(buffer, 0, n);
            return TestCertificate.load(out.toByteArray(), name);
        }
    }

    @Test
    public void passesTransportConformance() throws Exception {
        List<TransportConformance.Result> results = TransportConformance.run(load("a"), load("b"), load("c"), roots ->
            roots.isEmpty() ? new UrlConnectionTransport() : new UrlConnectionTransport(TestCertificate.trustRoots(roots.toArray(new TestCertificate[0]))));
        List<String> failed = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (TransportConformance.Result result : results) {
            System.out.println("conformance: " + result);
            if (result.getSkipped()) skipped.add(result.toString());
            else if (!result.getPassed()) failed.add(result.toString());
        }
        assertEquals(TransportConformance.CASES.size(), results.size());
        assertTrue(String.join("\n", failed), failed.isEmpty());
        assumeTrue(String.join("\n", skipped), skipped.isEmpty());
    }

    @Test
    public void aTransportThatResumesSessionsFailsTheResumptionCase() throws Exception {
        List<TransportConformance.Result> results = TransportConformance.run(load("a"), load("b"), load("c"),
            Collections.singletonList("pin_survives_session_resumption"), roots -> new ResumingTransport(roots));
        assertEquals(1, results.size());
        TransportConformance.Result result = results.get(0);
        System.out.println("conformance (resuming control): " + result);
        assertFalse("a transport that resumes sessions passed pin_survives_session_resumption, so the case proves nothing on this device",
            result.getPassed());
        assumeFalse(result.getDetail(), result.getSkipped());
        assertTrue(result.getDetail(), result.getDetail().contains("after the key switch received") || result.getDetail().contains("got success"));
    }
}
