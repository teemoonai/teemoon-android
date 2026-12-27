// design: teemoon-ios docs/DESIGN.md (iOS, not in its public tree), teemoon/Settings/Appearance.swift (iOS v1.3.0; PlatformColors) — REBUILD in Compose.
//         The iOS semantic palette and type scale expressed as a Material 3 color scheme plus the palette the kit reads
//         directly. Dark-first: the chat sits on the system background (black / white), grouped screens on the grouped
//         ground (black / #F2F2F7) with raised cards (#1C1C1E / white). The tint is the user's appearance choice; orange
//         is the default. TEE-verified green is semantic and never the tint.
package ai.teemoon.app

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

/**
 * Follow the phone's light/dark setting (the maintainer 2026-10-28: light is required, "as aesthetic as the dark mode",
 * because Android gives an app no way to ask for a dark keyboard and a light Gboard under a dark-only teemoon "looks
 * horrible"). Android's counterpart of iOS's `UIUserInterfaceStyle: Dark` plist key, which iOS still sets: Android leads
 * this visible change (the maintainer 2026-11-20, trial) and light is "Lift", picked 2026-11-25 ("Lift is good") from the 1.1.2
 * light round 2b. On since 1.1.2; dark draws exactly as it did through 1.1.1. Settings → appearance → mode (the maintainer
 * 2026-10-30, "Your rec") chooses: automatic follows the phone, dark and light force one ([resolvesDark]); an upgrade
 * keeps dark until changed (AppSettings.settleAppearanceDefault).
 *
 * The appearance a mode draws: automatic is the phone's; dark and light override it. (The FOLLOWS_SYSTEM_APPEARANCE
 * switch that pinned dark through 1.1.1 shipped true from 1.1.2 on and is gone.)
 */
fun resolvesDark(mode: AppAppearanceMode, systemDark: Boolean): Boolean =
    when (mode) { AppAppearanceMode.AUTOMATIC -> systemDark; AppAppearanceMode.DARK -> true; AppAppearanceMode.LIGHT -> false }

/**
 * The theme the NEXT start's system splash takes (SplashScreen.setSplashScreenTheme, API 33+): automatic hands it to
 * the phone through Theme.Teemoon.Auto (values / values-night @color/window), since the manifest theme is dark, a picked mode names its own ground so a forced mode does not open on
 * the phone's colour. Below 33 the system theme decides (docs/ANDROID_NATIVE.md).
 */
fun splashThemeFor(mode: AppAppearanceMode): Int = when (mode) {
    AppAppearanceMode.AUTOMATIC -> R.style.Theme_Teemoon_Auto   // the phone's ground (values / values-night); the manifest theme is dark
    AppAppearanceMode.DARK -> R.style.Theme_Teemoon_Dark
    AppAppearanceMode.LIGHT -> R.style.Theme_Teemoon_Light
}

/**
 * The theme's colours that differ by role, light and dark — iOS `Palette` (teemoon/Settings/Appearance.swift (iOS v1.3.0)).
 * Change a value here, never at a use site; PaletteContrastTest keeps every text colour at 4.5:1 on its ground. Light values are pm's, approved as final (review entry light-theme-colors, the maintainer 2026-10-28).
 * Dark values are what Android drew before, except the verified green: #5CC78C, iOS's `teeVerified` (shipped there since
 * 08-01), replacing Android's #30D158 (design-system draft, pm 2026-11-29: one value for both apps, iOS's). The green TINT
 * stays #30D158: it is a setting, not the proof.
 */
object Palette {
    data class Pair(val light: Color, val dark: Color) { fun of(dark: Boolean) = if (dark) this.dark else light }

    /** Fills and icons: the brand orange in both appearances. Not for text on white (2.6:1). */
    val accentFill = Pair(light = Color(0xFFFF7A1A), dark = Color(0xFFFF7A1A))
    /** Text, links and the tint. */
    val accentText = Pair(light = Color(0xFFB65200), dark = Color(0xFFFF7A1A))
    /** TEE-verified. iOS's systemGreen fails as text on white. */
    val positiveText = Pair(light = Color(0xFF147A3A), dark = Color(0xFF5CC78C))
    val warningText = Pair(light = Color(0xFFA84D08), dark = Color(0xFFFF9F0A))
    /**
     * The warning MARK: one standard warning orange for the glyphs that warn — the incident sheet's triangle and the title
     * lock's orange state (backlog #9, pm's design call for 1.2.1 after the maintainer 2026-12-10 on the 1.2.0 sheet in light: "Why is
     * the color that awful"; it was [warningText]'s #A84D08, a text shade, which read brown as a fill). Apple's systemOrange
     * as it renders, NOT darkened: #FF9500 light, #FF9F0A dark. One token for every theme, never per screen. A mark, not
     * text: #FF9500 is 2.0:1 on the warm ground, so warning TEXT stays [warningText]. WarningOrangeTokenTest pins it.
     */
    val warningMark = Pair(light = Color(0xFFFF9500), dark = Color(0xFFFF9F0A))

