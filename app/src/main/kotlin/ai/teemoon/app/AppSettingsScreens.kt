// ports: teemoon/Views/Settings/SettingsView.swift (iOS v1.3.0), ChatsSettingsView.swift (iOS v1.3.0), AppearanceSettingsView.swift (iOS v1.3.0),
//        ChatsSettingsView.swift (iOS v1.3.0; the 'generate chat titles' row and footer; the maintainer, 2026-11-30)
//        SearchSettingsView.swift (iOS v1.3.0; SearchSetupSections, BuiltInGroundingSection, KeyField, KeyCheckCopy.icon/tint),
//        CreditsView.swift (iOS v1.3.0; the list names Android's dependencies) — REBUILD in Compose
//        teemoon/Chat/ChatViewModel.swift, the Settings close path (no sha: iOS fix/121-search-off-stays-off has not landed):
//        SearchKeyVisit — only a Brave key added or changed during the Settings visit is saved, checked and re-asked for
package ai.teemoon.app

import ai.teemoon.providers.KeyEntry
import androidx.compose.ui.text.font.FontWeight

import ai.teemoon.inference.BraveWebSearchTool
import kotlinx.coroutines.isActive
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Build
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.ColumnScope
import kotlinx.coroutines.launch
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.SwitchDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp

// MARK: - Pure

/** SettingsView.placesSummary: the managed (non-phone) setups. */
fun placesSummary(managedCount: Int): String = when (managedCount) { 0 -> "none"; 1 -> "1 setup"; else -> "$managedCount setups" }

/** KeyCheckCopy.icon / tint, as glyph and semantic tone. */
enum class KeyCheckTone { GOOD, BAD, NEUTRAL }
fun keyCheckGlyph(check: BraveWebSearchTool.KeyCheck): String = when (check) {
    BraveWebSearchTool.KeyCheck.VALID -> "✓"; BraveWebSearchTool.KeyCheck.REJECTED -> "✕"
    BraveWebSearchTool.KeyCheck.OUT_OF_CREDIT -> "💳"; BraveWebSearchTool.KeyCheck.UNREACHABLE, BraveWebSearchTool.KeyCheck.BRAVE_UNAVAILABLE -> "⚠"
}
fun keyCheckTone(check: BraveWebSearchTool.KeyCheck): KeyCheckTone = when (check) {
    BraveWebSearchTool.KeyCheck.VALID -> KeyCheckTone.GOOD; BraveWebSearchTool.KeyCheck.REJECTED -> KeyCheckTone.BAD; else -> KeyCheckTone.NEUTRAL
}

/** What teemoon-android redistributes. Their licences travel with the app. */
data class Dependency(val name: String, val license: String, val role: String, val url: String)
val CREDITS: List<Dependency> = listOf(
    Dependency("OkHttp", "Apache-2.0", "http and tls", "https://github.com/square/okhttp"),
    Dependency("Jetpack Compose · Room", "Apache-2.0", "the ui and the chat store", "https://developer.android.com/jetpack"),
    Dependency("kotlinx.serialization · coroutines", "Apache-2.0", "json and concurrency", "https://github.com/Kotlin/kotlinx.serialization"),
    Dependency("Bouncy Castle", "MIT", "the crypto behind e2ee and attestation", "https://www.bouncycastle.org"),
    Dependency("snakeyaml-engine", "Apache-2.0", "reads the enclaves' compose files", "https://github.com/teemoonai/teemoon-android/blob/main/THIRD_PARTY_NOTICES.md"),   // DRAFT words (2026-12-24)
    Dependency("Nimbus JOSE+JWT", "Apache-2.0", "checks nvidia's signed answers", "https://github.com/teemoonai/teemoon-android/blob/main/THIRD_PARTY_NOTICES.md"),   // DRAFT words (2026-12-24)
    Dependency("secp256k1-kmp", "Apache-2.0", "signature checks on attested replies", "https://github.com/ACINQ/secp256k1-kmp"),
    Dependency("near.ai inference-sdk", "MIT", "near.ai's own intel tdx and amd sev-snp verifiers", "https://github.com/nearai/inference-sdk"),
    Dependency("dcap-qvl", "MIT", "intel tdx quote verification, inside near.ai's verifier", "https://github.com/Phala-Network/dcap-qvl"),
    Dependency("Jetpack JavaScriptEngine", "Apache-2.0", "runs near.ai's verifiers in the phone's web engine", "https://developer.android.com/jetpack/androidx/releases/javascriptengine"),
)

