// The strip under the composer (the maintainer via pm 2026-12-05 20:35, private notes: "Match" Claude iOS,
// private notes): the transcript that runs on under the panel is faint and heavily
// blurred — at most 0.12 of the text's full contrast, links included (Claude iOS reads ~0.08: its darkest text pixel ~220 on a ~242
// ground), a blur of 6-8 dp, and no tint but the ground's own wash. This replaces the 12-04 floor (iOS's marginPresentAtLeast,
// "keeps at least 0.45"), which the Pixel read at ~0.40.
//
// Layoutlib and Robolectric draw no RenderEffect, so the JVM cannot read the device's blur; this is a rendered model of the strip's
// frame: a line of body text with an underlined link, in the theme's light and dark inks on its ground, rasterised at each density a
// phone has, blurred as HWUI blurs a BlurEffect (frameworks/base libs/hwui/utils/Blur.cpp convertRadiusToSigma: sigma = 0.57735 x
// radius + 0.5 px — the radius is NOT the gaussian's sigma), then washed by the ground at the margin's stop (ChatGlassFade.bottomStops'
// dim), as ComposerEdgeHost draws it. The device's read is the AVD/Pixel crop (tools/strip_measure.py).
//
// The face is the phone's body font, Roboto Flex (Theme.kt ROBOTO_FLEX; the file layoutlib ships, kept in tools/fonts), loaded from the repo,
// its glyphs filled as outlines so the host's text rasteriser never enters (CI's Ubuntu and the Mac read the same image; fix/120-gate-red).
package ai.teemoon.app

