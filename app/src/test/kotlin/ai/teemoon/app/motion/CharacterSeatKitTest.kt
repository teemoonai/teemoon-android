// Kit 0.2.4's character seat (conformance/vendor/design/tokens.json, iOS release/1.1.2 92fc956a; the maintainer 2026-12-03 via pm:
// animals hide 22% of their DRAWING, not of their box; teemoon's B3 moon rises 45% behind the composer at 76/118 with a
// dark-only glow), held per character against what Android draws:
// - character.ink, where the drawing's ink starts and ends down its square box: the kit's ink is the drawing's DARK OUTLINE
//   (OutlineInk below, iOS's measure: rows with a pixel of luminance under 150 composited over white; alpha > 0 only when
//   nothing is dark, the moon's pale disc), against the character's drawable as Android rasterises it (Fit in a square,
//   centred). The drawing alone, its part not (iOS measures `c.asset`: the coconut's splash, the bao's steam, the straw and
//   the ears are not the kit's ink). Not ArtBounds' opaque rows: those take in the sticker's 16% shadow halo (pm 2026-12-05);
// - rules.characterSeat: a peeker's box sinks (1 − ink[1] + hides × (ink[1] − ink[0])) × size below the panel's top edge
//   (hides null: 1 − engine.mascot.peekFraction), a stander's none; against Android's 1 − JumpCharacterGeometry.fraction;
//   and the share of Android's own drawing below the edge against the kit's hides;
// - character.glow: colour, blur × size, opacity, the ink's disc, and dark only (rendered: the glow is there in dark at the
//   strength the kit's blur and opacity give, and absent in light).
// The kit wins: a difference is a parity question for the maintainer, never a reason to edit the kit or to move a drawing here
// unasked. What differs today is listed in [pending], each with its numbers; a listed row that agrees again fails, so the
// entry is removed then.
package ai.teemoon.app.motion