// MARK: - Screens

// The settings screens are insetGrouped lists (iOS Form): a back pill, section footnotes, raised groups.
// #35 V2: a page the two-column settings list opens directly draws no "‹" (LocalSettingsColumnRoot): the list is its way back
@Composable private fun Header(title: String, onBack: () -> Unit) = NavBar(title, leading = { if (!LocalSettingsColumnRoot.current) BackButton(onBack) })
@Composable private fun Section(title: String, first: Boolean = false) = SectionLabel(title, first = first)
@Composable private fun Footer(text: String) = GroupFooter(text)
/** One nav row as its own group; rows that belong together use [Group]. */
@Composable private fun NavRow(label: String, trailing: String? = null, onClick: () -> Unit) = InsetGroup { NavItem(label, trailing, divider = false, onClick = onClick) }
@Composable private fun NavItem(label: String, trailing: String? = null, divider: Boolean = true, glyph: ImageVector? = null, leading: (@Composable () -> Unit)? = null, selected: Boolean = false, onClick: () -> Unit) {
    // #35 V2: the two-column list marks the open page's row with the sidebar's selection look (SidebarSelection)
    val look = if (selected) SidebarSelection.of(TeemoonColors.palette) else null
    // two lines, not one: at font 2.0 "places & keys" beside its "2 setups" truncated to "places & k…" (the theme sweep, 2026-11-30)
    InsetRow(label, modifier = if (look != null) Modifier.background(look.fill).semantics { this.selected = true } else Modifier, onClick = onClick, chevron = look == null, divider = divider, titleMaxLines = 2,
        titleColor = look?.title ?: TeemoonColors.label, leading = leading ?: glyph?.let { { Icon(it, null, tint = rowIconTint(), modifier = Modifier.size(20.dp)) } },
        trailing = { trailing?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = look?.meta ?: TeemoonColors.secondaryLabel) } })
}
@Composable private fun Group(content: @Composable () -> Unit) = InsetGroup(content = content)
@Composable private fun ToggleRow(label: String, on: Boolean, onSet: (Boolean) -> Unit, enabled: Boolean = true) = InsetGroup { ToggleInsetRow(label, on, onSet, enabled = enabled, divider = false) }
@Composable private fun Page(header: (@Composable () -> Unit)? = null, topInset: Dp = 35.dp, content: @Composable ColumnScope.() -> Unit) = GroupedPage(header = header, topInset = topInset, content = content)
@Composable private fun Gap() = Spacer(Modifier.height(8.dp))

/** The settings root's words that a decision changed. */
object SettingsCopy {
    /** The maintainer 2026-11-13 (card settings-chip-footer): the model chip sits in the message box since the one-panel composer. */
    const val PLACES_FOOTER = "manage hosts and keys here. to switch model mid-chat, tap the model chip in the message box."
}

/** SettingsView: you / places & keys / app. Its xmark is chrome, so it is ink (chromeTint). */
@Composable
fun SettingsRootScreen(managedCount: Int, developerMode: Boolean, onSetDeveloperMode: (Boolean) -> Unit, onOpenAppearance: () -> Unit, onOpenChats: () -> Unit, onOpenSearch: () -> Unit, onOpenPlaces: () -> Unit, onOpenCredits: () -> Unit, onBack: () -> Unit,
    /** The build's version line (VersionLine.current, from MainActivity); null draws none, so a snapshot never shows a commit's sha. */
    versionLine: String? = null, onCopyVersion: (String) -> Unit = {}, haptics: Boolean = true,
    /** A dev build's own pages (DevPages.all: label and open), under developer mode; a store build has none. */
    devPages: List<Pair<String, () -> Unit>> = emptyList(),
    /** #35 V2: the two-column list's open category (DuoLayout.settingsCategory); null on a phone, where the list is a page. */
    selected: String? = null) {
    // teemoon play (#65): its section's page opens in place of the root, back returns to it. Every other build's PlayBuild
    // draws no section, so this stays false there and the root is what it was.
    var playPage by rememberSaveable { mutableStateOf(false) }
    if (playPage) { PlayBuild.SettingsPage(onBack = { playPage = false }); return }
    SettingsRoot(managedCount, developerMode, onSetDeveloperMode, onOpenAppearance, onOpenChats, onOpenSearch, onOpenPlaces, onOpenCredits, onBack,
        versionLine, onCopyVersion, haptics, devPages, selected, onOpenPlay = { playPage = true })
}

