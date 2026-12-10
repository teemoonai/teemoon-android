// Test-only themes, never in Themes.all: each is a shipped theme with other values on some axes, to
// prove the axes are independent (pm 2026-11-30, after the maintainer: "The design of coconut doesnt seem orthogonal to the cat
// etc"). Nothing in the engine knows them: they render through the same code as the seven (ThemeAxesTest,
// motion/ThemeAxesRenderTest).
package ai.teemoon.app

import androidx.compose.ui.unit.dp

object AxisThemes {
    /** nap cat's palette, type, shape, background and character, with the POSTER layout and the BANNER title. */
    val NAP_CAT_POSTER = Themes.NAP_CAT.copy(layout = ThemeLayout.POSTER, title = TitleStyle.BANNER)

    /**
     * The coconut can's palette, type, background (the palm), character and replies, with the STICKER title, a rounded shape,
     * the PLAIN layout and hero art none (the can's hidden theme art is the poster face's: the maintainer 2026-12-01, "hidden theme art is in 1.2"); plus
     * MARKERS on its replies, so that value is drawn somewhere (no shipped theme sets it).
     */
    val COCONUT_STICKER: ThemeSpec? get() = LaterInTests.coconutCan?.let { can -> can.copy(
        title = TitleStyle.STICKER,
        shape = ThemeShape(bubbleRadius = 22.dp, panelRadius = 26.dp),
        layout = ThemeLayout.PLAIN,
        replies = can.replies + ReplyMark.MARKERS,
        hero = null,
    ) }   // null without the later themes (LaterInTests)

    /** nap cat with square corners and flat controls (the coconut can's shape; the can is kept for later): SquareShapeTest. */
    val NAP_CAT_SQUARE = Themes.NAP_CAT.copy(shape = ThemeShape(corners = Corners.SQUARE, flat = true))

    /**
     * The coconut can's axes on nap cat: the POSTER layout, the BANNER title, square corners and flat controls. The sweep's
     * pinned cases take the can itself when the later themes are compiled in, else this ([CAN_LIKE]).
     */
    val NAP_CAT_POSTER_SQUARE = NAP_CAT_POSTER.copy(shape = ThemeShape(corners = Corners.SQUARE, flat = true))
    /** The coconut can (with the later themes) or its axes on nap cat (without). */
    val CAN_LIKE: ThemeSpec get() = LaterInTests.coconutCan ?: NAP_CAT_POSTER_SQUARE

    /** nap cat with a four-colour word-art title in both modes (the coconut can's title cycle; the can is kept for later). */
    val NAP_CAT_WORD_ART: ThemeSpec get() = listOf(androidx.compose.ui.graphics.Color(0xFFF52524), androidx.compose.ui.graphics.Color(0xFFFFE100),
        androidx.compose.ui.graphics.Color(0xFF5B8CFF), androidx.compose.ui.graphics.Color(0xFFFFFFFF)).let { cycle ->
        Themes.NAP_CAT.copy(dark = Themes.NAP_CAT.dark.copy(titleCycle = cycle), light = Themes.NAP_CAT.light.copy(titleCycle = cycle)) }

    val all: List<Pair<String, ThemeSpec>> get() = listOfNotNull("nap cat poster" to NAP_CAT_POSTER, COCONUT_STICKER?.let { "coconut sticker" to it })
}
