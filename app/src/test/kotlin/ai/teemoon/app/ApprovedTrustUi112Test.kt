// android leads; iOS ports from this commit (1.1.2 trust UI strings)
package ai.teemoon.app

import ai.teemoon.chat.ExposureFilterCopy
import ai.teemoon.chat.IncidentExposureCopy
import ai.teemoon.confidential.EverydayPointerCopy
import ai.teemoon.confidential.IncidentNoticeCopy
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 1.1.2 trust UI final wording: approved by the maintainer 2026-11-27, typed in the android session ("go on the strings, orange for both"),
 * on review entry trust-ui-strings-112 with his edits. 2A's expert-view strings (ExpertViewCopy, NearChecksCopy) left with 2A's layout on 2026-11-28 (private notes): they were new labels for that layout, never replacements of 1.1.1 strings, audit's
 * two copy nits (CONFIG_LINE, the delete message) and the open-incident version 2 lines (iOS). A change here is a new go.
 */
class ApprovedTrustUi112Test {
    @Test fun everydayPointer() {
        assertEquals("what runs inside the enclave", EverydayPointerCopy.TITLE)
        assertEquals("the running code and teemoon's reviews of it are in expert view. they don't change who holds the key.", EverydayPointerCopy.DETAIL)
    }

    @Test fun incidentNotice() {
        assertEquals("near.ai incident, 6–8 november", IncidentNoticeCopy.title("6–8 november"))
        assertEquals("near.ai incident, since 6 november", IncidentNoticeCopy.titleOpen("6 november"))
        assertEquals("incidents", IncidentNoticeCopy.EXPERT_SECTION)
        assertEquals("show chats that may have been exposed", IncidentNoticeCopy.SHOW_AFFECTED)
    }

    @Test fun exposureFilter() {
        assertEquals("all", ExposureFilterCopy.ALL)
        assertEquals("delete these chats", ExposureFilterCopy.DELETE_THESE)
        assertEquals("delete 1 chat?", ExposureFilterCopy.deleteTitle(1))
        assertEquals("delete 3 chats?", ExposureFilterCopy.deleteTitle(3))
        assertEquals("this chat is removed from this phone. it can't be undone. this doesn't delete any copy near.ai kept.", ExposureFilterCopy.deleteMessage(1))
        assertEquals("these 3 chats are removed from this phone. it can't be undone. this doesn't delete any copy near.ai kept.", ExposureFilterCopy.deleteMessage(3))
        assertEquals("cancel", ExposureFilterCopy.CANCEL)
        assertEquals("delete", ExposureFilterCopy.DELETE)
    }

    @Test fun openIncidentExposure() {
        assertEquals(
            "encrypted near.ai messages sent since the incident began on 6 november. it isn't over, so new near.ai messages may be seen too. teemoon can't tell which unencrypted near.ai messages were sent, so other chats may also have been seen.",
            IncidentExposureCopy.openQualifier("6 november"))
        assertEquals("messages above may have been seen during the near.ai incident that began 6 november and isn't over", IncidentExposureCopy.openDivider("6 november"))
        assertEquals("no encrypted near.ai messages since 6 november, when the incident began. that doesn't mean nothing else was seen.", IncidentExposureCopy.openEmptyState("6 november"))
    }

    /**
     * The exposure filter's empty state (a closed incident): the maintainer in pm, 2026-11-28, "Reword now" on audit's LOW (the old line
     * can be false after a Think Harder re-ask, or a send while near.ai's proof was loading). private notes.
     */
    @Test fun exposureEmptyStateSaysWhatTeemoonFound() {
        assertEquals("teemoon found no encrypted near.ai messages from 6\u20138 nov. that doesn't mean nothing else was seen.",
            ai.teemoon.chat.IncidentExposureCopy.emptyState("6\u20138 nov"))
    }
}