    /** Every pair drawn as text, for the contrast test. */
    val textPairs = listOf("accentText" to accentText, "positiveText" to positiveText, "warningText" to warningText)
}

/**
 * PlatformColors, resolved for one appearance. Backgrounds run one way in dark mode
 * (system #000 < secondary #1C1C1E < tertiary #2C2C2E — tertiary is the LIGHTEST), which
 * is the ladder the raised state of a chip depends on; see Appearance.swift's note.
 */
data class TeemoonPalette(
    val dark: Boolean,
    val background: Color,
    val secondaryBackground: Color,
    val tertiaryBackground: Color,
    val groupedBackground: Color,
    val groupedCard: Color,
    val label: Color,
    val secondaryLabel: Color,
    val tertiaryLabel: Color,
    val separator: Color,
    val fill: Color,
    val orange: Color,
    val green: Color,
    val blue: Color,
    val red: Color,
    val gray: Color,
    val tint: Color,
    /** [Palette.accentFill]: the orange a fill or icon keeps when the tint (text) darkens in light. */
    val accentFill: Color,
    /** [tintOnFillColor]: the tint as TEXT on light's fills (#ECEAE6, #EEECE8); the tint itself in dark. */
    val tintOnFill: Color = tint,
    /**
     * accent.fill (1.2.0, the maintainer's "C", pm 2026-11-29): what a FILL takes — the send, a primary pill, a toggle that is on, the
     * download pill, the "choose where" chip, a progress bar. Light orange splits: the text is #B65200, the fill the brand
     * #FF7A1A under black. Every other tint, and dark, fills with its own tint.
     */
    val tintFill: Color = tint,
    // ── the theme layer (1.2.0 themes, ThemeEngine.kt). Each default is today's value, so a palette built the old way
    // (light / dark of a tint) draws exactly as before; a theme sets them from its ThemeColors.
    /** The user's turn in dark (light draws LightStyle.bubbleFill). */
    val bubble: Color = secondaryBackground,
    /** The dark sheet ladder [elevated] shifts to: UIKit's elevated #1C1C1E / #2C2C2E / #3A3A3C unless a theme names its own. */
    val sheetGround: Color = Color(0xFF1C1C1E), val sheetCard: Color = Color(0xFF2C2C2E), val sheetRaised: Color = Color(0xFF3A3A3C),
    /** A theme's own ink on its accent fill (null: [onTintFor] picks white or black). */
    val onAccentOwn: Color? = null,
    /** A link: the accent, underlined ([TeemoonColors.link]). */
    val link: Color = tint,
    /** The display title's colour ([ThemeTitle]). */
    val title: Color = label,
    /** The composer's placeholder: a hint at ~3:1 on the composer, dimmer than [secondaryLabel] (ThemeColors.placeholder). */
    val placeholder: Color = secondaryLabel,
    /** The outlined shape's stroke (ThemeShape.outlineWidth > 0). */
    val outline: Color = separator,
    /** The dark alert's message ([AlertColors]). */
    val alertMessage: Color = Color(0xFFEBEBF5).copy(alpha = 0.6f),
    /** A raised disc's 3:1 edge on the ground (JumpDark.edge). */
    val raisedEdge: Color = Color(0xFF636366),
    /** The selected segment of a segmented control in dark (SegmentedPicker). */
    val platter: Color = Color(0xFF69696F),
    /** A ring round the accent fills (ThemeColors.rim): null, none. */
    val fillRim: Color? = null,
    /** The title's word-art cycle (ThemeColors.titleCycle): empty, the one [title]. */
    val titleCycle: List<Color> = emptyList(),
) {
    /**
     * The ink on a tint fill (Material's onPrimary; [TintFill]): white where it reads at 4.5:1 or better on the tint, else
     * black (1.2.0, pm 2026-11-29: q12's rule for every tint). Light's text shades all take white; every dark tint takes
     * black (dark orange's white arrow was 2.61:1). TintFillContrastTest holds 4.5:1 for all 13 in both modes.
     */
    val onTint: Color get() = onAccentOwn ?: onTintFor(tintFill)

    companion object {
        /** White where it reads at 4.5:1 or better on [fill], else black ([onTint]'s rule). */
        fun onTintFor(fill: Color): Color = if ((1.05 / (fill.luminance() + 0.05)) >= 4.5) Color.White else Color.Black

        /**
         * Light is 1.2.0's warm pair (pm 2026-11-29, the design-system default; Lift's structure, 1.1.2): a warm ground
         * #F5F4F2 under white surfaces with Lift's soft shadow ([LightStyle]), the user's bubble #ECEAE6, separators #E6E3DE.
         * Warm ink: label #17140F, secondary #68625A, tertiary #8A847B (chevrons and disabled values: 3.37:1 on the ground,
         * not a text tier; the composer's placeholder takes the secondary). It replaced Lift's cool grey (#F1F2F4, ink
         * #0F1318 / #5D6470 / #6F7682). PaletteContrastTest holds every text pair at AA.
         */
        fun light(tint: AppTintColor) = TeemoonPalette(
            dark = false,
            background = Color(0xFFF5F4F2), secondaryBackground = Color(0xFFECEAE6), tertiaryBackground = Color(0xFFFFFFFF),
            groupedBackground = Color(0xFFF5F4F2), groupedCard = Color(0xFFFFFFFF),
            placeholder = Color(0xFF989189), label = Color(0xFF17140F), secondaryLabel = Color(0xFF68625A), tertiaryLabel = Color(0xFF8A847B), separator = Color(0xFFE6E3DE),
            fill = Color(0xFFEEECE8),
            orange = Palette.warningText.light, green = Palette.positiveText.light, blue = Color(0xFF1A5FD0), red = Color(0xFFD70015), gray = Color(0xFF7A818C),
            tint = tintColor(tint, dark = false), accentFill = Palette.accentFill.light, tintOnFill = tintOnFillColor(tint, dark = false),
            tintFill = if (tint == AppTintColor.ORANGE) Palette.accentFill.light else tintColor(tint, dark = false),
        )
        /** Dark is 1.1.1's, but for the tertiary: #78787C (was #636366), the glyph tier at 3:1 on the sheet card #2C2C2E (1.2.0). */
        fun dark(tint: AppTintColor) = TeemoonPalette(
            dark = true,
            background = Color(0xFF000000), secondaryBackground = Color(0xFF1C1C1E), tertiaryBackground = Color(0xFF2C2C2E),
            groupedBackground = Color(0xFF000000), groupedCard = Color(0xFF1C1C1E),
            placeholder = Color(0xFF68686F), label = Color(0xFFFFFFFF), secondaryLabel = Color(0xFF98989F), tertiaryLabel = Color(0xFF78787C), separator = Color(0xFF38383A),
            fill = Color(0x5C787880),
            orange = Palette.warningText.dark, green = Palette.positiveText.dark, blue = Color(0xFF0A84FF), red = Color(0xFFFF453A), gray = Color(0xFF8E8E93),
            tint = tintColor(tint, dark = true), accentFill = Palette.accentFill.dark,
        )

        /**
         * Appearance.swift's tint list, as the iOS system colors render in each appearance. The tint colours text and links
         * (and fills a button under white), so in light each takes a TEXT SHADE (1.1.2 light polish, the maintainer 2026-11-28: "Park
         * themes, fix light", then "If you need to revise tints or redesign tints then do so"): one set, all near OKLCH
         * L 0.54, each reading as its name and at 4.5:1 on the ground (#F1F2F4) and on white, no two closer than ΔE00 10.
         * Hue and chroma moved where the plain darkening left a near-twin or a muddy colour: red leans crimson (it sat
         * 7.8 from the orange), pink raspberry, blue a step toward cyan (away from indigo), teal bluer and mint a deeper sea
         * green (they were 10.4 apart), yellow an ochre, brown a warmer, lower-chroma tan, gray cool like the ink. Indigo
         * (5.04:1) and orange (Palette.accentText) passed as they were. Before, ten failed as text on the ground (BLUE 3.59,
         * GREEN 1.98, RED 3.17, PINK 3.26, PURPLE 3.69, TEAL 2.30, MINT 1.89, YELLOW 1.35, BROWN 3.13, GRAY 2.91); the iOS
         * system colour each replaced is beside it. Dark is unchanged. PaletteContrastTest holds the set: AA on both
         * grounds, and the ΔE00 floor.
         */
        /**
         * The accent-on-fill tone (1.2.0, pm 2026-11-29): the tint as TEXT on light's fills — the secondary background #ECEAE6
         * and the fill #EEECE8 — where the text shades read 4.25–4.39. The same hue, darkened in OKLCH lightness to 4.5:1 or
         * better on #ECEAE6 (so on #EEECE8 too); indigo and monochrome already passed. Dark returns the tint: its fills are the
         * panel and sheet rungs, where every dark tint holds 4.5:1 (PaletteContrastTest).
         */
        fun tintOnFillColor(tint: AppTintColor, dark: Boolean): Color = if (dark) tintColor(tint, dark = true) else when (tint) {
            // each at its dark tint's exact OKLCH hue (the maintainer's "C", pm 2026-11-29); orange's #BD3C02 drifted 10° red and is gone
            AppTintColor.ORANGE -> Color(0xFFAC4D00); AppTintColor.BLUE -> Color(0xFF0368CD); AppTintColor.GREEN -> Color(0xFF027A2A)
            AppTintColor.RED -> Color(0xFFD30C12); AppTintColor.PINK -> Color(0xFFCE1645); AppTintColor.PURPLE -> Color(0xFF9741C2)
            AppTintColor.INDIGO -> Color(0xFF5856D6); AppTintColor.TEAL -> Color(0xFF026776); AppTintColor.MINT -> Color(0xFF017674)
            AppTintColor.YELLOW -> Color(0xFF7D6800); AppTintColor.BROWN -> Color(0xFF846337); AppTintColor.GRAY -> Color(0xFF696970)
            AppTintColor.MONOCHROME -> Color(0xFF000000)
        }

        fun tintColor(tint: AppTintColor, dark: Boolean): Color = when (tint) {
            // ML.accent (#FF7A1A), the product orange in both appearances — NOT systemOrange (#FF9F0A / #FF9500), which
            // read yellower than every iOS capture until the numbers were compared (2026-09-05). The tint colours text and
            // links, so light takes the text shade (iOS: the window tint is Palette.accentText).
            AppTintColor.ORANGE -> Palette.accentText.of(dark)
            // dark: six tints lifted in OKLCH lightness, hue kept, to 4.5:1 as text on the sheet card #2C2C2E (1.2.0, pm
            // 2026-11-29; before: blue #0A84FF 3.82, gray #8E8E93 4.27, indigo #5E5CE6 2.75, pink #FF375F 3.96, purple
            // #BF5AF2 3.96, red #FF453A 4.09). The rest already held it.
            // light (the maintainer's "C", pm 2026-11-29): every text tone sits at its dark tint's exact OKLCH hue, re-solved to 4.5:1 on
            // the ground #F5F4F2 and white; before, pink drifted 20°, gray 22°, brown 18°, mint 14°, yellow 13°, teal 10°, red 6°.
            // Teal is darker than the solve's floor so it stays apart from mint (ΔE00 10.2).
            AppTintColor.BLUE -> if (dark) Color(0xFF3B93FE) else Color(0xFF066CD2)     // light: iOS #007AFF
            AppTintColor.GREEN -> if (dark) Color(0xFF30D158) else Color(0xFF037F2C)    // light: iOS #34C759
            AppTintColor.RED -> if (dark) Color(0xFFFF5A4D) else Color(0xFFD9191A)      // light: iOS #FF3B30
            AppTintColor.PINK -> if (dark) Color(0xFFFF566E) else Color(0xFFD5214A)     // light: iOS #FF2D55
            AppTintColor.PURPLE -> if (dark) Color(0xFFCA65FE) else Color(0xFF9C46C7)   // light: iOS #AF52DE
            AppTintColor.INDIGO -> if (dark) Color(0xFF8087FE) else Color(0xFF5856D6)   // passes as it is (5.04:1)
            AppTintColor.TEAL -> if (dark) Color(0xFF40C8E0) else Color(0xFF026776)     // light: iOS #30B0C7
            AppTintColor.MINT -> if (dark) Color(0xFF63E6E2) else Color(0xFF017A78)     // light: iOS #00C7BE
            AppTintColor.YELLOW -> if (dark) Color(0xFFFFD60A) else Color(0xFF836D06)   // light: iOS #FFCC00
            AppTintColor.BROWN -> if (dark) Color(0xFFAC8E68) else Color(0xFF8A683C)    // light: iOS #A2845E
            AppTintColor.GRAY -> if (dark) Color(0xFF939398) else Color(0xFF6D6D74)     // light: iOS #8E8E93
            AppTintColor.MONOCHROME -> if (dark) Color(0xFFFFFFFF) else Color(0xFF000000)
        }
    }
}

