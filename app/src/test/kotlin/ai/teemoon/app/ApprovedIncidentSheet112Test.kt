// android leads; iOS ports from this commit (1.1.2 incident sheet strings)
package ai.teemoon.app

import ai.teemoon.chat.IncidentExposureCopy
import ai.teemoon.confidential.IncidentNoticeCopy
import ai.teemoon.confidential.IncidentSheetCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one-time incident sheet's wording, word for word: approved by the maintainer 2026-11-27 in review ("Approve"),
 * the planning notes. The rest of the sheet reuses strings approved before. A change here is a new go.
 */
class ApprovedIncidentSheet112Test {
    @Test fun theNewStrings() {
        assertEquals("near.ai had a security incident, 6–8 nov", IncidentSheetCopy.title("6–8 nov"))
        assertEquals("near.ai has a security incident that began 6 nov", IncidentSheetCopy.titleOpen("6 nov"))
        assertEquals("got it", IncidentSheetCopy.GOT_IT)
    }

    /** iOS: the title broke after the en dash. Drawn, the dates are one unit; the pinned bytes stay the copy's. */
    @Test fun theDatesNeverBreakAcrossLines() {
        val drawn = IncidentSheetCopy.drawn(IncidentSheetCopy.title("6\u20138 nov"))
        assertTrue(drawn, drawn.endsWith("6\u2013\u20608\u00A0nov"))
        assertEquals("near.ai had a security incident, 6\u20138 nov", drawn.replace("\u2060", "").replace('\u00A0', ' '))
        assertTrue(IncidentSheetCopy.drawn(IncidentSheetCopy.titleOpen("6 nov")).endsWith("began 6\u00A0nov"))
    }

    @Test fun theReusedStrings() {
        assertEquals("what happened", IncidentExposureCopy.DIVIDER_LINK)
        assertEquals("show chats that may have been exposed", IncidentNoticeCopy.SHOW_AFFECTED)
    }
}
