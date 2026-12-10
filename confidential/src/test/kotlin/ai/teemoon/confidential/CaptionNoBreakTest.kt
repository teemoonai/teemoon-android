// ports: teemoonTests/CaptionNoBreakTests.swift (iOS v1.2.0; fix/kit-ink-rows; green at 990416cb, release/1.1.2 99a4ed54)
package ai.teemoon.confidential

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** "end-to-end" never breaks across the pill's two caption lines (pm 2026-12-05: U+2011, same visible text). */
class CaptionNoBreakTest {
    @Test fun theDrawnCaptionKeepsEndToEndWhole() {
        val drawn = TrustVerdict.drawn("not end-to-end encrypted")
        assertEquals("not end‑to‑end encrypted", drawn)
        assertFalse(drawn.contains("end-to"))
    }

    @Test fun everyChipCaptionKeepsEndToEndWhole() {
        for (mode in TrustChipMode.entries) for (state in AttestationState.entries) for (sealed in listOf(false, true)) {
            val drawn = TrustVerdict.drawn(TrustVerdict.chipCaption(mode, state, sealed))
            assertFalse(drawn, drawn.contains("-to-") || drawn.contains("end-to") || drawn.contains("to-end"))
        }
    }

    /** Only the hyphens of "end-to-end" change: every other character of every caption is drawn as it is. */
    @Test fun nothingElseChanges() {
        for (mode in TrustChipMode.entries) for (state in AttestationState.entries) for (sealed in listOf(false, true)) {
            val caption = TrustVerdict.chipCaption(mode, state, sealed)
            assertEquals(caption, TrustVerdict.drawn(caption).replace('‑', '-'))
        }
    }
}
