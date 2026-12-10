// design: Android leads (1.2.0 themes; the maintainer, pm 2026-11-29: "Lets include themes in 1.2"; scope private notes,
//         "themes are the 1.3 headline" and its DECISION lines; the token roles and R1 in private notes).
//         iOS ports from this commit. No Swift source yet: this file is the definition.
// ports (the row's slide preview only): teemoon/Settings/ThemeTokens.swift (iOS v1.2.0; previewing(colorsFrom:)),
//         teemoon/Settings/AppSettings.swift (iOS v1.2.0; shownTokens: the saved theme, or the preview's colours over it).
//
// A theme is the unit of the whole look: values on independent axes (ThemeSpec) — palette (a light and a dark token set on
// the existing roles, with their block inks), typography (a display, a body and a block face), shape (corners, the outline,
// the bubble and the send), background (a pattern and a big art layer), layout (plain or poster), title (plain, sticker or
// banner), reply treatment (lead, numbers, markers, headings), character (the jump character), hero art and motion. The
// engine reads fields only: no theme id is ever checked, and any theme may take any value on any axis (ThemeAxesTest
// proves it with two themes that exist only in the tests). The trust rules are the engine's, not a theme's
// (drawnLayout and its kin). Themes are data (Themes.kt). There is no accent override inside a theme: it would break the theme's tuned
// contrast (pm DECISION 2026-11-29, "one picker, theme cards only").
package ai.teemoon.app

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.hypot
import kotlin.math.pow

/**
 * The stored id ("appTheme") and the theme's name on its card ([label]). The names are the maintainer's WORDING GO (pm
 * private notes, 2026-11-29, "Yes, as written": teemoon, mochi, nap cat, cloud sheep; lowercase), and the round-2
 * cute themes' (WORDING GO 2026-12-01, themes-1.1.md line 476: pond, slow sloth, axolotl, shiba). ApprovedThemeWording120Test
 * pins them.
 *
 * A class, not an enum: the store build defines the shipping seven here, and the later themes (src/laterThemes,
 * LaterThemeIds) add theirs only when they are compiled in, so the store build carries none of their names. Equal by
 * [stored].
 */
class ThemeId internal constructor(val stored: String, val label: String) {
    override fun equals(other: Any?) = other is ThemeId && other.stored == stored
    override fun hashCode() = stored.hashCode()
    override fun toString() = stored

    companion object {
        val TEEMOON = ThemeId("teemoon", "teemoon"); val MOCHI = ThemeId("mochi", "mochi")
        val NAP_CAT = ThemeId("napCat", "nap cat")
        // cloud sheep's id is LaterThemeIds.CLOUD_SHEEP since 2026-12-03 (kept for later: the maintainer in pm, "with the body its the odd man out")
        // the cute themes of round 2: WORDING GO 2026-12-01 (the maintainer in pm, "Yes, as written"; themes-1.1.md line 476)
        val POND = ThemeId("pond", "pond"); val SLOW_SLOTH = ThemeId("slowSloth", "slow sloth")
        val AXOLOTL = ThemeId("axolotl", "axolotl"); val SHIBA = ThemeId("shiba", "shiba")

        /** Every id this build defines, shown and hidden, in order (Themes.defined). */
        val entries: List<ThemeId> get() = Themes.defined.map { it.id }

        /**
         * A stored id as the theme it reads as, case-insensitively; always a SHOWN theme. A shown theme's id reads as
         * itself; a hidden or removed one's goes through [ThemeMigration.hidden] (in the store build the hidden themes are
         * not defined at all, and read the same way); anything else is null (the caller falls back to the tint, then the
         * default). The stored value itself is never rewritten here, so a theme that comes back brings its users with it.
         */
        fun from(stored: String?): ThemeId? {
            if (stored == null) return null
            val shown = Themes.all.firstOrNull { it.id.stored.equals(stored, ignoreCase = true) }
            return shown?.id ?: ThemeMigration.hidden.entries.firstOrNull { it.key.equals(stored, ignoreCase = true) }?.value
        }
    }
}

/**
 * One mode's tokens, by role. Every [TeemoonPalette] field has a role here, so a theme draws every screen with no literal
 * of its own ([toPalette]). The roles:
 * - grounds: [ground] (the chat and grouped pages), [panel] (the composer, chips, dark bubbles; light's warm fill rung),
 *   [card] (grouped cards), [raised] (the lightest dark rung, light's white), [bubble] (the user's turn);
 * - lines: [separator] (hairlines), [outline] (the outlined shape's stroke and the mascot's ink);
 * - ink: [ink], [ink2] (secondary text, ≥4.5:1), [ink3] (chevrons and disabled glyphs, ≥3:1, not a text tier);
 * - accent (R1: only what you can act on): [accentFill] under [onAccent] (send, primary pills, toggles on),
 *   [accentText] (text actions), [accentOnFill] (the same as text on [bubble] and [fill]), [link] (always underlined);
 * - [title]: the display title's colour;
 * - [placeholder]: the composer's hint ("message"): a hint, not content (the maintainer 2026-11-30: "is the message placeholder in
 *   composer too visible?"): ~3.1:1 over the composer's bare fill (light: [liftStyle]'s surface; dark: [panel]) — the
 *   composer is opaque, so the pattern never draws under it (pm 2026-11-30) — never under 3:1, and always dimmer than
 *   [ink2]; ink2's hue, dimmed (Apple's placeholderText);
 * - trust: [ok], [warning], [danger] — hue fixed, lightness re-solved per theme only where a ground needs it;
 * - dark sheets: [sheetGround], [sheetCard], [sheetRaised] ([elevated]); [raisedEdge] (a raised disc's 3:1 edge),
 *   [platter] (a segmented control's selected segment), [alertMessage].
 */
