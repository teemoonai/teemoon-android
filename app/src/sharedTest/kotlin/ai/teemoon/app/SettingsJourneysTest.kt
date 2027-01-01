package ai.teemoon.app

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import java.net.URI
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsJourneysTest : Journey() {
    /** The appearance grid's mochi cell is the selected one. */
    private fun mochiSelected() = compose.onAllNodes(hasContentDescription(ThemeCopy.a11y("mochi")) and androidx.compose.ui.test.isSelected()).fetchSemanticsNodes().isNotEmpty()
    /** B8: the system prompt set in settings → chats is what the next turn sends, with {{datetime}} filled in. */
    @Test fun theSystemPromptFromSettingsReachesTheWire() {
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model")
        keepingSettings {
        tap("settings"); tapLast("chats")
        // 1.1.0: the prompt is a row ("default") that opens its own screen with the editor and the footer
        tap("system prompt")
        waitUntil(10_000) { exists("{{date}} is replaced") }
        val promptField = sheetField(0)
        promptField.performTextClearance(); promptField.performTextInput("speak like a lighthouse keeper. now: {{datetime}}"); settle(500)
        tap("back"); tap("back"); tap(A11yLabels.CLOSE_SETTINGS)
        send("hello keeper"); waitForReply()
        val body = server.turnBodies.last()
        assertTrue("the system prompt from settings did not reach the wire: ${body.take(300)}", body.contains("speak like a lighthouse keeper"))
        assertFalse("{{datetime}} went out unexpanded", body.contains("{{datetime}}"))
        }
    }
    /** H1: appearance — tint and width chosen in settings stick, and survive the app being relaunched. */
    @Test fun appearanceChoicesStickAcrossARelaunch() {
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model")
        keepingSettings {
        tap("settings"); tap("appearance")
        tap("width"); tap("condensed")
        waitUntil(5_000) { exists("condensed") }
        assertEquals(AppFontWidth.CONDENSED, appState.settings.appFontWidth)
        launch(UiTestSeeding.EXTRA_LOCAL_ENDPOINT to server.baseUrl, UiTestSeeding.EXTRA_LOCAL_MODEL to "fake-model")
        tap("settings"); tap("appearance")
        waitUntil(5_000) { exists("condensed") }
        assertEquals("the width did not survive a relaunch", AppFontWidth.CONDENSED, appState.settings.appFontWidth)
        }
    }
    /** I4 (part): the activity is recreated on a nested settings screen and comes back on that screen, not the chat. */
    @Test fun aRecreatedActivityComesBackOnTheSameScreen() {
        launch(*local())
        tap("settings"); tap("appearance"); waitUntil(5_000) { exists("width") }
        scenario!!.recreate(); settle(2_000)
        waitUntil(10_000) { exists("width") && exists("design") }
    }
    /** I6: system back pops each sheet to its parent: appearance → settings → chat; where → its add form → where → chat; the chat → the chats list. */
    @Test fun systemBackPopsEachScreenToItsParent() {
        assumeEmulator("system back; the chat's back opens the chats list, and the list's leaves the app")
        launch(*local())
        tap("settings"); tap("appearance"); waitUntil(5_000) { exists("width") }
        back(); waitUntil(5_000) { exists("places & keys") && !exists("width") }
        back(); waitUntil(5_000) { !exists("places & keys") }
        tapTag("chat.whereChip"); tap("connect a computer"); waitUntil(5_000) { exists("HTTP isn't encrypted") }
        // the form focuses its host field 0.4 s after it opens (AddEditProviderScreen, iOS's .task); a back pressed
        // before the keyboard is up pops the form instead, and the next back then closes the where sheet
        waitUntil(5_000) { runCatching { sheetField(0).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true }.getOrDefault(false) }
        settle(800)
        back()   // the form's field has focus: the first back puts the keyboard away, as on every Android form
        back(); waitUntil(5_000) { exists("ready now") && !exists("HTTP isn't encrypted") }
        back(); waitUntil(5_000) { !exists("ready now") }
        // the chat's own back opens the chats list (docs/ANDROID_NATIVE.md: chat → the list; the list → leaves the app).
        // Closing a sheet hands focus back to the composer, so the keyboard is up and the first back puts it away.
        back(); back(); waitUntil(5_000) { exists("new chat") }
    }
    /** H2: developer mode on → the request card stands under the reply; off → it is gone. */
    @Test fun developerModeShowsAndHidesTheDebugCard() {
        launch(*local(UiTestSeeding.EXTRA_DEVELOPER to true))
        send("debug me"); waitForReply(); waitUntil(30_000) { !tagExists("chat.stop") }
        waitUntil(10_000) { tagExists("chat.debugCard") }
        tap("settings"); waitUntil(5_000) { exists("developer mode") }
        compose.onAllNodes(hasText("developer mode"))[0].performScrollTo(); settle(300)
        compose.onAllNodes(isToggleable())[0].performClick(); settle(500)
        tap(A11yLabels.CLOSE_SETTINGS)
        waitUntil(5_000) { !tagExists("chat.debugCard") }
    }
    /** H1: theme, size and width chosen in settings stick, and survive a relaunch. */
    @Test fun everyAppearanceChoiceSurvivesARelaunch() {
        launch(*local())
        keepingSettings {
            tap("settings"); tap("appearance")
            // the theme grid is on appearance itself (2026-12-01): a cell's tap applies it; system back pops the size page to
            // appearance — not past it (it skipped to settings until 2026-10-04)
            tap(ThemeCopy.a11y("mochi"))
            waitUntil(5_000) { mochiSelected() && exists("width") }
            // on a phone the page's own back (a system back must not run there: StayInApp)
            tap("size"); tap("xlarge"); if (StayInApp.onEmulator) back() else tapLast("back")
            waitUntil(5_000) { exists("xlarge") && exists("width") }
            tap("width"); tap("expanded")
            waitUntil(5_000) { exists("expanded") }
            launch(*local())
            tap("settings"); tap("appearance")
            waitUntil(5_000) { mochiSelected() && exists("xlarge") && exists("expanded") }
            assertEquals(ThemeId.MOCHI, appState.settings.appTheme); assertEquals(AppFontSize.XLARGE, appState.settings.appFontSize)
            assertEquals(AppFontWidth.EXPANDED, appState.settings.appFontWidth)
        }
    }
    /** H4: outbound links open the browser at the host they name — every credit, brave's api page, every preset's key page. */
    @Test fun outboundLinksOpenTheBrowserAtTheRightHost() {
        assumeEmulator("every link opens the browser, outside the app")
        launch(*local())
        tap("settings"); tapLast("credits")
        for (c in CREDITS) { waitUntil(10_000) { exists(c.name) }; linkOpens(c.name, URI(c.url).host.removePrefix("www.")) }
        launch(*local(UiTestSeeding.EXTRA_NO_BRAVE_KEY to true))
        tap("settings"); tapLast("search"); waitUntil(5_000) { exists("already have a key?") }
        linkOpens("brave.com/search/api", "brave.com")
        // every preset's key form links to where that vendor issues keys (ProviderPresets.signupURL)
        for ((tag, name, host) in listOf(
            Triple("near.ai", "near.ai", "near.ai"), Triple("grok", "grok", "x.ai"), Triple("fireworks", "fireworks", "fireworks.ai"),
            Triple("openrouter", "openrouter", "openrouter.ai"), Triple("nvidia", "nvidia", "nvidia.com"), Triple("brave answers", "brave answers", "brave.com"))) {
            launch(*local())
            tapTag("chat.whereChip"); tap("cloud")
            runCatching { waitUntil(10_000) { tagExists("where.preset.$tag") } }.onFailure {
                throw AssertionError("no where.preset.$tag row; texts: " + compose.onAllNodes(hasText("", substring = true)).fetchSemanticsNodes().mapNotNull { n -> n.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text } }.joinToString(" | ").take(800))
            }
            tapTag("where.preset.$tag")
            linkOpens(ai.teemoon.providers.FirstRunScreensCopy.getKey(name), host)
        }
    }
}
