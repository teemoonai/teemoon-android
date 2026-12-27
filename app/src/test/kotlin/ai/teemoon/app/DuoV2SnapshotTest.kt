//  V2 (the design lead's pick of the unfolded variants, 2026-12-19): the built layout at the Duo's unfolded size
// (951 × 669 dp, 2x), light, the demo chats the design frames use. The regular-width stills — the chat with the sidebar
// shown and hidden, the where sheet (off the composer chip) and "who can read this?" in the trailing inspector they share,
// browse models as the popover off the chip, settings as two columns, the attach card above "+" — and the folded where
// sheet (one Duo pane, today's sheet). Every frame is the
// app's own (DuoChatFrame, WherePopover, TwoColumnSettings, AttachCard, the live chip and "+" anchors). Copies:
// design/35-variants/final/. The composer is the phone's card in each.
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.ScreenOrientation
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.TimeZone

/** [windowW] × [windowH]: the window in dp when not [folded] (the Duo unfolded by default; the tablet stills pass theirs). */
abstract class DuoV2Looks(private val folded: Boolean, protected val windowW: Int = 951, private val windowH: Int = 669) {
    private val device = if (folded) DeviceConfig.PIXEL_5.copy(screenWidth = 926, screenHeight = 1338, density = Density.XHIGH, orientation = ScreenOrientation.PORTRAIT)
        else DeviceConfig.PIXEL_5.copy(screenWidth = windowW * 2, screenHeight = windowH * 2, density = Density.XHIGH,
            orientation = if (windowW > windowH) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT)
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(device, true, null), useDeviceResolution = true, theme = paparazziTheme(true))
    private val f = TrustUi112Fixtures
    protected val windowDp get() = windowW.toFloat()

    private var savedZone: TimeZone? = null
    @Before fun setUp() {
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
        savedZone = TimeZone.getDefault(); TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }
    @After fun tearDown() { NearAIModelCatalog.tierListSeenOverride = null; savedZone?.let { TimeZone.setDefault(it) } }

    private val settled by lazy { f.settled().second }
    protected val trust by lazy { f.snapshot(incidents = false) }
    private val home = Provider(id = "h", name = "second mac", endpoint = "http://10.0.2.2:11434/v1", model = "qwen3:14b", requiresAPIKey = false)
    private val cloud = Provider(id = "n", name = "near.ai", endpoint = "https://cloud-api.near.ai/v1/chat/completions", model = Provider.nearAI.model)
    private val lease = listOf("summarise the lease agreement I pasted",
        "The lease runs 12 months from 1 December, rent is due on the 1st, and either side can end it with 60 days' notice.",
        "what does it say about pets?", "Pets need written permission from the landlord; a deposit of one month's rent applies.")

    @Composable protected fun Lease() = ChatScreen(focusOnEmpty = false, vm = ChatViewModel(provider = { settled }).apply {
            restore(lease.mapIndexed { i, text -> MessageEntity("t4-m$i", "t4", if (i % 2 == 0) "user" else "assistant", text, f.now - (lease.size - i) * 40_000L, isE2EE = true) })
        }, title = "summarise the lease agreement", trust = trust, hasProvider = true, onOpenSettings = {},
        webSearchState = WebSearchChipState.OFF, whereModel = WideLayoutModel.CHIP, wherePlace = "near.ai",
        whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })

    @Composable protected fun Where(close: Boolean) =
        WhereSheet(providers = listOf(home, cloud), selectedId = "n", problem = null, onSelect = {}, onBack = {}, hasKey = { it.id == "n" }, showClose = close)

    protected val models = listOf(
        ai.teemoon.providers.KnownModel("zai-org/GLM-5.1-FP8", "GLM 5.1", "z-ai", "\$1.40/\$4.40", contextWindow = "1M", isNew = true),
        ai.teemoon.providers.KnownModel("deepseek-ai/DeepSeek-V4-Flash", "DeepSeek V4 Flash", "DeepSeek", "\$0.17/\$0.35", contextWindow = "1M"),
        ai.teemoon.providers.KnownModel("anthropic/claude-opus-4-6", "Claude Opus 4.6", "Anthropic", "\$15/\$75", contextWindow = "200K"),
    )

    protected val widths = linkedMapOf<String, Int>()

    /** The split as the root draws it, with [over] on top; the chip's and "+"'s anchors are the live ones. */
    protected fun shot(name: String, sidebarFolded: Boolean = false, inspector: (@Composable () -> Unit)? = null, inspectorTitle: String = "where",
                       over: (@Composable (where: WhereChipAnchor, plus: WhereChipAnchor) -> Unit)? = null) {
        widths.clear()
        paparazzi.snapshot(name) { SnapshotLanding {
            TeemoonTheme(dark = false) {
                val where = remember { WhereChipAnchor() }; val plus = remember { WhereChipAnchor() }
                CompositionLocalProvider(LocalUnfoldedProbe provides { k, px -> widths[k] = px }, LocalWhereAnchor provides where, LocalPlusAnchor provides plus) {
                    Surface(color = TeemoonColors.background) {
                        Box(Modifier.fillMaxSize()) {
                            DuoChatFrame(true, SidebarFold(sidebarFolded), DuoLayout.split(windowDp, null),
                                forceFold = inspector != null && DuoLayout.inspectorFoldsSidebar(windowDp, null), inspector = inspector, inspectorTitle = inspectorTitle,
                                list = { ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, sidebar = true, selectedId = "t4") },
                                chat = { Lease() }, onNew = {})
                            over?.invoke(where, plus)
                        }
                    }
                }
            }
        } }
        val dir = File("build/duo-v2").apply { mkdirs() }
        val line = listOf("chat.column", "inspector").joinToString("\t") { k -> widths[k]?.let { (it / 2f).toString() } ?: "-" }
        File(dir, "widths.tsv").appendText("$name\t$line\n")
    }

    /**
     * Below expanded width (a tablet in portrait, 800 dp) the root draws the phone layout: no sidebar, and [sheet] as
     * today's sheet over the chat, as the folded still does. [body] is the sheet's content.
     */
    internal fun phoneShot(name: String, sheet: Route? = null, body: (@Composable () -> Unit)? = null) {
        widths.clear()
        paparazzi.snapshot(name) { SnapshotLanding {
            TeemoonTheme(dark = false) {
                CompositionLocalProvider(LocalUnfoldedProbe provides { k, px -> widths[k] = px }) {
                    Surface(color = TeemoonColors.background) {
                        Box(Modifier.fillMaxSize()) {
                            DuoChatFrame(false, SidebarFold(), DuoLayout.split(windowDp, null), forceFold = false, inspector = null, list = {}, chat = { Lease() })
                            if (sheet != null && body != null)
                                IosSheet(visible = true, tops = sheetTops(sheet, false, 1f), onDismiss = {}, grabber = sheet == Route.Where,
                                    containerColor = TeemoonColors.groupedBackground, atRest = true) { body() }
                        }
                    }
                }
            }
        } }
        val dir = File("build/duo-v2").apply { mkdirs() }
        val line = listOf("chat.column", "inspector").joinToString("\t") { k -> widths[k]?.let { (it / 2f).toString() } ?: "-" }
        File(dir, "widths.tsv").appendText("$name\t$line\n")
    }

    @Composable protected fun Settings(selected: String?) =
        SettingsRootScreen(managedCount = 2, developerMode = false, onSetDeveloperMode = {}, onOpenAppearance = {}, onOpenChats = {}, onOpenSearch = {}, onOpenPlaces = {}, onOpenCredits = {}, onBack = {},
            selected = selected)
}