@Composable
private fun SettingsRoot(managedCount: Int, developerMode: Boolean, onSetDeveloperMode: (Boolean) -> Unit, onOpenAppearance: () -> Unit, onOpenChats: () -> Unit, onOpenSearch: () -> Unit, onOpenPlaces: () -> Unit, onOpenCredits: () -> Unit, onBack: () -> Unit,
    versionLine: String?, onCopyVersion: (String) -> Unit, haptics: Boolean, devPages: List<Pair<String, () -> Unit>>, selected: String?, onOpenPlay: () -> Unit) = Page(header = { NavBar("settings", leading = { CircleButton(Icons.Filled.Close, A11yLabels.CLOSE_SETTINGS, onBack) }) }, topInset = LABEL_FIRST_INSET) {
    // SettingsView is a sheet: xmark, then the groups with their glyphs.
    Section("you", first = true)
    InsetGroup(dividerInset = 52.dp) { NavItem("appearance", leading = { PaletteGlyph() }, selected = selected == "appearance", onClick = onOpenAppearance); NavItem("chats", leading = { BubbleGlyph() }, selected = selected == "chats", onClick = onOpenChats); NavItem("search", glyph = Icons.Filled.Search, divider = false, selected = selected == "search", onClick = onOpenSearch) }
    Section("places & keys")
    InsetGroup(dividerInset = 52.dp) { NavItem("places & keys", trailing = placesSummary(managedCount), leading = { KeyGlyph() }, divider = false, selected = selected == "places & keys", onClick = onOpenPlaces) }
    Footer(SettingsCopy.PLACES_FOOTER)
    Section("app")
    InsetGroup(dividerInset = 52.dp) {
        // the toggle row every switch uses (8e56151f): as tall as its siblings, the whole row its touch target; green as before
        ToggleInsetRow("developer mode", developerMode, onSetDeveloperMode, checkedTrack = TeemoonColors.verified,
            leading = { Icon(Icons.Filled.Build, null, tint = rowIconTint(), modifier = Modifier.size(20.dp)) })
    }
    if (developerMode && devPages.isNotEmpty()) { Gap(); Group { devPages.forEachIndexed { i, (label, open) -> NavItem(label, divider = i < devPages.lastIndex, onClick = open) } } }
    Gap()
    Group { NavItem("credits", divider = false, selected = selected == "credits", onClick = onOpenCredits) }
    // iOS draws the play section last, under the version line; here the version line is the page's foot, so it stays last
    PlayBuild.SettingsSection(onOpen = onOpenPlay)
    versionLine?.let { VersionFooter(it, onCopyVersion, haptics) }
}

/**
 * The version line at the foot of settings (backlog #64): caption, centred, the theme's secondary ink. A long press copies
 * it the way every copy here does (Clipboard.copy; Android 13+ confirms with the system's own clipboard overlay). No network.
 */
@Composable
internal fun VersionFooter(line: String, onCopy: (String) -> Unit, haptics: Boolean = true) =
    Text(line, style = MaterialTheme.typography.labelSmall, color = TeemoonColors.secondaryLabel, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 8.dp).testTag("settings.versionLine")
            .combinedClickable(onClick = {}, onLongClick = { onCopy(line) }, onLongClickLabel = "copy", hapticFeedbackEnabled = haptics)
            .padding(horizontal = 16.dp, vertical = 8.dp))

