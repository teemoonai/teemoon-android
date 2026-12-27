// android-first: iOS port pending (1.2.2)
//
// The first-run screens' colours (the maintainer's call, 2026-12-22: they had more rust orange than 1.2.1). In light the accent has
// two values: tintFill, the bright orange for fills, and tint, a dark rust that exists so small TEXT stays readable. Read from the
// source: icons are ink, progress is the fill, and a card has at most one rust action (what a card holds is the renders' to show).
package ai.teemoon.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstRunColourTest {
    private fun source(name: String) = listOf("src/main/kotlin/ai/teemoon/app/$name", "app/src/main/kotlin/ai/teemoon/app/$name").map(::File).first { it.exists() }.readLines()
    private val screens = listOf("AddPlaceForms.kt", "AddKeysScreen.kt", "PlacesKeysScreens.kt", "OnboardingViews.kt", "AddEditProviderScreen.kt")
    private fun offending(re: Regex) = screens.flatMap { f -> source(f).filter { re.containsMatchIn(it) && !it.trimStart().startsWith("fun ") }.map { "$f: ${it.trim().take(140)}" } }

    /** The drawn glyphs default to the text accent: a call that names no colour is a rust icon. */
    @Test fun `an icon is ink, never the text accent`() {
        assertEquals(emptyList<String>(), offending(Regex("""(Eye|Copy|OpenLink|ArrowUpRight|Refresh|Download)Glyph\((open = [^,()]*)?\)""")))
        assertEquals(emptyList<String>(), offending(Regex("""Glyph\([^)]*TeemoonColors\.tint\b""")))
        assertEquals("the pick marks are icons drawn as text", emptyList<String>(), offending(Regex("""[●○].*TeemoonColors\.tint\b""")))
    }

    @Test fun `progress and highlights take the fill`() {
        assertEquals(emptyList<String>(), offending(Regex("""ProgressIndicator\(.*[cC]olor = TeemoonColors\.tint\b""")))
        assertEquals(emptyList<String>(), offending(Regex("""background\(.*TeemoonColors\.tint\b""")))
    }

    /** "try again" and "save without checking" stand in one card: both are neutral pills. */
    @Test fun `a card's second action is a neutral pill`() {
        assertEquals(emptyList<String>(), offending(Regex("""(TRY_AGAIN|SAVE_WITHOUT_CHECKING|SHOW_ALL|SEND_WITH_SOMETHING_ELSE).*TeemoonColors\.tint\b""")))
    }

    @Test fun `an alert with a filled action has no other accent`() {
        val alert = chooseWhereAlert({}, {})
        assertTrue(alert.prominent in alert.actions.map { it.first })
        val accent = Color.of("accent"); val ink = Color.of("ink")
        assertEquals(ink, alertLabelInk(alert.prominent, accent = accent, ink = ink))
        assertEquals("an alert with none keeps the accent, as every alert", accent, alertLabelInk(null, accent = accent, ink = ink))
        assertFalse(accent == ink)
    }
    private object Color { fun of(name: String) = androidx.compose.ui.graphics.Color(if (name == "ink") 0xFF111111 else 0xFFB04A00) }
}
