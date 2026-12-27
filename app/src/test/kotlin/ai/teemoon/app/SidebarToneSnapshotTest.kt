//  sidebar tone (the design call, 2026-12-20): the list pane's own tone at expanded width (PaneTone), and nothing at
// phone width. teemoon and two pastel themes (mochi, pond), light and dark, two screens each — the chat with the chats list
// beside it (the sidebar at 951 dp; the chats sheet over the chat on a phone) and settings (two columns at 951 dp; the
// settings sheet on a phone). The phone stills were recorded before the change and must stay pixel-identical: the tone is
// an expanded-width surface only.
package ai.teemoon.app

import ai.teemoon.chat.MessageEntity
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.TimeZone

/** [wide]: the Duo unfolded (951 × 669 dp); else a phone (412 × 915 dp). Both at 2x. */
abstract class SidebarToneLooks(private val light: Boolean, private val wide: Boolean) {
    private val device = if (wide) DeviceConfig.PIXEL_5.copy(screenWidth = 1902, screenHeight = 1338, density = Density.XHIGH, orientation = ScreenOrientation.LANDSCAPE)
        else DeviceConfig.PIXEL_5.copy(screenWidth = 824, screenHeight = 1830, density = Density.XHIGH, orientation = ScreenOrientation.PORTRAIT)
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(device, light, null), useDeviceResolution = true, theme = paparazziTheme(light))
    private val f = TrustUi112Fixtures
    private val window = if (wide) 951f else 412f

    private var savedZone: TimeZone? = null
    @Before fun setUp() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
        savedZone = TimeZone.getDefault(); TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }
    @After fun tearDown() { NearAIModelCatalog.tierListSeenOverride = null; savedZone?.let { TimeZone.setDefault(it) } }

    private val settled by lazy { f.settled().second }
    private val trust by lazy { f.snapshot(incidents = false) }
    private val lease = listOf("summarise the lease agreement I pasted",
        "The lease runs 12 months from 1 December, rent is due on the 1st, and either side can end it with 60 days' notice.",
        "what does it say about pets?", "Pets need written permission from the landlord; a deposit of one month's rent applies.")

    @Composable private fun Lease() = ChatScreen(focusOnEmpty = false, vm = ChatViewModel(provider = { settled }).apply {
            restore(lease.mapIndexed { i, text -> MessageEntity("t4-m$i", "t4", if (i % 2 == 0) "user" else "assistant", text, f.now - (lease.size - i) * 40_000L, isE2EE = true) })
        }, title = "summarise the lease agreement", trust = trust, hasProvider = true, onOpenSettings = {},
        webSearchState = WebSearchChipState.OFF, whereModel = WideLayoutModel.CHIP, wherePlace = "near.ai",
        whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })

    @Composable private fun SettingsRoot(selected: String?) =
        SettingsRootScreen(managedCount = 2, developerMode = false, onSetDeveloperMode = {}, onOpenAppearance = {}, onOpenChats = {}, onOpenSearch = {}, onOpenPlaces = {}, onOpenCredits = {}, onBack = {},
            selected = selected)

    @Composable private fun Chats(sidebar: Boolean) =
        ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, sidebar = sidebar, selectedId = if (sidebar) "t4" else null)

    private fun shot(theme: ThemeSpec, screen: String) {
        paparazzi.snapshot("${theme.id.stored}-$screen") { SnapshotLanding {
            TeemoonTheme(dark = !light, theme = theme) {
                Surface(color = TeemoonColors.background) {
                    Box(Modifier.fillMaxSize()) {
                        DuoChatFrame(wide, SidebarFold(), DuoLayout.split(window, null), forceFold = false, inspector = null,
                            list = { Chats(sidebar = true) }, chat = { Lease() }, onNew = {})
                        when {
                            screen == "settings" && wide -> TwoColumnSettings(list = { SettingsRoot(DuoLayout.settingsCategory(Route.Settings)) }, page = {
                                CompositionLocalProvider(LocalSettingsColumnRoot provides DuoLayout.settingsColumnRoot(Route.Appearance)) { AppearanceSettingsScreen(AppSettings(InMemoryPrefs()), onBack = {}) }
                            })
                            screen == "settings" -> IosSheet(visible = true, tops = sheetTops(Route.Settings, false, 1f), onDismiss = {}, grabber = false,
                                containerColor = TeemoonColors.groupedBackground, atRest = true) { SettingsRoot(null) }
                            !wide -> IosSheet(visible = true, tops = sheetTops(Route.Threads, false, 1f), onDismiss = {}, grabber = false,
                                containerColor = TeemoonColors.groupedBackground, atRest = true) { Chats(sidebar = false) }
                        }
                    }
                }
            }
        } }
    }

    @Test fun teemoonChat() = shot(Themes.TEEMOON, "chat")
    @Test fun teemoonSettings() = shot(Themes.TEEMOON, "settings")
    @Test fun mochiChat() = shot(Themes.MOCHI, "chat")
    @Test fun mochiSettings() = shot(Themes.MOCHI, "settings")
    @Test fun pondChat() = shot(Themes.POND, "chat")
    @Test fun pondSettings() = shot(Themes.POND, "settings")
}

class SidebarToneWideLightSnapshotTest : SidebarToneLooks(light = true, wide = true)
class SidebarToneWideDarkSnapshotTest : SidebarToneLooks(light = false, wide = true)
class SidebarTonePhoneLightSnapshotTest : SidebarToneLooks(light = true, wide = false)
class SidebarTonePhoneDarkSnapshotTest : SidebarToneLooks(light = false, wide = false)