import ai.teemoon.app.CharacterSeat
import ai.teemoon.app.JumpCharacterArt
import ai.teemoon.app.JumpCharacterGeometry
import ai.teemoon.app.JumpCharacterState
import ai.teemoon.app.LocalCharacterIdles
import ai.teemoon.app.TeemoonTheme
import ai.teemoon.app.ThemeSpec
import ai.teemoon.app.Themes
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The kit's character.ink measure, iOS's exactly: teemoon-ios teemoonTests/CharacterInkRowsTests.swift `measuredInk`
 * (811b5da4 on fix/kit-ink-rows; the kit 0.2.8 rows, 6f261530, were measured with it). The art drawn Fit, centred, into a
 * 512 px square; a row is ink when one of its pixels, composited over white, has luminance
 * (299 R + 587 G + 114 B) / 1000 (integer division) under 150, the outline, never the soft 16% shadow halo round it; art
 * with no dark pixel at all (the moon's pale disc) counts every row with alpha > 0. Rows as fractions of the side:
 * (first, one past the last). iOS composites premultiplied bytes (c + 255 − a); Android's getPixels is unpremultiplied, so
 * the premultiplied byte is rounded from it first. Layers given together are drawn into one raster.
 */
object OutlineInk {
    const val SIDE = 512
    private const val DARK = 150
    private val cache = HashMap<List<Int>, Pair<Float, Float>>()
    fun of(context: android.content.Context, vararg res: Int): Pair<Float, Float> =
        res.filter { it != 0 }.let { layers -> cache.getOrPut(layers) { raster(context, layers) } }

    private fun raster(context: android.content.Context, layers: List<Int>): Pair<Float, Float> {
        val n = SIDE
        val bmp = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        for (r in layers) {
            val d = androidx.core.content.ContextCompat.getDrawable(context, r)!!
            val w = d.intrinsicWidth.toFloat(); val h = d.intrinsicHeight.toFloat(); val s = minOf(n / w, n / h)
            val dw = (w * s).toInt(); val dh = (h * s).toInt(); val x0 = (n - dw) / 2; val y0 = (n - dh) / 2
            d.setBounds(x0, y0, x0 + dw, y0 + dh); d.draw(canvas)
        }
        val px = IntArray(n * n); bmp.getPixels(px, 0, n, 0, 0, n, n)
        fun dark(p: Int): Boolean {
            val a = p ushr 24
            fun over(c: Int) = (c * a + 127) / 255 + 255 - a   // premultiplied, then over white
            return (over(p shr 16 and 0xFF) * 299 + over(p shr 8 and 0xFF) * 587 + over(p and 0xFF) * 114) / 1000 < DARK
        }
        fun rows(hit: (Int) -> Boolean): Pair<Int, Int>? {
            val ys = (0 until n).filter { y -> (0 until n).any { x -> hit(px[y * n + x]) } }
            return if (ys.isEmpty()) null else ys.first() to ys.last()
        }
        val (lo, hi) = rows(::dark) ?: rows { (it ushr 24) > 0 } ?: error("draws nothing: $layers")
        return lo / n.toFloat() to (hi + 1) / n.toFloat()
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-xhdpi", application = android.app.Application::class)
class CharacterSeatKitTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val kit by lazy { Json.parseToJsonElement(CharacterSeatKitTest::class.java.getResourceAsStream("/design/tokens.json")!!.readBytes().decodeToString()).jsonObject }
    private fun JsonObject.obj(k: String) = getValue(k).jsonObject
    private fun JsonObject.num(k: String) = getValue(k).jsonPrimitive.double
    private fun character(t: ThemeSpec) = kit.obj("themes").obj(t.id.stored).obj("character")
    private fun inkOf(kc: JsonObject) = kc.getValue("ink").jsonArray.map { it.jsonPrimitive.double }.let { it[0] to it[1] }
    private val peekFraction by lazy { kit.obj("engine").obj("mascot").num("peekFraction") }
    private fun hidesOf(kc: JsonObject) = kc["hides"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.double ?: (1 - peekFraction)
    private val characters get() = Themes.defined.filter { it.character != null }

    /** iOS's tolerance (CharacterInkRowsTests.tolerance): the kit rounds to 0.01, a 512 px raster adds 0.002. */
    private val INK = 0.012
    /** A share of the box or of the drawing: the kit's two decimals. */
    private val SHARE = 0.01

    /**
     * Rows where Android differs from kit 0.2.4 on purpose, each with its numbers. The tests skip exactly these rows and
     * fail once one agrees. pm 2026-12-03, option (a): Android keeps its own drawings where they sit in their boxes (not
     * re-placed to iOS's ink) and seats each by the kit's rule applied to ITS ink, so every animal hides the kit's 22% of
     * what Android draws (mochi, nap cat and shiba moved under 1 dp to get there).
     */
    private val ACCEPTED = "Android's own drawing, seated by the kit's rule on its ink (pm 2026-12-03, (a)); kit 0.2.4 measured iOS's"
    private val pending = mapOf(
        // where the drawing sits in its box, measured the kit's way (OutlineInk, pm 2026-12-05): mochi, nap cat, slow sloth and
        // shiba agree with the kit now (their opaque rows took in the shadow halo, the ears or both); pond's and axolotl's
        // vectors are not iOS's assets (some lifted by a translateY), and their outlines sit higher in the box; the moon matches
        "pond.character.ink" to "kit 0.27..0.95, android 0.232..0.916 ($ACCEPTED)",
        "axolotl.character.ink" to "kit 0.41..0.96, android 0.344..0.887 ($ACCEPTED)",
        // the later themes (-Pteemoon.laterThemes=true, ci.yml's later-themes job): kit 0.2.8 (iOS) measured the six
        // standers' outlines, and they agree; the bao's agrees; the sheep's is Android's own drawing (as pond's and axolotl's)
        "cloudSheep.character.ink" to "kit 0.37..0.96, android 0.307..0.896 ($ACCEPTED)",
    )

    private fun MutableList<String>.row(where: String, agrees: Boolean, numbers: String) {
        if (where in pending) { if (agrees) add("$where: agrees with the kit now ($numbers); remove the pending entry \"${pending[where]}\"") }
        else if (!agrees) add("$where: $numbers")
    }

    private fun f(x: Double) = "%.3f".format(x)

    /** character.ink: where the drawing's outline starts and ends down its box, as Android draws it (OutlineInk). */
    @Test fun everyCharactersInkIsTheKits() {
        val diffs = mutableListOf<String>(); val table = mutableListOf<String>()
        for (t in characters) {
            val c = t.character!!; val (k0, k1) = inkOf(character(t))
            val (a0, a1) = OutlineInk.of(rule.activity, c.drawable).let { it.first.toDouble() to it.second.toDouble() }
            table += "${t.id.stored}: kit ${f(k0)}..${f(k1)}, android ${f(a0)}..${f(a1)}"
            diffs.row("${t.id.stored}.character.ink", abs(a0 - k0) <= INK && abs(a1 - k1) <= INK, "kit ${f(k0)}..${f(k1)} vs android ${f(a0)}..${f(a1)} of the box")
        }
        println("ink:\n" + table.joinToString("\n"))
        assertTrue("differences:\n" + diffs.joinToString("\n"), diffs.isEmpty())
    }

    /**
     * rules.characterSeat: the box's sink below the edge by the kit's rule, applied to the drawing Android draws (its
     * rasterised ink, and the kit's hides), against the sink Android draws (1 − JumpCharacterGeometry.fraction: a peeker's
     * ThemeCharacter.peek, a stander's none); and the share of Android's own drawing below the edge against the kit's
     * hides. A stander sinks 0. The rule takes Android's ink, not the kit's: the kit's ink is iOS's drawing, and Android's
     * sit elsewhere in their boxes (the ink rows above; pm 2026-12-03, (a)).
     */
    @Test fun everyCharacterSinksByTheKitsSeatRule() {
        val diffs = mutableListOf<String>(); val table = mutableListOf<String>()
        for (t in characters) {
            val c = t.character!!; val kc = character(t); val id = t.id.stored
            val peeks = kc.getValue("seat").jsonPrimitive.content == "peek"
            val hides = hidesOf(kc)
            val (a0, a1) = ArtBounds.of(rule.activity, c.drawable, c.part).let { it.first.toDouble() to it.second.toDouble() }
            val kitSink = if (peeks) 1 - a1 + hides * (a1 - a0) else 0.0
            val androidSink = 1 - JumpCharacterGeometry.fraction(c).toDouble()
            val size = c.drawn.value.toDouble()   // one size, in a chat and on the empty chat (kit 0.2.7)
            diffs.row("$id.character.sink", abs(kitSink - androidSink) <= SHARE,
                "kit rule ${f(kitSink)} vs android ${f(androidSink)} of the box (${"%.1f".format(kitSink * size)} vs ${"%.1f".format(androidSink * size)} dp at $size dp)")
            val androidHides = if (c.seat == CharacterSeat.PEEK) ((androidSink - (1 - a1)) / (a1 - a0)).coerceAtLeast(0.0) else 0.0
            val kitHides = if (peeks) hides else 0.0
            diffs.row("$id.character.hides", abs(kitHides - androidHides) <= SHARE, "kit ${f(kitHides)} vs android ${f(androidHides)} of the drawing below the edge")
            // for the record only (not held): the same rule on the outline rows (OutlineInk), the kit's ink measure
            val (o0, o1) = OutlineInk.of(rule.activity, c.drawable).let { it.first.toDouble() to it.second.toDouble() }
            val outlineSink = if (peeks) 1 - o1 + hides * (o1 - o0) else 0.0
            val outlineHides = if (c.seat == CharacterSeat.PEEK) ((androidSink - (1 - o1)) / (o1 - o0)).coerceAtLeast(0.0) else 0.0
            table += "$id: seat ${if (peeks) "peek" else "stand"}, kit sink ${f(kitSink)} hides ${f(kitHides)}; android sink ${f(androidSink)} (peek ${c.peek}) hides ${f(androidHides)} of ink ${f(a0)}..${f(a1)}; on the outline ${f(o0)}..${f(o1)}: kit rule sink ${f(outlineSink)}, android hides ${f(outlineHides)}"
        }
        println("seat:\n" + table.joinToString("\n"))
        assertTrue("differences:\n" + diffs.joinToString("\n"), diffs.isEmpty())
    }

    /**
     * character.glow: null for every character but teemoon's moon; there #EEF0F2, blurred glow.blur × size (Android's
     * CharacterGlow.blur, a Gaussian's σ as a share of the box), at glow.opacity, the ink's disc (ink[0]…ink[1] across,
     * centred: CharacterGlow's centre and radius).
     */
    @Test fun everyGlowIsTheKits() {
        val diffs = mutableListOf<String>()
        for (t in characters) {
            val id = t.id.stored; val kc = character(t); val g = t.character!!.glow
            val kg = kc["glow"]?.takeIf { it !is JsonNull }?.jsonObject
            if (kg == null || g == null) { diffs.row("$id.character.glow", kg == null && g == null, "kit ${if (kg == null) "none" else "a glow"} vs android ${if (g == null) "none" else "a glow"}"); continue }
            val colour = kg.obj("colour"); val hex = colour.getValue("\$value").jsonPrimitive.content
            val kitArgb = ((colour.num("alpha") * 255).roundToInt() shl 24) or hex.substring(1).toInt(16)
            diffs.row("$id.character.glow.colour", kitArgb == g.color.toArgb(), "kit %08X vs android %08X".format(kitArgb, g.color.toArgb()))
            diffs.row("$id.character.glow.blur", abs(kg.num("blur") - g.blur) <= 1e-6, "kit ${kg.num("blur")} vs android ${g.blur} × size")
            diffs.row("$id.character.glow.opacity", abs(kg.num("opacity") - g.opacity) <= 1e-6, "kit ${kg.num("opacity")} vs android ${g.opacity}")
            val (k0, k1) = inkOf(kc)
            diffs.row("$id.character.glow.disc", abs(g.centerX - 0.5) <= 1e-6 && abs(g.centerY - (k0 + k1) / 2) <= 1e-6 && abs(g.radius - (k1 - k0) / 2) <= 1e-6,
                "kit centre (0.5, ${(k0 + k1) / 2}) radius ${(k1 - k0) / 2} vs android (${g.centerX}, ${g.centerY}) radius ${g.radius}")
        }
        assertTrue("differences:\n" + diffs.joinToString("\n"), diffs.isEmpty())
    }

    /**
     * The glow is drawn in dark only, behind the character: teemoon's moon over black at its empty-chat box, sampled on its
     * vertical axis just above the art's disc (where the drawing is clear), one σ and two σ past the disc's edge. In dark
     * the glow's opacity × Φ(−n) there (the kit's blur and opacity); in light nothing. One composition per mode.
     */
    @Test fun theGlowIsDrawnInDark() {
        val opacity = character(Themes.TEEMOON).obj("glow").num("opacity")
        val lum = (0xEE + 0xF0 + 0xF2) / 3.0 / 255.0   // #EEF0F2 over black at alpha a reads ≈ 0.94 a
        val want = listOf(Phi(-1.0), Phi(-2.0)).map { opacity * it * lum }
        val got = glowSamples(dark = true)
        println("glow in dark: ${got.map(::f)} (want ${want.map(::f)})")
        val failures = got.zip(want).mapIndexedNotNull { i, (g, w) -> if (abs(g - w) > maxOf(0.35 * w, 2.0 / 255)) "dark, ${i + 1}σ above the disc: ${f(g)}, wants ${f(w)} (opacity × Φ(−${i + 1}))" else null }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun noGlowInLight() {
        val got = glowSamples(dark = false)
        println("glow in light: ${got.map(::f)}")
        val failures = got.mapIndexedNotNull { i, g -> if (g > 1.0 / 255) "light, ${i + 1}σ above the disc: ${f(g)}, wants 0 (no glow in light)" else null }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    private fun glowSamples(dark: Boolean): List<Double> {
        val t = Themes.TEEMOON; val c = t.character!!; val kc = character(t)
        val blur = kc.obj("glow").num("blur"); val (k0, _) = inkOf(kc)
        rule.setContent {
            TeemoonTheme(theme = t, dark = dark) {
                CompositionLocalProvider(LocalCharacterIdles provides false) {
                    Box(Modifier.testTag("glow.probe").background(Color.Black)) {
                        JumpCharacterArt(t, c.drawn, jumpAvailable = false, state = JumpCharacterState())
                    }
                }
            }
        }
        rule.waitForIdle()
        val bmp = rule.onNodeWithTag("glow.probe").captureToImage().asAndroidBitmap()
        val side = bmp.height.toDouble(); val sigma = blur * side
        val cx = bmp.width / 2; val top = k0 * side   // the disc's top edge on its axis
        return listOf(1.0, 2.0).map { n ->
            val px = bmp.getPixel(cx, (top - n * sigma).roundToInt())
            ((px shr 16 and 0xFF) + (px shr 8 and 0xFF) + (px and 0xFF)) / 3.0 / 255.0
        }
    }

    /** The standard normal CDF (erf by Abramowitz–Stegun 7.1.26). */
    private fun Phi(x: Double): Double {
        val z = x / kotlin.math.sqrt(2.0); val tt = 1 / (1 + 0.3275911 * abs(z))
        val erf = 1 - (((((1.061405429 * tt - 1.453152027) * tt) + 1.421413741) * tt - 0.284496736) * tt + 0.254829592) * tt * kotlin.math.exp(-z * z)
        return 0.5 * (1 + if (z >= 0) erf else -erf)
    }
}