/** The appearance page's words that a decision set. */
object AppearanceCopy {
    /** theme-strings, approved on the review page 2026-10-30 22:45Z ("mode"; the values are AppAppearanceMode.label). */
    const val MODE = "mode"
}

/**
 * AppearanceSettingsView: the theme grid first (the maintainer 2026-12-01, his pick "A"), then mode, then the font group: design and
 * width as inline menus, size to its own page.
 */
@Composable
fun AppearanceSettingsScreen(settings: AppSettings, onBack: () -> Unit,
    /** Test seam: the page open at first ("mode", "size"); null, or "theme" (the grid is on appearance itself), is appearance. */
    initialPage: String? = null) {
    // Values are read through `tick` after every write.
    var tick by remember { mutableIntStateOf(0) }; @Suppress("UNUSED_VARIABLE") val v = tick
    var page by remember { mutableStateOf(initialPage?.takeIf { it != "theme" }) }
    // The mode and size pages are pushes INSIDE this route: system back pops them to appearance. Without this the
    // route's own back (MainActivity) took appearance away with them, straight to settings (the H1 journey, 2026-10-04).
    BackHandler(enabled = page != null) { page = null }
    when (page) {
        // the mode and size pages are pushes inside appearance: they keep their "‹" in the two-column settings too
        "mode" -> androidx.compose.runtime.CompositionLocalProvider(LocalSettingsColumnRoot provides false) { OptionPage(AppearanceCopy.MODE, AppAppearanceMode.entries, settings.appAppearanceMode, { it.label }, onPick = { settings.appAppearanceMode = it; tick++ }, onBack = { page = null }) }
        "size" -> androidx.compose.runtime.CompositionLocalProvider(LocalSettingsColumnRoot provides false) { OptionPage("size", AppFontSize.entries, settings.appFontSize, { it.name.lowercase() }, onPick = { settings.appFontSize = it; tick++ }, onBack = { page = null }) }
        else -> Page(header = { Header("appearance", onBack) }) {
            // the theme grid (ThemeGrid.kt): every theme as its own chat in the current mode; a tap applies it. The tints
            // retired with the theme cards: a saved one reads as its nearest theme (AppSettings.appTheme).
            Section(ThemeCopy.THEME)
            ThemeGrid(Themes.of(settings.appTheme), onPick = { settings.appTheme = it.id; tick++ }, modifier = Modifier.padding(top = 4.dp))
            // mode, the theme's modifier: its row alone under the grid, no heading (WORDING GO 2026-12-01: the "mode" heading is dropped)
            InsetGroup(Modifier.padding(top = 20.dp), dividerInset = 52.dp) {
                // iOS: a pushed picker (.navigationLink), glyph circle.lefthalf.filled
                InsetRow(AppearanceCopy.MODE, onClick = { page = "mode" }, chevron = true, leading = { HalfCircleGlyph(rowIconTint()) },
                    trailing = { Text(settings.appAppearanceMode.label, style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.secondaryLabel) })
            }
            Section("font")
            InsetGroup(dividerInset = 52.dp) {
                MenuRow("design", "Aa", AppFontDesign.entries.sortedBy { it.name }, settings.appFontDesign, { it.name.lowercase() }) { settings.appFontDesign = it; tick++ }
                MenuRow("width", "↔", AppFontWidth.entries.sortedBy { it.name }, settings.appFontWidth, { it.name.lowercase() }, enabled = settings.appFontDesign == AppFontDesign.STANDARD) { settings.appFontWidth = it; tick++ }
                InsetRow("size", onClick = { page = "size" }, chevron = true, leading = { ResizeGlyph(rowIconTint()) },
                    trailing = { Text(settings.appFontSize.name.lowercase(), style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.secondaryLabel) })
            }
        }
    }
}

/**
 * A row whose value is picked from a menu — the inline Picker of a SwiftUI Form. Its value and chevrons are plain
 * secondary, like a pushed row's value (review item appearance-plain-values, the maintainer 2026-11-07); tertiary when
 * the row is off.
 */
