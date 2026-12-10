// 1.2.0 chat titles (Android leads; the maintainer's pick via pm, 2026-11-30): the rename sheet over the chats list and over the chat, the row menu, the
// title menu and the settings row, in dark, light (Lift) and at the largest text. A popup window and the keyboard do not draw in Paparazzi, so a
// menu is its card drawn where the popup opens, and the sheet is drawn at its detent (35% down; the keyboard would take the lower ~40%, under
// the field). The behaviour under them is RenameStateTest, ChatTitleRequestTest and ChatListTitleSearchTest.
package ai.teemoon.app

import ai.teemoon.chat.MessageEntity
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.TimeZone

abstract class ChatTitleRenameLooks(private val light: Boolean, private val scale: Float = 1f) {
    private val phone = DeviceConfig.PIXEL_5.copy(screenWidth = 411, screenHeight = 891, density = Density.MEDIUM, fontScale = scale)
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(phone, light, null), useDeviceResolution = true, theme = paparazziTheme(light))
    private val f = TrustUi112Fixtures
    private val tag get() = (if (light) "light" else "dark") + (if (scale > 1f) "-largest" else "")
    private val renamed = "lisbon weekend"

    private var savedZone: TimeZone? = null
    @Before fun setUp() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
        savedZone = TimeZone.getDefault(); TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }
    @After fun tearDown() { NearAIModelCatalog.tierListSeenOverride = null; savedZone?.let { TimeZone.setDefault(it) } }

    private fun shot(name: String, sheet: Boolean = false, content: @Composable () -> Unit) {
        paparazzi.snapshot("${tag}_$name") { SnapshotLanding { TeemoonTheme(theme = Themes.TEEMOON, dark = !light) {
            val p = LocalTeemoonPalette.current
            CompositionLocalProvider(LocalTeemoonPalette provides if (sheet) p.elevated() else p, LocalMoonDate provides java.time.LocalDate.of(2026, 11, 14)) {
                Surface(color = if (sheet) TeemoonColors.groupedBackground else TeemoonColors.background) { content() }
            }
        } } }
    }

    // ── the screens under the variants ──────────────────────────────────────────────────────────────────────────────

    @Composable private fun list(title1: String = f.threads[0].title!!) =
        ThreadsScreen(listOf(f.threads[0].copy(title = title1)) + f.threads.drop(1), onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now })

    // the chrome pin is a one-frame stand-in at the default size; at the largest text the chat measures its own
    @Composable private fun chat(title: String) =
        CompositionLocalProvider(LocalTranscriptChrome provides TranscriptChromePx(title = 44, inset = 108 + JUMP_STRIP_MDPI).takeIf { scale == 1f }) {
            val (_, p) = f.settled()
            val vm = ChatViewModel(provider = { p }).apply {
                restore(listOf(
                    MessageEntity("m1", "t1", "user", "what should i pack for a weekend in lisbon in march?", f.now - 60_000, isE2EE = true),
                    MessageEntity("m2", "t1", "assistant", "March in Lisbon is mild but changeable, usually 12 to 18 °C with some rain. Pack a light waterproof jacket, shoes with good grip for the cobbled streets, and a warm layer for the evenings.", f.now - 50_000, isE2EE = true)))
            }
            ChatScreen(focusOnEmpty = false, vm = vm, title = title, trust = f.snapshot(incidents = false), hasProvider = true, hasAnySetup = true, onOpenSettings = {},
                webSearchState = WebSearchChipState.OFF, whereModel = "GLM-5.1-FP8", wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
        }

    /** A popup menu's card, drawn where the popup opens. */
    @Composable private fun withMenu(rows: List<MenuRow>, top: Int, alignEnd: Boolean, screen: @Composable () -> Unit) = Box(Modifier.fillMaxSize()) {
        screen()
        MenuCard(rows, Modifier.align(if (alignEnd) Alignment.TopEnd else Alignment.TopCenter).padding(top = top.dp, end = if (alignEnd) 24.dp else 0.dp))
    }

    /** The rename sheet at its detent (IosSheet tops 0.35) over the scrim, its grabber on top. */
    @Composable private fun withSheet(text: String?, screen: @Composable () -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
        screen()
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
        // a sheet is drawn on the raised palette over any screen, as the root presents the where sheet
        CompositionLocalProvider(LocalTeemoonPalette provides LocalTeemoonPalette.current.elevated()) { Column(Modifier.align(Alignment.TopCenter).padding(top = maxHeight * 0.35f).fillMaxWidth().clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)).background(TeemoonColors.groupedBackground)) {
            Box(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.width(36.dp).height(5.dp).clip(RoundedCornerShape(3.dp)).background(TeemoonColors.secondaryLabel.copy(alpha = 0.5f)))
            }
            RenameSheetContent(RenameState(text), onCancel = {}, onSave = {}, modifier = Modifier.fillMaxSize())
        } }
    }

    // ── the chats list: the row menu (long-press) and the rename sheet ───────────────────────────────────────────────────────────────────────────────

    @Test fun rowMenu() = shot("L1_row-menu", sheet = true) { withMenu(chatRowMenu({}, {}), top = 150, alignEnd = true) { list() } }
    @Test fun rowSheetEmpty() = shot("L2_sheet-empty", sheet = true) { withSheet(null) { list() } }
    @Test fun rowSheetText() = shot("L3_sheet-text", sheet = true) { withSheet(renamed) { list() } }
    @Test fun rowResult() = shot("L4_result", sheet = true) { list(renamed) }

    // ── the chat: the title menu (long-press on the title; a tap still opens the trust ladder) ──────────────────────

    @Test fun titleMenu() = shot("C1_title-menu") { withMenu(chatTitleMenu {}, top = 56, alignEnd = false) { chat(f.threads[0].title!!) } }
    @Test fun titleSheetEmpty() = shot("C2_sheet-empty") { withSheet(null) { chat(f.threads[0].title!!) } }
    @Test fun titleSheetText() = shot("C3_sheet-text") { withSheet(renamed) { chat(f.threads[0].title!!) } }
    @Test fun titleResult() = shot("C4_result") { chat(renamed) }

    // ── the settings row: generate chat titles, under haptics, with its footer ───────────────────────────────────────

    @Test fun settingsChatsPage() = shot("S1_settings-chats-page", sheet = true) { ChatsSettingsScreen(AppSettings(InMemoryPrefs()), onDeleteAllChats = {}, onBack = {}) }
    @Test fun settingsChatsPageOff() = shot("S2_settings-chats-page-off", sheet = true) { ChatsSettingsScreen(AppSettings(InMemoryPrefs()).also { it.generatedTitlesEnabled = false }, onDeleteAllChats = {}, onBack = {}) }
}

class ChatTitleRenameDarkSnapshotTest : ChatTitleRenameLooks(light = false)