data class ThemeColors(
    val ground: Color, val panel: Color, val card: Color, val raised: Color, val bubble: Color,
    val separator: Color, val outline: Color,
    val ink: Color, val ink2: Color, val ink3: Color, val fill: Color,
    val accentFill: Color, val onAccent: Color, val accentText: Color, val accentOnFill: Color, val link: Color,
    val title: Color, val placeholder: Color,
    val ok: Color, val warning: Color, val danger: Color, val blue: Color, val gray: Color,
    val sheetGround: Color = Color(0xFF1C1C1E), val sheetCard: Color = Color(0xFF2C2C2E), val sheetRaised: Color = Color(0xFF3A3A3C),
    val raisedEdge: Color = Color(0xFF636366), val platter: Color = Color(0xFF69696F),
    val alertMessage: Color = Color(0xFFEBEBF5).copy(alpha = 0.6f),
    /** A ring round every accent fill (the coconut can's red rim, 2dp: send, primary pills); null: none. */
    val rim: Color? = null,
    /** Word-art: the chat title's characters cycle these colours, spaces skipped (the coconut can); empty: the one [title]. Other titles take [title]. */
    val titleCycle: List<Color> = emptyList(),
    /**
     * The block inks (ThemePoster.kt): the colours of everything drawn as a solid block (a banner title, the poster's panels,
     * stickers, columns and face, heading and section banners, markers, the lead line). Null: derived from the roles above
     * ([BlockInks.derive]), so every palette can wear every layout, title and reply treatment.
     */
    val blocks: BlockInks? = null,
) {
    /** This set's block inks: its own, or derived from its roles. */
    fun blockInks(): BlockInks = blocks ?: BlockInks.derive(this)

    /** The palette every screen reads. The default theme's equals [TeemoonPalette.light] / [TeemoonPalette.dark] of orange (ThemeEngineTest). */
    fun toPalette(dark: Boolean): TeemoonPalette = TeemoonPalette(
        dark = dark, background = ground, secondaryBackground = panel, tertiaryBackground = raised,
        groupedBackground = ground, groupedCard = card,
        label = ink, secondaryLabel = ink2, tertiaryLabel = ink3, separator = separator, fill = fill,
        orange = warning, green = ok, blue = blue, red = danger, gray = gray,
        tint = accentText, accentFill = accentFill, tintOnFill = accentOnFill, tintFill = accentFill,
        bubble = bubble, sheetGround = sheetGround, sheetCard = sheetCard, sheetRaised = sheetRaised,
        // only when it differs from what the palette would pick on its own, so the default's palette is today's exactly
        onAccentOwn = onAccent.takeIf { it != TeemoonPalette.onTintFor(accentFill) },
        link = link, title = title, placeholder = placeholder, outline = outline, alertMessage = alertMessage, raisedEdge = raisedEdge, platter = platter,
        fillRim = rim, titleCycle = titleCycle,
    )

    /** Light's chrome for this set (Lift's structure): the ink's hairlines and shadow, white-ish surfaces, the ink2 idle glyph. */
    fun liftStyle(): LightStyle = LightStyle.LIFT.copy(
        surface = card, hairline = ink.copy(alpha = 0x24 / 255f), hairlineStrong = ink.copy(alpha = 0x59 / 255f), shadowColor = ink,
        cardSurface = card, panelEdge = separator, chipSelectedFill = ink.copy(alpha = 0x0D / 255f),
        sendIdle = ink.copy(alpha = 0.08f), sendIdleGlyph = ink2, stopFill = ink, stopGlyph = ground, composerPlaceholder = placeholder,
        bubbleFill = bubble,
    )
}

/** The bubble: filled ([FILL]), or filled with the theme's [ThemeColors.outline] around it ([OUTLINE], the cute themes). */
enum class BubbleStyle { FILL, OUTLINE }
/** The send: the accent disc ([DISC]), or the disc with the outline's ring ([RINGED]). */
enum class SendShape { DISC, RINGED }
/**
 * The title axis: how a title is lettered. [PLAIN] (the display face, word-art where the palette has a cycle), [STICKER]
 * (a stroke under the fill, and a soft shadow in light), [BANNER] (the chat's title block as a framed block of heavy
 * lettering with the cells strip and the trust stamp, ThemePoster.kt; list section labels as banners). Any layout takes any
 * title.
 */
enum class TitleStyle { PLAIN, STICKER, BANNER }

/**
 * The corners of the shape axis: [ROUND] (the radii below, as the kit gives them) or [SQUARE] (every corner the theme draws
 * is square: controls, cards, the composer, the bubble, the search pill).
 */
enum class Corners { ROUND, SQUARE }

/**
 * The shape axis: corners, the outline and the two shaped controls. The default's values are today's (bubble 24, composer 30).
 * [corners] SQUARE squares every radius ([radius]); [flat] drops the floating chrome (no shadow under a card or a control,
 * no disc under the title bar's glyphs).
 */
data class ThemeShape(
    val bubbleRadius: Dp = 24.dp, val panelRadius: Dp = ComposerSpacing.PANEL_RADIUS,
    val outlineWidth: Dp = 0.dp, val bubble: BubbleStyle = BubbleStyle.FILL, val send: SendShape = SendShape.DISC,
    val corners: Corners = Corners.ROUND, val flat: Boolean = false,
) {
    /** [r] as this shape draws it: itself, or 0 when the corners are square. */
    fun radius(r: Dp): Dp = if (corners == Corners.SQUARE) 0.dp else r
}

