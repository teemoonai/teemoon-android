package ai.teemoon.app

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The smoke tour's "last bubble under the composer" failures (mochi light d0199b5e, slowSloth light 69834c77): with the
 * keyboard scrolling the LazyColumn, a row composed and measured ahead but not placed read as (0, 0) clipped to the whole
 * list (0..2410), a "bubble" under the composer. The frames showed the last reply ~150 px above it.
 */
class LowestTurnTest {
    private val list = Rect(0f, 0f, 1080f, 2410f)

    @Test fun aRowMeasuredAheadButNotPlacedIsIgnored() {
        val shown = Rect(40f, 1500f, 1040f, 1900f)
        val ahead = LowestTurn.Read(Rect(0f, 0f, 1080f, 2410f), placed = false)
        assertEquals(shown, LowestTurn.of(listOf(LowestTurn.Read(shown, true), ahead), list))
    }

    @Test fun aPlacedRectAsBigAsTheWholeListIsNotABubble() {
        val shown = Rect(40f, 1500f, 1040f, 1900f)
        assertEquals(shown, LowestTurn.of(listOf(LowestTurn.Read(shown, true), LowestTurn.Read(list, true)), list))
    }

    @Test fun aRectOutsideTheTranscriptIsIgnored() {
        val shown = Rect(40f, 1500f, 1040f, 1900f)
        val off = Rect(40f, 2300f, 1040f, 2600f)
        assertEquals(shown, LowestTurn.of(listOf(LowestTurn.Read(shown, true), LowestTurn.Read(off, true)), list))
    }

    @Test fun theLowestPlacedBubbleIsKept() {
        val a = Rect(40f, 200f, 1040f, 900f); val b = Rect(300f, 1000f, 1040f, 1400f)
        assertEquals(b, LowestTurn.of(listOf(LowestTurn.Read(a, true), LowestTurn.Read(b, true), LowestTurn.Read(Rect(0f, 0f, 0f, 0f), true)), list))
    }

    @Test fun aBubbleUnderTheComposerIsStillReported() {
        // the check must keep its teeth: a placed bubble whose bottom reaches into the composer's band is the lowest one
        val low = Rect(40f, 1800f, 1040f, 2250f)
        assertEquals(low, LowestTurn.of(listOf(LowestTurn.Read(Rect(40f, 900f, 1040f, 1700f), true), LowestTurn.Read(low, true)), list))
    }

    @Test fun noPlacedBubbleIsNull() {
        assertNull(LowestTurn.of(listOf(LowestTurn.Read(list, false)), list))
    }
}
