// android-first: iOS port pending (1.2.2)
//
// The first-run screens of 1.2.2, every state, light and dark, on the smallest phone at the default and the largest text and on
// a normal phone. At the largest text the canvas is taller than the phone, so a whole page is on one picture. Each is a resting
// state; what moves is motion/FirstRunMotionScreensTest's. Fake keys, no request.
package ai.teemoon.app

import ai.teemoon.chat.Arrival
import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.AddEditProviderModel.CustomStart
import ai.teemoon.providers.AddEditProviderModel.Mode
import ai.teemoon.providers.AddKeysModel
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.EndpointProbe
import ai.teemoon.providers.EndpointScheme
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.LocalServerKind
import ai.teemoon.providers.ModelBrowserDoor
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.OllamaDownloadCenter
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderKeyValidator
import ai.teemoon.providers.ServerApi
import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Mochi's jump character stands this much above the composer (the default theme's: [JUMP_STRIP_MDPI]). */
private const val MOCHI_STRIP_MDPI = 51

/** The pages and their fixtures; [theme]: null is the default one. */
abstract class FirstRunPages(private val light: Boolean, private val width: Int, protected val height: Int, private val fontScale: Float = 1f, private val theme: ThemeId? = null) {
    private val phone = DeviceConfig.PIXEL_5.copy(screenWidth = width, screenHeight = height, density = Density.MEDIUM, fontScale = fontScale)
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(phone, light, null), theme = paparazziTheme(light))

    @Before fun offlineTiers() { NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = ai.teemoon.providers.EndpointDirectory(fetch = { null }); NearAIModelCatalog.tierListSeenOverride = true }
    @After fun forgetTiers() { NearAIModelCatalog.tierListSeenOverride = null }

    protected val key = "sk-9f2TESTtestTESTtestTESTc81a"
    protected fun failed(kind: EndpointModelCatalog.FailureKind) = EndpointModelCatalog.ProbeResult.Failed(kind)
    protected fun catalog(report: Int = 200, answer: EndpointModelCatalog.ProbeResult = failed(EndpointModelCatalog.FailureKind.OFFLINE), api: Provider.WireFormat = Provider.WireFormat.OPENAI_CHAT) = EndpointProbe.Catalog(
        checkWireKey = { _, _ -> 400 to ByteArray(0) },
        detectKind = { LocalServerKind.OLLAMA }, listOllama = { answer }, listLMStudio = { answer }, liveCatalog = { _, _, _, _ -> answer },
        loadedOllama = { setOf("gemma4:e4b") }, loadedLMStudio = { emptySet() }, validateKey = { _, _ -> ProviderKeyValidator.ValidationResult.OTHER_FAILURE },
        checkModels = { _, _, _ -> answer }, checkAttestation = { _, _ -> if (report == 0) throw java.io.IOException("offline") else report },
        askServer = { _, _, known, header -> ServerApi.Answer(known ?: api, header, answer) })
    private val store = object : AddEditProviderModel.Store {
        override var providers: List<Provider> = emptyList()
        override var currentProviderID: String? = null
        override fun credential(provider: Provider) = ""
        override fun credential(endpoint: String): String? = null
        override fun addProvider(provider: Provider) = provider.id
        override fun updateProvider(provider: Provider) {}
        override fun removeProvider(provider: Provider) {}
        override fun setCredential(apiKey: String, providerID: String) {}
    }

    @Composable private fun Themed(content: @Composable () -> Unit) =
        if (theme == null) TeemoonTheme(tint = AppTintColor.ORANGE, dark = !light) { content() } else TeemoonTheme(theme = Themes.all.first { it.id == theme }, dark = !light) { content() }

    /** A page, in its sheet's colours; [tall] at the largest text, so nothing is below the edge. */
    protected fun shot(tall: Int = 1500, sheet: Boolean = true, content: @Composable () -> Unit) {
        if (fontScale > 1f) paparazzi.unsafeUpdateConfig(deviceConfig = lookOf(phone.copy(screenHeight = tall), light, null))
        // a form's answer lands after its first composition. Another class can leave Compose's one UI dispatcher dead, and then no second one comes and
        // the still shows the form unasked (88 stills in one full run, 2026-12-27): always from that state, and SnapshotLanding revives it.
        SnapshotNotifierWedge.wedge()
        paparazzi.snapshot { Themed {
            val p = LocalTeemoonPalette.current
            SnapshotLanding { CompositionLocalProvider(LocalTeemoonPalette provides if (sheet) p.elevated() else p, LocalOnboardingStill provides true, LocalMoonDate provides java.time.LocalDate.of(2026, 12, 18)) { Surface(color = if (sheet) TeemoonColors.groupedBackground else TeemoonColors.background) { content() } } }
        } }
    }

    /** The form, then what happened on it: the screen loads its values in its first composition, a check's answer lands after. */
    protected fun form(model: AddEditProviderModel, advanced: Boolean = false, tall: Int = 1500, after: suspend (AddEditProviderModel) -> Unit = {}) = shot(tall) {
        model.store = store
        AddEditProviderScreen(model, onDone = {}, focusOnOpen = false, downloadCenter = OllamaDownloadCenter(CoroutineScope(Dispatchers.Unconfined)), advancedOpen = advanced)
        SideEffect { runBlocking { after(model) }; model.onAnimatedChange {} }
    }
    protected fun keyForm(preset: Provider = Provider.nearAI, k: String? = null, wire: EndpointProbe.Catalog = catalog()) = AddEditProviderModel(Mode.Add, initialKey = k, initialPreset = preset).also { it.probeCatalog = wire }
    protected fun custom(start: CustomStart, wire: EndpointProbe.Catalog = catalog()) = AddEditProviderModel(Mode.Add, startsCustom = true, customStart = start).also { it.probeCatalog = wire }
    protected fun models(vararg ids: String) = EndpointModelCatalog.ProbeResult.Connected(ids.map { KnownModel(it, it, "", "") })

    // the chat

    @Composable protected fun Chat(model: String?, progress: Double? = null, waiting: String? = null, web: WebSearchChipState = WebSearchChipState.OFF) =
        CompositionLocalProvider(LocalTranscriptChrome provides TranscriptChromePx(title = 44, inset = (if (fontScale > 1f) 122 else 108) + (if (theme == null) JUMP_STRIP_MDPI else MOCHI_STRIP_MDPI))) {
            ChatScreen(focusOnEmpty = false, vm = androidx.compose.runtime.remember { ChatViewModel(provider = { null }) }, title = "chat", trust = null, hasProvider = model != null, hasAnySetup = model != null, onOpenSettings = {},
                webSearchState = web, whereModel = model, wherePlace = if (model != null) "on this device" else null, whereLocality = if (model != null) WhereLocality.PHONE else null,
                whereProgress = progress, whereProgressLabel = waiting, onOpenWhere = {}, pickImages = { _, _ -> emptyList() })
        }
    @Composable protected fun Over(chat: @Composable () -> Unit, alert: AlertSpec) = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        chat(); Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)))
        Box(Modifier.padding(horizontal = 40.dp)) { IosAlertCard(alert.title, alert.message, alert.actions, alert.destructive, alert.prominent) }
    }
    private fun startsOn(host: String?) = models(Provider.presets.first { Provider.parsedHost(it.endpoint) == host }.model)
    protected fun keys(saved: String? = null) = AddKeysModel(catalog(answer = models("m")).copy(liveCatalog = { host, _, _, _ -> startsOn(host) }, checkModels = { base, _, _ -> startsOn(Provider.parsedHost(base)) }, validateKey = { _, _ -> ProviderKeyValidator.ValidationResult.SUCCESS })).also {
        it.store = object : AddKeysModel.Store {
            override fun credential(endpoint: String) = saved?.takeIf { _ -> endpoint == Provider.openRouter.endpoint }
            override fun connect(preset: Provider, apiKey: String) {}
        }
    }
    protected val paste = "HOME=/Users/someone\nOPENROUTER_API_KEY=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\n" +
        "XAI_API_KEY=xai-TESTxTESTxTESTxTEST0123456789abcdefABCDEF\nNVIDIA_API_KEY=nvapi-TEST_test-TEST_test-0123456789abcdefghijklmnop\n" +
        "sk-0123456789abcdef0123456789abcdef\nabcdef0123456789abcdef0123456789\n"
    protected fun typed(m: AddEditProviderModel, address: String = "192.168.1.20") = m.endpointEdited(address)
}

