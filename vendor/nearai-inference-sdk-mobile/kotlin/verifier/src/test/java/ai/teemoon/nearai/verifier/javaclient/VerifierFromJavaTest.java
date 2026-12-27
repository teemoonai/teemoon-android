package ai.teemoon.nearai.verifier.javaclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ai.teemoon.nearai.verifier.SelfTestVector;
import ai.teemoon.nearai.verifier.TcbPolicy;
import ai.teemoon.nearai.verifier.TcbStatus;
import ai.teemoon.nearai.verifier.VerifierModule;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SelfTestVectorsFromJavaTest {
    @Test
    void theSelfTestVectorsCannotBeSwappedOrDropped() {
        for (VerifierModule module : VerifierModule.values()) {
            List<SelfTestVector> vectors = module.getSelfTest();
            assertEquals(module == VerifierModule.SNP_TDX_VERIFIER ? 4 : 2, vectors.size(), module.name());
            List<SelfTestVector> before = List.copyOf(vectors);
            SelfTestVector accept = vectors.get(0);
            SelfTestVector refusal = vectors.get(1);
            try {
                assertThrows(UnsupportedOperationException.class, () -> vectors.set(1, accept), module.name());
                assertThrows(UnsupportedOperationException.class, () -> Collections.swap(vectors, 0, 1), module.name());
                assertThrows(UnsupportedOperationException.class, () -> vectors.remove(1), module.name());
                assertThrows(UnsupportedOperationException.class, vectors::clear, module.name());
            } finally {
                try {
                    vectors.set(0, accept);
                    vectors.set(1, refusal);
                } catch (UnsupportedOperationException expected) {
                }
            }
            assertEquals(before, module.getSelfTest(), module.name());
            assertNotEquals(accept.getReplySha256(), refusal.getReplySha256(), module.name());
        }
    }
}

class TcbPolicyFromJavaTest {
    private static final List<TcbStatus> UPSTREAM_DEFAULT = TcbStatus.listOf("UpToDate", "OutOfDate", "TDRelaunchAdvised");
    private static final TcbStatus REVOKED = TcbStatus.listOf("Revoked").get(0);

    @Test
    void defaultStatusesCannotBeChanged() {
        List<TcbStatus> defaults = TcbPolicy.DEFAULT_ACCEPTED_STATUSES;
        assertThrows(UnsupportedOperationException.class, () -> defaults.set(0, REVOKED));
        assertThrows(UnsupportedOperationException.class, () -> defaults.add(REVOKED));
        assertThrows(UnsupportedOperationException.class, () -> defaults.remove(0));
        assertThrows(UnsupportedOperationException.class, defaults::clear);
        assertEquals(UPSTREAM_DEFAULT, TcbPolicy.DEFAULT_ACCEPTED_STATUSES);
        assertEquals(UPSTREAM_DEFAULT, new TcbPolicy().getAcceptedStatuses());
    }

    @Test
    void knownStatusesCannotBeChanged() {
        Set<TcbStatus> known = TcbPolicy.KNOWN_STATUSES;
        assertThrows(UnsupportedOperationException.class, () -> known.add(TcbStatus.listOf("Bogus").get(0)));
        assertThrows(UnsupportedOperationException.class, () -> known.remove(REVOKED));
        assertThrows(UnsupportedOperationException.class, known::clear);
        assertEquals(10, TcbPolicy.KNOWN_STATUSES.size());
    }

    @Test
    void aPolicyKeepsACopyOfTheCallersList() {
        List<TcbStatus> mine = new ArrayList<>(TcbStatus.listOf("UpToDate"));
        TcbPolicy policy = new TcbPolicy(mine);
        mine.add(REVOKED);
        mine.set(0, TcbStatus.listOf("OutOfDate").get(0));
        assertEquals(TcbStatus.listOf("UpToDate"), policy.getAcceptedStatuses());
        assertEquals("UpToDate", policy.getAcceptedStatuses().get(0).toString());
        assertThrows(UnsupportedOperationException.class, () -> policy.getAcceptedStatuses().add(REVOKED));
        assertEquals(TcbStatus.listOf("UpToDate"), policy.getAcceptedStatuses());
    }
}
