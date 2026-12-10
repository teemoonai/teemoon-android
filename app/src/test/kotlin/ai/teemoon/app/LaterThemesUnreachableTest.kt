// The hidden theme art and the coconut can's art stay in the tree (src/laterThemes) but are not REACHABLE in 1.2.0 (the maintainer 2026-12-02,
// private notes; the App Store / Play rating stays 4+): nothing the app offers (Themes.all) draws them,
// no main source names them, and in the default build (the store's) they are not resources at all. Not left to R8 or
// resource shrinking: the release build runs neither, and tools/check_release_themes.py reads the built APK / AAB.
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LaterThemesUnreachableTest {
    /** The later themes' drawables and fonts, by resource name (tools/check_release_themes.py holds the same list). */
    private val laterDrawables = setOf("poster_art_pinup", "poster_art_pinup_peek", "backdrop_coconut_palm", "jump_coconut",
        "jump_coconut_splash", "jump_boat", "jump_ink_drop", "jump_little_bao", "jump_little_bao_steam", "jump_momo",
        "jump_onigiri", "jump_boba", "jump_boba_straw",
        // cloud sheep, kept for later 2026-12-03 (the maintainer in pm: "with the body its the odd man out")
        "mascot_cloud_sheep")
    private val laterFonts = setOf("archivo_black_regular", "noto_sans_sc_black")

    private fun drawableName(id: Int): String = R.drawable::class.java.fields.first { it.getInt(null) == id }.name
    private fun fontName(id: Int): String = R.font::class.java.fields.first { it.getInt(null) == id }.name

    /** Every drawable a theme draws: its character and that character's part, its background art, its hero art. */
    private fun art(t: ThemeSpec): List<Int> = listOfNotNull(t.character?.drawable, t.character?.part?.takeIf { it != 0 },
        t.background.art?.drawable, t.hero?.full, t.hero?.peek)

    @Test fun nothingTheAppOffersDrawsTheLaterArtOrFonts() {
        for (t in Themes.all) {
            val drawn = art(t).map(::drawableName)
            assertTrue("${t.name} draws ${drawn.filter { it in laterDrawables }}", drawn.none { it in laterDrawables })
            assertEquals("${t.name}: no hero art (the hidden theme art is the coconut can's)", null, t.hero)
            val fonts = listOfNotNull(t.type.display, t.type.body, t.type.heavy).flatMap { f ->
                (f as? androidx.compose.ui.text.font.FontListFontFamily)?.fonts.orEmpty().mapNotNull { (it as? androidx.compose.ui.text.font.ResourceFont)?.resId } }
            assertTrue("${t.name} sets ${fonts.map(::fontName)}", fonts.map(::fontName).none { it in laterFonts })
        }
    }

    /** In the store build the later art and fonts are not resources at all, and src/main holds none of them or their notices. */
    @Test fun theStoreBuildHasNoneOfTheirResourcesOrNotices() {
        val drawables = R.drawable::class.java.fields.map { it.name }.toSet()
        val fonts = R.font::class.java.fields.map { it.name }.toSet()
        if (!LaterInTests.on) {
            assertEquals(emptySet<String>(), drawables intersect laterDrawables)
            assertEquals(emptySet<String>(), fonts intersect laterFonts)
        }
        val main = File("src/main").walk().filter { it.isFile }.toList()
        assertTrue(main.filter { it.nameWithoutExtension in laterDrawables + laterFonts }.toString(), main.none { it.nameWithoutExtension in laterDrawables + laterFonts })
        assertTrue("the hidden theme art's notice moved with it", !File("src/main/assets/licenses/art").exists() || File("src/main/assets/licenses/art").list()!!.isEmpty())
        for (n in listOf("archivo-black-OFL.txt", "noto-sans-sc-OFL.txt")) assertTrue(n, !File("src/main/assets/licenses/fonts/$n").exists())
        // kept, for later, in the development tree; the public tree carries no src/laterThemes at all (tools/assemble_publish_candidate.py)
        if (File("src/laterThemes").isDirectory) assertTrue(File("src/laterThemes/res/drawable-nodpi/poster_art_pinup.webp").isFile)
    }

    /** No main source names a later drawable or font: only src/laterThemes does. */
    @Test fun noMainSourceNamesThem() {
        val names = Regex("""R\.(drawable|font)\.(\w+)""")
        val hits = File("src/main").walk().filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }.flatMap { f ->
            names.findAll(f.readText()).map { it.groupValues[2] }.filter { it in laterDrawables + laterFonts }.map { "${f.name}: $it" } +
                Regex("""@(drawable|font)/(\w+)""").findAll(f.readText()).map { it.groupValues[2] }.filter { it in laterDrawables + laterFonts }.map { "${f.name}: $it" }
        }.toList()
        assertTrue(hits.toString(), hits.isEmpty())
    }
}
