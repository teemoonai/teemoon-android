// Android leads (the maintainer's pick via pm, 2026-11-30): the rename sheet's state holder. Save writes the trimmed name; a cleared field writes no
// title and keeps the source manual, so the chat is never auto-titled (CHAT_TITLES.md "Storage").
package ai.teemoon.app

import ai.teemoon.chat.ChatTitleSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RenameStateTest {
    @Test fun theFieldStartsAtTheStoredNameOrEmpty() {
        assertEquals("lisbon weekend", RenameState("lisbon weekend").text)
        assertEquals("", RenameState(null).text)
    }

    @Test fun saveWritesTheTrimmedNameWithSourceManual() {
        val s = RenameState("old"); s.text = "  lisbon weekend  "
        assertEquals(RenameSaved("lisbon weekend", ChatTitleSource.MANUAL), s.saved())
    }

    @Test fun aClearedFieldWritesNoTitleButStaysManual() {
        for (blank in listOf("", "   ", "\n \t")) {
            val s = RenameState("old"); s.text = blank
            assertNull(s.saved().title); assertEquals(ChatTitleSource.MANUAL, s.saved().source)
        }
    }

    /** The final words (the maintainer via pm, 2026-11-30): changing one needs his go. */
    @Test fun theWordsAreTheApprovedOnes() {
        assertEquals("generate chat titles", TitleCopy.SETTING)
        assertEquals("after the first reply, the app asks your chosen model for a short title.", TitleCopy.FOOTER)
        assertEquals("rename", TitleCopy.RENAME); assertEquals("chat name", TitleCopy.PLACEHOLDER)
        assertEquals("cancel", TitleCopy.CANCEL); assertEquals("save", TitleCopy.SAVE)
        assertEquals("delete", TitleCopy.DELETE); assertEquals(listOf("rename"), chatTitleMenu {}.map { it.title })
    }

    @Test fun theSettingDefaultsOn() {
        val settings = AppSettings(InMemoryPrefs())
        assertEquals(true, settings.generatedTitlesEnabled)
        settings.generatedTitlesEnabled = false; assertEquals(false, settings.generatedTitlesEnabled)
    }

    /** pm 2026-11-30: the field opens on the shown name, all selected, so typing replaces it and a small edit is no retype. */
    @Test fun theFieldOpensOnTheShownNameAllSelected() {
        val s = RenameState("lisbon weekend")
        assertEquals(androidx.compose.ui.text.TextRange(0, 14), s.input.selection)
        s.input = androidx.compose.ui.text.input.TextFieldValue("x", androidx.compose.ui.text.TextRange(1))
        assertEquals("x", s.saved().title)
        assertEquals(androidx.compose.ui.text.TextRange(0, 0), RenameState(null).input.selection)
    }

    /** The shown name: the stored one, else the first user text; never a placeholder the app draws for no name. */
    @Test fun theFieldOpensOnTheShownNameNeverAPlaceholder() {
        val first = { text: String?, saw: Boolean -> ai.teemoon.chat.ThreadFirstUser("t", text, saw) }
        assertEquals("lisbon weekend", renameInitial("lisbon weekend", first("two days in lisbon?", true)))
        assertEquals("two days in lisbon?", renameInitial(null, first("two days in lisbon?", true)))
        assertEquals("two days in lisbon?", renameInitial("  ", first("two days in lisbon?", true)))
        assertEquals(null, renameInitial(null, first(null, true)))     // image only: "image" is the app's word, not a name
        assertEquals(null, renameInitial("2 images", first(null, true)))
        assertEquals(null, renameInitial(null, null))                  // no user message: "untitled"
    }
}