/**
 * The fonts: bundled OFL files in res/font (app/src/main/assets/licenses/fonts holds each licence and sha256). Null is the
 * system font. Sizes stay in sp, so the phone's font scale applies; a script a bundled font lacks falls back to the
 * system's font for it (Android's font fallback chain: the Latin subsets name only Latin).
 */
data class ThemeType(val display: FontFamily? = null, val body: FontFamily? = null,
    /**
     * The block face: banners, the lead line, enlarged numbers, the poster's hero lettering and stickers (heavy lettering on
     * a solid block). Null: the display face, else the system font at [heavyWeight].
     */
    val heavy: FontFamily? = null, val heavyWeight: FontWeight = FontWeight.Black)

/**
 * The background's tiled layer: procedural patterns drawn in a Canvas from [ThemePattern]'s params, never an image file.
 * RINGS left with butter tin, its only theme (kit 0.1.7; iOS dropped PatternKind.rings the same way).
 */
enum class PatternKind { DOTS, STRIPES, TILES, GLOW, SCANLINES }

/**
 * A background pattern: [light] / [dark] carry the colour and its opacity; [size] is a dot's radius or a line's width,
 * [spacing] the period. Drawn in the chat's own coordinates so its bands line up with the ground (ThemeDecor.kt).
 */
data class ThemePattern(val kind: PatternKind, val light: Color, val dark: Color, val size: Dp, val spacing: Dp) {
    fun colour(dark: Boolean) = if (dark) this.dark else light
}

/**
 * The background's big art layer: one vector element (a VectorDrawable, e.g. the coconut can's palm) tinted [light] /
 * [dark], drawn [size] wide at its own aspect [spacing] in from the right and bottom, or placed in proportion to the screen
 * by [place]. Only the chat draws it (a list or a form takes the pattern only).
 */
data class BackgroundArt(@DrawableRes val drawable: Int, val light: Color, val dark: Color, val size: Dp = 200.dp, val spacing: Dp = 0.dp,
    val place: ArtPlace? = null) {
    fun colour(dark: Boolean) = if (dark) this.dark else light
}

/** The background axis: a tiled [pattern], a big [art] element over it, both, or neither (the plain ground). */
data class ThemeBackground(val pattern: ThemePattern? = null, val art: BackgroundArt? = null)

/**
 * A background element sized to the screen, as a mock draws it: [width] of the screen's width, overhanging the right
 * edge by [overhang] of its own width, its bottom [bottom] of the screen's height up; never taller than [maxHeight] of
 * the screen (a short or landscape screen keeps the element's aspect and shrinks it).
 */
data class ArtPlace(val width: Float, val overhang: Float, val bottom: Float, val maxHeight: Float) {
    /** Where the element of intrinsic [aspect] (height / width) goes on a [root]-sized screen, in root coordinates. */
    fun rect(root: androidx.compose.ui.geometry.Size, aspect: Float): androidx.compose.ui.geometry.Rect {
        val w = minOf(root.width * width, root.height * maxHeight / aspect)
        val h = w * aspect
        val right = root.width + w * overhang
        val bottomY = root.height * (1f - bottom)
        return androidx.compose.ui.geometry.Rect(right - w, bottomY - h, right, bottomY)
    }

    /**
     * How far up a mark whose top is [markTop] and height [mark] (root px) moves so its bottom stands at least [gap] above
     * the element's top on a [root]-sized screen; 0 when it is clear already. The empty chat's moon (pm 2026-11-30: the
     * moon touching a frond tip read as accidental; a moon-width gap above the palm, both modes).
     */
    fun lift(root: androidx.compose.ui.geometry.Size, aspect: Float, markTop: Float, mark: Float, gap: Float): Float =
        maxOf(0f, markTop + mark + gap - rect(root, aspect).top)
}

/**
 * The mascot's fit (kit 0.1.6 rules.mascotFit): full size while the band leaves MascotPlacement.MIN_BAND under its strip; a
 * shorter band (the keyboard up) shrinks it to the size that does, never under [MIN_SIZE], and never hides it. The constant
 * only: the fit itself lands with the jump character (feat/120-jump-characters).
 */
object MascotFit {
    val MIN_SIZE = 44.dp
}

/**
 * A character's mascot slots (kit "mascotSlots"): it peeks over the composer at [peek], in a chat and on the empty chat alike,
 * and shows on its theme's card. A character without them is an object at its own [ThemeCharacter.size]. One size
 * everywhere (pm 2026-12-05; kit 0.2.7, iOS: mascotSlots.empty = peek for every theme): the empty chat's larger
 * slot (96dp) is gone from the kit and from here.
 */
data class MascotSlots(val peek: Dp = 62.dp)

/**
 * What the jump character does when tapped (1.2.0 jump characters; the maintainer via pm 2026-11-30: "have the cat or other icon
 * act as the scroll to latest button instead and provide a cute animation when pressed", then "we would need something
 * similar to the cat in all themes"). A theme picks one; the poses are [JumpReactions]'s, the time a motion token
 * (MotionSpecs.reaction). Every reaction ends where it began: the character is always there. None takes the box below its
 * foot (the maintainer 2026-12-01): where one dropped behind the composer, it presses down instead. A stander's foot is the edge; a
 * peeker's ([CharacterSeat.PEEK]) is behind the composer, so its hidden part stays hidden through the reaction.
 * The names keep the first set's words.
 */