/**
 * The ELEVATED palette: what UIKit resolves inside a presented sheet in dark mode — the whole ladder shifts one rung
 * (systemBackground #1C1C1E, secondary #2C2C2E, tertiary #3A3A3C; grouped ground #1C1C1E with #2C2C2E cards), so
 * a sheet reads as a lighter surface over the black chat. Light mode is unchanged: iOS elevates nothing there.
 * Measured on the tag's captures 2026-09-04 (sheet ground 28,28,30; card 44,44,46) after the port shipped sheets on
 * the base ladder (black ground, #1C1C1E cards) and nobody looked at the numbers.
 */
fun TeemoonPalette.elevated(): TeemoonPalette = if (!dark) this else copy(
    // a theme's own ladder (ThemeColors.sheetGround …); the defaults are the values above
    background = sheetGround, secondaryBackground = sheetCard, tertiaryBackground = sheetRaised,
    groupedBackground = sheetGround, groupedCard = sheetCard,
)

/**
 * How light draws its chrome — Lift's floating objects (1.1.2 light round 2b, picked 2026-11-25): white surfaces with a
 * soft shadow and a 0.5dp hairline, transparent hairline chips, and the send's four looks. [LocalLightStyle] is null in
 * dark, where every call site keeps the exact drawing it had through 1.1.1: that is how dark stays byte-identical.
 */