abstract class FirstRunScreens(light: Boolean, width: Int, height: Int, fontScale: Float = 1f) : FirstRunPages(light, width, height, fontScale) {
    @Test fun a1_firstOpen() = shot(tall = height, sheet = false) { Chat(null) }
    @Test fun a2_startHere() = shot { WhereSheet(providers = emptyList(), selectedId = null, problem = null, onSelect = {}, onBack = {}, hasKey = { false }, installed = { false }, onRefreshHome = {}) }
    @Test fun a3_sendWithNothingSetUp() = shot(tall = height, sheet = false) { Over({ Chat(null) }, chooseWhereAlert({}, {})) }
    @Test fun a4_downloading() = shot(tall = height, sheet = false) { Chat("gemma 4 e2b · tensor", 0.37) }
    @Test fun a5_waitingForWifi() = shot(tall = height, sheet = false) { Chat("gemma 4 e2b · tensor", 0.37, "waiting for wi-fi") }
    @Test fun a6_stillDownloading() = shot(tall = height, sheet = false) { Over({ Chat("gemma 4 e2b · tensor", 0.37) }, stillDownloadingAlert(Arrival("gemma 4 e2b · tensor", 0.37, Arrival.Kind.PHONE), {}, {})) }
    @Test fun a7_ready() = shot(tall = height, sheet = false) { CompositionLocalProvider(LocalChipLanded provides true) { Chat("gemma 4 e2b · tensor") } }

