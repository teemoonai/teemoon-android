// Test-only themes, never in Themes.all: each is a shipped theme with other values on some axes, to
// prove the axes are independent (pm 2026-11-30, after the maintainer: "The design of coconut doesnt seem orthogonal to the cat
// etc"). Nothing in the engine knows them: they render through the same code as the seven (ThemeAxesTest,
// motion/ThemeAxesRenderTest). The poster / banner / square mixes left with the coconut can, the only theme that set those
// axes (deleted 2026-12-09, the maintainer: "Delete them"; the tag archive/hidden-themes holds them).
package ai.teemoon.app

object AxisThemes {
    /** nap cat's palette, background and character, with teemoon's PLAIN title, system type and filled shape. */
    val NAP_CAT_PLAIN = Themes.NAP_CAT.copy(title = TitleStyle.PLAIN, type = Themes.TEEMOON.type, shape = Themes.TEEMOON.shape)

    /** teemoon's palette, background and character, with the animals' STICKER title, rounded type and outlined shape. */
    val TEEMOON_STICKER = Themes.TEEMOON.copy(title = TitleStyle.STICKER, type = Themes.MOCHI.type, shape = Themes.MOCHI.shape)

    /** nap cat with a four-colour word-art title in both modes (the deleted coconut can's title cycle). */
    val NAP_CAT_WORD_ART: ThemeSpec get() = listOf(androidx.compose.ui.graphics.Color(0xFFF52524), androidx.compose.ui.graphics.Color(0xFFFFE100),
        androidx.compose.ui.graphics.Color(0xFF5B8CFF), androidx.compose.ui.graphics.Color(0xFFFFFFFF)).let { cycle ->
        Themes.NAP_CAT.copy(dark = Themes.NAP_CAT.dark.copy(titleCycle = cycle), light = Themes.NAP_CAT.light.copy(titleCycle = cycle)) }

    val all: List<Pair<String, ThemeSpec>> get() = listOf("nap cat plain" to NAP_CAT_PLAIN, "teemoon sticker" to TEEMOON_STICKER)
}