data class LightStyle(
    /** The floating controls' surface (header capsules, composer, search) and the 0.5dp hairline every edge uses. */
    val surface: Color, val hairline: Color, val hairlineStrong: Color, val hairlineWidth: Dp,
    /** Compose shadow, ambient = spot [shadowColor]: header capsules and composer 10dp, cards 3dp, the user bubble 2dp. */
    val controlElevation: Dp, val cardElevation: Dp, val shadowColor: Color,
    /** Cards (settings groups, the chats list, trust evidence): white, 14dp corners. */
    val cardSurface: Color, val cardRadius: Dp,
    /** The developer card's 1dp edge on the ground (the request panel, 1.1.2 light polish). */
    val panelEdge: Color,
    /** Chips and choices: transparent with the hairline; selected = this faint fill and the strong hairline. */
    val chipSelectedFill: Color,
    /**
     * The send: idle (a quiet grey), stop (an ink disc, a light square). Ready is the user's tint under a white arrow, as in
     * dark (design-system draft, pm 2026-11-29, pick 3; it was the fixed text orange #C2410C): every light tint takes white
     * at 4.5:1 or better (PaletteContrastTest.everyTintReadsAtAAInLight).
     */
    val sendIdle: Color, val sendIdleGlyph: Color, val stopFill: Color, val stopGlyph: Color,
    /** The composer's placeholder ([COMPOSER_PLACEHOLDER]): light's side of ThemeColors.placeholder. */
    val composerPlaceholder: Color,
    /** The user's turn, the only bubble: white, its hairline edge and a 2dp shadow. */
    val bubbleFill: Color, val bubbleEdge: Color, val bubbleElevation: Dp,
    /** The chat transcript's side margins and the gap between turns (dark: 16 / 16). */
    val transcriptMargin: Dp, val turnGap: Dp,
) {
    companion object {
        /**
         * Lift's tokens (round2b NOTES.md, "Tokens"), warmed for 1.2.0 (pm 2026-11-29): the hairline and shadow take the warm
         * ink #17140F (was the cool #1B2433) at the same 14% / 35% / 5%; the developer card's edge #DCD7CF (was #D5DAE1).
         */
        val LIFT = LightStyle(
            surface = Color(0xFFFFFFFF), hairline = Color(0x2417140F), hairlineStrong = Color(0x5917140F), hairlineWidth = 0.5.dp,
            controlElevation = 10.dp, cardElevation = 3.dp, shadowColor = Color(0xFF17140F),
            cardSurface = Color(0xFFFFFFFF), cardRadius = 14.dp, panelEdge = Color(0xFFDCD7CF), chipSelectedFill = Color(0x0D17140F),
            // 1.1.2 light polish (the maintainer 2026-11-28, "Park themes, fix light"; agreed with iOS, pm 2026-11-28): the ready disc
            // was #E25B0B, 3.66:1 under its white arrow, then the text orange (Palette.accentText, 5.18:1), now the tint (pick 3); the idle disc was a
            // flat #E6E8EC, now the ink at 8% over the composer (its arrow 3.99:1 on it); the placeholder was the tertiary ink
            // (#6F7682, 4.08:1 on the ground), now the secondary (#5D6470, 5.32:1).
            // 1.2.0 (pm 2026-11-29): the warm ink for idle and stop, the secondary #68625A for the placeholder, and the user's
            // bubble a flat warm #ECEAE6 on the ground (Lift's was white with an edge and a 2dp shadow)
            sendIdle = Color(0xFF17140F).copy(alpha = 0.08f), sendIdleGlyph = Color(0xFF6F6A62),
            // the placeholder a hint, not content (the maintainer 2026-11-30, "is the message placeholder in composer too visible?"):
            // #989189, 3.11:1 on the white composer, ink2's hue; it was ink2 #68625A at 6.03:1 and competed with typed text
            stopFill = Color(0xFF17140F), stopGlyph = Color.White, composerPlaceholder = Color(0xFF989189),
            bubbleFill = Color(0xFFECEAE6), bubbleEdge = Color.Transparent, bubbleElevation = 0.dp,
            transcriptMargin = 22.dp, turnGap = 24.dp,
        )
    }
}