    // the provider list, autodetect

    @Test fun b1_providerList() = shot { CloudKeyProviderPickerScreen(Provider.presets, {}, {}, {}, onFound = {}) }
    /** Pushed from places & keys, which has the card. */
    @Test fun b2_providerListAlone() = shot { CloudKeyProviderPickerScreen(Provider.presets, {}, {}, {}, onFound = null) }
    @Test fun b3_pasteNothingArrived() = shot(tall = height) { GroupedPage { KeyPasteCard({}, snapshotNothingArrived = true) } }
    @Test fun b3_pasteNoKeys() = shot(tall = height) { GroupedPage { KeyPasteCard({}, snapshotNoKeys = true) } }
    @Test fun b4_autodetectFound() = shot(tall = 2100) { AddKeysScreen(androidx.compose.runtime.remember { keys(saved = "sk-or-v1-old0000000000000000000000000a1f2").also { m -> m.paste(paste); runBlocking { m.checkAll() } } }, {}, {}, snapshotPaste = paste) }
    @Test fun b5_autodetectShowAll() = shot(tall = 2100) { AddKeysScreen(keys(), {}, {}, snapshotPaste = paste, snapshotShowKeys = true) }

    // the key form

    @Test fun c1_keyEmpty() = form(keyForm())
    @Test fun c2_keyAdvanced() = form(keyForm(), advanced = true)
    @Test fun c3_keyTyped() = form(keyForm(k = key))
    @Test fun c4_keyChecking() = form(keyForm(k = key)) { it.checkingKeyForSave = true }
    @Test fun c5_keyAccepted() = form(keyForm(k = key)) { it.saveChecked() }
    @Test fun c6_keyRejected() = form(keyForm(k = key, wire = catalog(report = 401))) { it.saveChecked() }
    @Test fun c7_keyCouldNotCheck() = form(keyForm(k = key, wire = catalog(report = 0))) { it.saveChecked() }
    @Test fun c8_keyNotChecked() = form(keyForm(Provider.nvidia, "nvapi-TESTtestTESTtest0123456789"))
    @Test fun d1_browseModels() = shot { ModelBrowserScreen(ModelBrowserDoor(models = listOf(KnownModel("z-ai/glm-5.3-flash", "GLM 5.3 Flash", "z-ai", "\$0.30/\$1.20", contextWindow = "200k"),
        KnownModel("deepseek-ai/deepseek-v4", "DeepSeek V4", "deepseek", "\$0.60/\$2.20", contextWindow = "128k")), showsConfidentialityTags = false), onSelect = {}, onCancel = {}, onBack = {}, selectedModel = "z-ai/glm-5.3-flash") }

    // a computer

    @Test fun e1_computerFirst() = form(custom(CustomStart.COMPUTER))
    @Test fun e2_computerAdvanced() = form(custom(CustomStart.COMPUTER), advanced = true) { typed(it) }
    @Test fun e3_computerAsking() = form(custom(CustomStart.COMPUTER)) { typed(it); it.conn = AddEditProviderModel.ConnState.Testing }
    @Test fun e4_computerNothingAnswered() = form(custom(CustomStart.COMPUTER, catalog(answer = failed(EndpointModelCatalog.FailureKind.NOTHING_LISTENING)))) { typed(it); it.probe(userInitiated = true) }
    @Test fun e5_computerConnected() = form(custom(CustomStart.COMPUTER, catalog(answer = models("gemma4:e4b", "qwen3:14b", "llama4:8b", "gpt-oss:20b")))) { typed(it); it.probe(userInitiated = true) }
    @Test fun e6_computerNoModels() = form(custom(CustomStart.COMPUTER, catalog(answer = models()))) { typed(it); it.probe(userInitiated = true) }
    @Test fun e7_computerNeedsKey() = form(custom(CustomStart.COMPUTER, catalog(answer = failed(EndpointModelCatalog.FailureKind.UNAUTHORIZED)))) { typed(it); it.probe(userInitiated = true) }

