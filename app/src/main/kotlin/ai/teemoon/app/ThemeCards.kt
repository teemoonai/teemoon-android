// design: Android leads (1.2.0 themes). The theme page's words (since 2026-12-01 the picker is ThemeGrid.kt's grid; the card
//         that stayed for the square-shape check left with the square theme, 2026-12-09). Was: settings → appearance → theme: one card per theme, replacing the colour picker
//         (the maintainer, 2026-11-29: "I would think theme cards replace the color picker"; DECISION: one picker, theme cards
//         only). Mode (automatic / dark / light) stays its own row.
package ai.teemoon.app

/** The theme page's words: the maintainer's WORDING GO (the planning notes, 2026-11-29, "Yes, as written"). ApprovedThemeWording120Test pins them. */
object ThemeCopy {
    /** The appearance row and the page's title; replaces "color". */
    const val THEME = "theme"

    // WORDING GO 2026-12-01 (the maintainer, pm, "Yes, as written"; the planning notes): the appearance grid's words.
    /** TalkBack's label for a theme in the grid; "selected" is the system's own, from the `selected` semantics. */
    fun a11y(themeName: String) = "$themeName theme"
    /** The grid's preview chat: the user's turn and the reply. */
    const val PREVIEW_ASK = "what's the moon doing tonight?"
    const val PREVIEW_REPLY = "a waxing crescent, about a third lit. it sets a little before midnight."
}
