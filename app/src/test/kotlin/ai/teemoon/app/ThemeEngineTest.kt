// The 1.2.0 theme engine (ThemeEngine.kt, Themes.kt; Android leads, pm 2026-11-29): the default theme IS today's look,
// value for value, and a saved tint migrates to the nearest theme through a prefs key only.
package ai.teemoon.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeEngineTest {
    // ── the default changes nothing ─────────────────────────────────────────────────────────────────────────────────

    /** Every field, the theme-layer ones included: the palette a screen reads under teemoon is the one it read before. */
    @Test fun theDefaultThemesPalettesAreTodaysOrangePalettes() {
        assertEquals(TeemoonPalette.dark(AppTintColor.ORANGE), Themes.TEEMOON.palette(dark = true))
        assertEquals(TeemoonPalette.light(AppTintColor.ORANGE), Themes.TEEMOON.palette(dark = false))
        assertEquals(TeemoonPalette.dark(AppTintColor.ORANGE).elevated(), Themes.TEEMOON.palette(dark = true).elevated())
    }

    @Test fun theDefaultThemeKeepsLiftsLightChromeAndAddsNoShapeTypeOrDecoration() {
        val t = Themes.TEEMOON
        assertEquals(LightStyle.LIFT, t.lightStyle)
        assertEquals(ThemeShape(bubbleRadius = 24.dp, panelRadius = 30.dp, outlineWidth = 0.dp, bubble = BubbleStyle.FILL, send = SendShape.DISC), t.shape)
        assertEquals(ThemeType(), t.type)
        assertEquals(TitleStyle.PLAIN, t.title)
        assertEquals(ThemeBackground(), t.background); assertEquals(false, t.characterIsMascot)
        assertEquals(ThemeLayout.PLAIN, t.layout); assertEquals(emptySet<ReplyMark>(), t.replies); assertNull(t.hero)
    }

    /** The old elevation ladder is now the palette's sheet fields; their defaults are UIKit's elevated rungs. */
    @Test fun theDarkSheetLadderDefaultsToUIKitsElevatedRungs() {
        val e = TeemoonPalette.dark(AppTintColor.BLUE).elevated()
        assertEquals(listOf(0xFF1C1C1E, 0xFF2C2C2E, 0xFF3A3A3C, 0xFF1C1C1E, 0xFF2C2C2E).map { Color(it) },
            listOf(e.background, e.secondaryBackground, e.tertiaryBackground, e.groupedBackground, e.groupedCard))
    }

    /** A theme names its own ink on the fill; the default's is the rule's (black on #FF7A1A). */
    @Test fun aThemesOnAccentIsItsOwnAndTheDefaultsIsTheRules() {
        assertEquals(Color(0xFF3B2A24), Themes.MOCHI.palette(dark = false).onTint)
        assertEquals(Color(0xFF3B2A24), Themes.MOCHI.palette(dark = true).onTint)
        assertNull(Themes.TEEMOON.palette(dark = false).onAccentOwn)
        assertEquals(Color.Black, Themes.TEEMOON.palette(dark = false).onTint)
    }

    @Test fun aThemesDarkSheetsAreItsOwnLadder() {
        val e = Themes.MOCHI.palette(dark = true).elevated()
        assertEquals(Color(0xFF362730), e.groupedBackground); assertEquals(Color(0xFF4A3240), e.groupedCard)
    }

    // ── the migration as data (HiddenThemeMigrationTest reads it through the settings; red first there) ──────────────────

    /** No chains: every target of both tables is a shown theme, and no hidden key is also a shown id (kit 0.2.2). */
    @Test fun everyMigrationTargetIsShown() {
        val shown = Themes.all.map { it.id }.toSet()
        for ((k, v) in ThemeMigration.hidden) assertTrue("$k → $v", v in shown)
        for ((k, v) in ThemeMigration.tints) assertTrue("$k → $v", v in shown)
        assertEquals(AppTintColor.entries.toSet(), ThemeMigration.tints.keys)
        assertTrue(ThemeMigration.hidden.keys.none { k -> shown.any { it.stored.equals(k, ignoreCase = true) } })
        // every hidden theme this build defines has its row (with the later themes compiled in: all eight; cloud sheep since 2026-12-03)
        for (t in Themes.defined.filter { it.hidden }) assertTrue("${t.id.stored} has a migration row", t.id.stored in ThemeMigration.hidden)
        assertEquals(setOf("blue", "mono", "coconutCan", "littleBao", "momo", "onigiri", "boba", "butterTin", "cloudSheep"), ThemeMigration.hidden.keys)
    }

    /** ThemeId.from answers only shown themes, case-insensitively; null for nothing or an unknown id. */
    @Test fun aStoredIdReadsAsAShownTheme() {
        for (t in Themes.all) assertEquals(t.id, ThemeId.from(t.id.stored.uppercase()))
        for ((k, v) in ThemeMigration.hidden) assertEquals(k, v, ThemeId.from(k.lowercase()))
        assertEquals(null, ThemeId.from(null)); assertEquals(null, ThemeId.from("neon"))
    }

    /** The coconut can's word-art: one colour per character in order, spaces skipped, so the cycle runs on across words. */
    @Test fun wordArtCyclesPerCharacterAndSkipsSpaces() {
        val cycle = listOf(Color.Red, Color.Yellow, Color.Blue, Color.White)
        val a = wordArt("glm 5.1", cycle)
        val colourAt = { i: Int -> a.spanStyles.first { i >= it.start && i < it.end }.item.color }
        assertEquals(listOf(Color.Red, Color.Yellow, Color.Blue), (0..2).map(colourAt))
        assertTrue(a.spanStyles.none { 3 >= it.start && 3 < it.end })   // the space
        assertEquals(listOf(Color.White, Color.Red, Color.Yellow), (4..6).map(colourAt))
        // no shipped theme draws word-art (the coconut can, kept for later, does: LaterThemesTest)
        assertTrue(Themes.all.all { it.light.titleCycle.isEmpty() && it.dark.titleCycle.isEmpty() })
    }

    // ── the mascot's place and motion ───────────────────────────────────────────────────────────────────────────────

    // one size everywhere: the empty chat draws the chat's 62 too (pm 2026-12-05; kit 0.2.7's mascotSlots {peek 62, empty 62})
    @Test fun theMascotIsOneSizeAndReservesItsPeek() {
        val m = Themes.MOCHI.character!!
        assertEquals(MascotSlots(peek = 62.dp), m.mascot); assertEquals(62.dp, m.drawn)
        assertEquals(62.dp * 0.78f, MascotPlacement.reserve(62.dp))
    }

    /** It never crowds a short band (landscape, or the keyboard up on a small window): what is left must stay 200dp. */
    @Test fun theMascotHidesWhenTheBandLeftUnderItIsTooShort() {
        assertTrue(MascotPlacement.shows(bandDp = 600f, size = 62.dp))
        assertTrue(!MascotPlacement.shows(bandDp = 240f, size = 62.dp))   // 240 − 48.4 < 200
        assertTrue(MascotPlacement.shows(bandDp = 250f, size = 62.dp))
    }

    @Test fun animationsOffStopsTheBob() {
        assertTrue(!MascotMotion.bobs(animatorScale = 0f))
        assertTrue(MascotMotion.bobs(animatorScale = 1f)); assertTrue(MascotMotion.bobs(animatorScale = 0.5f))
    }
}
