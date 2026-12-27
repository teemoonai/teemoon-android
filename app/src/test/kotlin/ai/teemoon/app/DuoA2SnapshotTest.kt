//  (A2, the maintainer "Accept a2" 2026-12-15): the SHIPPED expanded-width layout at the Duo's unfolded size (951×669 dp, 2x),
// light and dark — the sidebar shown, folded, the where popover open, the trust dialog open, and a long chat with code.
// Unlike UnfoldedVideoFramesSnapshotTest on design/35-unfolded-variants (test-only renders over unchanged screens), every
// piece here is the app's: DuoPanes (ListDetailPaneScaffold), ThreadsScreen(sidebar = true), ChatScreen with the toggle
// and the reading gutter it reads from DuoPanes, WhereSheet and TrustScreen in the trailing
// inspector they share (V2, 2026-12-19; A2's centred dialog until then; the inspector folds the sidebar at this width).
// The fixtures are the design frames' (TrustUi112Fixtures, the same chats and turns), so the goldens can be read beside
// the A2 clips. The popover's anchor is pinned at the chip's measured bounds (the root's live anchor is a device check).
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

abstract class DuoA2Looks(private val light: Boolean) {
    private val duo = DeviceConfig.PIXEL_5.copy(screenWidth = 1902, screenHeight = 1338, density = Density.XHIGH, orientation = ScreenOrientation.LANDSCAPE)
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(duo, light, null), useDeviceResolution = true, theme = paparazziTheme(light))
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
    private val home = Provider(id = "h", name = "second mac", endpoint = "http://10.0.2.2:11434/v1", model = "qwen3:14b", requiresAPIKey = false)
    private val cloud = Provider(id = "n", name = "near.ai", endpoint = "https://cloud-api.near.ai/v1/chat/completions", model = Provider.nearAI.model)

    private fun vmOf(thread: String, texts: List<String>) = ChatViewModel(provider = { settled }).apply {
        restore(texts.mapIndexed { i, text -> MessageEntity("$thread-m$i", thread, if (i % 2 == 0) "user" else "assistant", text, f.now - (texts.size - i) * 40_000L, isE2EE = true) })
    }

    @Composable private fun Chat(vm: ChatViewModel, title: String) =
        ChatScreen(focusOnEmpty = false, vm = vm, title = title, trust = trust, hasProvider = true, onOpenSettings = {},
            webSearchState = WebSearchChipState.OFF, whereModel = WideLayoutModel.CHIP, wherePlace = "near.ai",
            whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })

    private val lease = listOf("summarise the lease agreement I pasted",
        "The lease runs 12 months from 1 December, rent is due on the 1st, and either side can end it with 60 days' notice.",
        "what does it say about pets?", "Pets need written permission from the landlord; a deposit of one month's rent applies.")

    private val longChat = listOf(
        "what does a trusted execution environment actually protect?",
        """
        |A TEE keeps the model's work sealed inside the processor. The operator's host sees ciphertext going in and out; the
        |plaintext exists only inside the enclave's encrypted memory.
        |
        |- **your prompt and the reply**, from the host OS, the hypervisor and the cloud operator
        |- **the model weights**, from being swapped without the measurement changing
        """.trimMargin(),
        "can you show me how to check the quote's report data myself?",
        """
        |Yes. The quote binds the enclave's public key in `report_data`. Hash the key and compare:
        |
        |```python
        |import hashlib, json
        |
        |def check_binding(attestation: dict) -> bool:
        |    key = bytes.fromhex(attestation["signing_public_key"])
        |    report_data = bytes.fromhex(attestation["report_data"])
        |    digest = hashlib.sha256(key).digest()
        |    # the first 32 bytes carry the key's hash; the rest is the nonce
        |    return report_data[:32] == digest
        |```
        |
        |If it prints `True`, the key that sealed your chat is the one the hardware vouched for.
        """.trimMargin(),
        "and in kotlin?",
        """
        |The same check, on the JVM:
        |
        |```kotlin
        |fun checkBinding(signingKeyHex: String, reportDataHex: String): Boolean {
        |    val digest = MessageDigest.getInstance("SHA-256").digest(signingKeyHex.hexToByteArray())
        |    return reportDataHex.hexToByteArray().copyOfRange(0, 32).contentEquals(digest)
        |}
        |```
        """.trimMargin(),
    )

    @Composable private fun Lease() = Chat(vmOf("t4", lease), "summarise the lease agreement")
    @Composable private fun Tee() = Chat(vmOf("t3", longChat), "what is a trusted execution environment?")

    private fun shot(name: String, selected: String, folded: Boolean = false, chat: @Composable () -> Unit, over: (@Composable () -> Unit)? = null,
                     inspector: (@Composable () -> Unit)? = null) {
        // SnapshotLanding: the settled frame whatever state the JVM's UI dispatcher is in (a full verify drew the first composition)
        paparazzi.snapshot(name) { SnapshotLanding {
            TeemoonTheme(dark = !light) {
                Surface(color = TeemoonColors.background) {
                    Box(Modifier.fillMaxSize()) {
                        DuoChatFrame(true, SidebarFold(folded), DuoLayout.split(951f, null), forceFold = inspector != null && DuoLayout.inspectorFoldsSidebar(951f, null), inspector = inspector,
                            list = { ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, sidebar = true, selectedId = selected) },
                            chat = chat)
                        over?.invoke()
                    }
                }
            }
        } }
    }

    @Test fun sidebarShown() = shot("sidebar", "t4", chat = { Lease() })
    @Test fun sidebarFolded() = shot("folded", "t3", folded = true, chat = { Tee() })
    /** V2: where is the trailing inspector (A2's popover until 2026-12-19), its own X its close. */
    @Test fun wherePopover() = shot("where", "t4", chat = { Lease() }, inspector = {
        WhereSheet(providers = listOf(home, cloud), selectedId = "n", problem = null, onSelect = {}, onBack = {}, hasKey = { it.id == "n" }, showClose = true)
    })
    @Test fun trustDialog() = shot("trust", "t4", chat = { Lease() }, inspector = { TrustScreen(trust, onBack = {}, onReverify = {}) })
    @Test fun longChat() = shot("long", "t3", chat = { Tee() })
}

class DuoA2DarkSnapshotTest : DuoA2Looks(light = false)
class DuoA2LightSnapshotTest : DuoA2Looks(light = true)
