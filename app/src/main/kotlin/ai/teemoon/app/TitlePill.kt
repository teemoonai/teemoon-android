// ports: teemoon/Views/Chat/E2EETitleBlock.swift (iOS v1.2.0; enum TitlePill, TitlePillBackground, plainLabel's padding and frame)
//        teemoon/Views/ThemeDecorViews.swift (iOS v1.2.0; ThemeTitle's `sticker` switch: no sticker edge in the pill)
//        (the maintainer 2026-12-05 "Good", private notes; the pill is pm 2026-12-04, variant C, "Just copy [Claude iOS]")
package ai.teemoon.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.dp

/**
 * The chat title's pill (iOS TitlePill): the title and its trust caption in ONE rounded shape, the round buttons' glass with the chat's ground at
 * 85% on top, so both lines read at 4.5:1 or better over whatever the transcript has scrolled under the bar (TitlePillTest, every theme, light
 * and dark). Not drawn for a banner title, which is its own block (ThemePoster.kt).
 *
 * Android's "glass" is the side buttons' own fill ([chromeBackground]: dark's secondary background, light's Lift surface): Compose has no
 * backdrop glass, so the pill is opaque and the transcript never shows through it. Where the screen draws no glass at all, the title bar's
 * [EdgeMode.SOLID] (API 29-30, and the high-contrast stand-in for iOS's Reduce Transparency, where iOS's pill takes the solid ground too) the pill
 * is the solid ground.
 */
internal object TitlePill {
    val MIN_HEIGHT = 44.dp
    val SIDE_PADDING = 16.dp
    /**
     * iOS 3 pt. Android's two lines are taller (title 24 dp + caption 16 dp against 17 + 13 pt of line), so 3 dp would make the pill 46 dp and
     * the title block 2 dp taller than the round buttons it sits between: 2 dp keeps the pill at the buttons' 44 at the default text size, and
     * the title block's measured height (which the transcript's padding and the edge bands read) unchanged.
     */
    val VERTICAL_PADDING = 2.dp
    val CORNER_RADIUS = 22.dp
    /** The ground over the glass. Lighter lets the chat through in dark (85% is the lightest passing every theme, iOS). */
    const val FROST = 0.85

    /** The pill's colour: the ground at [FROST] over the buttons' [glass] fill, or the plain ground when [solid] (no glass drawn). Opaque either way. */
    fun fill(ground: Color, glass: Color, solid: Boolean): Color = if (solid) ground else ground.copy(alpha = FROST.toFloat()).compositeOver(glass)

    /**
     * The pill's edge, the side buttons' own ([floatingSurface]): in light (Lift) the controls' shadow and 0.5 dp hairline, which is what makes the pill read
     * as a capsule (its fill is the ground at 85% over white, almost the ground: iOS's glass pill has a lit rim and a soft edge; the first AVD crops showed
     * Android's with none). Dark's buttons have no edge, so neither has the pill. Null where [light] is null (dark) or the theme's shape is flat.
     */
    fun edge(light: LightStyle?, flat: Boolean): Edge? = if (light == null || flat) null else Edge(light.controlElevation, light.shadowColor, light.hairlineWidth, light.hairline)

    class Edge(val elevation: androidx.compose.ui.unit.Dp, val shadow: Color, val hairlineWidth: androidx.compose.ui.unit.Dp, val hairline: Color)

    /** [fill] for the theme the screen draws: the ground and the buttons' fill, as the title bar and its round buttons use them. */
    @Composable
    fun fill(mode: EdgeMode): Color = fill(TeemoonColors.background, chromeBackground(), solid = mode == EdgeMode.SOLID)
}