enum class JumpReaction {
    /** Tips back, rights itself, presses down on the edge and hops (teemoon's moon). */
    TIP_AND_DROP,
    /** Bobs, sails a little to the right and back, then presses down on the edge (blue's paper boat). */
    BOB_AND_SAIL,
    /** Stretches up, squashes down onto the edge and springs back (mono's ink drop). */
    STRETCH_AND_DRIP,
    /** Hops up, lands with a squash and a splash ([ThemeCharacter.part] is the splash), and hops once more (the coconut). */
    BOUNCE_AND_SPLASH,
    /** Wakes, hops and pats down (nap cat). */
    WAKE_HOP_PAT,
    /** A squishy hop (mochi). */
    SQUISH_HOP,
    /** Rises a little and floats down (cloud sheep). */
    FLOAT_DOWN,
    // the cute themes of round 2 (2026-12-01): close variants of the set above
    /** The bun presses down and its steam ([ThemeCharacter.part]) puffs up and fades, then steams again (little bao). */
    STEAM_PUFF,
    /** Crouches, leaps up stretched and lands with a squash (pond's frog). */
    LEAP,
    /** One slow sway to the side and back, about its foot (slow sloth). */
    SLOW_SWAY,
    /** Rocks side to side, quick and shrinking, on its foot's corners (axolotl). */
    WIGGLE,
    /** The ears ([ThemeCharacter.part]) flick up twice, then a hop (shiba). */
    EAR_FLICK_HOP,
    /** Pressed down twice like a rice ball being shaped, no hop (onigiri). */
    SQUISH,
    /** The straw ([ThemeCharacter.part]) bobs up out of the lid twice, then the cup hops (boba). */
    STRAW_BOB,
}

/**
 * How the character sits on the composer's top edge (kit 0.2.1 proposal, character.seat; the maintainer 2026-12-01 via pm: "animals
 * PEEK, objects stand WHOLE", and of the creatures' old look: "It used to be half hidden by the composer which was nice").
 * [PEEK]: a creature peeks over the edge, its top MascotPlacement.PEEK (the kit's mascot.peekFraction, 0.78: the face
 * shows) above it and the rest BEHIND the opaque composer, drawn beneath it; never clipped by a frame of its own. [STAND]:
 * an object stands whole on the edge, in front of the composer (the maintainer 2026-12-01: "some of the character like the moon are
 * covered by the composer ... it looks weird"). Either way the touch target is the part above the edge.
 * Then (the maintainer 2026-12-03 via pm, "ok lets do b3"): teemoon's moon is a full moon that PEEKS too, deeper, like a moonrise: a
 * peeker's depth is its own (ThemeCharacter.peek, the box's share above the edge; the animals keep the kit's 0.78).
 */
enum class CharacterSeat { PEEK, STAND }

/**
 * A dark-mode glow behind the character (teemoon's full moon B3, the maintainer 2026-12-03 via pm: "ok lets do b3"; the art's note:
 * "a faint glow = this disc filled #eef0f2, Gaussian blur 1.5 (viewBox units), opacity 0.32, drawn behind. No glow in light
 * mode"; the maintainer earlier: "dark mode blur looks weird" of a round halo, so the glow follows the lit disc only). A disc at
 * ([centerX], [centerY]) of radius [radius] (fractions of the character's box), filled [color], blurred by [blur] (a
 * Gaussian's standard deviation, a fraction of the box) at [opacity]. Never drawn in light mode (JumpCharacterArt).
 */
data class CharacterGlow(val color: Color, val centerX: Float, val centerY: Float, val radius: Float, val blur: Float, val opacity: Float)

/**
 * The character axis: the theme's jump character, always at the composer's top corner, the scroll-to-latest control when the
 * jump is available (it beckons then) and the quick theme switch on a long press (JumpCharacter.kt). [drawable] at [size],
 * or at its [mascot] slots' sizes when it has them (it then shows on the theme's card); [part] is the reaction's
 * second piece drawn over it in the same frame (the coconut's splash, the bun's steam), 0 for none; [seat]: whether it peeks
 * over the composer or stands on it ([CharacterSeat]); [peek]: a peeker's share of its box above the composer's edge (the
 * kit's mascot.peekFraction unless its drawing needs its own: teemoon's moon); [glow]: a dark-mode glow behind it, or none.
 * A theme without one keeps the plain jump button; so does every trust surface.
 */
data class ThemeCharacter(@DrawableRes val drawable: Int, val reaction: JumpReaction,
    @DrawableRes val part: Int = 0, val size: Dp = 40.dp, val mascot: MascotSlots? = null, val seat: CharacterSeat = CharacterSeat.STAND,
    val peek: Float = MascotPlacement.PEEK, val glow: CharacterGlow? = null) {
    /**
     * The one size it is drawn at, in every state: the mascot's peek (chat) size, else its own. One size everywhere (pm
     * 2026-12-05, after the maintainer: "the moon icon (and perhaps others) is still oversized when the keyboard is showing"): an empty
     * chat draws it at the chat's size too, with the keyboard down or up, so nothing resizes it. Kit 0.2.7 (iOS)
     * agrees: its mascotSlots.empty is each theme's peek (animals 62, teemoon 76), held by DesignTokensKitTest.
     */
    val drawn: Dp get() = mascot?.peek ?: size
}