/**
 * Light's chrome, or null in dark. Dynamic, as [LocalTeemoonPalette] and [LocalTheme]: the theme row's slide previews a
 * theme's colours at every slot change (iOS), and a static local re-runs every composable under the root on a new
 * value, reader or not (~55 ms of the Pixel's ~85 ms slot-change frame, fix/120-row-frame-cost); a dynamic one re-runs
 * only the composables that read it.
 */
val LocalLightStyle = compositionLocalOf<LightStyle?> { null }

val LocalTeemoonPalette = compositionLocalOf { TeemoonPalette.dark(AppTintColor.ORANGE) }

/**
 * The theme root's colours as snapshot state, for reads in the DRAW phase (a drawBehind, a text's colour producer, a layer
 * block): one instance per [TeemoonTheme], so the local never changes and reading it re-runs nothing; a re-theme writes
 * the new palette and light chrome here and only the draws that read them redraw. The theme row's slide previews a colour
 * at each slot change (iOS): a colour read in composition re-runs its composable each time (the Pixel's release
 * build: 76 of 84 frames over 16.6 ms at a slot change), a colour read here does not (ThemeRowFrameCostTest).
 */
@Stable
class ThemeColorsState(palette: TeemoonPalette, light: LightStyle?, spec: ThemeSpec = Themes.TEEMOON) {
    var palette by mutableStateOf(palette)
    var light by mutableStateOf(light)
    /** The theme drawn (its colour sets). */
    var spec by mutableStateOf(spec)
}
val LocalThemeColors = staticCompositionLocalOf { ThemeColorsState(TeemoonPalette.dark(AppTintColor.ORANGE), null) }

