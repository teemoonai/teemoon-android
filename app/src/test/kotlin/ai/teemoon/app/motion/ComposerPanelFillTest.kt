// The composer panel's fill, as drawn (the maintainer 2026-12-04 on the Pixel smoke sheets: "the composer is too transparent"; his pick 2026-11-14:
// an 85% fill, "85 is fine"). Measured the way iOS draws it (teemoon-ios 5e9a5e76, ChatComposer.swift ComposerSurface): dark is Liquid Glass
// `.regular` over the SYSTEM's secondary background at 85% (ChatGlassFade.panelFill), on the theme's ground; light is Lift's opaque surface.
//
// The targets are iOS's own measurements at 5e9a5e76:
//  - dark: ThemeContrastTests.iosDarkGlass, the colour iOS's ComposerPlaceholderPinnedTests reads off the rendered composer over each theme's
//    ground in the simulator (it holds the render to the table within 2/255 per channel). The 1.2.0 iOS smoke sheets are light only, so this
//    table is the only dark iOS render data there is.
//  - light: the theme's light surface (iOS's Lift: `theme.light.surface`, glass `.identity`; the same pinned test holds the render to it within
//    2/255). Read off the planning notes too: #FFFFFF in both.
// Tolerance: 2/255 on each channel of the panel's mean colour, iOS's own tolerance for the same table (channelDelta > 2 fails there); 2/255 is
// ~0.8% of luminance at these levels, under a visible step.
//
// Dots: the pattern is drawn by the screen's background, under the transcript's host, so the host's blur never reached it: an 85% fill let 15%
// of the SHARP dots through. iOS's glass blurs its whole backdrop, pattern included; a 3-unit dot every 26 averages to the ground (its coverage
// is ~1%, at the pattern's ~13% alpha: under 0.5/255). So no pixel in the panel's empty rows may differ from the panel's fill by more than
// 1/255 on any channel (rounding).
//
// fix/120-composer-fill (the maintainer 2026-12-09, his iPhone shot the planning notes): the simulator's glass
// is lighter than the iPhone's; the dark target is the table moved by ComposerGlass.DEVICE (read on sloth dark), and the model's fit is held to
// the table through ComposerGlass.simulator. ComposerBleedTest holds the rendered panel to the iPhone on the AVD.
//
// Robolectric NATIVE graphics draws the RenderEffect blur (the BLUR mode is the device's on API 31+).
package ai.teemoon.app.motion

import ai.teemoon.app.AppSettings
import ai.teemoon.app.ChatScreen
import ai.teemoon.app.ChatViewModel
import ai.teemoon.app.EdgeMode
import ai.teemoon.app.LocalEdgeModeOverride
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.ThemeId
import ai.teemoon.app.ThemeSpec
import ai.teemoon.app.Themes
import ai.teemoon.app.WebSearchChipState
import ai.teemoon.chat.MessageEntity
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.pow

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-xhdpi", application = android.app.Application::class)
class ComposerPanelFillTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    companion object {
        /** teemoon-ios 5e9a5e76 teemoonTests/ThemeContrastTests.swift iosDarkGlass: the dark composer as iOS renders it, per theme. */
        val IOS_DARK_GLASS = mapOf(
            ThemeId.TEEMOON to 0x353536, ThemeId.MOCHI to 0x3A383B, ThemeId.NAP_CAT to 0x383939, ThemeId.POND to 0x373939,
            ThemeId.SLOW_SLOTH to 0x37393A, ThemeId.AXOLOTL to 0x39373B, ThemeId.SHIBA to 0x393838,
        )
        const val TOLERANCE = 2
        const val DOT_TOLERANCE = 1

        fun luminance(c: Int): Double {
            fun f(v: Int) = (v / 255.0).let { if (it <= 0.04045) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
            return 0.2126 * f(c shr 16 and 255) + 0.7152 * f(c shr 8 and 255) + 0.0722 * f(c and 255)
        }
        fun delta(a: Int, b: Int) = maxOf(abs((a shr 16 and 255) - (b shr 16 and 255)), abs((a shr 8 and 255) - (b shr 8 and 255)), abs((a and 255) - (b and 255)))
        fun hex(c: Int) = "#%06X".format(c and 0xFFFFFF)
        /** A simulator render moved by the iPhone's step ([ai.teemoon.app.ComposerGlass.DEVICE]). */
        fun onDevice(c: Int): Int {
            val d = ai.teemoon.app.ComposerGlass.DEVICE
            fun ch(v: Int, i: Int) = (v + d[i]).let { kotlin.math.round(it).toInt().coerceIn(0, 255) }
            return (ch(c shr 16 and 255, 0) shl 16) or (ch(c shr 8 and 255, 1) shl 8) or ch(c and 255, 2)
        }
    }

    private val reply = "A trusted execution environment keeps the model's work sealed inside the processor, so the operator sees ciphertext going in and out."
    private data class Case(val theme: ThemeSpec, val dark: Boolean, val n: Int)
    private var case by mutableStateOf<Case?>(null)
    private var n = 0

