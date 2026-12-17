// android-only: TranscriptEndGrowth, the re-follow when the last row (the reply and its developer card) grows after the turn's
// pin has rested (FollowDebugCardTest drives it on the screen).
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptEndGrowthTest {
    private val atEnd = TranscriptEndGrowth.Frame(index = 3, size = 900, overflow = 0, room = 1800)

    @Test fun aRowThatGrowsUnderAReaderAtTheEndIsFollowedByItsGrowth() =
        assertEquals(120, TranscriptEndGrowth.scrollBy(atEnd, atEnd.copy(size = 1020, overflow = 120), free = true, density = px))

    @Test fun inTheAnchorBandOnlyWhatRunsPastTheRoomIsFollowed() =
        assertEquals(30, TranscriptEndGrowth.scrollBy(atEnd.copy(overflow = -90), atEnd.copy(size = 1020, overflow = 30), free = true, density = px))

    @Test fun growthInsideTheRoomMovesNothing() =
        assertEquals(0, TranscriptEndGrowth.scrollBy(atEnd.copy(overflow = -200), atEnd.copy(size = 1020, overflow = -80), free = true, density = px))

    @Test fun aReaderScrolledUpIsNeverMoved() =
        assertEquals(0, TranscriptEndGrowth.scrollBy(atEnd.copy(overflow = 400), atEnd.copy(size = 1020, overflow = 520), free = true, density = px))

    @Test fun notWhileTheFollowIsNotFree() =
        assertEquals(0, TranscriptEndGrowth.scrollBy(atEnd, atEnd.copy(size = 1020, overflow = 120), free = false, density = px))

    @Test fun aNewLastRowOrAChangedRoomIsSomeoneElsesRule() {
        assertEquals(0, TranscriptEndGrowth.scrollBy(atEnd, atEnd.copy(index = 4, size = 1020, overflow = 120), free = true, density = px))
        assertEquals(0, TranscriptEndGrowth.scrollBy(atEnd, atEnd.copy(size = 1020, overflow = 120, room = 1500), free = true, density = px))
    }

    @Test fun aShrinkingRowIsNotFollowed() =
        assertEquals(0, TranscriptEndGrowth.scrollBy(atEnd.copy(overflow = 0), atEnd.copy(size = 800, overflow = 5), free = true, density = px))

    // iOS (fix/late-card-follow, TranscriptCollectionView.swift): "at the end" is the follow's own band, distanceFromEnd
    // under the 50 pt interruption threshold, and the grown tail is re-pinned to the TRUE end. At 2.625 px a dp (the Pixel 10 Pro)
    // the band is 131.25 px.
    private val px = 2.625

    @Test fun aReader30dpAboveTheEndIsRepinnedToTheTrueEnd() {
        val above = (30 * px).toInt()
        assertEquals(above + 120, TranscriptEndGrowth.scrollBy(atEnd.copy(overflow = above), atEnd.copy(size = 1020, overflow = above + 120), free = true, density = px))
    }

    @Test fun aReader60dpAboveTheEndKeepsTheirOffset() {
        val above = (60 * px).toInt()
        assertEquals(0, TranscriptEndGrowth.scrollBy(atEnd.copy(overflow = above), atEnd.copy(size = 1020, overflow = above + 120), free = true, density = px))
    }

    // backlog #59 (iOS, the maintainer 2026-12-13): developer mode off after the turn. The card leaves the row; the list clamps to its own
    // end, 16 dp of item gap past the row (42 px at 2.625), and the reader at the end is put back on the row's bottom.
    @Test fun aRowThatShrinksUnderAReaderAtTheEndIsPutBackOnItsBottom() =
        assertEquals(-42, TranscriptEndGrowth.scrollBy(atEnd, atEnd.copy(size = 600, overflow = -42), free = true, density = px, trailing = 42))

    @Test fun aShrinkNeverScrollsBackPastWhatTheListHoldsAfterTheRow() =
        assertEquals(-42, TranscriptEndGrowth.scrollBy(atEnd, atEnd.copy(size = 600, overflow = -300), free = true, density = px, trailing = 42))

    @Test fun aShrinkInTheAnchorBandIsTheReservesNotThisRule() =
        assertEquals(0, TranscriptEndGrowth.scrollBy(atEnd.copy(overflow = -400), atEnd.copy(size = 600, overflow = -700), free = true, density = px, trailing = 742))

    @Test fun aShrinkUnderAReaderScrolledUpOrANotFreeFollowMovesNothing() {
        assertEquals(0, TranscriptEndGrowth.scrollBy(atEnd.copy(overflow = 400), atEnd.copy(size = 600, overflow = -42), free = true, density = px, trailing = 42))
        assertEquals(0, TranscriptEndGrowth.scrollBy(atEnd, atEnd.copy(size = 600, overflow = -42), free = false, density = px, trailing = 42))
    }

    @Test fun theBandIsTheFollowsInterruptionThreshold() =
        assertEquals(TranscriptFollow.INTERRUPTION_THRESHOLD * px, TranscriptEndGrowth.atEndPx(px), 1e-9)
}