/** Every link's decoration: underlined, whatever its colour ([TeemoonColors.link]). */
val LinkUnderline = androidx.compose.ui.text.style.TextDecoration.Underline

/** The palette the kit reads directly — the semantic colors Material has no slot for. */
object TeemoonColors {
    val palette: TeemoonPalette @Composable get() { if (FrameCostArms.trace) FrameCostArms.paletteReads++; return LocalTeemoonPalette.current }
    val secondaryBackground: Color @Composable get() = palette.secondaryBackground
    val tertiaryBackground: Color @Composable get() = palette.tertiaryBackground
    val groupedBackground: Color @Composable get() = palette.groupedBackground
    val groupedCard: Color @Composable get() = palette.groupedCard
    /** A sheet's pinned band (the where sheet's reasoning bar): [sheetBand]. */
    val sheetBand: Color @Composable get() = sheetBand(palette)
    val background: Color @Composable get() = palette.background
    val label: Color @Composable get() = palette.label
    val secondaryLabel: Color @Composable get() = palette.secondaryLabel
    val tertiaryLabel: Color @Composable get() = palette.tertiaryLabel
    val separator: Color @Composable get() = palette.separator
    val fill: Color @Composable get() = palette.fill
    /**
     * A chip inside the composer's panel (COMPOSER_PANEL.md: plain capsules on the tertiary fill): the tertiary background
     * in the dark; in the light that rung is white, the chat's own ground, so the system fill stands in (as Capsule's raised).
     */
    val panelChip: Color @Composable get() = if (palette.dark) palette.tertiaryBackground else palette.fill
    /** TEE-verified. Semantic: never the tint, never composed into copy. */
    val verified: Color @Composable get() = palette.green
    val blue: Color @Composable get() = palette.blue
    val red: Color @Composable get() = palette.red
    /** The trust warning (TrustTone.ADVISORY): fixed, and only for what the trust record says. */
    val orange: Color @Composable get() = palette.orange
    /**
     * A warning that is not about trust — context truncated, a download reconnecting, a model retiring, an error card's edge
     * (design-system draft, pm 2026-11-29, pick 5): its own role, so the two can part later; today the same value as [orange].
     */
    val warning: Color @Composable get() = palette.orange
    /** [Palette.warningMark]: the warning triangle's and the orange lock's colour, the same in every theme (backlog #9). */
    val warningMark: Color @Composable get() = Palette.warningMark.of(palette.dark)
    val gray: Color @Composable get() = palette.gray
    val tint: Color @Composable get() = palette.tint
    /** The tint as text on a fill (the secondary background, the fill): [TeemoonPalette.tintOnFill]. */
    val tintOnFill: Color @Composable get() = palette.tintOnFill
    /** accent.fill: [TeemoonPalette.tintFill], under [TintFill.ink]. */
    val tintFill: Color @Composable get() = palette.tintFill
    /**
     * A link: the accent (the user's tint), always drawn UNDERLINED ([LinkUnderline]) so it stays apart from body text and
     * from a text action (pm 2026-11-29, after the maintainer's "shouldnt the link color be part of the theme?" on q2; the fixed blue
     * #1A5FD0 / #0099FF of pick 2 is gone).
     */
    val link: Color @Composable get() = palette.link
}

private fun TeemoonPalette.scheme(): ColorScheme {
    // the ink that reads at 4.5:1 on the tint (onTint): white on light's shades, black on every dark tint
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = tint, onPrimary = onTint, primaryContainer = tint.copy(alpha = 0.18f), onPrimaryContainer = label,
        secondary = gray, onSecondary = Color.White, secondaryContainer = secondaryBackground, onSecondaryContainer = label,
        tertiary = orange, onTertiary = Color.White, tertiaryContainer = orange.copy(alpha = 0.18f), onTertiaryContainer = label,
        background = background, onBackground = label,
        surface = background, onSurface = label,
        surfaceVariant = secondaryBackground, onSurfaceVariant = secondaryLabel,
        surfaceContainerLowest = background, surfaceContainerLow = secondaryBackground, surfaceContainer = secondaryBackground,
        surfaceContainerHigh = tertiaryBackground, surfaceContainerHighest = tertiaryBackground,
        surfaceTint = Color.Transparent,
        outline = separator, outlineVariant = separator,
        error = red, onError = Color.White, errorContainer = red.copy(alpha = 0.18f), onErrorContainer = label,
        inverseSurface = label, inverseOnSurface = background, scrim = Color.Black,
    )
}

