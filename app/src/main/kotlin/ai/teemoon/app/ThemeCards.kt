// design: Android leads (1.2.0 themes). The theme page's words (since 2026-12-01 the picker is ThemeGrid.kt's grid; the card
//         that stayed for the square-shape check left with the square theme). Was: settings → appearance → theme: one card per theme, replacing the colour picker
//         (one picker, theme cards
//         only). Mode (automatic / dark / light) stays its own row.
package ai.teemoon.app

/** The theme page's words: approved wording. ApprovedThemeWording120Test pins them. */
object ThemeCopy {
    /** The appearance row and the page's title; replaces "color". */
    const val THEME = "theme"

    // Approved wording: the appearance grid's words.
    /** TalkBack's label for a theme in the grid; "selected" is the system's own, from the `selected` semantics. */
    fun a11y(themeName: String) = "$themeName theme"
    /** The grid's preview chat: the user's turn and the reply. */
    const val PREVIEW_ASK = "what's the moon doing tonight?"
    const val PREVIEW_REPLY = "a waxing crescent, about a third lit. it sets a little before midnight."
}