import androidx.compose.ui.graphics.Color as UiColor
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.font.FontRenderContext
import java.awt.geom.Line2D
import java.awt.image.BufferedImage
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerEdgeMarginTest {
    private val body = "the hardware proves what runs, and the phone checks "
    private val link = "it before it sends a word"

    /** The phone's body face, the same bytes on every host (the module's directory is the test's working directory). */
    private val face: Font by lazy { Font.createFont(Font.TRUETYPE_FONT, robotoFlex()) }

    /**
     * The dev tree's copy (tools/fonts, which the store screenshots also use), else the same file from the layoutlib runtime
     * Paparazzi downloads: the public tree does not carry tools/fonts (1.2.0 (3920) re-cut 3, 2026-12-10: its own
     * `./gradlew test` failed here). Either way the bytes are checked, so the margin is measured on one face everywhere.
     */
    private fun robotoFlex(): File {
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

    private companion object { const val ROBOTO_FLEX_SHA256 = "94a7ea95ccee28c54885a507e3cc0a534ce41ec61d413935df0e07261a7ffe63" }

    /** Two coverage maps (0..1), the body text and the link with its underline, on one line. */
    private class Line(val body: Array<DoubleArray>, val link: Array<DoubleArray>)

    private fun raster(sp: Double, density: Double): Line {
        val px = (sp * density).toInt()
        val font = face.deriveFont(px.toFloat())
        val frc = FontRenderContext(null, true, true)
        // room above and below for the widest blur's tails (3 sigma at 8 dp and 3.5x), so the profile's mass stays in the image
        val pad = (16 * density).toInt() + (3 * (0.57735 * 8 * density + 0.5)).toInt()
        val base = (pad + px * 1.4).toFloat()
        val bodyOutline = font.createGlyphVector(frc, body).getOutline(px.toFloat(), base)
        val bodyAdvance = font.createGlyphVector(frc, body).logicalBounds.width.toFloat()
        val linkOutline = font.createGlyphVector(frc, link).getOutline(px + bodyAdvance, base)
        // the underline as Compose draws TextDecoration.Underline: the font's own offset and thickness
        val lm = font.getLineMetrics(link, frc)
        val uy = base + lm.underlineOffset; val ut = max(lm.underlineThickness, 1f)
        val x0 = px + bodyAdvance; val x1 = x0 + font.createGlyphVector(frc, link).logicalBounds.width.toFloat()
        val w = x1.toInt() + px * 4; val h = (px * 2.6).toInt() + 2 * pad
        fun draw(block: java.awt.Graphics2D.() -> Unit): Array<DoubleArray> {
            val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
            img.createGraphics().apply {
                setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
                color = Color.BLACK; fillRect(0, 0, w, h); color = Color.WHITE; block()
            }
            return Array(h) { y -> DoubleArray(w) { x -> (img.getRGB(x, y) and 0xFF) / 255.0 } }
        }
        val b = draw { fill(bodyOutline) }
        val l = draw { fill(linkOutline); stroke = BasicStroke(ut); draw(Line2D.Float(x0, uy + ut / 2, x1, uy + ut / 2)) }
        return Line(b, l)
    }

    private fun blur(a: Array<DoubleArray>, sigma: Double): Array<DoubleArray> {
        val r = (sigma * 3).toInt().coerceAtLeast(1)
        val k = DoubleArray(2 * r + 1) { exp(-((it - r) * (it - r)) / (2 * sigma * sigma)) }.let { v -> val s = v.sum(); DoubleArray(v.size) { v[it] / s } }
        val h = a.size; val w = a[0].size
        val tmp = Array(h) { y -> DoubleArray(w) { x -> var s = 0.0; for (i in -r..r) s += k[i + r] * a[y][(x + i).coerceIn(0, w - 1)]; s } }
        return Array(h) { y -> DoubleArray(w) { x -> var s = 0.0; for (i in -r..r) s += k[i + r] * tmp[(y + i).coerceIn(0, h - 1)][x]; s } }
    }

    /** HWUI's BlurEffect: the radius (px) to the gaussian's sigma (px). */
    private fun sigmaOf(radiusPx: Double) = if (radiusPx > 0) 0.57735 * radiusPx + 0.5 else 0.0
    private fun radiusOf(sigmaPx: Double) = (sigmaPx - 0.5) / 0.57735

    /** The margin's stop as the host draws it: the blur radius (dp) and the ground's wash over the blur (the bottom stops' last dim). */
    private val radiusDp get() = ChatGlassFade.MARGIN_BLUR_RADIUS
    private val wash get() = ChatGlassFade.bottomStops(ChatGlassFade.PANEL_RAMP, 72.0, 0.0).last().dim

    private fun ch(c: UiColor) = doubleArrayOf(c.red * 255.0, c.green * 255.0, c.blue * 255.0)

    /** The strip's contrast at one density and size, in [palette]: the largest channel step from the ground, over the ink's own full step. */
    private fun read(line: Line, palette: TeemoonPalette, density: Double): Pair<Double, Double> {
        val g = ch(palette.background); val ink = ch(palette.label); val lk = ch(palette.link)
        val s = sigmaOf(radiusDp * density)
        val bb = blur(line.body, s); val lb = blur(line.link, s)
        var textPeak = 0.0; var linkPeak = 0.0
        for (y in bb.indices) for (x in bb[0].indices) for (c in 0..2) {
            // the transcript's pixel (text and link over the ground), blurred, then the ground's wash over it
            val blurred = g[c] + bb[y][x] * (ink[c] - g[c]) + lb[y][x] * (lk[c] - g[c])
            val out = blurred * (1 - wash) + g[c] * wash
            val d = abs(out - g[c])
            if (bb[y][x] >= lb[y][x]) textPeak = max(textPeak, d / max(abs(ink[c] - g[c]), 1.0))
            else if (abs(lk[c] - g[c]) >= 32) linkPeak = max(linkPeak, d / abs(lk[c] - g[c]))
        }
        return textPeak to linkPeak
    }

    /** The strip is faint: text and links at most 0.12 of their full contrast, light and dark, every density, body text 14 sp to 20 sp; still there (at least 0.04). */
    @Test fun theStripIsFaint_textAndLinks_lightAndDark() {
        val failures = ArrayList<String>(); val table = ArrayList<String>()
        for ((name, palette) in listOf("light" to TeemoonPalette.light(AppTintColor.ORANGE), "dark" to TeemoonPalette.dark(AppTintColor.ORANGE))) {
            for (density in listOf(2.0, 2.625, 3.0, 3.5)) for (sp in listOf(14.0, 16.0, 20.0)) {
                val (text, lnk) = read(raster(sp, density), palette, density)
                table += "$name, density $density, ${sp.toInt()} sp: text ${"%.3f".format(text)}, link ${"%.3f".format(lnk)} of full contrast"
                if (text > 0.12 || lnk > 0.12) failures += table.last()
                if (sp == 16.0 && text < 0.04) failures += table.last() + " (gone: the strip must still show the text)"
            }
        }
        println("theStripIsFaint_textAndLinks_lightAndDark (radius $radiusDp dp, wash $wash):\n" + table.joinToString("\n"))
        assertTrue("the strip under the composer is not faint (Claude iOS ~0.08, the cap 0.12):\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * The strip's blur, read off the rendered line as a radius: a gaussian adds its sigma squared to the variance of whatever it blurs,
     * so the link's row profile (its glyphs and underline, summed across) blurred, less its sharp variance, is the blur's sigma squared;
     * HWUI's radius for that sigma, in dp, is 6-8 at every density.
     */
    @Test fun theStripBlurIs6To8Dp() {
        val failures = ArrayList<String>(); val table = ArrayList<String>()
        fun variance(img: Array<DoubleArray>): Double {
            val col = DoubleArray(img.size) { y -> img[y].sum() }
            val m = col.sum(); val mu = col.indices.sumOf { it * col[it] } / m
            return col.indices.sumOf { col[it] * (it - mu) * (it - mu) } / m
        }
        for (density in listOf(2.0, 2.625, 3.0, 3.5)) {
            val line = raster(16.0, density)
            val measured = sqrt(max(variance(blur(line.link, sigmaOf(radiusDp * density))) - variance(line.link), 0.0))
            val asRadius = radiusOf(measured) / density
            table += "density $density: sigma ${"%.2f".format(measured / density)} dp, a BlurEffect radius of ${"%.2f".format(asRadius)} dp"
            if (asRadius < 6.0 || asRadius > 8.0) failures += table.last()
        }
        println("theStripBlurIs6To8Dp:\n" + table.joinToString("\n"))
        assertTrue("the strip's blur is not 6-8 dp:\n" + failures.joinToString("\n"), failures.isEmpty())
    }
}