/** The iOS text scale (Dynamic Type "large"): 34/28/22/20/17/16/15/13/12/11, mapped onto the Material slots the screens use. */
fun teemoonTypography(family: FontFamily, scale: Float): Typography {
    fun style(size: Int, weight: FontWeight = FontWeight.Normal, line: Int = (size * 1.3f).toInt()) =
        TextStyle(fontFamily = family, fontSize = (size * scale).sp, fontWeight = weight, lineHeight = (line * scale).sp)
    return Typography(
        displayLarge = style(34, FontWeight.Bold), displayMedium = style(28, FontWeight.Bold), displaySmall = style(22, FontWeight.Bold),
        headlineLarge = style(28, FontWeight.Bold), headlineMedium = style(22, FontWeight.Bold), headlineSmall = style(20, FontWeight.SemiBold),
        titleLarge = style(20, FontWeight.SemiBold), titleMedium = style(17, FontWeight.SemiBold), titleSmall = style(15, FontWeight.SemiBold),
        bodyLarge = style(17), bodyMedium = style(16), bodySmall = style(13),
        labelLarge = style(15, FontWeight.Medium), labelMedium = style(13, FontWeight.Medium), labelSmall = style(12),
    )
}

/**
 * A theme's display font on the display and headline slots. Its families are single-weight, so the slots draw it at its
 * own weight rather than a synthesised bold. Null: the typography as it was.
 */
fun Typography.withDisplay(display: FontFamily?): Typography {
    if (display == null) return this
    fun TextStyle.d() = copy(fontFamily = display, fontWeight = FontWeight.Normal)
    return copy(displayLarge = displayLarge.d(), displayMedium = displayMedium.d(), displaySmall = displaySmall.d(),
        headlineLarge = headlineLarge.d(), headlineMedium = headlineMedium.d(), headlineSmall = headlineSmall.d())
}

/** [cut]: the chosen width's own face, loaded ([FlexCuts]); null is the standard width. */
fun AppFontDesign.family(cut: FontFamily? = null): FontFamily = when (this) {
    AppFontDesign.MONOSPACED -> FontFamily.Monospace
    AppFontDesign.SERIF -> FontFamily.Serif
    AppFontDesign.ROUNDED -> FontFamily.SansSerif   // Android's system font has no rounded cut
    // iOS applies `.fontWidth` to the standard design only (the width row is disabled for the others), and so does this
    AppFontDesign.STANDARD -> cut ?: FontFamily.SansSerif
}

/**
 * SF's width cuts on the system's Roboto Flex: its `wdth` axis runs 25–151. Values pick the same relative widths as
 * SF Compressed / Condensed / Expanded against the regular cut.
 */
fun AppFontWidth.wdth(): Float? = when (this) {
    AppFontWidth.COMPRESSED -> 62.5f; AppFontWidth.CONDENSED -> 82f; AppFontWidth.EXPANDED -> 125f; AppFontWidth.STANDARD -> null
}

/** Android ships Roboto Flex in /system/fonts (API 33 on, so every supported release; both the AVD and the Pixel have it). Read in place — no bundled font. */
internal val ROBOTO_FLEX = File("/system/fonts/RobotoFlex-Regular.ttf")

/**
 * The standard design's fonts at [this] width, or null for STANDARD — and null where the system has no Roboto Flex,
 * so the choice reads as the standard width there. The default `sans-serif` (Roboto) has a `wdth` axis too, but only
 * 75–100: it cannot expand. Reads the disk (the file's presence), so only [FlexCuts] calls it, on its lane.
 */
@OptIn(ExperimentalTextApi::class)
internal fun AppFontWidth.flexFonts(file: File = ROBOTO_FLEX): List<Font>? {
    val w = wdth() ?: return null
    if (!file.canRead()) return null
    return listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { weight ->
        Font(file, weight = weight, variationSettings = FontVariation.Settings(
            FontVariation.weight(weight.weight), FontVariation.width(w)))
    }
}

/**
 * The step on top of the phone's font scale, which `sp` already carries: iOS's Dynamic Type body sizes around "large"
 * (xSmall 14, small 15, medium 16, large 17, xLarge 19), so each choice draws as on iOS. Before 1.1.0 medium
 * was 1.0 here — iOS's large — one step above iOS's medium.
 */
fun AppFontSize.scale(): Float = when (this) {
    AppFontSize.XSMALL -> 14f / 17; AppFontSize.SMALL -> 15f / 17; AppFontSize.MEDIUM -> 16f / 17; AppFontSize.SYSTEM -> 1f; AppFontSize.XLARGE -> 19f / 17
}