@Composable
private fun <T> MenuRow(label: String, glyph: String, options: List<T>, selected: T, text: (T) -> String, enabled: Boolean = true, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        // AppearanceSettingsView's Labels: `textformat` reads as "Aa"; width is arrow.left.and.line.vertical.and.arrow.right.
        InsetRow(label, onClick = if (enabled) ({ open = true }) else null, leading = { if (glyph == "↔") WidthGlyph() else Text(glyph, color = rowIconTint(), style = MaterialTheme.typography.titleMedium) },
            trailing = { Text(text(selected), style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.secondaryLabel); UpDownChevrons(if (enabled) TeemoonColors.secondaryLabel else TeemoonColors.tertiaryLabel) })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { o -> DropdownMenuItem(text = { Text((if (o == selected) "✓ " else "   ") + text(o)) }, onClick = { open = false; onPick(o) }) }
        }
    }
}

/** A page of options with a check on the chosen one — the pushed Picker of a SwiftUI Form. */
@Composable
private fun <T> OptionPage(title: String, options: List<T>, selected: T, text: (T) -> String, onPick: (T) -> Unit, onBack: () -> Unit, swatch: (@Composable (T) -> Color)? = null) = Page(header = { Header(title, onBack) }) {
        InsetGroup(Modifier.padding(top = 8.dp), dividerInset = if (swatch != null) 52.dp else 16.dp) {
        options.forEach { o ->
            InsetRow(text(o), onClick = { onPick(o) },
                leading = swatch?.let { { Box(Modifier.size(20.dp).clip(CircleShape).background(it(o))) } },
                trailing = { if (o == selected) SelectedCheck() })
        }
    }
}

/**
 * ChatsSettingsView: the system prompt, haptics, importing chats (IMPORT_NEAR.md §5: the row opens the system picker,
 * the summary comes back here), delete all chats.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatsSettingsScreen(
    settings: AppSettings, onDeleteAllChats: () -> Unit, onBack: () -> Unit,
    /** Opens the import page (iOS ChatsSettingsView's NavigationLink to NearImportView, cdea210c). */
    onImport: () -> Unit = {},
    onOpenSystemPrompt: () -> Unit = {},
) = Page(header = { Header("chats", onBack) }) {   // the first row has no label above it: Form's ~35pt inset, not the label-first 0 (the maintainer's Pixel, 2026-11-07)
    var haptics by remember { mutableStateOf(settings.shouldPlayHaptics) }
    var titles by remember { mutableStateOf(settings.generatedTitlesEnabled) }
    var confirm by remember { mutableStateOf(false) }
    // UI audit #10: a row with its value that opens its own screen — the whole prompt filled this screen and pushed
    // "import chats" to the bottom.
    NavRow("system prompt", trailing = SystemPromptCopy.rowValue(settings.systemPrompt), onClick = onOpenSystemPrompt)
    Gap()
    ToggleRow("haptics", haptics, onSet = { haptics = it; settings.shouldPlayHaptics = it })
    Gap()
    // iOS ChatsSettingsView (iOS v1.3.0): its own section under haptics, with the footer. Final wording (the maintainer, 2026-11-30): TitleCopy.
    Box(Modifier.testTag("chats.generatedTitles")) { ToggleRow(TitleCopy.SETTING, titles, onSet = { titles = it; settings.generatedTitlesEnabled = it }) }
    Footer(TitleCopy.FOOTER)
    Gap()
    // iOS ChatsSettingsView (iOS v1.3.0): a row that pushes the import page, where the steps, the file and its progress are.
    Group { InsetRow(ImportCopy.PAGE_TITLE, onClick = onImport, chevron = true, modifier = Modifier.testTag("chats.import")) }
    // the footer alone: "how to export" and its sheet went with import-page-strings v5 (pm default, the maintainer approved
    // 2026-11-01) — the import page itself names the export path
    Footer(ImportCopy.FOOTER)
    Gap()
    Group { InsetRow("delete all chats", onClick = { confirm = true }, titleColor = DestructiveInk.of(TeemoonColors.palette)) }
    if (confirm) AlertFor(deleteAllChatsAlert(onDelete = { confirm = false; onDeleteAllChats() }, onCancel = { confirm = false }))
}