    // a custom server

    @Test fun f1_customFirst() = form(custom(CustomStart.CLOUD_KEY))
    @Test fun f2_customConnectedHttp() = form(custom(CustomStart.CLOUD_KEY, catalog(answer = models("mixtral-8x22b"))), advanced = true) { typed(it, "http://models.example.com:8000/v1"); it.apiKey = "token-TESTtestTESTtest1234"; it.probe(userInitiated = true) }
    @Test fun f3_customUnreachable() = form(custom(CustomStart.CLOUD_KEY)) { typed(it, "api.example.com/v1"); it.scheme = EndpointScheme.HTTPS; it.probe(userInitiated = true) }

    @Test fun f4_customFoundMessages() = form(custom(CustomStart.CLOUD_KEY, catalog(answer = models("claude-opus-5-5"), api = Provider.WireFormat.ANTHROPIC_MESSAGES)), advanced = true) { typed(it, "gateway.example.com/v1"); it.apiKey = "token-TESTtestTESTtest1234"; it.probe(userInitiated = true) }

    // editing a saved setup keeps the full form; a custom server's (a beta's anthropic setup among them) is the form it was added in
    @Test fun g2_editAnthropic() = form(AddEditProviderModel(Mode.Edit(Provider.anthropic.copy(id = "a", model = "claude-opus-5-5")), initialKey = "sk-ant-api03-TESTtestTESTtestc81a"), advanced = true, tall = 2400)
    @Test fun g1_edit() = form(AddEditProviderModel(Mode.Edit(Provider.nearAI.copy(id = "n")), initialKey = key), tall = 2400)
}

class FirstRunScreensSmallLightTest : FirstRunScreens(light = true, width = 320, height = 640)
class FirstRunScreensSmallDarkTest : FirstRunScreens(light = false, width = 320, height = 640)
class FirstRunScreensLargestTextLightTest : FirstRunScreens(light = true, width = 320, height = 640, fontScale = 2f)
class FirstRunScreensLargestTextDarkTest : FirstRunScreens(light = false, width = 320, height = 640, fontScale = 2f)
class FirstRunScreensLightTest : FirstRunScreens(light = true, width = 412, height = 892)
class FirstRunScreensDarkTest : FirstRunScreens(light = false, width = 412, height = 892)

/** The screens with an accent on them, in a theme with another one: every colour comes from the theme. */
abstract class FirstRunOtherTheme(light: Boolean) : FirstRunPages(light, 412, 892, theme = ThemeId.MOCHI) {
    @Test fun a2_startHere() = shot { WhereSheet(providers = emptyList(), selectedId = null, problem = null, onSelect = {}, onBack = {}, hasKey = { false }, installed = { false }, onRefreshHome = {}) }
    @Test fun a3_sendWithNothingSetUp() = shot(sheet = false) { Over({ Chat(null) }, chooseWhereAlert({}, {})) }
    @Test fun a4_downloading() = shot(sheet = false) { Chat("gemma 4 e2b · tensor", 0.37) }
    @Test fun b1_providerList() = shot { CloudKeyProviderPickerScreen(Provider.presets, {}, {}, {}, onFound = {}) }
    @Test fun b4_autodetectFound() = shot { AddKeysScreen(androidx.compose.runtime.remember { keys(saved = "sk-or-v1-old0000000000000000000000000a1f2").also { m -> m.paste(paste); runBlocking { m.checkAll() } } }, {}, {}, snapshotPaste = paste) }
    @Test fun c1_keyEmpty() = form(keyForm())
    @Test fun c3_keyTyped() = form(keyForm(k = key))
    @Test fun c7_keyCouldNotCheck() = form(keyForm(k = key, wire = catalog(report = 0))) { it.saveChecked() }
    @Test fun e6_computerNoModels() = form(custom(CustomStart.COMPUTER, catalog(answer = models()))) { typed(it); it.probe(userInitiated = true) }
}
class FirstRunMochiLightTest : FirstRunOtherTheme(light = true)
class FirstRunMochiDarkTest : FirstRunOtherTheme(light = false)
