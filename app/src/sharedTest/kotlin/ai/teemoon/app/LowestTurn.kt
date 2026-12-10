// The lowest turn bubble on screen, from the semantics of the transcript's rows. One copy, shared by the device smoke tour
// (SmokeTourTest.lastBubbleClear) and the jump jank test (JumpCharacterJankTest.assertLandedAtTheEnd), and held on the JVM
// by LowestTurnTest. Pure over Compose's geometry Rect: no semantics or layout types.
package ai.teemoon.app

import androidx.compose.ui.geometry.Rect

object LowestTurn {
    /** One chat.turn.reply / chat.turn.user node as read: its bounds in the root (clipped) and whether it is placed. */
    data class Read(val bounds: Rect, val placed: Boolean)

    /**
     * The read with the largest bottom among those placed and shown inside the [transcript]'s visible box, or null when none
     * is. With the keyboard scrolling the LazyColumn, a row composed and measured ahead of time but not yet placed reads as
     * (0, 0) clipped to the whole list (0..2410 on the Pixel): a "bubble" under the composer that no frame shows (mochi light
     * d0199b5e, slowSloth light 69834c77, the last reply ~150 px above the composer). So: placed only, inside the transcript
     * (1 px slack), and never the list's whole box. [transcript] null (no transcript on screen) checks placement only.
     */
    fun of(turns: List<Read>, transcript: Rect?, slack: Float = 1f): Rect? =
        turns.filter { it.placed }.map { it.bounds }.filter { it.width > 0f && it.height > 0f }
            .filter { r -> transcript == null || (inside(r, transcript, slack) && !same(r, transcript, slack)) }
            .maxByOrNull { it.bottom }

    private fun inside(r: Rect, t: Rect, s: Float) = r.left >= t.left - s && r.top >= t.top - s && r.right <= t.right + s && r.bottom <= t.bottom + s
    private fun same(r: Rect, t: Rect, s: Float) =
        kotlin.math.abs(r.left - t.left) <= s && kotlin.math.abs(r.top - t.top) <= s && kotlin.math.abs(r.right - t.right) <= s && kotlin.math.abs(r.bottom - t.bottom) <= s
}
