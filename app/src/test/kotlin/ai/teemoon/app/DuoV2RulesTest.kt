//  V2 (the design lead's pick of the unfolded variants, 2026-12-19): where each secondary surface presents at expanded
// width, and the state rules around them. Pure (DuoLayout); the Compose half is DuoV2StateTest.
package ai.teemoon.app

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DuoV2RulesTest {
    private val settingsPages = listOf(Route.Settings, Route.Appearance, Route.ChatsSettings, Route.SystemPrompt, Route.Search, Route.Credits,
        Route.PlacesHub, Route.CloudKeyPicker, Route.AddKeys)

    @Test fun whoCanReadThisIsTheTrailingInspectorAtExpandedWidth() =
        assertEquals(DuoLayout.Presentation.INSPECTOR, DuoLayout.presentation(Route.Trust, null, expanded = true))

    @Test fun foldedTheInspectorIsTodaysSheetWithTheSameContent() =
        assertEquals(DuoLayout.Presentation.SHEET, DuoLayout.presentation(Route.Trust, null, expanded = false))

    @Test fun theWhereSheetOffTheChipIsTheSameInspector() {
        assertEquals(DuoLayout.Presentation.INSPECTOR, DuoLayout.presentation(Route.Where, null, expanded = true))
        assertEquals("folded: today's where sheet", DuoLayout.Presentation.SHEET, DuoLayout.presentation(Route.Where, null, expanded = false))
    }

    @Test fun settingsTakeTheWindowAsTwoColumnsAndAreTodaysSheetFolded() = settingsPages.forEach { r ->
        assertEquals("$r expanded", DuoLayout.Presentation.COLUMNS, DuoLayout.presentation(r, null, expanded = true))
        assertEquals("$r compact", DuoLayout.Presentation.SHEET, DuoLayout.presentation(r, null, expanded = false))
    }

    @Test fun theInspectorFoldsTheSidebarOnlyWhenTheChatWouldFallUnder400() {
        assertTrue("951: 951 − 375 − 390 = 186 dp", DuoLayout.inspectorFoldsSidebar(951f, null))
        assertFalse("1280: 1280 − 375 − 390 = 515 dp", DuoLayout.inspectorFoldsSidebar(1280f, null))
    }

    @Test fun theInspectorLeavesTheKeyboardAndTheChatAlone() {
        assertTrue(DuoLayout.keepsFocus(DuoLayout.Presentation.INSPECTOR))
        assertFalse(DuoLayout.keepsFocus(DuoLayout.Presentation.SHEET))
        assertFalse("beside the inspector the chat is not scenery", DuoLayout.chatIsScenery(DuoLayout.Presentation.INSPECTOR))
        assertFalse(DuoLayout.chatIsScenery(DuoLayout.Presentation.POPOVER))
        assertTrue(DuoLayout.chatIsScenery(DuoLayout.Presentation.SHEET))
        assertTrue("two-column settings cover the chat", DuoLayout.chatIsScenery(DuoLayout.Presentation.COLUMNS))
        assertFalse(DuoLayout.chatIsScenery(DuoLayout.Presentation.NONE))
    }

    @Test fun theSettingsListHighlightsThePagesCategory() {
        assertEquals("appearance", DuoLayout.settingsCategory(Route.Settings))
        assertEquals("appearance", DuoLayout.settingsCategory(Route.Appearance))
        assertEquals("chats", DuoLayout.settingsCategory(Route.SystemPrompt))
        assertEquals("search", DuoLayout.settingsCategory(Route.Search))
        assertEquals("places & keys", DuoLayout.settingsCategory(Route.AddKeys))
        assertEquals("places & keys", DuoLayout.settingsCategory(Route.CloudKeyPicker))
        assertEquals("credits", DuoLayout.settingsCategory(Route.Credits))
    }

    @Test fun theSettingsRootShowsItsFirstPageAndAPageOffTheListHasNoBack() {
        assertEquals(Route.Appearance, DuoLayout.settingsPage(Route.Settings))
        assertEquals(Route.Search, DuoLayout.settingsPage(Route.Search))
        assertTrue(DuoLayout.settingsColumnRoot(Route.Appearance))
        assertTrue(DuoLayout.settingsColumnRoot(Route.PlacesHub))
        assertFalse("a page pushed from a page keeps its back", DuoLayout.settingsColumnRoot(Route.SystemPrompt))
        assertFalse(DuoLayout.settingsColumnRoot(Route.CloudKeyPicker))
    }

    /** Lines a message may take in the room it has: whole ones, never under three. */
    @Test fun aMessageKeepsThreeLinesWhateverTheRoom() {
        assertEquals(listOf(3, 3, 3, 4, 9), listOf(-50, 0, 99, 100, 240).map { ComposerPanel.linesThatFit(it, 25) })
    }
}