/** The system prompt row's words (UI audit #10, the same on iOS). */

object SystemPromptCopy {
    const val RESET = "reset to default"
    const val FOOTER = "{{date}} is replaced with today's date. The current time is added to each message you send."
    fun rowValue(prompt: String) = if (prompt == AppSettings.DEFAULT_SYSTEM_PROMPT) "default" else "custom"
    fun canReset(prompt: String) = prompt != AppSettings.DEFAULT_SYSTEM_PROMPT
}

/** UI audit #10: the system prompt's own screen — the editor, what {{date}} does, and "reset to default". */
@Composable
fun SystemPromptScreen(settings: AppSettings, onBack: () -> Unit) = Page(header = { Header("system prompt", onBack) }) {   // starts with its field, no label: Form's inset
    var prompt by remember { mutableStateOf(settings.systemPrompt) }
    Group { InsetField(prompt, { prompt = it; settings.systemPrompt = it }, "system prompt", singleLine = false, minLines = 8) }
    Footer(SystemPromptCopy.FOOTER)
    Gap()
    val canReset = SystemPromptCopy.canReset(prompt)
    Group { InsetRow(SystemPromptCopy.RESET, onClick = if (canReset) ({ prompt = AppSettings.DEFAULT_SYSTEM_PROMPT; settings.systemPrompt = prompt }) else null,
        titleColor = if (canReset) TeemoonColors.tint else TeemoonColors.secondaryLabel) }
}

/**
 * SearchSettingsView. A key is checked with Brave when the field loses focus
 * (here: on save); a valid key turns grounding on. Every non-valid outcome
 * still saves the key — an unreachable Brave is not a bad key. Only a key added
 * or changed on this visit is saved and checked (SearchKeyVisit).
 */
