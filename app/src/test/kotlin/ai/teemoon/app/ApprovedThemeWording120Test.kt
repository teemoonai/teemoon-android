package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 1.2.0 themes: the appearance row and page "theme" (replacing "color") and the theme names, approved by the maintainer 2026-11-29
 * in pm ("Yes, as written"; private notes, WORDING GO 2026-11-29). A change here is a new go.
 */
class ApprovedThemeWording120Test {
    @Test fun theRowAndPageAreTheme() = assertEquals("theme", ThemeCopy.THEME)
    /** The appearance grid (WORDING GO 2026-12-01, the maintainer in pm, "Yes, as written"; private notes). */
    @Test fun theGridsWords() {
        assertEquals("slow sloth theme", ThemeCopy.a11y(Themes.SLOW_SLOTH.name))
        assertEquals("what's the moon doing tonight?", ThemeCopy.PREVIEW_ASK)
        assertEquals("a waxing crescent, about a third lit. it sets a little before midnight.", ThemeCopy.PREVIEW_REPLY)
    }
    @Test fun theNamesAsApprovedEveryOneOfThemThatShips() {
        // the round-2 cute themes: WORDING GO 2026-12-01 (the maintainer in pm, "Yes, as written"; themes-1.1.md line 476); butter tin
        // removed 2026-12-01 (themes-1.1.md:492, "Get rid of cookie theme"); 1.2.0 ships teemoon and seven animals (the maintainer
        // 2026-12-02, themes-1.1.md:504), the rest kept for later with the names approved then (LaterThemesTest); cloud
        // sheep kept for later 2026-12-03 (the maintainer in pm: "with the body its the odd man out"), so teemoon and six animals ship
        val approved = listOf("teemoon", "mochi", "nap cat", "pond", "slow sloth", "axolotl", "shiba")
        assertEquals(approved, Themes.all.map { it.id.label })
    }
}
