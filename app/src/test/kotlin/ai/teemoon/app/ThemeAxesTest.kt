// The theme axes (ThemeEngine.kt): every theme is values on the same independent axes, and the engine reads only those
// values (pm 2026-11-30, after the maintainer: "The design of coconut doesnt seem orthogonal to the cat etc"). Held here as data
// and source: the engine names no theme; the test-only themes differ from their bases on exactly the axes they name. The
// renders are motion/ThemeAxesRenderTest's. The layout, reply, hero and block-ink axes left with the coconut can, the only
// theme that set them (deleted 2026-12-09, the maintainer: "Delete them").
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ThemeAxesTest {
    private fun axes(t: ThemeSpec): Map<String, Any?> = mapOf(
        "palette" to (t.light to t.dark), "typography" to t.type, "shape" to t.shape, "background" to t.background,
        "title" to t.title, "character" to t.character, "motion" to t.motion)

    /** A drawable's resource name, from its id (R.drawable's fields: no Android runtime in this JVM test). */
    private fun drawableName(id: Int): String = R.drawable::class.java.fields.first { it.getInt(null) == id }.name

    private fun changed(a: ThemeSpec, base: ThemeSpec): Set<String> { val b = axes(base); return axes(a).filter { (k, v) -> b[k] != v }.keys }

    /**
     * The picker's set is exactly the seven 1.2.0 ships (the maintainer 2026-12-02, private notes: "I want some
     * consistency for 1.2 and having only cute animals helps"; cloud sheep kept for later 2026-12-03, the maintainer in pm: "with the body its the odd man out"):
     * teemoon, then the six animals in the roster order (WORDING GO 2026-11-29 and 2026-12-01, themes-1.1.md line 476).
     * The kit's eight hidden themes were deleted 2026-12-09 (the maintainer: "Delete them"); the axis mixes are test fixtures only.
     */
    @Test fun themesAllIsExactlyTheSevenShippingThemes() {
        assertEquals(listOf("teemoon", "mochi", "nap cat", "pond", "slow sloth", "axolotl", "shiba"), Themes.all.map { it.name })
        assertEquals(ThemeId.entries, Themes.all.map { it.id })
    }

    /**
     * No stock or placeholder art, ever (pm 2026-11-30: a test theme's empty chat drew a grey person silhouette): no drawable
     * in the app is a placeholder, and every character drawable is named for what it is (never "placeholder", "fallback",
     * "stock" or "default": the sweep's ThemeArtRes check reads the same names).
     */
    @Test fun noThemeDrawsPlaceholderArt() {
        val res = File("src/main/res").walk().filter { it.isFile }.map { it.name }.toList()
        assertTrue(res.filter { it.contains("placeholder", ignoreCase = true) }.toString(), res.none { it.contains("placeholder", ignoreCase = true) })
        for (t in Themes.all + AxisThemes.all.map { it.second }) for (r in listOfNotNull(t.character?.drawable, t.character?.part?.takeIf { it != 0 })) {
            val name = drawableName(r)
            assertFalse("${t.name}: character art $name", Regex("placeholder|fallback|stock|default", RegexOption.IGNORE_CASE).containsMatchIn(name))
        }
    }

    @Test fun theTestThemesAreNeverShipped() {
        for ((name, t) in AxisThemes.all) assertFalse(name, Themes.all.any { it == t })
    }

    @Test fun eachTestThemeDiffersFromItsBaseOnlyOnTheAxesItNames() {
        assertEquals(setOf("title", "typography", "shape"), changed(AxisThemes.NAP_CAT_PLAIN, Themes.NAP_CAT))
        assertEquals(setOf("title", "typography", "shape"), changed(AxisThemes.TEEMOON_STICKER, Themes.TEEMOON))
        assertEquals(setOf("palette"), changed(AxisThemes.NAP_CAT_WORD_ART, Themes.NAP_CAT))
    }

    /**
     * The axes' values as the shipped themes set them (the table in pm evidence/design-system/themes-120/axes.md, less the
     * deleted hidden themes): every animal a sticker title; a character on every theme.
     */
    @Test fun theShippedThemesValues() {
        assertEquals(listOf(ThemeId.MOCHI, ThemeId.NAP_CAT, ThemeId.POND, ThemeId.SLOW_SLOTH,
            ThemeId.AXOLOTL, ThemeId.SHIBA), Themes.all.filter { it.title == TitleStyle.STICKER }.map { it.id })
        assertTrue(Themes.all.all { it.character != null })
    }

    /**
     * Data, not code: no file of the engine names a theme. The only theme it may name is the default, as the fallback (the
     * composition's default, the root's, the tint migration's).
     */
    @Test fun theEngineNamesNoTheme() {
        val named = Regex("""ThemeId\.(BLUE|MONO|COCONUT_CAN|MOCHI|NAP_CAT|CLOUD_SHEEP|LITTLE_BAO|MOMO|POND|SLOW_SLOTH|AXOLOTL|SHIBA|ONIGIRI|BOBA)\b|Themes\.(BLUE|MONO|COCONUT_CAN|MOCHI|NAP_CAT|CLOUD_SHEEP|LITTLE_BAO|MOMO|POND|SLOW_SLOTH|AXOLOTL|SHIBA|ONIGIRI|BOBA)\b""")
        val switches = Regex("""LocalCoconut|coconutV3|posterV4|\.id\s*==\s*ThemeId|ThemeId\.\w+\s*->|"(blue|mono|coconutCan|cloudSheep|littleBao|momo|onigiri|boba)"\s*(==|->)""")
        val hits = File("src/main/kotlin/ai/teemoon/app").walk().filter { it.isFile && it.extension == "kt" && it.name != "Themes.kt" }.flatMap { f ->
            f.readLines().withIndex().filter { (_, l) -> val t = l.trimStart(); !t.startsWith("//") && !t.startsWith("*") && !t.startsWith("/*") }
                .filter { (_, l) -> named.containsMatchIn(l) || switches.containsMatchIn(l) }.map { (i, l) -> "${f.name}:${i + 1}: ${l.trim()}" }
        }.toList()
        assertTrue("the engine names a theme:\n" + hits.joinToString("\n"), hits.isEmpty())
    }
}
