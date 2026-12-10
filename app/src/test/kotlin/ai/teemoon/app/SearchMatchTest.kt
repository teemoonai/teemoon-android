package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The maintainer 2026-11-12 ("yes to the search match change"): a search match in the chat list — a snippet's matched
 * words and a title match — is bold in the primary label color, not the tint; the rest of a snippet stays secondary.
 */
class SearchMatchTest {
    @Test fun aMatchIsTheLabelColorNotTheTintInBothAppearances() {
        for (p in listOf(TeemoonPalette.dark(AppTintColor.ORANGE), TeemoonPalette.light(AppTintColor.ORANGE), TeemoonPalette.dark(AppTintColor.BLUE))) {
            assertEquals(p.label, SearchMatch.color(p))
        }
    }

    // titles are regular in and out of search since 2026-12-06 (the list themed as settings, iOS): ChatListThemeTest
}