/**
 * The layout axis: how the chat is arranged. [PLAIN] (the transcript between the title and the composer, bubbles and bare
 * replies); [POSTER] (the packed poster, ThemePoster.kt: each reply on a block panel in the palette's panel cycle with its fine
 * print, the user's turns as tilted stickers, columns of the chat's own facts down both edges, the composer on a framed
 * block, the empty chat as a poster face). Any palette, title or reply treatment goes with either.
 */
enum class ThemeLayout { PLAIN, POSTER }

/**
 * The reply axis: what a reply's text wears, combinable (none: as written). [LEAD]: its first sentence as a heavy lead
 * line; [NUMBERS]: digit runs with their units enlarged, and bold, in the number colour; [MARKERS]: square bullets, numbers
 * on blocks, a block bar beside a quote, inline code on a block; [HEADINGS]: # and ## headings as banners.
 */
enum class ReplyMark { LEAD, NUMBERS, MARKERS, HEADINGS }

/** The hero art axis: the empty chat's big art ([full]) and its head-and-shoulders crop for a banner title's right end ([peek]). */
data class HeroArt(@DrawableRes val full: Int, @DrawableRes val peek: Int)

/**
 * The whole look, as values on independent axes: [light] / [dark] (palette), [type] (typography), [shape], [background],
 * [layout], [title], [replies], [character], [hero] and [motion]. The engine reads only these fields: nothing anywhere asks
 * which theme is in force, and any theme may take any value on any axis. What a theme never sets are the trust rules
 * ([themeDecorAllowed], [drawnLayout] and their kin): those are the engine's. [identity] is the colour a theme reads as,
 * which the tint migration matches against.
 */
@Stable
data class ThemeSpec(
    val id: ThemeId,
    /**
     * Kept for later, not offered (kit 0.2.2 `hidden`; the maintainer 2026-12-02, private notes). Off [Themes.all],
     * so the grid, the row and TalkBack's next / previous never reach it, and a saved one reads as [ThemeMigration.hidden]
     * says. Only the later themes (src/laterThemes) set it.
     */
    val hidden: Boolean = false,
    val identity: Color,
    val light: ThemeColors, val dark: ThemeColors,
    val type: ThemeType = ThemeType(),
    val shape: ThemeShape = ThemeShape(),
    val background: ThemeBackground = ThemeBackground(),
    val layout: ThemeLayout = ThemeLayout.PLAIN,
    val title: TitleStyle = TitleStyle.PLAIN,
    val replies: Set<ReplyMark> = emptySet(),
    /** The jump character (JumpCharacter.kt); null keeps the plain jump button. */
    val character: ThemeCharacter? = null,
    val hero: HeroArt? = null,
    /**
     * The theme's motion tokens (Motion.kt). Every theme ships teemoon's set in 1.2.0 (pm 2026-11-30, after the maintainer on the feel
     * clips: "I honestly cant tell much difference"): the plumbing lets a theme set motion; personality comes later as
     * signature moments. Trust surfaces and the chat title's lock always take teemoon's (TrustMotion); Reduce Motion moves nothing.
     */
    val motion: ThemeMotion = ThemeMotion.STANDARD,
    /** Light's chrome. The default keeps Lift's own tokens exactly; a theme derives them from its light set. */
    val lightStyle: LightStyle = light.liftStyle(),
) {
    val name: String get() = id.label
    fun colors(dark: Boolean) = if (dark) this.dark else light
    fun palette(dark: Boolean) = colors(dark).toPalette(dark)
    /** The character has mascot slots (kit "mascot"): it shows on the card. */
    val characterIsMascot: Boolean get() = character?.mascot != null
    /** The character's size, the same in every state (pm 2026-12-05; [ThemeCharacter.drawn]), or null without one. */
    fun characterSize(): Dp? = character?.drawn

    /**
     * The row's slide preview (the maintainer 2026-12-03, "they shouldt distort the screen when changing"): [colorsFrom]'s colours,
     * identity and ground over this theme's fonts, shape, layout, title, replies, character and motion, so a slide never
     * re-wraps the transcript. Port of iOS ThemeTokens.previewing(colorsFrom:) at 1b95aace (2026-12-06: "Each slot change
     * re-themed fonts too and the 0.2 s crossfade dissolved two wraps of the transcript"); the fonts change once, on the
     * lift that keeps a pick. The colour axis here is [light] / [dark], light's chrome ([lightStyle], derived from the light
     * set) and the ground ([background]); the id stays this theme's, as on iOS. On a Pixel at 120 Hz each slot's new fonts
     * re-laid out every visible message: ~134 ms frames (ThemeRowSlideJankTest, fix/120-row-frame-cost).
     */
    fun previewing(colorsFrom: ThemeSpec): ThemeSpec =
        copy(identity = colorsFrom.identity, light = colorsFrom.light, dark = colorsFrom.dark, lightStyle = colorsFrom.lightStyle, background = colorsFrom.background)
}

/** The theme in force. Today's look unless a root provides another, so a test that names no theme draws what it always drew. */
val LocalTheme = androidx.compose.runtime.compositionLocalOf { Themes.TEEMOON }   // dynamic: see LocalLightStyle

/**
 * The theme's axes other than its colours (type, shape, layout, title, replies, character, hero, motion, id), for the
 * composables that read only those. While the theme row previews another theme's colours ([ThemeSpec.previewing], iOS
 * 1b95aace) these are the saved theme's, so this value does not change at a slot change and none of its readers re-run;
 * [LocalTheme] carries the previewed colours and ground. Outside a preview both are the same theme.
 */
