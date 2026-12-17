// The bundled theme fonts (res/font): each is listed in its source set's licenses SOURCES.txt with its true sha256, and its
// OFL licence text ships beside it in the app (the licence travels with the font). One set, src/main's: the later themes'
// Archivo Black and Noto Sans SC Black left with their source set and their notices (deleted 2026-12-09, the maintainer: "Delete them").
package ai.teemoon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class BundledFontsTest {
    /** (res/font, the licences directory beside its SOURCES.txt) per source set. */
    private val sets = listOf("src/main/res/font" to "src/main/assets/licenses/fonts")

    private fun sha256(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    @Test fun everyFontIsListedWithItsTrueSha256() {
        for ((res, lic) in sets) {
            val fonts = File(res).listFiles()!!.filter { it.extension == "ttf" }.sortedBy { it.name }
            val sources = File("$lic/SOURCES.txt").readText()
            assertTrue(res, fonts.isNotEmpty())
            for (f in fonts) {
                val listed = Regex("""res/font/${Regex.escape(f.name)}\s+sha256 ([0-9a-f]{64})""").find(sources)?.groupValues?.get(1)
                assertEquals("${f.name} in $lic/SOURCES.txt", sha256(f), listed)
            }
            // and nothing listed that this set does not hold
            for (m in Regex("""^res/font/([\w.-]+\.ttf)""", RegexOption.MULTILINE).findAll(sources))
                assertTrue("$lic lists ${m.groupValues[1]}, not in $res", File(res, m.groupValues[1]).isFile)
        }
    }

    @Test fun everyLicenceNamedInTheSourcesShipsInTheApp() {
        for ((_, lic) in sets) {
            val named = Regex("""licence ([\w.-]+-OFL\.txt)""").findAll(File("$lic/SOURCES.txt").readText()).map { it.groupValues[1] }.toSet()
            assertTrue(named.toString(), named.isNotEmpty())
            for (n in named) assertTrue("$n is in $lic", File("$lic/$n").let { it.isFile && it.readText().contains("SIL OPEN FONT LICENSE", ignoreCase = true) })
            val shipped = File(lic).listFiles()!!.filter { it.name.endsWith("-OFL.txt") }.map { it.name }.toSet()
            assertEquals("$lic: every licence beside SOURCES.txt is one it names", named, shipped)
        }
    }
}
