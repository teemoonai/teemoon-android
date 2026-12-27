//  Duo / foldables polish (the review's design calls, 2026-12-18): the wide two-pane layout at two window sizes — a Pixel Fold-
// sized inner display (900 x 650 dp, where the sidebar first takes 375 dp) and a tablet (1280 x 800 dp) — light and dark:
// the list shown and the sidebar hidden, both with the wide layout's slim composer (call 9, the review's pick of B 2026-12-18).
// The stills in docs/35-duo-polish/ are these goldens. Every piece is the app's: DuoPanes, ThreadsScreen(sidebar = true),
// ChatScreen. The chats and turns are the demo chats the design frames use (TrustUi112Fixtures); the model chip reads
// near.ai's current default (Provider.nearAI, as the app's chip labels it), never the trust fixture's retired record.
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

abstract class DuoPolishLooks(private val light: Boolean, private val widthDp: Int, private val heightDp: Int) {
    private val device = DeviceConfig.PIXEL_5.copy(screenWidth = widthDp * 2, screenHeight = heightDp * 2, density = Density.XHIGH, orientation = ScreenOrientation.LANDSCAPE)
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(device, light, null), useDeviceResolution = true, theme = paparazziTheme(light))
    private val f = TrustUi112Fixtures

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

    private fun vmOf(thread: String, texts: List<String>) = ChatViewModel(provider = { settled }).apply {
        restore(texts.mapIndexed { i, text -> MessageEntity("$thread-m$i", thread, if (i % 2 == 0) "user" else "assistant", text, f.now - (texts.size - i) * 40_000L, isE2EE = true) })
    }

    private val lease = listOf("summarise the lease agreement I pasted",
        "The lease runs 12 months from 1 December, rent is due on the 1st, and either side can end it with 60 days' notice.",
        "what does it say about pets?", "Pets need written permission from the landlord; a deposit of one month's rent applies.")

    @Composable private fun Lease() =
        ChatScreen(focusOnEmpty = false, vm = vmOf("t4", lease), title = "summarise the lease agreement", trust = trust, hasProvider = true, onOpenSettings = {},
            webSearchState = WebSearchChipState.OFF, whereModel = WideLayoutModel.CHIP, wherePlace = "near.ai",
            whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })

    private fun shot(name: String, folded: Boolean = false) {
        paparazzi.snapshot(name) { SnapshotLanding {
            TeemoonTheme(dark = !light) {
                Surface(color = TeemoonColors.background) {
                    Box(Modifier.fillMaxSize()) {
                        DuoPanes(SidebarFold(folded), DuoLayout.split(widthDp.toFloat(), null),
                            list = { ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, sidebar = true, selectedId = "t4") },
                            chat = { Lease() }, onNew = {})
                    }
                }
            }
        } }
    }

    @Test fun listShown() = shot("shown")
    @Test fun sidebarHidden() = shot("hidden", folded = true)
}

/**
 * The model chip in the wide-layout snapshots: near.ai's current default as the app's chip names it (no saved catalogue),
 * so a still never shows a retired model. The trust fixtures keep their own record (TrustUi112Fixtures); only the chip's
 * display name is the snapshot's.
 */
internal object WideLayoutModel {
    val CHIP: String = ai.teemoon.providers.WhereProviderPresentation.modelLabel(Provider.nearAI)
}

class DuoPolishFoldDarkSnapshotTest : DuoPolishLooks(light = false, widthDp = 900, heightDp = 650)
class DuoPolishFoldLightSnapshotTest : DuoPolishLooks(light = true, widthDp = 900, heightDp = 650)
class DuoPolishTabletDarkSnapshotTest : DuoPolishLooks(light = false, widthDp = 1280, heightDp = 800)
class DuoPolishTabletLightSnapshotTest : DuoPolishLooks(light = true, widthDp = 1280, heightDp = 800)