val LocalThemeAxes = androidx.compose.runtime.compositionLocalOf { Themes.TEEMOON }

/**
 * Trust screens (the trust ladder and expert, the incident sheet, the send gate and the E2EE asks) take the theme's
 * ground, surface and ink but NEVER its mascot or its pattern (themes-1.1.md guardrail 8). Two guards: inside a trust
 * screen [LocalOnTrustSurface] is true, so nothing decorative composes there; and while one is up over the chat
 * ([TrustSurface] counts them) the chat's mascot and pattern are gone, so a dimmed mascot never shows round an ask.
 */
val LocalOnTrustSurface = staticCompositionLocalOf { false }

/** How many trust screens are up. One per theme root ([TeemoonTheme]). */
class TrustPresence { var count by mutableIntStateOf(0) }
val LocalTrustPresence = staticCompositionLocalOf { TrustPresence() }

/** Marks a trust screen while it is composed. */
@Composable
fun TrustSurface() {
    val presence = LocalTrustPresence.current
    DisposableEffect(presence) { presence.count++; onDispose { presence.count-- } }
}

/** Whether a decoration (mascot, pattern) may draw here and now. */
@Composable
fun themeDecorAllowed(): Boolean = !LocalOnTrustSurface.current && LocalTrustPresence.current.count == 0

/*
 * The trust rules for the structural axes. These are the engine's, never a theme's: a trust screen takes the theme's
 * palette and type and nothing else (the decorations above, and here the layout, the title, the reply treatment and the
 * shape's corners, flatness and outline all take their plain values). Over the chat while a trust screen is up only the
 * decorations go (themeDecorAllowed: the background, the character, the hero art): the layout, title and replies are the
 * chat's structure and hold under the screen's scrim. The poster's own trust rules (the "sealed" stamp only on a verified
 * chat, the caption off a banner when degraded) are SealStamp and BannerCaption, read from the trust snapshot.
 */

/** The layout this place draws: the theme's, or [ThemeLayout.PLAIN] on a trust screen. */
@Composable
fun drawnLayout(): ThemeLayout = if (LocalOnTrustSurface.current) ThemeLayout.PLAIN else LocalThemeAxes.current.layout

/**
 * The composer as it is drawn, so its inks are measured against the fill actually under them (pm 2026-12-01: the coconut
 * can's dark composer is the white block, and a check read the dark set's ink2 against it). A [ThemeLayout.POSTER] block
 * holds the palette's LIGHT set in both modes ([PosterComposerTheme]); otherwise the mode's own set. The fill is that
 * set's composer surface: light, the light style's surface (white in every theme); dark, the panel.
 */
object ComposerSurface {
    /** Whether the composer's inks come from the dark set, for [theme] drawn in [dark]. */
    fun dark(theme: ThemeSpec, dark: Boolean): Boolean = dark && theme.layout != ThemeLayout.POSTER
    /** The set the composer's placeholder, ink, ink2 and chip text are drawn from. */
    fun colors(theme: ThemeSpec, dark: Boolean): ThemeColors = theme.colors(dark(theme, dark))
    /** The composer's fill under its text. */
    fun fill(theme: ThemeSpec, dark: Boolean): Color = if (dark(theme, dark)) theme.colors(true).panel else theme.lightStyle.surface
    /**
     * The chips' fill on the composer: on a poster block its block chip; else TeemoonColors.panelChip (dark: the raised
     * rung; light: the fill), composited over [fill].
     */
    fun chipFill(theme: ThemeSpec, dark: Boolean): Color {
        val c = colors(theme, dark)
        if (theme.layout == ThemeLayout.POSTER) return c.blockInks().chip.compositeOver(fill(theme, dark))
        return (if (dark(theme, dark)) c.raised else c.fill).compositeOver(fill(theme, dark))
    }
}

/** The title style this place draws: the theme's, or [TitleStyle.PLAIN] on a trust screen. */
@Composable
fun drawnTitle(): TitleStyle = if (LocalOnTrustSurface.current) TitleStyle.PLAIN else LocalThemeAxes.current.title

/** The reply treatment this place draws: the theme's, or none on a trust screen. */
@Composable
fun drawnReplies(): Set<ReplyMark> = if (LocalOnTrustSurface.current) emptySet() else LocalThemeAxes.current.replies

/**
 * The shape this place draws: the theme's; on a trust screen without its outline (the outline is decoration). Corners and
 * flatness hold there too: the maintainer's "square corners everywhere except palm, moon and art" (themes-1.1.md) is the theme's
 * geometry, not decoration, so a square theme's trust ladder cards are square.
 */
@Composable
fun drawnShape(): ThemeShape = LocalThemeAxes.current.shape.let { if (LocalOnTrustSurface.current) it.copy(outlineWidth = 0.dp) else it }

/**
 * A card's, group's, menu's or alert's corner of radius [r] as this theme draws it: [r], or square. Android's native circular corner, not ContinuousCornerShape: HWUI has a fast path only for rect and circular round-rect clips, shapes and shadows; a continuous Path cost ~4-5 ms of COMMAND_ISSUE a frame in scrolling sheets and lists (private notes). The maintainer 2026-12-09: "Lets just use Androids native primatives for the corners that are causibf slowdown" (docs/ANDROID_NATIVE.md).
 */
@Composable
fun themeCorners(r: Dp): androidx.compose.ui.graphics.Shape = androidx.compose.foundation.shape.RoundedCornerShape(drawnShape().radius(r))

