// design: #35 sidebar tone (the maintainer's question, 2026-12-20; the design call: the list pane gets its own tone) —
// ANDROID LEADS; iOS port pending (1.2.2).
//
// Why: at expanded width the chats sidebar and the settings list column drew the very ground of the surface beside them,
// with only a 0.5 dp hairline between. Platform apps don't: Apple's Messages and Settings at regular width, and Material 3's
// list-detail, give the LIST pane its own, slightly different tone and keep the detail as the main surface.
//
// THE RULE (iOS ports it one-to-one): pane = the detail's ground with its CIELAB lightness L* moved by one tone step —
// −4 in light (darker), +6 in dark (lighter) — and its a*, b* kept, so the hue and chroma stay the theme's own (mochi's
// pink pane is a deeper pink, not grey). The step is Material's: HCT tone IS L*, and surfaceContainer sits at tone 94
// against surface 98 in light, 12 against 6 in dark; taken a hair further where 8-bit rounding leaves a theme under the floor. In dark every rung drawn ON the pane (secondary, tertiary, the
// card) moves by the same step, so the header's buttons and the settings cards keep their step off the ground; light's
// rungs above the ground are the white cards, which stay white. The hairline between the panes is drawn only while the
// two tones are less than VISIBLE_STEP apart, which this rule never leaves them (Apple drops it too).
// PaneToneTest holds every theme, light and dark, with its own CIELAB.
package ai.teemoon.app

import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.roundToInt

internal object PaneTone {
    /** The tone step, in CIELAB L*: light's pane is darker than its detail, dark's lighter. */
    const val LIGHT_STEP = -4.0
    const val DARK_STEP = 6.0
    /**
     * How far a pane must measure from its detail: what teemoon's light and mochi's dark have (the maintainer, 2026-12-27; iOS's values).
     * Rounding to 8 bits leaves the plain step a hair under it in some themes.
     */
    const val LIGHT_FLOOR = 3.84
    const val DARK_FLOOR = 6.14
    /** Under this ΔL* two grounds read as one, and the hairline between the panes stays. */
    const val VISIBLE_STEP = 3.0

    /** Whether the hairline between the list pane and the detail is drawn: only while their tones are under a visible step apart. */
    fun hairline(detail: Color, pane: Color): Boolean = abs(lightness(pane) - lightness(detail)) < VISIBLE_STEP

    /** The step for one ground: the rule's, taken further only until the pane measures the floor. iOS PaneTone.step(from:dark:). */
    fun stepFrom(ground: Color, dark: Boolean): Double {
        var dL = if (dark) DARK_STEP else LIGHT_STEP
        val floor = if (dark) DARK_FLOOR else LIGHT_FLOOR
        while (abs(lightness(step(ground, dL)) - lightness(ground)) < floor && abs(dL) < 10) dL += if (dark) 0.05 else -0.05
        return dL
    }

    /** [c] with its L* moved by [dL], a* and b* kept; its alpha kept; each channel clamped to sRGB and rounded to 8 bits. */
    fun step(c: Color, dL: Double): Color {
        val (l, a, b) = lab(c)
        return fromLab(l + dL, a, b, c.alpha)
    }

    fun lightness(c: Color): Double = lab(c)[0]

    // sRGB (D65) ↔ CIELAB (D65 white, no chromatic adaptation): the plain textbook pair, so the Swift port can match it bit
    // for bit (sRGB companding, the IEC 61966-2-1 matrix rounded to 4 places, κ = 24389/27, ε = 216/24389).
    private val WHITE = doubleArrayOf(0.95047, 1.0, 1.08883)
    private const val EPS = 216.0 / 24389
    private const val KAPPA = 24389.0 / 27

    private fun lin(c: Float): Double = if (c <= 0.04045f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    private fun gamma(v: Double): Double { val x = v.coerceIn(0.0, 1.0); return if (x <= 0.0031308) x * 12.92 else 1.055 * x.pow(1 / 2.4) - 0.055 }
    private fun f(t: Double) = if (t > EPS) cbrt(t) else (KAPPA * t + 16) / 116
    private fun fInv(t: Double) = (t * t * t).let { if (it > EPS) it else (116 * t - 16) / KAPPA }

    private fun lab(c: Color): DoubleArray {
        val r = lin(c.red); val g = lin(c.green); val b = lin(c.blue)
        val x = (0.4124 * r + 0.3576 * g + 0.1805 * b) / WHITE[0]
        val y = (0.2126 * r + 0.7152 * g + 0.0722 * b) / WHITE[1]
        val z = (0.0193 * r + 0.1192 * g + 0.9505 * b) / WHITE[2]
        return doubleArrayOf(116 * f(y) - 16, 500 * (f(x) - f(y)), 200 * (f(y) - f(z)))
    }

    private fun fromLab(l: Double, a: Double, b: Double, alpha: Float): Color {
        val fy = (l + 16) / 116; val fx = fy + a / 500; val fz = fy - b / 200
        val x = WHITE[0] * fInv(fx); val y = WHITE[1] * fInv(fy); val z = WHITE[2] * fInv(fz)
        fun ch(v: Double) = (gamma(v) * 255).roundToInt() / 255f
        return Color(ch(3.2406 * x - 1.5372 * y - 0.4986 * z), ch(-0.9689 * x + 1.8758 * y + 0.0415 * z), ch(0.0557 * x - 0.2040 * y + 1.0570 * z), alpha)
    }
}

/**
 * The palette a pane draws with at expanded width (the chats sidebar and the trailing inspector beside the chat; the settings list beside the
 * settings page, on [elevated]'s ladder): the detail's own palette with its ground one tone step off ([PaneTone]). The ink,
 * the accent and the separators are the theme's; only the surfaces move.
 */
internal fun TeemoonPalette.pane(): TeemoonPalette {
    val dL = if (dark) PaneTone.DARK_STEP else PaneTone.LIGHT_STEP
    fun s(c: Color) = PaneTone.step(c, dL)
    // a translucent fill (dark's #787880 at 36 %) already lets the stepped ground through: it stays as it is
    fun fill(c: Color) = if (c.alpha < 1f) c else s(c)
    // only the pane itself is held to the floor: a card or a near-grey fill moved further with it rounds its hue away (iOS the same)
    val ground = PaneTone.step(groupedBackground, PaneTone.stepFrom(groupedBackground, dark))
    return if (dark) copy(background = ground, groupedBackground = ground, secondaryBackground = s(secondaryBackground),
        tertiaryBackground = s(tertiaryBackground), groupedCard = s(groupedCard), fill = fill(fill))
    // light: the ground and the fills drawn on it (the search field, light's warm fill rung) step; the white cards stay white
    else copy(background = ground, groupedBackground = ground, secondaryBackground = s(secondaryBackground), fill = fill(fill))
}

/**
 * The trailing inspector's palette (where, "who can read this?" and their pages): [pane], the list's tone exactly, and the accent as text at
 * the value the theme keeps for its fills, since the plain one reads 4.1:1 on the default's light pane. iOS PaneTone.panel.
 */
internal fun TeemoonPalette.inspector(): TeemoonPalette = pane().copy(tint = tintOnFill, link = tintOnFill)