class DuoV2SnapshotTest : DuoV2Looks(folded = false) {
    @Test fun s01ChatSidebar() = shot("01-chat-sidebar")
    @Test fun s02ChatHidden() = shot("02-chat-hidden", sidebarFolded = true)
    @Test fun s03Where() = shot("03-where", inspector = { Where(close = true) })
    @Test fun s03bWhoCanRead() = shot("03b-who-can-read", inspector = { TrustScreen(trust, onBack = {}, onReverify = {}) }, inspectorTitle = "who can read this?")
    /** Browse models (pushed from where): a small picker, the popover off the chip, over where in the inspector. */
    @Test fun s04Model() = shot("04-model", inspector = { Where(close = true) }) { where, _ ->
        WherePopover(visible = true, anchor = where.bounds, onDismiss = {}, title = "browse models", width = 420.dp, heightMax = 560.dp) {
            ModelBrowserScreen(ai.teemoon.providers.ModelBrowserDoor(models = models, showsConfidentialityTags = true), onSelect = {}, onCancel = {}, selectedModel = "zai-org/GLM-5.1-FP8", onBack = {})
        }
    }
    @Test fun s05Settings() = shot("05-settings") { _, _ ->
        TwoColumnSettings(list = {
            SettingsRootScreen(managedCount = 2, developerMode = false, onSetDeveloperMode = {}, onOpenAppearance = {}, onOpenChats = {}, onOpenSearch = {}, onOpenPlaces = {}, onOpenCredits = {}, onBack = {},
                selected = DuoLayout.settingsCategory(Route.Settings))
        }, page = {
            CompositionLocalProvider(LocalSettingsColumnRoot provides DuoLayout.settingsColumnRoot(Route.Appearance)) { AppearanceSettingsScreen(AppSettings(InMemoryPrefs()), onBack = {}) }
        })
    }
    @Test fun s06Attach() = shot("06-attach") { _, plus ->
        AttachCard(visible = true, anchor = plus.bounds, onDismiss = {}) {
            AttachSheet(AttachSheetRequest(ai.teemoon.app.imaging.ImageCopy.attachSheet(hasCamera = true), fullNote = null, act = {}), onDismiss = {})
        }
    }
}

