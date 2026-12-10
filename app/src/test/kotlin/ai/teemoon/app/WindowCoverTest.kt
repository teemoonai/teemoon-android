package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The smoke tour's cover checks (WindowCover): a popup over a sheet's text is named, never read as the text's ground. */
class WindowCoverTest {
    // the failing shot's geometry (napCat light, 4326ad3a, 1080 x 2410): "recently used" under the reply's copy menu
    private val copyMenu = ScreenBox(58, 1680, 712, 1810)
    private val recentlyUsed = ScreenBox(104, 1640, 330, 1700)

    @Test fun aTextUnderAPopupIsCovered() = assertEquals(copyMenu, WindowCover.coverOf(recentlyUsed, listOf(copyMenu)))

    @Test fun aTextClearOfEveryPopupIsNot() {
        assertNull(WindowCover.coverOf(ScreenBox(104, 1000, 330, 1060), listOf(copyMenu)))
        // edges that only touch do not cover ([left, right) boxes)
        assertNull(WindowCover.coverOf(ScreenBox(104, 1620, 330, 1680), listOf(copyMenu)))
        assertNull(WindowCover.coverOf(recentlyUsed, emptyList()))
        // a popup with no area (still measuring, or closed) covers nothing
        assertNull(WindowCover.coverOf(recentlyUsed, listOf(ScreenBox(58, 1680, 58, 1810))))
    }

    @Test fun anOpenPopupIsNamedWithItsText() {
        assertEquals("a popup is open over where-sheet: copy", WindowCover.strayPopup("where-sheet", listOf(listOf("copy"))))
        assertEquals("a popup is open over where-sheet: think harder, copy | (no text)",
            WindowCover.strayPopup("where-sheet", listOf(listOf("think harder", "copy"), emptyList())))
        assertNull(WindowCover.strayPopup("where-sheet", emptyList()))
    }
}
