package ai.teemoon.app

// android-only: Data Saver vs iOS's per-network Low Data Mode (NetworkPathObserver.dataSaverConstrains).

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkPathObserverTest {
    @Test fun dataSaverDoesNotConstrainUnmeteredWifi() {
        assertFalse("Data Saver on, home wi-fi: Android restricts nothing here, and neither may the download gate",
            NetworkPathObserver.dataSaverConstrains(dataSaverOn = true, metered = false))
    }
    @Test fun dataSaverConstrainsAMeteredPath() {
        assertTrue(NetworkPathObserver.dataSaverConstrains(dataSaverOn = true, metered = true))
        assertFalse(NetworkPathObserver.dataSaverConstrains(dataSaverOn = false, metered = true))
    }

    /** A return is a validation false → true edge (a DNS outage on wi-fi keeps the network and drops only VALIDATED; device review 2026-11-27). */
    @Test fun aReturnIsCountedOnceOnTheValidatedEdge() {
        val path = NetworkPathObserver.simulating(satisfied = true)
        path.noteValidated(true); org.junit.Assert.assertEquals("already validated: no return", 0L, path.returns.value)
        path.noteValidated(false); path.noteValidated(false); org.junit.Assert.assertEquals(0L, path.returns.value)
        path.noteValidated(true); org.junit.Assert.assertEquals(1L, path.returns.value)
        path.noteValidated(true); org.junit.Assert.assertEquals("no second return without a drop", 1L, path.returns.value)
    }
}