/** A control's shape: a circle, or a square when the shape's corners are square. */
@Composable
fun controlShape(): androidx.compose.ui.graphics.Shape =
    if (drawnShape().corners == Corners.SQUARE) androidx.compose.ui.graphics.RectangleShape else androidx.compose.foundation.shape.CircleShape

/** OKLCH (Björn Ottosson's OKLab, polar), for the migration's hue match. */
object Oklch {
    data class Lch(val l: Double, val c: Double, val h: Double)
    fun of(color: Color): Lch {
        fun lin(v: Float): Double = if (v <= 0.04045f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        val r = lin(color.red); val g = lin(color.green); val b = lin(color.blue)
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        val ll = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s
        val a = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s
        val bb = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
        return Lch(ll, hypot(a, bb), (Math.toDegrees(atan2(bb, a)) + 360.0) % 360.0)
    }

    /**
     * The sRGB colour at lightness [l], chroma [c] and hue [h] (degrees), rounded to 8 bits. Where sRGB cannot hold [c] at
     * [l], the chroma comes down (bisected) until it can: the hue and the lightness are kept, never the chroma.
     */
    fun color(l: Double, c: Double, h: Double): Color {
        val hr = Math.toRadians(h)
        fun rgb(cc: Double): DoubleArray {
            val a = cc * kotlin.math.cos(hr); val b = cc * kotlin.math.sin(hr)
            val l1 = (l + 0.3963377774 * a + 0.2158037573 * b).pow(3)
            val m1 = (l - 0.1055613458 * a - 0.0638541728 * b).pow(3)
            val s1 = (l - 0.0894841775 * a - 1.2914855480 * b).pow(3)
            return doubleArrayOf(4.0767416621 * l1 - 3.3077115913 * m1 + 0.2309699292 * s1,
                -1.2684380046 * l1 + 2.6097574011 * m1 - 0.3413193965 * s1,
                -0.0041960863 * l1 - 0.7034186147 * m1 + 1.7076147010 * s1)
        }
        fun inGamut(v: DoubleArray) = v.all { it >= -1e-6 && it <= 1.0 + 1e-6 }
        var lin = rgb(c)
        if (!inGamut(lin)) {
            var lo = 0.0; var hi = c
            repeat(40) { val mid = (lo + hi) / 2; if (inGamut(rgb(mid))) lo = mid else hi = mid }
            lin = rgb(lo)
        }
        fun enc(v: Double): Int {
            val x = v.coerceIn(0.0, 1.0)
            val e = if (x <= 0.0031308) 12.92 * x else 1.055 * x.pow(1 / 2.4) - 0.055
            return (e * 255.0).let { kotlin.math.round(it) }.toInt().coerceIn(0, 255)
        }
        return Color(red = enc(lin[0]), green = enc(lin[1]), blue = enc(lin[2]))
    }
}

/**
 * A capsule tag (CapsuleTag: the "may have been exposed" badge on the chats list, the trust ladder's provenance and
 * "primary" tags): its trust hue at [FILL_ALPHA] over the card it sits on, the hue's ink as its text.
 *
 * The ink is the engine's, never a theme's (the trust rule: hue fixed, lightness re-solved only where a ground needs it).
 * The tint lifts the ground under the text, so a hue that reads on the bare card can miss on its own capsule: the Pixel
 * smoke tour (2026-12-02) read nap cat dark's "may have been exposed" at 4.14:1 (#FF9F0A on its tint over the sheet card),
 * and the token check found the dark red at 3.5-3.8:1 on every theme's sheet card, the light red at 4.10 and the light green
 * at 4.39 on the default's white card. So the ink is solved against the fill COMPOSITED over every surface a capsule is
 * drawn on ([cards]: the theme's card, and in dark its sheet card), the worst of them: the tone itself where it reads
 * [TARGET]:1 on each, else its OKLCH lightness moved (away from the cards: lighter on dark, darker on light) to the least
 * change that does, at the tone's hue, its chroma kept unless sRGB cannot hold it at that lightness. One ink per tone and
 * theme mode, whichever card is under it. The fill keeps the tone, so the capsule's colour reads as before.
 *
 * [TARGET] is 4.6, not the floor: solved to 4.52 against the sheet card, mochi dark's badge read 4.49:1 on the Pixel
 * (#FFA737 on #654337, the tokens' #654238 blended a unit off), so the solve leaves room for the device's blend and
 * antialiasing. No theme can regress it: a new theme is solved the same way
 * (ThemeContrastTest.everyCapsuleInkReadsOnItsCompositedFill).
 */
object CapsuleInk {
    const val FILL_ALPHA = 0.15f
    const val FLOOR = 4.5
    /** What the ink reads on each composited fill: the floor with room for the device's blend (mochi dark read 4.49 at 4.52). */
    const val TARGET = 4.6
    /** The capsule's fill as drawn: [tone] at [alpha] over [card]. */
    fun fill(tone: Color, card: Color, alpha: Float = FILL_ALPHA): Color = tone.copy(alpha = alpha).compositeOver(card)

    /**
     * The surfaces a capsule is drawn on in [theme] / [dark]: a grouped card, which is the theme's card, or in a dark sheet
     * (the chats list, the trust ladder) its sheet card. Filter B's menu and its search-field token draw no capsule.
     */
    fun cards(theme: ThemeSpec, dark: Boolean): List<Color> = theme.colors(dark).let { c -> if (dark) listOf(c.card, c.sheetCard).distinct() else listOf(c.card) }