@Composable
fun SearchSettingsScreen(
    activeProviderHasBuiltInGrounding: Boolean,
    storedKey: String?,
    groundingEnabled: Boolean,
    onSaveKey: (String) -> String?,
    onSetEnabled: (Boolean) -> Unit,
    onCopySensitive: (String) -> Unit,
    /** Brave answered VALID for this key: it re-asks the question a keyless reply offered search for (AppState.braveKeyAccepted, #67). */
    onKeyAccepted: (String) -> Unit = {},
    check: suspend (String) -> BraveWebSearchTool.KeyCheckResult = { BraveWebSearchTool.checkKey(it) },
    onBack: () -> Unit,
) = Page(header = { Header("web search", onBack) }, topInset = if (storedKey != null && !activeProviderHasBuiltInGrounding) LABEL_FIRST_INSET else 35.dp) {
    val uri = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf(storedKey ?: "") }
    var showKey by remember { mutableStateOf(false) }
    val latestEnable = rememberUpdatedState(onSetEnabled)
    val latestAccepted = rememberUpdatedState(onKeyAccepted)
    val keyCheck = remember { SearchKeyCheck(verify = { check(it) }, onValid = { latestEnable.value(true); latestAccepted.value(it) }) }
    val checking = keyCheck.checking; val result = keyCheck.result
    val latestSave = rememberUpdatedState(onSaveKey)
    val visit = remember { SearchKeyVisit(storedKey, save = { latestSave.value(it) }, check = keyCheck, launch = { block -> scope.launch { block() } }) }
    val problem = visit.problem
    val showsGetKeyPath = remember { (storedKey ?: "").isEmpty() }
    if (activeProviderHasBuiltInGrounding) {
        Group { InsetRow("search is built in here", titleColor = TeemoonColors.secondaryLabel, trailing = { SelectedCheck() }) }
        Footer("brave answers searches the web itself. switch to another place to set up search for it.")
        return@Page
    }
    if (showsGetKeyPath) {
        Text("the model looks things up on its own initiative", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold), color = TeemoonColors.label, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp))   // 20pt semibold, primary
        // SearchSettingsView: 14pt secondary, flush with the headline (its VStack, leading 16), 8pt under it
        Text("when it needs more information, it calls brave's llm context api and receives the extracted page content — not just links. nothing is fetched unless the model decides it needs it.",
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp), color = TeemoonColors.secondaryLabel, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp))
        // the link row: 16pt semibold in the accent, the arrow.up.right at the trailing edge
        Group { InsetRow("brave.com/search/api", subtitle = "get a key · account and a card · a few minutes", onClick = { uri.openUri(BRAVE_SIGNUP_URL) }, titleColor = TeemoonColors.tint, titleWeight = FontWeight.SemiBold, trailing = { ArrowUpRightGlyph() }) }
        Footer("\$5 of free credit a month — about 1,000 searches. billed per search after that.")
    }
    // SearchSettingsView's Form renders its headers prominent — 17pt semibold, secondary — unlike the settings lists' footnote headers
    SectionLabel(if (showsGetKeyPath) "already have a key?" else "brave api key", style = MaterialTheme.typography.titleMedium)
    val whole = guardRevealedKey(showKey && key.isNotEmpty(), onMask = { showKey = false })
    Group {
        // SearchSetupSections: the toggle carries the magnifier; the key row ends in square.on.square and eye; the key
        // is committed when the field is left (`onSubmit` / focus loss) — there is no save row.
        if (key.isNotEmpty() && storedKey != null) ToggleInsetRow("enabled", groundingEnabled, onSetEnabled, leading = { Icon(Icons.Filled.Search, null, tint = rowIconTint(), modifier = Modifier.size(20.dp)) })
        InsetField(key, { if (it != key) keyCheck.edited(); key = it }, "api key", secret = !whole, sensitive = true, singleLine = !whole, onFocusLost = { key = visit.commit(key) }, trailing = {
            if (key.isNotEmpty()) Box(Modifier.clickable { onCopySensitive(key) }.semantics { contentDescription = A11yLabels.COPY_KEY }) { CopyGlyph() }
            Box(Modifier.clickable { showKey = !showKey }.semantics { contentDescription = if (showKey) A11yLabels.HIDE_KEY else A11yLabels.SHOW_KEY }) { EyeGlyph(open = !showKey) }
        })
    }
    problem?.let { GroupFooter(it, color = TeemoonColors.red) }
    when {
        checking -> Footer("checking with brave…")
        result != null -> GroupFooter("${keyCheckGlyph(result.kind)} ${KeyCheckCopy.message(result)}",
            color = when (keyCheckTone(result.kind)) { KeyCheckTone.BAD -> TeemoonColors.red; KeyCheckTone.GOOD -> TeemoonColors.verified; KeyCheckTone.NEUTRAL -> TeemoonColors.secondaryLabel })
    }
    Footer("stored in the keystore on this device — not synced, so a new phone means doing this again. brave sees the search terms, never your conversation.")
}

/**
 * The search settings' key check (pm sweep 2026-11-06): each commit is one run; an edit ends it. The result was kept
 * while the key was edited or emptied, and a VALID that arrived after an edit turned search on for a key Brave had not
 * accepted. Only the current run's answer shows, and only it enables search.
 */
internal class SearchKeyCheck(
    private val verify: suspend (String) -> BraveWebSearchTool.KeyCheckResult,
    private val onValid: (key: String) -> Unit,
) {
    var checking by mutableStateOf(false); private set
    var result by mutableStateOf<BraveWebSearchTool.KeyCheckResult?>(null); private set
    private var run = 0

    /** The key field changed: whatever was being checked no longer answers for it. */
    fun edited() { run++; checking = false; result = null }

    /**
     * A CANCELLED CHECK IS NEVER A PASS (1.2.1 delta audit): the check runs in the page's scope and leaving the page
     * cancels it. A verify that does not stop at the cancellation (a blocking fetch that came back 200 as the page went)
     * still returned VALID, and onValid turned search on and armed the re-ask for a check the user had walked away from.
     * The coroutine is checked after the answer, before anything counts it; a cancelled run shows nothing and arms nothing.
     */
    suspend fun commit(key: String) {
        val mine = ++run
        result = null
        if (key.isEmpty()) { checking = false; return }
        checking = true
        val r = try { verify(key) } catch (e: kotlinx.coroutines.CancellationException) { if (mine == run) checking = false; throw e }
        if (mine != run) return
        if (!kotlin.coroutines.coroutineContext.isActive) { checking = false; return }
        result = r; checking = false
        if (r.kind == BraveWebSearchTool.KeyCheck.VALID) onValid(key)
    }
}