/**
 * V2 on an Android tablet in landscape (1280 × 800 dp, 2x, light): the layout switches on window width, so a tablet
 * takes it too. At 1280 the inspector opens BESIDE the sidebar (1280 − 375 − 390 = 515 ≥ 400): nothing folds, and the
 * list, the chat column and the inspector tile the window with no overlap. Copies: design/35-variants/tablet/.
 */
class DuoV2TabletLandscapeSnapshotTest : DuoV2Looks(folded = false, windowW = 1280, windowH = 800) {
    private fun tiles(withInspector: Boolean) {
        val list = DuoLayout.listWidth(windowDp).value
        val chat = widths.getValue("chat.column") / 2f
        val inspector = if (withInspector) widths.getValue("inspector") / 2f else 0f
        assertTrue("the list, the chat column and the inspector tile the window ($list + $chat + $inspector)",
            kotlin.math.abs(list + chat + inspector - windowW) <= 1f)
    }
    @Test fun t01ChatSidebar() { shot("tablet-land-01-chat-sidebar"); assertTrue(DuoLayout.expanded(windowDp, 800f)); tiles(false) }
    @Test fun t03Where() {
        assertTrue("1280 keeps the sidebar beside the inspector", !DuoLayout.inspectorFoldsSidebar(windowDp, null))
        shot("tablet-land-03-where", inspector = { Where(close = true) }); tiles(true)
        assertTrue("the chat keeps ≥ 400 dp beside sidebar and inspector", widths.getValue("chat.column") / 2f >= DuoLayout.INSPECTOR_MIN_CHAT.value)
    }
    @Test fun t03bWhoCanRead() {
        shot("tablet-land-03b-who-can-read", inspector = { TrustScreen(trust, onBack = {}, onReverify = {}) }, inspectorTitle = "who can read this?"); tiles(true)
    }
    @Test fun t05Settings() = shot("tablet-land-05-settings") { _, _ ->
        TwoColumnSettings(list = { Settings(DuoLayout.settingsCategory(Route.Settings)) }, page = {
            CompositionLocalProvider(LocalSettingsColumnRoot provides DuoLayout.settingsColumnRoot(Route.Appearance)) { AppearanceSettingsScreen(AppSettings(InMemoryPrefs()), onBack = {}) }
        })
    }
}

/**
 * The same tablet in portrait (800 × 1280 dp): under the 840 dp expanded width, so the root draws the PHONE layout —
 * no sidebar (the ≡ opens the list as a sheet), where, "who can read this?" and settings as today's sheets. These stills
 * show that the tablet keeps it whole at 800 dp, not V2.
 */
class DuoV2TabletPortraitSnapshotTest : DuoV2Looks(folded = false, windowW = 800, windowH = 1280) {
    @Test fun t01Chat() { assertTrue(!DuoLayout.expanded(windowDp, 1280f)); phoneShot("tablet-port-01-chat") }
    @Test fun t01bChats() = phoneShot("tablet-port-01b-chats", Route.Threads) {
        ThreadsScreen(TrustUi112Fixtures.threads, onOpen = {}, onNew = {}, onClose = {}, previews = TrustUi112Fixtures.previews, nowMs = { TrustUi112Fixtures.now })
    }
    @Test fun t03Where() = phoneShot("tablet-port-03-where", Route.Where) { Where(close = true) }
    @Test fun t03bWhoCanRead() = phoneShot("tablet-port-03b-who-can-read", Route.Trust) { TrustScreen(trust, onBack = {}, onReverify = {}) }
    @Test fun t05Settings() = phoneShot("tablet-port-05-settings", Route.Settings) { Settings(null) }
}

/** Folded (one Duo pane, 463 × 669 dp): where is today's where sheet over the phone chat. */
class DuoV2FoldedSnapshotTest : DuoV2Looks(folded = true) {
    @Test fun foldedWhere() {
        paparazzi.snapshot("folded-03-where") { SnapshotLanding {
            TeemoonTheme(dark = false) {
                Surface(color = TeemoonColors.background) {
                    Box(Modifier.fillMaxSize()) {
                        DuoChatFrame(false, SidebarFold(), DuoLayout.split(463f, null), forceFold = false, inspector = null, list = {}, chat = { Lease() })
                        IosSheet(visible = true, tops = sheetTops(Route.Where, false, 1f), onDismiss = {}, grabber = true, containerColor = TeemoonColors.groupedBackground, atRest = true) {
                            Where(close = true)
                        }
                    }
                }
            }
        } }
    }
}
