package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 1.1.1 audit B19: the screenshot tests' seams (LocalTranscriptChrome and its two checks in ChatScreen, LocalMoonDate in
 * DesignKit, ThreadsScreen's initialHits) read through [screenshotSeam]. In a release build it is null whatever was
 * supplied, so the seam cannot change a frame and the chrome checks, which only run on a pinned value, cannot throw.
 */
class ScreenshotSeamTest {
    @Test fun aReleaseBuildIgnoresTheSeam() {
        assertNull(screenshotSeam(TranscriptChromePx(title = 44, inset = 108), debug = false))
        assertNull(screenshotSeam(java.time.LocalDate.of(2026, 11, 14), debug = false))
        assertNull(screenshotSeam(listOf("hit"), debug = false))
    }

    /** Paparazzi runs the debug variant: there the seam is what the test supplied, so every golden is unchanged. */
    @Test fun aDebugBuildPassesTheSeamThrough() {
        val pin = TranscriptChromePx(title = 44, inset = 108)
        assertEquals(pin, screenshotSeam(pin, debug = true))
        assertNull(screenshotSeam<TranscriptChromePx>(null, debug = true))
    }
}
