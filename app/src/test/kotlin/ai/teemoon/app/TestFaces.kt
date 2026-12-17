// The phone's body face for the JVM's rendered models (ComposerEdgeMarginTest, TitleEdgeProfileTest): Roboto Flex (Theme.kt ROBOTO_FLEX), the same
// bytes on every host. A model that draws with the host's own Font.SANS_SERIF reads a different face on the Mac than on CI's Ubuntu, and its numbers
// with it: TitleEdgeProfileTest passed on the Mac and failed in the public repo's `test` workflow from 1.2.0 (3920) on (fix/121-public-ci).
// The models fill the glyphs as outlines, so the host's text rasteriser never enters either.
package ai.teemoon.app

import java.awt.Font
import java.io.File

object TestFaces {
    /** Roboto Flex, sha-checked: a different file would move every measured number. */
    val robotoFlex: Font by lazy { Font.createFont(Font.TRUETYPE_FONT, robotoFlexFile()) }

    /**
     * The dev tree's copy (tools/fonts, which the store screenshots also use; the module's directory is the test's working directory), else the same
     * file from the layoutlib runtime Paparazzi downloads: the public tree does not carry tools/fonts (1.2.0 (3920) re-cut 3, 2026-12-10).
     */
    private fun robotoFlexFile(): File {
        val local = File("../tools/fonts/RobotoFlex-Regular.ttf")
        val home = File(System.getenv("GRADLE_USER_HOME") ?: ((System.getProperty("user.home") ?: "") + "/.gradle"))
        // Gradle's transforms: caches/<gradle version>/transforms/<hash>/transformed/layoutlib-runtime-<version>-<host>/
        val file = local.takeIf { it.isFile } ?: home.resolve("caches").listFiles().orEmpty().asSequence()
            .flatMap { it.resolve("transforms").listFiles().orEmpty().asSequence() }
            .flatMap { it.resolve("transformed").listFiles().orEmpty().asSequence() }
            .filter { it.name.startsWith("layoutlib-runtime-") }
            .map { it.resolve("data/fonts/RobotoFlex-Regular.ttf") }.firstOrNull { it.isFile }
        checkNotNull(file) { "Roboto Flex: neither ../tools/fonts nor a layoutlib runtime under $home/caches" }
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        check(sha == ROBOTO_FLEX_SHA256) { "Roboto Flex at $file is not the measured face: $sha" }
        return file
    }

    private const val ROBOTO_FLEX_SHA256 = "94a7ea95ccee28c54885a507e3cc0a534ce41ec61d413935df0e07261a7ffe63"
}
