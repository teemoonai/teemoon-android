// The design-system matrix (the planning notes item 3; the maintainer 2026-11-29 "build the design system"): every
// AppTintColor × light and dark × the main screens, rendered for review sheets (the planning notes). Not a
// golden suite: it runs only with TEEMOON_DS_MATRIX=1 and its images are copied out, never committed.
package ai.teemoon.app

import ai.teemoon.chat.MessageEntity
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.inference.GroundingSource
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Build
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.TimeZone

abstract class DsMatrixLooks(private val light: Boolean) {
    private val phone = DeviceConfig.PIXEL_5.copy(screenWidth = 411, screenHeight = 891, density = Density.MEDIUM)
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(phone, light, null), useDeviceResolution = true, theme = paparazziTheme(light))
    private val f = TrustUi112Fixtures
    private val mode get() = if (light) "light" else "dark"

    private var savedZone: TimeZone? = null
    @Before fun setUp() {
        assumeTrue("set TEEMOON_DS_MATRIX=1 to render the design-system matrix", System.getenv("TEEMOON_DS_MATRIX") == "1")
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
        savedZone = TimeZone.getDefault(); TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }
    @After fun tearDown() { NearAIModelCatalog.tierListSeenOverride = null; savedZone?.let { TimeZone.setDefault(it) } }

    /** One shot per tint, named "<tint>_<mode>"; [sheet]: drawn on the elevated palette, as the root presents a sheet. */
    private fun everyTint(tall: Int = 891, sheet: Boolean = false, content: @Composable () -> Unit) {
        paparazzi.unsafeUpdateConfig(deviceConfig = lookOf(phone.copy(screenHeight = tall), light, null))
        for (t in AppTintColor.entries.sortedBy { it.name }) {
            paparazzi.snapshot("${t.name.lowercase()}_$mode") { TeemoonTheme(tint = t, dark = !light) {
                val p = LocalTeemoonPalette.current
                CompositionLocalProvider(LocalTeemoonPalette provides if (sheet) p.elevated() else p) { Surface(color = if (sheet) TeemoonColors.groupedBackground else TeemoonColors.background) { content() } }
            } }
        }
    }

    private val sources = listOf(GroundingSource("https://www.gov.uk/private-renting", "gov.uk", "Private renting"), GroundingSource("https://shelter.org.uk/pets", "shelter.org.uk", "Pets in rented homes"))
    private val linkReply = "Pets need written permission from the landlord. See [the tenancy guide](https://www.gov.uk/private-renting) for the standard clause."

    /** The chat: the open incident's orange lock and caption over the title, a user bubble, a reply with a link and its sources chip. */
    @Test fun chat() {
        val s = f.snapshot(open = true, sheetSeen = true); val (_, p) = f.settled()
        val now = TrustUi112Fixtures.now
        val vm = ChatViewModel(provider = { p })
        vm.restore(listOf(
            MessageEntity("m1", "t4", "user", "what does the lease say about pets?", now - 60_000, isE2EE = true),
            MessageEntity("m2", "t4", "assistant", linkReply, now - 50_000, isE2EE = true, sourcesJson = GroundingSource.encodeList(sources))))
        everyTint {
            CompositionLocalProvider(LocalTranscriptChrome provides TranscriptChromePx(title = 44, inset = 108 + JUMP_STRIP_MDPI)) {
                ChatScreen(focusOnEmpty = false, vm = vm, title = s.modelName, trust = s, hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                    whereModel = s.modelName, wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
            }
        }
    }

    /** The transcript's parts in developer mode: the bubble, the reply with its link, the sources chip, the request card and an error card. */
    @Test fun transcriptParts() {
        val info = LastRequestDebugInfo(providerName = "near.ai", modelID = "z-ai/glm-5.3-flash", url = "https://cloud-api.near.ai/v1/chat/completions",
            requestHeaders = mapOf("Content-Type" to "application/json"), requestBodyJson = "{ }", responseBody = "…", toolCalls = emptyList(),
            threadID = "t", totalDuration = 4.3, timeToFirstToken = 0.6, thinkingTime = 1.2, outputTokens = 182, isE2EEActive = true, teeVerification = null)
        val error = ai.teemoon.inference.LlmError(ai.teemoon.inference.LlmError.Source.Provider("near.ai glm 5.2"), ai.teemoon.inference.LlmError.providerMessage(402, "near.ai"), httpStatus = 402,
            url = "https://cloud-api.near.ai/v1/chat/completions", responseBody = "{\"error\":{\"message\":\"Insufficient balance\"}}")
        everyTint(tall = 1000) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                UserBubble("what does the lease say about pets?")
                AssistantMessageView(messageId = "m", content = linkReply, generatingTimeMs = 1000, isLLMRunning = false, streaming = false, sources = sources)
                RequestDebugCard(info, onCopy = {})
                ErrorCard(error, consoleRecovery = null, onDisableWebSearch = {}, onCopy = {})
            }
        }
    }

    /** The composer: idle, ready (text typed, web on) and the first run's "choose where". */
    @Test fun composer() = everyTint(tall = 420) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val where: @Composable (Boolean) -> Unit = { io -> WhereChip("glm-5.2", "near.ai", WhereLocality.CLOUD, onClick = {}, iconOnly = io) }
            Composer(value = "", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {}, whereChip = where, webChip = { io -> WebSearchChip(WebSearchChipState.OFF, onClick = {}, iconOnly = io) })
            Composer(value = "what does the lease say about pets?", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {}, whereChip = where, webChip = { io -> WebSearchChip(WebSearchChipState.ON, onClick = {}, iconOnly = io) })
            Composer(value = "", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {},
                whereChip = { io -> WhereChip(null, null, null, onClick = {}, iconOnly = io) }, webChip = { io -> WebSearchChip(WebSearchChipState.DISABLED, onClick = {}, iconOnly = io) })
        }
    }

    @Test fun settingsRoot() = everyTint(sheet = true) {
        SettingsRootScreen(managedCount = 2, developerMode = true, onSetDeveloperMode = {}, onOpenAppearance = {}, onOpenChats = {}, onOpenSearch = {}, onOpenPlaces = {}, onOpenCredits = {}, onBack = {})
    }

    @Test fun appearance() = everyTint(tall = 640, sheet = true) { AppearanceSettingsScreen(AppSettings(InMemoryPrefs()), onBack = {}) }

    @Test fun trustEveryday() { val s = f.snapshot(); everyTint(tall = 1500, sheet = true) { TrustScreen(s, onBack = {}, onReverify = {}) } }

    @Test fun trustExpert() { val s = f.snapshot(); everyTint(tall = 3200, sheet = true) { TrustScreen(s, onBack = {}, onReverify = {}, onCopyScript = {}, initialRung = TrustRung.EXPERT, onShowExposed = {}) } }

    /** The incident's one-time sheet over the chat, at rest. */
    @Test fun incidentSheet() {
        val s = f.snapshot(); val (_, p) = f.settled()
        val (vm, d) = f.leaseChat(p)
        everyTint {
            CompositionLocalProvider(LocalTranscriptChrome provides TranscriptChromePx(title = 44, inset = 108 + JUMP_STRIP_MDPI)) {
                ChatScreen(focusOnEmpty = false, vm = vm, title = s.modelName, trust = s, hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                    whereModel = s.modelName, wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() }, exposureDivider = d)
            }
            Box(Modifier.fillMaxSize()) { IncidentSheetHost(s.incidentSheet, exposedCount = 3, onClosed = {}, onShowExposed = {}, animate = false) }
        }
    }

    /** The where sheet with a home and a cloud place (row glyphs, the selected check). */
    @Test fun whereSheet() {
        val home = Provider(id = "h", name = "second mac", endpoint = "http://10.0.2.2:11434/v1", model = "qwen3:14b", requiresAPIKey = false)
        val cloud = Provider(id = "n", name = "near.ai", endpoint = "https://cloud-api.near.ai/v1/chat/completions", model = "z-ai/glm-5.2")
        everyTint(tall = 1100, sheet = true) { WhereSheet(providers = listOf(home, cloud), selectedId = "n", problem = null, onSelect = {}, onBack = {}, hasKey = { it.id == "n" }) }
    }

    /** The where sheet's first run: the "start here" card and its download pill. */
    @Test fun whereFirstRun() = everyTint(tall = 1100, sheet = true) {
        WhereSheet(providers = emptyList(), selectedId = null, problem = null, onSelect = {}, onBack = {}, hasKey = { false }, installed = { false }, onRefreshHome = {})
    }

    /**
     * q0, the tint map (the maintainer 2026-11-29: "its not clear after this analysis what the tint color applies to?"): purple, the
     * loudest tint, on three panels side by side — the composer (idle, ready, the first run's "choose where"); a settings
     * page with an action row and two toggles on (search's, which takes the tint, and developer mode's fixed green); a chat
     * reply with a link, its sources and the request card. Named "tintmap_<mode>".
     */
    @Test fun tintMap() {
        val home = Provider(id = "h", name = "second mac", endpoint = "http://10.0.2.2:11434/v1", model = "qwen3:14b", requiresAPIKey = false)
        val info = LastRequestDebugInfo(providerName = "near.ai", modelID = "z-ai/glm-5.3-flash", url = "https://cloud-api.near.ai/v1/chat/completions",
            requestHeaders = mapOf("Content-Type" to "application/json"), requestBodyJson = "{ }", responseBody = "…", toolCalls = emptyList(),
            threadID = "t", totalDuration = 4.3, timeToFirstToken = 0.6, thinkingTime = 1.2, outputTokens = 182, isE2EEActive = true, teeVerification = null)
        paparazzi.unsafeUpdateConfig(deviceConfig = lookOf(phone.copy(screenHeight = 600), light, null))
        // three panels, composed side by side for the card by the review script
        paparazzi.snapshot("tintmap_1composer_$mode") { TeemoonTheme(tint = AppTintColor.PURPLE, dark = !light) {
            Surface(color = TeemoonColors.background, modifier = Modifier.fillMaxSize()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    val where: @Composable (Boolean) -> Unit = { io -> WhereChip("glm-5.2", "near.ai", WhereLocality.CLOUD, onClick = {}, iconOnly = io) }
                    Composer(value = "", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {}, whereChip = where, webChip = { io -> WebSearchChip(WebSearchChipState.OFF, onClick = {}, iconOnly = io) })
                    Composer(value = "what does the lease say about pets?", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {}, whereChip = where, webChip = { io -> WebSearchChip(WebSearchChipState.ON, onClick = {}, iconOnly = io) })
                    Composer(value = "", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {},
                        whereChip = { io -> WhereChip(null, null, null, onClick = {}, iconOnly = io) }, webChip = { io -> WebSearchChip(WebSearchChipState.DISABLED, onClick = {}, iconOnly = io) })
                }
            }
        } }
        paparazzi.snapshot("tintmap_2settings_$mode") { TeemoonTheme(tint = AppTintColor.PURPLE, dark = !light) {
            val p = LocalTeemoonPalette.current
            CompositionLocalProvider(LocalTeemoonPalette provides p.elevated()) { Surface(color = TeemoonColors.groupedBackground, modifier = Modifier.fillMaxSize()) { Column {
                Box(Modifier.height(560.dp)) { PlacesKeysScreen(emptyList(), listOf(home), subtitle = { "ollama · 10.0.2.2" }, onFound = {}, onPickProvider = {}, onConnectComputer = {}, onEdit = {}, onDelete = {}, onBack = {}) }
                InsetGroup(dividerInset = 52.dp) {
                    ToggleInsetRow("search · enabled", true, {}, divider = true, leading = { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.Search, null, tint = rowIconTint(), modifier = Modifier.size(20.dp)) })
                    ToggleInsetRow("developer mode", true, {}, checkedTrack = TeemoonColors.verified, leading = { androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.Build, null, tint = rowIconTint(), modifier = Modifier.size(20.dp)) })
                }
            } } }
        } }
        paparazzi.snapshot("tintmap_3chat_$mode") { TeemoonTheme(tint = AppTintColor.PURPLE, dark = !light) {
            Surface(color = TeemoonColors.background, modifier = Modifier.fillMaxSize()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    UserBubble("what does the lease say about pets?")
                    AssistantMessageView(messageId = "m", content = linkReply, generatingTimeMs = 1000, isLLMRunning = false, streaming = false, sources = sources)
                    RequestDebugCard(info, onCopy = {})
                }
            }
        } }
    }

    /** Places & keys: the paste card's button, a place row and "connect a computer". */
    @Test fun placesHome() {
        val home = Provider(id = "h", name = "second mac", endpoint = "http://10.0.2.2:11434/v1", model = "qwen3:14b", requiresAPIKey = false)
        everyTint(tall = 820, sheet = true) { PlacesKeysScreen(emptyList(), listOf(home), subtitle = { "ollama · 10.0.2.2" }, onFound = {}, onPickProvider = {}, onConnectComputer = {}, onEdit = {}, onDelete = {}, onBack = {}) }
    }
}

class DsMatrixDarkSnapshotTest : DsMatrixLooks(light = false)
class DsMatrixLightSnapshotTest : DsMatrixLooks(light = true)
