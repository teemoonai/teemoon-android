// The theme axes (ThemeEngine.kt): every theme is values on the same independent axes, and the engine reads only those
// values (pm 2026-11-30, after the maintainer: "The design of coconut doesnt seem orthogonal to the cat etc"). Held here as data
// and source: the engine names no theme; the two test-only themes differ from their bases on exactly the axes they name;
// every palette's block inks read, so every palette can wear every layout, title and reply treatment. The renders are
// motion/ThemeAxesRenderTest's.
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ThemeAxesTest {
    private fun axes(t: ThemeSpec): Map<String, Any?> = mapOf(
        "palette" to (t.light to t.dark), "typography" to t.type, "shape" to t.shape, "background" to t.background, "layout" to t.layout,
        "title" to t.title, "replies" to t.replies, "character" to t.character, "hero" to t.hero, "motion" to t.motion)

    /** A drawable's resource name, from its id (R.drawable's fields: no Android runtime in this JVM test). */
    private fun drawableName(id: Int): String = R.drawable::class.java.fields.first { it.getInt(null) == id }.name

    private fun changed(a: ThemeSpec, base: ThemeSpec): Set<String> { val b = axes(base); return axes(a).filter { (k, v) -> b[k] != v }.keys }

    /**
     * The picker's set is exactly the seven 1.2.0 ships (the maintainer 2026-12-02, private notes: "I want some
     * consistency for 1.2 and having only cute animals helps"; cloud sheep kept for later 2026-12-03, the maintainer in pm: "with the body its the odd man out"):
     * teemoon, then the six animals in the roster order (WORDING GO 2026-11-29 and 2026-12-01, themes-1.1.md line 476).
     * The kit's fifteen, with the eight hidden ones in their places,
     * are LaterThemesTest's (with -Pteemoon.laterThemes=true); the axis mixes are test fixtures only.
     */
    @Test fun themesAllIsExactlyTheSevenShippingThemes() {
        assertEquals(listOf("teemoon", "mochi", "nap cat", "pond", "slow sloth", "axolotl", "shiba"), Themes.all.map { it.name })
        assertTrue(Themes.all.none { it.hidden })
        assertEquals(ThemeId.entries, Themes.defined.map { it.id })
        assertEquals("defined is all, plus the hidden ones when compiled in", Themes.all, Themes.defined.filterNot { it.hidden })
        if (!LaterInTests.on) assertEquals(Themes.all, Themes.defined)
    }

    /**
     * No stock or placeholder art, ever (pm 2026-11-30: coconut sticker's empty chat drew a grey person silhouette): hero art
     * none draws nothing, no drawable in the app is a placeholder for one, and every hero art drawable is named for what it
     * is (never "placeholder", "fallback", "stock" or "default": the sweep's ThemeArtRes check reads the same names).
     */
    @Test fun noThemeDrawsPlaceholderArt() {
        val res = File("src/main/res").walk().filter { it.isFile }.map { it.name }.toList()
        assertTrue(res.filter { it.contains("placeholder", ignoreCase = true) }.toString(), res.none { it.contains("placeholder", ignoreCase = true) })
        for (t in Themes.defined + AxisThemes.all.map { it.second }) for (r in listOfNotNull(t.hero?.full, t.hero?.peek)) {
            val name = drawableName(r)
            assertFalse("${t.name}: hero art $name", Regex("placeholder|fallback|stock|default", RegexOption.IGNORE_CASE).containsMatchIn(name))
        }
    }

    @Test fun theTestThemesAreNeverShipped() {
        for ((name, t) in AxisThemes.all) assertFalse(name, Themes.all.any { it == t })
    }

    @Test fun eachTestThemeDiffersFromItsBaseOnlyOnTheAxesItNames() {
        assertEquals(setOf("layout", "title"), changed(AxisThemes.NAP_CAT_POSTER, Themes.NAP_CAT))
        AxisThemes.COCONUT_STICKER?.let { assertEquals(setOf("title", "shape", "layout", "replies", "hero"), changed(it, LaterInTests.coconutCan!!)) }
        assertEquals(setOf("shape"), changed(AxisThemes.NAP_CAT_SQUARE, Themes.NAP_CAT))
        assertEquals(setOf("layout", "title", "shape"), changed(AxisThemes.NAP_CAT_POSTER_SQUARE, Themes.NAP_CAT))
        assertEquals(setOf("palette"), changed(AxisThemes.NAP_CAT_WORD_ART, Themes.NAP_CAT))
    }

    /**
     * The axes' values as the shipped themes set them (the table in pm evidence/design-system/themes-120/axes.md, less the
     * themes kept for later): every animal a sticker title; no poster, no banner, no reply marks, no hero art (the coconut
     * can and its hidden theme art are kept for later: LaterThemesTest, LaterThemesUnreachableTest); a character on every theme.
     */
    @Test fun theShippedThemesValues() {
        assertTrue(Themes.all.none { it.layout == ThemeLayout.POSTER })
        assertTrue(Themes.all.none { it.title == TitleStyle.BANNER })
        assertEquals(listOf(ThemeId.MOCHI, ThemeId.NAP_CAT, ThemeId.POND, ThemeId.SLOW_SLOTH,
            ThemeId.AXOLOTL, ThemeId.SHIBA), Themes.all.filter { it.title == TitleStyle.STICKER }.map { it.id })
        assertTrue(Themes.all.all { it.replies.isEmpty() })
        assertTrue(Themes.all.all { it.hero == null })
        assertTrue(Themes.all.all { it.character != null })
    }

    /**
     * Data, not code: no file of the engine names a theme. The only theme it may name is the default, as the fallback (the
     * composition's default, the root's, the tint migration's).
     */
    @Test fun theEngineNamesNoTheme() {
        val named = Regex("""ThemeId\.(BLUE|MONO|COCONUT_CAN|MOCHI|NAP_CAT|CLOUD_SHEEP|LITTLE_BAO|MOMO|POND|SLOW_SLOTH|AXOLOTL|SHIBA|ONIGIRI|BOBA)\b|Themes\.(BLUE|MONO|COCONUT_CAN|MOCHI|NAP_CAT|CLOUD_SHEEP|LITTLE_BAO|MOMO|POND|SLOW_SLOTH|AXOLOTL|SHIBA|ONIGIRI|BOBA)\b""")
        val switches = Regex("""LocalCoconut|coconutV3|posterV4|\.id\s*==\s*ThemeId|ThemeId\.\w+\s*->|LaterThemeIds|LaterFonts|\.hidden\s*==|"(blue|mono|coconutCan|cloudSheep|littleBao|momo|onigiri|boba)"\s*(==|->)""")
        val hits = File("src/main/kotlin/ai/teemoon/app").walk().filter { it.isFile && it.extension == "kt" && it.name != "Themes.kt" }.flatMap { f ->
            f.readLines().withIndex().filter { (_, l) -> val t = l.trimStart(); !t.startsWith("//") && !t.startsWith("*") && !t.startsWith("/*") }
                .filter { (_, l) -> named.containsMatchIn(l) || switches.containsMatchIn(l) }.map { (i, l) -> "${f.name}:${i + 1}: ${l.trim()}" }
        }.toList()
        assertTrue("the engine names a theme:\n" + hits.joinToString("\n"), hits.isEmpty())
        // and the hero art is drawn only through the hero axis: no file but Themes.kt names its drawables
        val art = Regex("""R\.drawable\.poster_art_\w+""")
        val artHits = File("src/main/kotlin").walk().filter { it.isFile && it.extension == "kt" && it.name != "Themes.kt" }
            .filter { art.containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertTrue("the hero art named outside Themes.kt: $artHits", artHits.isEmpty())
    }

    /**
     * Every palette's block inks (its own, or derived from its roles) read: each text-on-block pair ≥ 4.5:1, in both modes,
     * for the seven themes and the two test themes. So any palette can take the poster layout, the banner title and every
     * reply treatment.
     */
    @Test fun everyPalettesBlockInksRead() {
        val bad = mutableListOf<String>()
        for (t in Themes.defined + AxisThemes.all.map { it.second }) for (dark in listOf(true, false)) {
            val c = t.colors(dark); val b = c.blockInks()
            val pairs = mutableListOf<Triple<String, androidx.compose.ui.graphics.Color, androidx.compose.ui.graphics.Color>>()
            fun ink(n: String, i: Ink) { pairs += Triple(n, i.ink, i.fill) }
            ink("title", b.title); ink("providerCell", b.providerCell); ink("captionCell", b.captionCell); ink("dateCell", b.dateCell); ink("stamp", b.stamp)
            ink("sticker", b.sticker); ink("leftColumn", b.leftColumn); ink("rightColumn", b.rightColumn); ink("hero", b.hero)
            ink("faceProvider", b.faceProvider); ink("faceCaption", b.faceCaption); b.faceClaims.forEachIndexed { i, x -> ink("faceClaim $i", x) }
            ink("markerNumber", b.markerNumber); ink("code", b.code)
            (b.headings + b.sections).forEachIndexed { i, x -> pairs += Triple("banner $i", x.ink, x.fill) }
            b.panels.forEachIndexed { i, p ->
                for ((n, fg) in listOf("ink" to p.ink, "ink2" to p.ink2, "link" to p.link, "lead" to p.lead, "number" to p.number)) pairs += Triple("panel $i $n", fg, p.fill)
                ink("panel $i finePrint", p.finePrint)
            }
            // off a block, on the ground: the lead line, enlarged numbers and bold, the marker bullet
            pairs += Triple("lead on ground", b.lead, c.ground); pairs += Triple("marker on ground", b.marker, c.ground)
            for ((n, fg, bg) in pairs) { val r = contrastRatio(fg, bg); if (r < 4.5) bad += "${t.name} ${if (dark) "dark" else "light"} $n: ${"%.2f".format(r)}" }
        }
        assertTrue("block inks under 4.5:1:\n" + bad.joinToString("\n"), bad.isEmpty())
    }
}