    private data class Key(val tone: Color, val cards: List<Color>, val alpha: Float)
    private val solved = java.util.concurrent.ConcurrentHashMap<Key, Color>()

    /** What a capsule draws: its trust [tone] (the fill's hue, at [FILL_ALPHA]) and its text's [ink]. */
    data class Drawn(val tone: Color, val ink: Color)

    /**
     * The theme a capsule draws with (iOS teemoon/Settings/CapsuleInk.swift `palette(_:onTrustSurface:)` and
     * teemoon/Views/Chat/TrustUi112Views.swift CapsuleTag, 5851355c, "trust surfaces keep teemoon's capsule ink and fill, as
     * their motion does"): teemoon's on a trust surface ([LocalOnTrustSurface]: the trust ladder's provenance and "primary ·
     * own quote" tags), which never takes the picked theme; the picked theme's elsewhere (the chats list's exposure badge).
     * Its ink is still solved over the card it is drawn on as well ([drawn]'s drawnOn), so it reads on the picked card too.
     */
    fun theme(picked: ThemeSpec, onTrustSurface: Boolean): ThemeSpec = if (onTrustSurface) Themes.TEEMOON else picked

    /**
     * A capsule's tone and ink here: [tone] from [pickedPalette] (the palette in force, [picked]'s), its ink solved over
     * [theme]'s capsule cards and [drawnOn], the grouped card this place draws.
     */
    fun drawn(tone: CapsuleTone, picked: ThemeSpec, pickedPalette: TeemoonPalette, onTrustSurface: Boolean, drawnOn: Color, alpha: Float = FILL_ALPHA): Drawn {
        val dark = pickedPalette.dark
        val t = theme(picked, onTrustSurface)
        val c = tone.of(if (t === picked) pickedPalette else t.palette(dark))
        return Drawn(c, ink(c, (cards(t, dark) + drawnOn).distinct(), alpha))
    }

    /** The capsule's text over every one of [cards]: [tone], or [tone] re-solved in lightness at its hue to read on each composited fill. */
    fun ink(tone: Color, cards: List<Color>, alpha: Float = FILL_ALPHA): Color = solved.getOrPut(Key(tone, cards, alpha)) { solve(tone, cards, alpha) }

    private fun solve(tone: Color, cards: List<Color>, alpha: Float): Color {
        val fills = cards.map { fill(tone, it, alpha) }
        fun readsAll(x: Color) = fills.all { contrastRatio(x, it) >= TARGET }
        if (readsAll(tone)) return tone
        val (l0, c, h) = Oklch.of(tone)
        val lighter = cards.first().luminance() < 0.18f   // dark cards: the ink moves toward white
        fun at(l: Double) = Oklch.color(l, c, h)
        // the least move: bisect the lightness between the tone's and the end it moves toward
        var near = l0; var far = if (lighter) 1.0 else 0.0
        if (!readsAll(at(far))) return if (lighter) Color.White else Color.Black   // no lightness at this hue reads: the ink's end
        repeat(40) { val mid = (near + far) / 2; if (readsAll(at(mid))) far = mid else near = mid }
        // a step at a time past rounding to 8 bits, until the drawn colour itself reads
        var l = far; var out = at(l)
        while (!readsAll(out) && l in 0.0..1.0) { l += if (lighter) 0.001 else -0.001; out = at(l) }
        return out
    }
}

/** A capsule tag's trust tone (iOS CapsuleInk.Tone; kit contrast.capsuleInk.tones): ok, warning, danger. */
enum class CapsuleTone {
    OK, WARNING, DANGER;
    /** The tone in [p]: the kit's ok, warning and red (Android's green, orange and red). */
    fun of(p: TeemoonPalette): Color = when (this) { OK -> p.green; WARNING -> p.orange; DANGER -> p.red }
}

/** WCAG 2.x contrast, for the theme tests and the cards. */
fun contrastRatio(a: Color, b: Color): Double {
    val la = a.luminance().toDouble(); val lb = b.luminance().toDouble()
    return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
}

/** The bundled families (res/font). */
object ThemeFonts {
    val mochiyPopOne = FontFamily(Font(R.font.mochiy_pop_one_regular, FontWeight.Normal))
    val mPlusRounded1c = FontFamily(
        Font(R.font.m_plus_rounded_1c_regular, FontWeight.Normal),
        Font(R.font.m_plus_rounded_1c_medium, FontWeight.Medium),
        Font(R.font.m_plus_rounded_1c_bold, FontWeight.Bold),
    )
    // Archivo Black and Noto Sans SC Black, the coconut can's alone, are LaterFonts (src/laterThemes): not in the store build.

    /**
     * The faces whose U+2026 is the Japanese one: three dots at mid-height across a full em, not on the baseline (measured
     * from the files: M PLUS Rounded 1c's ellipsis ink 285..435 of 1000 above the baseline, its period 0..150; Mochiy Pop
     * One's 279..481, its period -81..150). In these a label's "…" is drawn as three of the face's own periods, so the
     * dots sit where iOS's do (the maintainer 2026-12-09: "not at period height. Theyre verically centered"). See [drawnEllipsis].
     */
    val centredEllipsis: Set<FontFamily> = setOf(mochiyPopOne, mPlusRounded1c)

    /** What a label is DRAWN as in [family]: its words, with "…" as three periods where the face centres the ellipsis. */
    fun drawnEllipsis(text: String, family: FontFamily?): String =
        if (family in centredEllipsis) text.replace("\u2026", "...") else text
}