/**
 * One visit to Settings › search: what leaving the key field does. The field commits on focus loss (SwiftUI's
 * `onSubmit`), so a commit is not evidence the user typed anything — only [commit]'s argument says what the key is now.
 * The save is synchronous (the page may be leaving); the check with Brave runs on [launch].
 *
 * THE RULE (pm decision 2026-12-16, both platforms; 1.2.1 audit of record on the #67 fix): the key is saved, checked
 * with Brave, search turned on and the pending offer's question re-asked ONLY when the key was added or changed during
 * this visit. A commit of the key the visit already holds does nothing at all. Before this, entering and leaving the
 * field with a stored key and search switched off re-saved it (setBraveKey turns search on), sent it to Brave, and
 * Brave's VALID armed the re-ask (AppState.braveKeyAccepted): the user's off switch was undone without a tap, and
 * queries built from their question went to Brave. Search stays as the user left it; the "enabled" row is their switch.
 *
 * "The key the visit holds" starts as the stored key and follows each successful save, so a key changed once is not
 * checked again when the field is left a second time. Compared trimmed, as AppState.setBraveKey stores it; no key and
 * an empty field are the same. A failed save changes nothing, so the same key may be tried again.
 */
internal class SearchKeyVisit(
    storedKey: String?,
    private val save: (String) -> String?,
    private val check: SearchKeyCheck,
    private val launch: (suspend () -> Unit) -> Unit,
) {
    /** The save's failure message, drawn under the field. */
    var problem by mutableStateOf<String?>(null); private set
    private var held = storedKey.orEmpty().trim()

    /** Returns what the field shows then: the one key taken out of the text, or the saved one. */
    fun commit(text: String): String {
        problem = null
        if (text.trim() == held) return text   // unchanged this visit: no save, no Brave request, search and the offer as they were
        val key = when (val read = KeyEntry.read(text, KeyEntry.Place.webSearch)) {
            is KeyEntry.Read.Key -> read.key
            is KeyEntry.Read.Refused -> { problem = read.line; return held }   // not saved, not sent: the field shows the saved key again
            KeyEntry.Read.Empty -> ""
        }
        if (key == held) return key
        problem = save(key)
        // Brave is sent the key as it is stored, and nothing at all for a blank field (1.2.1 delta audit): the
        // untrimmed text went to Brave once, and a field cleared to spaces sent the spaces
        if (problem == null) { held = key; if (key.isNotEmpty()) launch { check.commit(key) } }
        return key
    }
}

/** CreditsView. */
@Composable
fun CreditsScreen(onBack: () -> Unit) = Page(header = { Header("credits", onBack) }) {
    val uri = LocalUriHandler.current
    Section("open source")
    Group { CREDITS.forEach { d -> InsetRow(d.name, subtitle = "${d.role} · ${d.license}", onClick = { uri.openUri(d.url) }, trailing = { Text("↗", color = TeemoonColors.link, textDecoration = LinkUnderline) }) } }
    Footer("teemoon redistributes these. their licences travel with the app; the full texts are at the links above.")
    Section("models")
    Footer("models you download run under their publisher's own licence — gemma under the gemma terms of use, and so on. teemoon ships no model weights.")
}

/**
 * "delete all chats"'s confirm, as data (AlertSpec): a title alone, "delete" (red) above "cancel"; outside tap or back
 * cancels (pm 2026-12-09, match iOS: AlertFor, was Material's, whose delete wore colorScheme.error).
 */
internal fun deleteAllChatsAlert(onDelete: () -> Unit, onCancel: () -> Unit) =
    AlertSpec("are you sure?", "", listOf("delete" to onDelete, "cancel" to onCancel), onDismiss = onCancel, destructive = setOf("delete"))
