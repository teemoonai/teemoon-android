// pm 2026-12-09, match iOS (under the maintainer's match-iOS direction): the grouped radii as iOS draws them, teemoon-ios 424e4640.
//   InsetGroup: iOS's system .insetGrouped card (PlatformChrome.swift:358), 26 pt on iOS 26, in dark AND light (was 20 / 14).
//   The trust and expert cards: 12 in light as in dark (TrustLadderSupport.swift:70, EnclaveGroupView.swift:138,
//   TrustUi112Views.swift:14; light drew Lift's 14).
//   The web-search offer: a 16 pt continuous card (WebSearchOffer.swift:289) and a 10 pt continuous paste row (:149);
//   Android drew Material's Card, a circular 12.
//   The chats list's card in light: 26, like dark (the maintainer 2026-12-09: "26, like iOS today"; Lift's 14 there is dropped).
package ai.teemoon.app

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class RadiiIosTest {
    @Test fun theInsetGroupIsIosInsetGroupedCardInBothModes() {
        assertEquals("dark", 26.dp, CardRadii.insetGroup(light = null))
        assertEquals("light (Lift)", 26.dp, CardRadii.insetGroup(light = LightStyle.LIFT))
    }

    @Test fun theTrustAndExpertCardsAre12InBothModes() {
        assertEquals("dark", 12.dp, CardRadii.trustCard(light = null))
        assertEquals("light (Lift)", 12.dp, CardRadii.trustCard(light = LightStyle.LIFT))
    }

    @Test fun theWebSearchOfferIsA16ContinuousCard() {
        assertEquals(ContinuousCornerShape(16.dp), WebSearchOfferLayout.cardShape())
    }

    @Test fun theWebSearchPasteRowIs10Continuous() {
        assertEquals(ContinuousCornerShape(10.dp), WebSearchOfferLayout.pasteRowShape())
    }

    @Test fun theChatsListCardIs26InLightToo() {
        assertEquals(26.dp, ChatListCard.radius(ThemeShape(), light = LightStyle.LIFT))
    }
}