    private fun step(ms: Long) {
        var t = 0L
        while (t < ms) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)); rule.mainClock.advanceTimeByFrame(); t += 16 }
    }

    private fun show(theme: ThemeSpec, dark: Boolean) {
        if (n == 0) {
            rule.mainClock.autoAdvance = false
            rule.runOnUiThread { androidx.core.view.WindowCompat.setDecorFitsSystemWindows(rule.activity.window, false) }
            rule.setContent {
                val c = case ?: return@setContent
                key(c.n) {
                    val vm = androidx.compose.runtime.remember { ChatViewModel(provider = { Provider.fireworks }, systemPrompt = { AppSettings.DEFAULT_SYSTEM_PROMPT }).apply {
                        val now = 1_756_900_000_000L
                        restore((0 until 8).flatMap { i -> listOf(MessageEntity("u$i", "t1", "user", "question ${i + 1}", now + i * 2_000),
                            MessageEntity("a$i", "t1", "assistant", reply, now + i * 2_000 + 1_000)) })
                    } }
                    TeemoonTheme(theme = c.theme, dark = c.dark) {
                        CompositionLocalProvider(LocalEdgeModeOverride provides EdgeMode.BLUR) {
                            ChatScreen(focusOnEmpty = false, vm = vm, title = "a long chat", hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                                whereModel = "glm-5.3-flash", wherePlace = "fireworks", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
                        }
                    }
                }
            }
        }
        rule.runOnIdle { case = Case(theme, dark, ++n) }
        step(3_300)   // the chat rests at its end: nothing of the transcript under the panel, only the ground and its pattern
    }

    private fun bounds(tag: String) = rule.onAllNodes(androidx.compose.ui.test.hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }

    /** One measurement: the panel's empty rows (the text row, right of the placeholder, clear of the peeker), their mean and their most distant pixel. */
    data class Read(val mean: Int, val worstDot: Int, val pixels: Int)

    private fun read(name: String): Read {
        val d = rule.density.density
        val screen = rule.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        // the renders, for the side-by-side (TEEMOON_PANEL_DUMP: a directory)
        System.getenv("TEEMOON_PANEL_DUMP")?.let { dir -> java.io.File(dir).mkdirs()
            java.io.FileOutputStream(java.io.File(dir, "$name.png")).use { screen.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
        val panel = bounds("chat.panel").single()
        val chips = bounds("chat.whereChip").single()
        // clear of the peeker: its box, widened by 60 dp (the margin it kept when the hidden part was frosted under the panel, before fix/120-peek-hidden)
        val art = (bounds("chat.jumpCharacter.art") + bounds("theme.mascot")).minOfOrNull { it.left } ?: panel.right
        val x0 = (panel.left + panel.width * 0.45f).toInt()
        val x1 = minOf(panel.right - 40 * d, art - 60 * d).toInt()
        val y0 = (panel.top + 4 * d).toInt(); val y1 = (chips.top - 4 * d).toInt()
        check(x1 - x0 > 40 * d && y1 - y0 > 8 * d) { "no empty rows to read: x $x0..$x1, y $y0..$y1 (panel $panel, chips $chips, art $art)" }
        var r = 0L; var g = 0L; var b = 0L; var count = 0
        val px = IntArray((x1 - x0) * (y1 - y0)); var i = 0
        for (y in y0 until y1) for (x in x0 until x1) { val c = screen.getPixel(x, y) and 0xFFFFFF; px[i++] = c; r += c shr 16 and 255; g += c shr 8 and 255; b += c and 255; count++ }
        val mean = ((r / count).toInt() shl 16) or ((g / count).toInt() shl 8) or (b / count).toInt()
        // the fill: the commonest colour; a dot is any pixel off it
        val fill = px.toList().groupingBy { it }.eachCount().maxBy { it.value }.key
        return Read(mean, px.maxOf { delta(it, fill) }, count)
    }

    /** The glass model against iOS's table (the model's fit is to iOS's 15 renders; these are the shipping seven). */
    @Test fun theGlassModelIsIosTable() {
        val failures = ArrayList<String>()
        for ((id, want) in IOS_DARK_GLASS) {
            val c = ai.teemoon.app.ComposerGlass.simulator(Themes.of(id).dark.ground)
            val got = android.graphics.Color.rgb((c.red * 255 + 0.5f).toInt(), (c.green * 255 + 0.5f).toInt(), (c.blue * 255 + 0.5f).toInt()) and 0xFFFFFF
            if (delta(got, want) > 1) failures += "${id.stored}: the model gives ${hex(got)}, iOS renders ${hex(want)}"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun thePanelIsIosFillWithNoDotsThrough_7themesLightAndDark() {
        val failures = ArrayList<String>(); val table = ArrayList<String>()
        for (id in IOS_DARK_GLASS.keys) for (dark in listOf(true, false)) {
            val theme = Themes.of(id)
            show(theme, dark)
            val m = read("${id.stored}-${if (dark) "dark" else "light"}")
            val want = if (dark) onDevice(IOS_DARK_GLASS.getValue(id)) else theme.light.card.let { c -> android.graphics.Color.rgb((c.red * 255 + 0.5f).toInt(), (c.green * 255 + 0.5f).toInt(), (c.blue * 255 + 0.5f).toInt()) and 0xFFFFFF }
            val where = "${id.stored} ${if (dark) "dark" else "light"}"
            table += "$where: panel ${hex(m.mean)} (Y ${"%.4f".format(luminance(m.mean))}), iOS ${hex(want)} (Y ${"%.4f".format(luminance(want))}), off by ${delta(m.mean, want)}/255; dots: the most distant pixel is ${m.worstDot}/255 off the fill (${m.pixels} px)"
            if (delta(m.mean, want) > TOLERANCE) failures += "$where: the panel draws ${hex(m.mean)}, iOS ${hex(want)} (${delta(m.mean, want)}/255 > $TOLERANCE)"
            if (m.worstDot > DOT_TOLERANCE) failures += "$where: the dots show through the panel (${m.worstDot}/255 > $DOT_TOLERANCE)"
        }
        println("thePanelIsIosFillWithNoDotsThrough:\n" + table.joinToString("\n"))
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
