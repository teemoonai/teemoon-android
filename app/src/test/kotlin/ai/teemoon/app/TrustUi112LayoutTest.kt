// android leads (1.1.2 trust UI): the picked mocks' gaps and sizes (throwaway/112-trust-variants 245c2df0, the maintainer's picks
// 2026-11-26), pinned as ComposerSpacingTest pins the composer's. A change here is a design change: re-render the variants first.
package ai.teemoon.app

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class TrustUi112LayoutTest {
    private val l = TrustUi112Layout

    /** 3A: the card 12/12 with a 16 triangle. The chat band is gone (the maintainer's pick "B + lock tweak", 2026-11-27): IncidentSheetLayoutTest. */
    @Test fun incidentCard() {
        assertEquals(12.dp, l.CARD_RADIUS); assertEquals(12.dp, l.CARD_PAD); assertEquals(16.dp, l.CARD_GLYPH)
    }

    /** Backlog #60 (iOS): the X's 44 target in the card's corner (glyph centred 22 in), the text column 44 − 12 = 32 short of it. */
    @Test fun incidentCardX() {
        assertEquals(44.dp, l.DISMISS_TARGET); assertEquals(32.dp, l.DISMISS_TEXT_END); assertEquals(l.DISMISS_TARGET - l.CARD_PAD, l.DISMISS_TEXT_END)
    }

    /** 1B: the slot sits 14 under the chain, as the chain's own rows. */
    @Test fun theSlot() = assertEquals(14.dp, l.FOOT_GAP)

    /** B (the maintainer's pick, 2026-12-01; it replaced 4A's chips): the button as the top bar's circles, 8 from "+"; a 28 token; 48 menu rows. */
    @Test fun filterBar() {
        val b = ChatFilterLayout
        assertEquals(44.dp, b.BUTTON); assertEquals(8.dp, b.BUTTON_GAP); assertEquals(28.dp, b.TOKEN_HEIGHT); assertEquals(48.dp, b.MENU_ROW); assertEquals(16.dp, b.QUALIFIER_SIDE)
    }

    /** D1: a 1 dp rule dashed 4 on 3 off, 4 between the rule, the sentence and the link. */
    @Test fun divider() {
        assertEquals(1.dp, l.RULE); assertEquals(4.dp, l.DASH_ON); assertEquals(3.dp, l.DASH_OFF); assertEquals(4.dp, l.RULE_GAP)
    }
}