/** Radii: 24 for the composer pill and buttons, 20 for grouped cards and bubbles, 12 for panels, 8 for small controls. */
val TeemoonShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun TeemoonTheme(
    tint: AppTintColor = AppTintColor.ORANGE,
    fontDesign: AppFontDesign = AppFontDesign.STANDARD,
    fontSize: AppFontSize = AppFontSize.SYSTEM,
    fontWidth: AppFontWidth = AppFontWidth.STANDARD,
    /**
     * Dark or light. iOS pins `UIUserInterfaceStyle: Dark` in Info.plist (teemoonApp.swift:613: light mode "was never
     * designed, only inherited"); the first port followed the system theme with an undesigned light, so a Play install on
     * a light-mode Pixel opened white (the user, 2026-10-12) and the app was pinned dark through 1.1.1. Light is designed
     * now (Lift, 1.1.2): MainActivity passes the mode's answer ([resolvesDark]). The default stays dark,
     * so a test that names no appearance draws what it always drew.
     */
    dark: Boolean = true,
    /**
     * The theme (1.2.0, ThemeEngine.kt): its palette, light chrome, fonts, shapes, title, background and mascot. Null keeps
     * the [tint] path, which is how every snapshot that names no theme draws what it always drew; the app passes the
     * user's theme (AppSettings.appTheme), and [tint] is then unused: the tints retire with the theme cards.
     */
    theme: ThemeSpec? = null,
    /**
     * The theme Material's colour scheme is made from; null: [theme]. The root passes the SAVED theme while the theme row
     * previews another's colours: Material's scheme is a static local (M3 1.4), so a new scheme re-runs the whole app; the
     * screens under a preview (the chat) read the palette ([TeemoonColors]), never the scheme, and the scheme follows on
     * the lift's save.
     */
    materialFrom: ThemeSpec? = null,
    content: @Composable () -> Unit,
) {
    val spec = theme ?: Themes.TEEMOON
    val palette = theme?.palette(dark) ?: if (dark) TeemoonPalette.dark(tint) else TeemoonPalette.light(tint)
    // The label color is provided here, not by a Surface: screens paint their own ground (chat on the system
    // background, lists on the grouped one), and text without an explicit color must still be the label in the dark.
    val lightStyle = if (dark) null else spec.lightStyle
    // the theme's body font stands in for the standard design at the standard width; a design or width the user picked wins
    val themeBody = spec.type.body.takeIf { fontDesign == AppFontDesign.STANDARD && fontWidth == AppFontWidth.STANDARD }
    val family = bodyFamily(fontDesign, fontWidth, themeBody)
    val scale = fontSize.scale()
    val baseType = remember(family, scale, spec.type.display) { teemoonTypography(family, scale).withDisplay(spec.type.display) }
    // light (Lift): the reply reads airier — 17/26 instead of 17/22; secondary text 15/20. Dark keeps its scale.
    val type = if (dark) baseType else remember(baseType) { baseType.copy(
        bodyLarge = baseType.bodyLarge.copy(lineHeight = baseType.bodyLarge.fontSize * (26f / 17f)),
        bodyMedium = baseType.bodyMedium.copy(fontSize = baseType.bodyMedium.fontSize * (15f / 16f), lineHeight = baseType.bodyMedium.fontSize * (20f / 16f))) }
    // Material's scheme, one instance per palette (ColorScheme has no equals: a fresh one each composition re-ran the app)
    val schemePalette = materialFrom?.palette(dark) ?: palette
    val scheme = remember(schemePalette) { schemePalette.scheme() }
    val presence = remember { TrustPresence() }
    // the draw phase's colours: written after this composition applies, before its frame draws
    val colours = remember { ThemeColorsState(palette, lightStyle, spec) }
    androidx.compose.runtime.SideEffect { colours.palette = palette; colours.light = lightStyle; colours.spec = spec }
    CompositionLocalProvider(LocalTeemoonPalette provides palette, LocalContentColor provides palette.label, LocalLightStyle provides lightStyle,
        LocalThemeColors provides colours, LocalTheme provides spec, LocalThemeAxes provides (materialFrom ?: spec), LocalTrustPresence provides presence, LocalReduceMotion provides systemReducesMotion()) {
        MaterialTheme(colorScheme = scheme, typography = type, shapes = TeemoonShapes) {
            CompositionLocalProvider(LocalContentColor provides palette.label, content = content)
        }
    }
}

/**
 * A sheet's pinned band, the where sheet's reasoning bar (the maintainer 2026-11-13, "Do 1 and 3"): part of the sheet's frame, not
 * another row, so neither the sheet's ground nor the groups' fill — halfway between them, one step off each (dark
 * elevated: #1C1C1E ground, #2C2C2E cards → #242426; light: #F2F2F7, white → #F9F9FB). iOS draws its band in `.bar`.
 */
fun sheetBand(p: TeemoonPalette): Color = androidx.compose.ui.graphics.lerp(p.groupedBackground, p.groupedCard, 0.5f)
