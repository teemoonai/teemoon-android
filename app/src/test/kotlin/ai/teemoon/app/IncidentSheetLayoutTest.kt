// android leads (1.1.2 incident sheet): the picked variant B's gaps and sizes (throwaway/112-incident-variants 8ed2fbe2, the maintainer's pick
// 2026-11-27, the planning notes), pinned as TrustUi112LayoutTest pins the trust UI's. A change is a design change.
package ai.teemoon.app

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class IncidentSheetLayoutTest {
    private val l = IncidentSheetLayout

    @Test fun theSheet() {
        // the corners and the grabber are IosSheet's since 2026-12-09 (match iOS); they were 28 and 36×4 here
        assertEquals(24.dp, l.PAD_H); assertEquals(10.dp, l.PAD_TOP); assertEquals(28.dp, l.PAD_BOTTOM)
        assertEquals(14.dp, l.GAP); assertEquals(28.dp, l.GLYPH)
        assertEquals(48.dp, l.BUTTON_MIN_H); assertEquals(4.dp, l.BUTTONS_EXTRA_TOP); assertEquals(0.45f, l.SCRIM_ALPHA)
    }
}
