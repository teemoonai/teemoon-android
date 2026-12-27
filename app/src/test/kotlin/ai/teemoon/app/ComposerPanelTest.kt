// spec: teemoon-ios docs/COMPOSER_PANEL.md (iOS, not in its public tree; the maintainer 2026-11-12, "One panel, in 1.1.0")
package ai.teemoon.app

import ai.teemoon.app.ComposerPanel.Item
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One rounded panel holds everything: the photos strip, the image / over-limit note, the text, and one bottom row —
 * "+" · where chip · web chip … send/stop. Nothing floats beside or above it.
 */
class ComposerPanelTest {
    @Test fun theBottomRowIsPlusWhereWebThenSend() {
        assertEquals(listOf(Item.ATTACH, Item.WHERE, Item.WEB, Item.SEND), ComposerPanel.bottomRow(modelTakesTools = true))
    }

    /** New on both apps: the web chip hides when the selected model can't take tools, and the row closes the gap. */
    @Test fun theWebChipHidesForAModelThatCantTakeTools() {
        assertEquals(listOf(Item.ATTACH, Item.WHERE, Item.SEND), ComposerPanel.bottomRow(modelTakesTools = false))
    }

    /** The text grows to 6 lines then scrolls; 4 at accessibility sizes, where the chips turn icon-only. */
    @Test fun sixLinesThenItScrollsFourAtAccessibilitySizes() {
        assertEquals(6, ComposerPanel.maxLines(fontScale = 1.0f))
        assertEquals(6, ComposerPanel.maxLines(fontScale = 1.3f))
        assertEquals(4, ComposerPanel.maxLines(fontScale = 2.0f))
        assertFalse(ComposerPanel.iconOnlyChips(fontScale = 1.3f))
        assertTrue(ComposerPanel.iconOnlyChips(fontScale = 2.0f))
    }

    /** TalkBack: the strip's thumbnails (each with its x) first, then the text, "+", where, web, send (or stop). */
    @Test fun talkBackReadsTextPlusWhereWebSend() {
        assertEquals(listOf(Item.STRIP, Item.TEXT, Item.ATTACH, Item.WHERE, Item.WEB, Item.SEND), ComposerPanel.readingOrder)
        assertTrue(ComposerPanel.readingOrder.zipWithNext().all { (a, b) -> ComposerPanel.traversal(a) < ComposerPanel.traversal(b) })
    }

    // ── light (Lift, 1.1.2 round 2b NOTES.md "Production work"): the where chip reads `model · place` ────────────────

    /**
     * The web chip keeps iOS's magnifier and "web" in light as in dark (the maintainer 2026-11-25: not round 2b's globe alone); it
     * drops the word only at accessibility sizes and beside a where-chip status. The place gives way instead.
     */
    @Test fun theWebChipKeepsItsWordExceptAtAccessibilitySizesOrBesideAStatus() {
        fun needs(none: Boolean = false, down: Boolean = false, parked: Boolean = false, landed: Boolean = false) = ComposerPanel.whereNeeds(none, down, parked, landed)
        assertEquals("a model that answers: the web chip stays at every width", 0, needs())
        for (n in listOf(needs(none = true), needs(down = true), needs(landed = true))) assertEquals("whole on a 320 dp phone, beside the web chip from 360", 360, n)
        assertEquals("why it waits is longer", 400, needs(down = true, parked = true))
        assertFalse(ComposerPanel.webIconOnly(fontScale = 1.0f, whereStatus = false))
        assertFalse(ComposerPanel.webIconOnly(fontScale = 1.3f, whereStatus = false))
        assertTrue(ComposerPanel.webIconOnly(fontScale = 1.0f, whereStatus = true))
        assertTrue(ComposerPanel.webIconOnly(fontScale = 2.0f, whereStatus = false))
    }

    // widths in px: model 90 ("qwen3:14b"), its floor 40 ("qwen…"), place 60 ("· studio")
    private fun fit(available: Int, model: Int = 90, place: Int = 60) = ComposerPanel.fitNameAndPlace(available, model, modelFloor = 40, place = place)

    @Test fun bothWholeWhenTheyFit() = assertEquals(ComposerPanel.NameFit(90, 60), fit(200))

    /**
     * Short of room for the whole place, the place goes with its " · ", never cut (2026-12-01: "gemma 4 e2b · on thi…"
     * must never appear); the model keeps its whole name while it fits alone.
     */
    @Test fun aPlaceThatDoesNotFitWholeIsDropped() {
        assertEquals(ComposerPanel.NameFit(90, 60), fit(150))
        assertEquals(ComposerPanel.NameFit(90, 0), fit(149))
        assertEquals(ComposerPanel.NameFit(90, 0), fit(130))
        assertEquals(ComposerPanel.NameFit(90, 0), fit(110))
    }

    /** With the place gone, the model shortens — never below its floor of 4 characters and an ellipsis. */
    @Test fun thenTheModelShortensToItsFloorAndNoFurther() {
        assertEquals(ComposerPanel.NameFit(70, 0), fit(70))
        assertEquals(ComposerPanel.NameFit(40, 0), fit(20))
        assertEquals(ComposerPanel.NameFit(40, 0), fit(-5))
    }

    /** A model shorter than its floor is drawn at its own width, not padded out to the floor. */
    @Test fun aShortModelIsNotPaddedToTheFloor() = assertEquals(ComposerPanel.NameFit(24, 0), fit(10, model = 24))

    /** No place (a status replaces it): the model alone, by the same floor. */
    @Test fun noPlaceIsTheModelAlone() {
        assertEquals(ComposerPanel.NameFit(90, 0), fit(200, place = 0))
        assertEquals(ComposerPanel.NameFit(50, 0), fit(50, place = 0))
    }

    /** At accessibility sizes the chip is the glyph alone: the words, and so this rule, are not drawn. */
    @Test fun atAccessibilitySizesTheChipIsTheGlyphAlone() = assertTrue(ComposerPanel.iconOnlyChips(fontScale = ComposerPanel.ACCESSIBILITY_SCALE))

    /**
     * Light's chip name is cut tight: no space before the ellipsis (design review of 1.1.2 light: "gemma …"), never fewer
     * than 4 characters. Widths here are characters, as in a monospace face.
     */
    @Test fun theChipNameIsCutTightAndKeepsFourCharacters() {
        fun cut(text: String, cells: Int) = ComposerPanel.tightCut(text) { it.length <= cells }
        assertEquals("gemma 4 e4b", cut("gemma 4 e4b", 11))
        assertEquals("gemma…", cut("gemma 4 e4b", 7))
        assertEquals("gemma 4…", cut("gemma 4 e4b", 8))
        assertEquals("qwen…", cut("qwen3:14b", 3))
    }
}
