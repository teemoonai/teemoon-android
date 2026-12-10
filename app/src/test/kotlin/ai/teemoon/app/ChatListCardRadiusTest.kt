// The chats list's card corner is iOS's (pm's go 2026-12-09 under the maintainer's match-iOS direction: 20 dp -> 26). iOS draws
// the list `.insetGrouped` (teemoon-ios 424e4640, teemoon/Views/PosterViews.swift:432, PosterListStyle), so the card is
// the system's: 26 pt on iOS 26, read r45 26.00 pt off the chats list's card in a native 3x simulator still
// (private notes; ElementCornerProfileTest).
package ai.teemoon.app

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatListCardRadiusTest {
    /** iOS's inset-grouped card corner on iOS 26, in pt (= dp). */
    private val iosChatsListCard = 26.dp

    @Test fun theChatsListsCardTakesIosRadius() {
        assertEquals(iosChatsListCard, ChatListCard.RADIUS)
        assertEquals(iosChatsListCard, ChatListCard.radius(ThemeShape(), light = null))
    }

    @Test fun aSquareThemeSquaresIt() {
        assertEquals(0.dp, ChatListCard.radius(ThemeShape(corners = Corners.SQUARE), light = null))
        assertEquals(0.dp, ChatListCard.radius(ThemeShape(corners = Corners.SQUARE), light = LightStyle.LIFT))
    }

    /** Light too (the maintainer 2026-12-09: "26, like iOS today"): Lift's 14 no longer applies to the chats list. */
    @Test fun liftTakesIosRadiusToo() {
        assertEquals(iosChatsListCard, ChatListCard.radius(ThemeShape(), light = LightStyle.LIFT))
    }
}
