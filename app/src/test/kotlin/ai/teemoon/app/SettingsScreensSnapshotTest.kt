// Paparazzi baselines: the settings root (and its version line), the web-search setup with no key yet, the chats page with its import row,
// and the import page at each step.
package ai.teemoon.app

import androidx.compose.material3.Surface
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

abstract class SettingsScreensLooks(private val light: Boolean, private val lightScale: Float?) {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(DeviceConfig.PIXEL_5.copy(screenWidth = 320, screenHeight = 900, density = com.android.resources.Density.MEDIUM), light, lightScale), useDeviceResolution = lightScale != null, theme = paparazziTheme(light))

    /** Settings › appearance: mode and color (a new install shows automatic), then the font group (design, width, size), each row's value beside its chevron. */
    @Test fun appearance() {
        paparazzi.snapshot { SnapshotLanding { TeemoonTheme(dark = !light) { Surface { AppearanceSettingsScreen(AppSettings(InMemoryPrefs()), onBack = {}) } } } }
    }

    @Test fun settingsRoot() {
        paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface { SettingsRootScreen(managedCount = 2, developerMode = true, onSetDeveloperMode = {}, onOpenAppearance = {}, onOpenChats = {}, onOpenSearch = {}, onOpenPlaces = {}, onOpenCredits = {}, onBack = {}) } } }
    }
    /** : the version line at the foot of settings, as a store build draws it. A fixed line, never BuildConfig's, so no commit moves it. */
    @Test fun settingsRoot_versionLine() = versionLine(VersionLine.format("1.2.2", 3921, devSha = null))
    /** The same foot in the dev app: "beta", when it was built (a fixed instant, zone and locale), then the sha. */
    @Test fun settingsRoot_versionLineDev() = versionLine(VersionLine.format("1.2.2", 3921, devSha = "ba6e646",
        builtAt = 1797581400000L, zone = java.time.ZoneId.of("UTC"), locale = java.util.Locale.US, is24Hour = true))
    private fun versionLine(line: String) = paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface {
        SettingsRootScreen(managedCount = 2, developerMode = true, onSetDeveloperMode = {}, onOpenAppearance = {}, onOpenChats = {}, onOpenSearch = {}, onOpenPlaces = {}, onOpenCredits = {}, onBack = {},
            versionLine = line) } } }
    /** IMPORT_NEAR.md §5/§8: "import chats" and its footer between haptics and delete all chats. */
    @Test fun chatsSettings_importRow() {
        paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface { ChatsSettingsScreen(AppSettings(InMemoryPrefs()), onDeleteAllChats = {}, onBack = {}) } } }
    }
    /** The import page (iOS NearImportView, cdea210c) at each step, with its placeholder words. */
    private fun importPage(state: ChatImportUi) = paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface {
        NearImportScreen(state, onChooseFile = {}, onConfirm = {}, onDone = {}, onDismissFailure = {}, onBack = {}) } } }
    // The Safari-style import page's six states (review canvas, 2026-11-01), plus the dry run reading the file.
    private val file = ImportFile("private-chat-export-2026-10-15.json", 24_300, null)
    private val summary = ai.teemoon.chat.imports.ImportSummary(6, 25, 1, 4, imagesImported = 1)
    @Test fun nearImport_start() = importPage(ChatImportUi.Idle)
    @Test fun nearImport_checking() = importPage(ChatImportUi.Checking(file))
    @Test fun nearImport_fileChosen() = importPage(ChatImportUi.Confirm(summary, file))
    @Test fun nearImport_nothingNew() = importPage(ChatImportUi.Confirm(ai.teemoon.chat.imports.ImportSummary(chatsAlreadyHere = 6), file))
    @Test fun nearImport_emptyFile() = importPage(ChatImportUi.Confirm(ai.teemoon.chat.imports.ImportSummary(), file))
    @Test fun nearImport_importing() = importPage(ChatImportUi.Importing(read = 4, total = 6))
    @Test fun nearImport_done() = importPage(ChatImportUi.Finished(summary))
    @Test fun nearImport_notAnExport() = importPage(ChatImportUi.Failed(ChatImportUi.Failed.Reason.WRONG_FILE))
    // the offer to delete the export over the done step, and its failure (2026-11-01, iOS)
    // the offer to delete the export, asked once the page has closed to the chats settings (v9, D4), and its failure
    @Test fun nearImport_deleteOffer() = paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface {
        ChatsSettingsScreen(AppSettings(InMemoryPrefs()), onDeleteAllChats = {}, onBack = {})
        ExportDeleteAlert(ExportDelete.Offer(file.name), onDelete = {}, onNotNow = {}, onDismissFailure = {}) } } }
    @Test fun nearImport_deleteFailed() = paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface {
        ChatsSettingsScreen(AppSettings(InMemoryPrefs()), onDeleteAllChats = {}, onBack = {})
        ExportDeleteAlert(ExportDelete.Failed, onDelete = {}, onNotNow = {}, onDismissFailure = {}) } } }
    /** UI audit : the system prompt's own screen, edited (so "reset to default" is live). */
    @Test fun systemPrompt_edited() {
        val settings = AppSettings(InMemoryPrefs()).apply { systemPrompt = "You are terse. Today's date is {{date}}." }
        paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface { SystemPromptScreen(settings, onBack = {}) } } }
    }
    @Test fun searchSettings_noKeyYet() {
        paparazzi.snapshot { TeemoonTheme(dark = !light) { Surface { SearchSettingsScreen(activeProviderHasBuiltInGrounding = false, storedKey = null, groundingEnabled = false, onSaveKey = { null }, onSetEnabled = {}, onCopySensitive = {}, onBack = {}) } } }
    }
}

class SettingsScreensSnapshotTest : SettingsScreensLooks(light = false, lightScale = null)
