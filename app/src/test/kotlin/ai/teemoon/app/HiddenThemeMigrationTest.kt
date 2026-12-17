// The 1.2.0 scope (the maintainer 2026-12-02, private notes: "i want to keep them around just not in this build"):
// teemoon and seven animals ship; blue, mono, the coconut can, little bao, momo, onigiri and boba are kept for later, out of
// the store build. Cloud sheep joined them 2026-12-03 (the maintainer in pm: "i think we can get rid of the sheep if its not cute
// ... with the body its the odd man out"): six animals ship, a saved cloudSheep and the purple tint read as teemoon. A saved choice must never crash or silently become something unexpected (the project rules, Data & Schema
// Safety): a saved hidden id reads as its shown target (ThemeMigration.hidden), a 1.1.x tint settles on a shown theme
// (ThemeMigration.tints), the stored value is never rewritten (a theme that comes back brings its users back), every shown
// id reads as itself, and an unknown id falls back as before. Written red first against line/112 9529634e, through the
// settings API alone (AppSettings, ThemeId's shown constants), so the same file ran there and fails there.
// The hidden themes were deleted 2026-12-09 (the maintainer: "Delete them"; the tag archive/hidden-themes holds them): the migration
// stays (the counterpart of iOS ThemeMigration.hidden), and [everyDeletedThemeIdMapsToAShippingTheme] holds that every id
// that ever named a removed theme reads as a theme the app ships, so no saved setting breaks.
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenThemeMigrationTest {
    /** The hidden and removed ids → the shown theme each reads as (kit 0.2.2 `themeMigration.hidden`; iOS holds the same). */
    private val hidden = mapOf(
        "blue" to ThemeId.TEEMOON, "mono" to ThemeId.TEEMOON, "coconutCan" to ThemeId.TEEMOON, "littleBao" to ThemeId.TEEMOON,
        "momo" to ThemeId.MOCHI, "onigiri" to ThemeId.TEEMOON, "boba" to ThemeId.TEEMOON,
        // kept for later 2026-12-03 (the maintainer in pm: "i think we can get rid of the sheep if its not cute ... with the body its
        // the odd man out"): its lavender has no shown neighbour, so it reads as the default
        "cloudSheep" to ThemeId.TEEMOON,
        // removed 2026-12-01 (themes-1.1.md:492), read as blue until blue was hidden: now teemoon directly, no chain
        "butterTin" to ThemeId.TEEMOON,
    )

    /** The 1.1.x tints → the theme an upgrade settles on, every one shown (pm 2026-12-02: yellow and indigo → teemoon). */
    private val tints = mapOf(
        "orange" to ThemeId.TEEMOON, "brown" to ThemeId.TEEMOON,
        "blue" to ThemeId.TEEMOON, "teal" to ThemeId.TEEMOON, "mint" to ThemeId.TEEMOON,    // were blue
        "indigo" to ThemeId.TEEMOON,                                                        // was butter tin, then blue
        "yellow" to ThemeId.TEEMOON,                                                        // was the coconut can
        "green" to ThemeId.NAP_CAT, "purple" to ThemeId.TEEMOON /* was cloud sheep (2026-12-03) */, "pink" to ThemeId.MOCHI, "red" to ThemeId.MOCHI,
        "gray" to ThemeId.TEEMOON, "monochrome" to ThemeId.TEEMOON,                         // were mono
    )

    private val shown = listOf("teemoon", "mochi", "napCat", "pond", "slowSloth", "axolotl", "shiba")

    private fun variants(id: String) = listOf(id, id.lowercase(), id.uppercase())

    @Test fun aSavedHiddenThemeReadsAsItsShownTargetAndStaysStored() {
        for ((id, target) in hidden) for (stored in variants(id)) {
            // a saved tint beside it must not win: the hidden id maps, it does not fall through to the tint (green → nap cat)
            val prefs = InMemoryPrefs().apply { putString(UserDefaultsKey.APP_THEME, stored); putString(UserDefaultsKey.APP_TINT_COLOR, "green"); putInt(UserDefaultsKey.NUMBER_OF_VISITS, 40) }
            assertEquals(stored, target, AppSettings(prefs).appTheme)
            AppSettings(prefs).apply { recordLaunch(); settleThemeFromTint() }
            assertEquals("$stored is never rewritten", stored, prefs.getString(UserDefaultsKey.APP_THEME))
            assertEquals(stored, target, AppSettings(prefs).appTheme)
        }
    }

    @Test fun everyLegacyTintSettlesOnAShownTheme() {
        assertEquals(AppTintColor.entries.map { it.name.lowercase() }.toSet(), tints.keys)
        for ((tint, target) in tints) {
            assertTrue("$tint → ${target.stored} is shown", target.stored in shown)
            assertEquals(tint, target, AppSettings(InMemoryPrefs().apply { putString(UserDefaultsKey.APP_TINT_COLOR, tint) }).appTheme)
            // the first launch that knows about themes writes it once, and the tint key stays
            val prefs = InMemoryPrefs().apply { putString(UserDefaultsKey.APP_TINT_COLOR, tint); putInt(UserDefaultsKey.NUMBER_OF_VISITS, 40) }
            AppSettings(prefs).recordLaunch()
            assertEquals(tint, target.stored, prefs.getString(UserDefaultsKey.APP_THEME))
            assertEquals(tint, prefs.getString(UserDefaultsKey.APP_TINT_COLOR))
        }
    }

    @Test fun everyShownIdReadsAsItselfAndTheAppOffersOnlyThose() {
        assertEquals(shown, Themes.all.map { it.id.stored })
        for (id in shown) for (stored in variants(id))
            assertEquals(stored, id, AppSettings(InMemoryPrefs().apply { putString(UserDefaultsKey.APP_THEME, stored); putString(UserDefaultsKey.APP_TINT_COLOR, "pink") }).appTheme.stored)
    }

    /**
     * The deletion's guarantee: every removed theme's stored id (the eight hidden ones and butter tin) has a row, each row
     * lands on a theme in Themes.all (never a chain, never a removed id), no removed id is a theme the app defines, and their
     * art and fonts are gone from the build's resources.
     */
    @Test fun everyDeletedThemeIdMapsToAShippingTheme() {
        val deleted = setOf("blue", "mono", "coconutCan", "cloudSheep", "littleBao", "momo", "onigiri", "boba", "butterTin")
        assertEquals("the migration names exactly the removed ids", deleted, ThemeMigration.hidden.keys)
        assertEquals(hidden.mapValues { it.value.stored }, ThemeMigration.hidden.mapValues { it.value.stored })
        for ((id, target) in ThemeMigration.hidden) {
            assertTrue("$id → ${target.stored} is a shipping theme", Themes.all.any { it.id == target })
            assertTrue("$id is not a theme the app defines", Themes.all.none { it.id.stored.equals(id, ignoreCase = true) })
            assertEquals(id, target, ThemeId.from(id))
            assertEquals(id, target, Themes.of(ThemeId.from(id)!!).id)   // resolves to a real spec, so the app can draw it
        }
        val drawables = R.drawable::class.java.fields.map { it.name }.toSet()
        val fonts = R.font::class.java.fields.map { it.name }.toSet()
        val gone = setOf("poster_art_pinup", "poster_art_pinup_peek", "backdrop_coconut_palm", "jump_coconut", "jump_coconut_splash",
            "jump_boat", "jump_ink_drop", "jump_little_bao", "jump_little_bao_steam", "jump_momo", "jump_onigiri", "jump_boba",
            "jump_boba_straw", "mascot_cloud_sheep")
        assertEquals(emptySet<String>(), drawables intersect gone)
        assertEquals(emptySet<String>(), fonts intersect setOf("archivo_black_regular", "noto_sans_sc_black"))
    }

    @Test fun anUnknownIdFallsBackToTheTintThenTheDefaultAndStaysStored() {
        val prefs = InMemoryPrefs().apply { putString(UserDefaultsKey.APP_THEME, "neon"); putString(UserDefaultsKey.APP_TINT_COLOR, "green") }
        assertEquals(ThemeId.NAP_CAT, AppSettings(prefs).appTheme)
        AppSettings(prefs).settleThemeFromTint()
        assertEquals("neon", prefs.getString(UserDefaultsKey.APP_THEME))
        assertEquals(ThemeId.TEEMOON, AppSettings(InMemoryPrefs().apply { putString(UserDefaultsKey.APP_THEME, "neon") }).appTheme)
        assertEquals(ThemeId.TEEMOON, AppSettings(InMemoryPrefs().apply { putString(UserDefaultsKey.APP_THEME, "") }).appTheme)
    }
}
