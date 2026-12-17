// The 1.2.0 screen tour (pm 2026-11-29; the maintainer: "be comprehensive. for example, wheres the debug screen that was a problem
// before"): every screen and state the app draws, orange, light and dark, at 411 dp on a tall canvas the review script
// crops to its content. Reuses the snapshot fixtures (TrustUi112Fixtures, SendGateFixtures, the settings, places, model
// browser and import states). Not a golden suite: it runs only with TEEMOON_DS_TOUR=1 and its images are copied out.
package ai.teemoon.app

import ai.teemoon.chat.AttachmentEntity
import ai.teemoon.chat.MessageEntity
import ai.teemoon.confidential.AttestationRecord
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.confidential.DcapTcbStatus
import ai.teemoon.confidential.DcapVerification
import ai.teemoon.confidential.ImageRef
import ai.teemoon.confidential.ManifestProvenance
import ai.teemoon.confidential.NrasVerification
import ai.teemoon.confidential.RecordDcapVerification
import ai.teemoon.confidential.TdxVerificationResult
import ai.teemoon.confidential.TlsAttestation
import ai.teemoon.inference.GroundingSource
import ai.teemoon.inference.LlmError
import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.EndpointDirectory
import ai.teemoon.providers.EndpointModelCatalog
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.ModelBrowserDoor
import ai.teemoon.providers.ModelCapability
import ai.teemoon.providers.PlacesKeysBadge
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.OllamaDownloadCenter
import ai.teemoon.providers.Provider
import ai.teemoon.providers.WhereLocality
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.TimeZone

abstract class DsTourLooks(private val light: Boolean) {
    private val phone = DeviceConfig.PIXEL_5.copy(screenWidth = 411, screenHeight = 891, density = Density.MEDIUM)
    @get:Rule val paparazzi = Paparazzi(deviceConfig = lookOf(phone, light, null), useDeviceResolution = true, theme = paparazziTheme(light))
    private val f = TrustUi112Fixtures
    private val mode get() = if (light) "light" else "dark"
    private val now = TrustUi112Fixtures.now

    private var savedZone: TimeZone? = null
    @Before fun setUp() {
        assumeTrue("set TEEMOON_DS_TOUR=1 to render the 1.2.0 screen tour", System.getenv("TEEMOON_DS_TOUR") == "1")
        NearAIModelCatalog.resetTierCache(); NearAIModelCatalog.endpointDirectory = EndpointDirectory(fetch = { null })
        NearAIModelCatalog.recordTiers(mapOf((AttestationRecord.preview.model ?: Provider.nearAI.model) to NearAIModelCatalog.Confidentiality.TEE_OWN))
        NearAIModelCatalog.tierListSeenOverride = true
        savedZone = TimeZone.getDefault(); TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }
    @After fun tearDown() { NearAIModelCatalog.tierListSeenOverride = null; savedZone?.let { TimeZone.setDefault(it) } }

    /** One shot "<name>_<mode>", orange; [sheet]: on the elevated palette, as the root presents a sheet; [tall]: the canvas. */
    private fun shot(name: String, tall: Int = 2400, sheet: Boolean = false, content: @Composable () -> Unit) {
        paparazzi.unsafeUpdateConfig(deviceConfig = lookOf(phone.copy(screenHeight = tall), light, null))
        paparazzi.snapshot("${name}_$mode") { TeemoonTheme(tint = AppTintColor.ORANGE, dark = !light) {
            val p = LocalTeemoonPalette.current
            CompositionLocalProvider(LocalTeemoonPalette provides if (sheet) p.elevated() else p) {
                Surface(color = if (sheet) TeemoonColors.groupedBackground else TeemoonColors.background) { content() }
            }
        } }
    }

    // ── fixtures ────────────────────────────────────────────────────────────────────────────────────────────────────

    private val sources = listOf(GroundingSource("https://www.gov.uk/private-renting", "gov.uk", "Private renting"),
        GroundingSource("https://shelter.org.uk/pets", "shelter.org.uk", "Pets in rented homes"), GroundingSource("https://citizensadvice.org.uk", "citizensadvice.org.uk", "Renting"))
    private val richReply = """
        |Pets need written permission from the landlord. See [the tenancy guide](https://www.gov.uk/private-renting) for the standard clause.
        |
        || clause | what it says |
        ||---|---|
        || 4.2 | pets with written consent |
        || 7.1 | deposit of one month's rent |
        |
        |```python
        |def deposit(rent):
        |    return rent * 1
        |```
        """.trimMargin()

    private fun photo(i: Int, w: Int = 64, h: Int = 48): Pair<android.graphics.Bitmap, ByteArray> {
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            .apply { eraseColor(android.graphics.Color.HSVToColor(floatArrayOf(i * 47f, 0.55f, 0.85f))) }
        return bmp to java.io.ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }
    private fun chatImage(i: Int) = ChatImage("img-$i", "image/jpeg", 64, 48, "attachments/img-$i.jpg", photo(i).second)

    private val debugInfo = LastRequestDebugInfo(providerName = "near.ai", modelID = "z-ai/glm-5.3-flash", url = "https://cloud-api.near.ai/v1/chat/completions",
        requestHeaders = mapOf("Content-Type" to "application/json"), requestBodyJson = "{ \"model\" : \"z-ai/glm-5.3-flash\" }", responseBody = "…", toolCalls = emptyList(),
        threadID = "t", totalDuration = 4.3, timeToFirstToken = 0.6, thinkingTime = 1.2, outputTokens = 182, isE2EEActive = true, teeVerification = null)
    private val error = LlmError(LlmError.Source.Provider("near.ai glm 5.2"), LlmError.providerMessage(402, "near.ai"), httpStatus = 402,
        url = "https://cloud-api.near.ai/v1/chat/completions", responseBody = "{\"error\":{\"message\":\"Insufficient balance\"}}")

    @Composable private fun chat(vm: ChatViewModel, s: TrustSnapshot?, model: String = "GLM-5.1-FP8", developerMode: Boolean = false, hasProvider: Boolean = true, hasAnySetup: Boolean = true) =
        CompositionLocalProvider(LocalTranscriptChrome provides TranscriptChromePx(title = 44, inset = 108 + JUMP_STRIP_MDPI)) {
            ChatScreen(focusOnEmpty = false, vm = vm, title = s?.modelName ?: model, trust = s, hasProvider = hasProvider, hasAnySetup = hasAnySetup, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                whereModel = if (hasProvider) model else null, wherePlace = if (hasProvider) "near.ai" else null, whereLocality = if (hasProvider) WhereLocality.CLOUD else null,
                onOpenWhere = {}, pickImages = { _, _ -> emptyList() }, developerMode = developerMode)
        }

    private fun richChatVm(p: Provider): ChatViewModel {
        val vm = ChatViewModel(provider = { p })
        val img = photo(3, 640, 480)
        vm.restore(listOf(
            MessageEntity("m1", "t1", "user", "what does the lease say about pets? here's the page", now - 60_000, isE2EE = true),
            MessageEntity("m2", "t1", "assistant", richReply, now - 50_000, isE2EE = true, sourcesJson = GroundingSource.encodeList(sources))),
            attachments = listOf(AttachmentEntity("a1", "m1", 0, "image/jpeg", 640, 480, "attachments/a1.jpg", img.second)))
        return vm
    }

    private val scope = CoroutineScope(Dispatchers.Unconfined)
    /** A near.ai session whose model quote's signature does not check: the trust screens' failed state. */
    private fun quoteFailed(): TrustSnapshot {
        val base = AttestationRecord.preview.copy(nvidiaPayload = "{}", fetchedAt = TrustUi112Fixtures.NOW)
        val mqv = base.modelQuoteVerification!!
        val record = base.copy(modelQuoteVerification = TdxVerificationResult(mqv.measurements, signatureValid = false, certChainValid = mqv.certChainValid, certChainError = null))
        val p = Provider.nearAI.copy(id = record.providerID, model = record.model ?: Provider.nearAI.model)
        val s = ConfidentialSession(scope, { p }, services = ConfidentialSession.Services(skipLiveAttestation = true, now = { TrustUi112Fixtures.NOW }),
            sealedModels = ai.teemoon.confidential.SealedModels(ai.teemoon.confidential.InMemorySealedModelStore()))
        s.attestation = record; s.lastRequestUsedE2EE = true
        s.dcapVerification = RecordDcapVerification(gateway = DcapVerification.Verified(DcapTcbStatus.UP_TO_DATE, "01", ""))
        s.gpuAttestation = NrasVerification.Verified; s.tlsAttestation = TlsAttestation.Verified
        s.imageProvenance = ManifestProvenance.AllVerified(listOf(ImageRef("nearaidev/cloud-api", "a".repeat(64))), emptyList())
        return trustSnapshot(s, p)
    }

    // ── chat ────────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun chat() {
        val good = f.snapshot(incidents = false); val (_, p) = f.settled()
        val vm = richChatVm(p)
        shot("01_chat", tall = 1100) { chat(vm, good) }
    }

    /** The transcript's pieces in developer mode, as the chat draws them under a reply: the debug card, the error card, the chips. */
    @Test fun chatDeveloperCards() = shot("02_chat-developer-cards") {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            AssistantMessageView(messageId = "m", content = richReply, generatingTimeMs = 1000, isLLMRunning = false, streaming = false, sources = sources)
            RequestDebugCard(debugInfo, onCopy = {})
            ErrorCard(error, consoleRecovery = "https://cloud.near.ai/" to "near.ai", onDisableWebSearch = {}, onCopy = {})
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { ActivityChip(ActivityState.Thinking, 45.0); ActivityChip(ActivityState.SourcesFound(5), null) }
            ActivityChip(ActivityState.WaitingForProvider("fireworks"), 12.0)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { SourcesChip(sources.take(1)); SourcesChip(sources) }
            UserBubble("four photos of the flat", images = (1..4).map { chatImage(it) })
        }
    }

    @Test fun chatEmpty() { val vm = ChatViewModel(provider = { null }); shot("03_chat-first-launch", tall = 891) { chat(vm, null, hasProvider = false, hasAnySetup = false) } }

    @Test fun jumpButton() = shot("04_jump-to-latest", tall = 560) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(4) { androidx.compose.material3.Text("A trusted execution environment keeps the model's work sealed inside the processor, so the operator sees ciphertext going in and out.", style = androidx.compose.material3.MaterialTheme.typography.bodyLarge) }
                }
                JumpToLatestLayer(true, bottom = 0.dp, onClick = {})
            }
            Composer(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), value = "", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {},
                whereChip = { io -> WhereChip("glm-5.3-flash", "fireworks", WhereLocality.CLOUD, onClick = {}, iconOnly = io) },
                webChip = { io -> WebSearchChip(WebSearchChipState.OFF, onClick = {}, iconOnly = io) })
        }
    }

    // ── composer ────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun composer() = shot("05_composer") {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val where: @Composable (Boolean) -> Unit = { io -> WhereChip("glm-5.2", "near.ai", WhereLocality.CLOUD, onClick = {}, iconOnly = io) }
            Composer(value = "", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {}, whereChip = where, webChip = { io -> WebSearchChip(WebSearchChipState.OFF, onClick = {}, iconOnly = io) })
            Composer(value = "what does the lease say about pets?", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {}, whereChip = where, webChip = { io -> WebSearchChip(WebSearchChipState.ON, onClick = {}, iconOnly = io) })
            Composer(value = "what does the lease say about pets?", onValueChange = {}, streaming = true, onSend = {}, onStop = {}, onAttach = {}, whereChip = where, webChip = { io -> WebSearchChip(WebSearchChipState.ON, onClick = {}, iconOnly = io) })
            Composer(value = "which of these is the brightest?", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {}, images = (1..3).map { photo(it).first.asImageBitmap() },
                whereChip = where, webChip = { io -> WebSearchChip(WebSearchChipState.OFF, onClick = {}, iconOnly = io) })
            Composer(value = "", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {},
                whereChip = { io -> WhereChip(null, null, null, onClick = {}, iconOnly = io) }, webChip = { io -> WebSearchChip(WebSearchChipState.DISABLED, onClick = {}, iconOnly = io) })
            Composer(value = "", onValueChange = {}, streaming = false, onSend = {}, onStop = {}, onAttach = {},
                whereChip = { io -> WhereChip("gemma 4 e2b", "this phone", WhereLocality.PHONE, onClick = {}, iconOnly = io, progress = 0.61) },
                webChip = { io -> WebSearchChip(WebSearchChipState.UNCONFIGURED, onClick = {}, iconOnly = io) }, whereStatus = true)
        }
    }

    // ── chats list ──────────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun threads() = shot("06_chats-list", tall = 891, sheet = true) { ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }) }
    @Test fun threadsSearch() {
        val hit = ai.teemoon.chat.search.ChatSearchResult("m3", "t3", "user", now - 86_400_000, "a \u0001trusted\u0002 execution environment")
        shot("07_chats-search", tall = 891, sheet = true) { ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, initialQuery = "trusted", initialHits = listOf(hit), onSearch = { listOf(hit) }) }
    }
    @Test fun exposureMarked() { val e = f.exposure(); shot("08_exposure-marked", tall = 891, sheet = true) { ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, exposure = e) } }
    @Test fun exposureFiltered() { val e = f.exposure(); shot("09_exposure-filtered", tall = 891, sheet = true) { ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, exposure = e, initialFiltering = true) } }
    @Test fun exposureEmpty() {
        val e = ai.teemoon.chat.ExposureFilter.state(ai.teemoon.chat.ExposureFilter.incidents(f.audit()), emptyMap(), nearaiUser = true, f.now)
        shot("10_exposure-empty", tall = 891, sheet = true) { ThreadsScreen(f.threads, onOpen = {}, onNew = {}, onClose = {}, previews = f.previews, nowMs = { f.now }, exposure = e, initialFiltering = true) }
    }

    // ── settings ────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun settingsRoot() = shot("11_settings", sheet = true) { SettingsRootScreen(managedCount = 2, developerMode = true, onSetDeveloperMode = {}, onOpenAppearance = {}, onOpenChats = {}, onOpenSearch = {}, onOpenPlaces = {}, onOpenCredits = {}, onBack = {}) }
    @Test fun settingsChats() = shot("12_settings-chats", sheet = true) { ChatsSettingsScreen(AppSettings(InMemoryPrefs()), onDeleteAllChats = {}, onBack = {}) }
    @Test fun settingsSystemPrompt() {
        val settings = AppSettings(InMemoryPrefs()).apply { systemPrompt = "You are terse. Today's date is {{date}}." }
        shot("13_settings-system-prompt", sheet = true) { SystemPromptScreen(settings, onBack = {}) }
    }
    @Test fun settingsSearchNoKey() = shot("14_settings-search-no-key", sheet = true) { SearchSettingsScreen(activeProviderHasBuiltInGrounding = false, storedKey = null, groundingEnabled = false, onSaveKey = { null }, onSetEnabled = {}, onCopySensitive = {}, onBack = {}) }
    @Test fun settingsSearchKey() = shot("15_settings-search-key", sheet = true) { SearchSettingsScreen(activeProviderHasBuiltInGrounding = false, storedKey = "BSA-abcdefghijklmnopqrstuvwxyz", groundingEnabled = true, onSaveKey = { null }, onSetEnabled = {}, onCopySensitive = {}, onBack = {}) }
    @Test fun settingsCredits() = shot("16_settings-credits", tall = 3600, sheet = true) { CreditsScreen(onBack = {}) }
    @Test fun appearance() = shot("17_appearance", sheet = true) { AppearanceSettingsScreen(AppSettings(InMemoryPrefs()), onBack = {}) }
    @Test fun appearanceMode() = shot("18_appearance-mode", sheet = true) { AppearanceSettingsScreen(AppSettings(InMemoryPrefs()), onBack = {}, initialPage = "mode") }
    @Test fun appearanceColour() = shot("19_appearance-colour", sheet = true) { AppearanceSettingsScreen(AppSettings(InMemoryPrefs()), onBack = {}, initialPage = "color") }
    @Test fun appearanceSize() = shot("20_appearance-size", sheet = true) { AppearanceSettingsScreen(AppSettings(InMemoryPrefs()), onBack = {}, initialPage = "size") }

    // ── where ───────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun where() {
        val home = Provider(id = "h", name = "second mac", endpoint = "http://10.0.2.2:11434/v1", model = "qwen3:14b", requiresAPIKey = false)
        val cloud = Provider(id = "n", name = "near.ai", endpoint = "https://cloud-api.near.ai/v1/chat/completions", model = "z-ai/glm-5.2")
        shot("21_where", tall = 2600, sheet = true) { WhereSheet(providers = listOf(home, cloud), selectedId = "n", problem = null, onSelect = {}, onBack = {}, hasKey = { it.id == "n" }) }
    }
    @Test fun whereFirstRun() = shot("22_where-first-run", sheet = true) { WhereSheet(providers = emptyList(), selectedId = null, problem = null, onSelect = {}, onBack = {}, hasKey = { false }, installed = { false }, onRefreshHome = {}) }

    // ── places & keys ───────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun placesHub() = shot("23_places-keys", sheet = true) { PlacesKeysHubScreen(2, PlacesKeysBadge.cloud(keyed = 1, unkeyed = 2), {}, {}, {}) }
    @Test fun cloudKeys() {
        val near = Provider.nearAI.copy(id = "n", name = "near.ai glm 5.2", equippedModels = listOf("z-ai/glm-5.2", "z-ai/glm-5.1"))
        val grok = Provider.grok.copy(id = "g", model = "grok-4.5", equippedModels = listOf("grok-4.5"))
        shot("24_cloud-keys", sheet = true) { PlacesManageScreen(WhereLocality.CLOUD, listOf(near, grok), subtitle = { placeManageSubtitle(it, null, it.id == "n") }, onAdd = {}, onEdit = {}, onDelete = {}, onBack = {}) }
    }
    @Test fun homeMachines() {
        val home = Provider(id = "h", name = "second mac", endpoint = "http://10.0.2.2:11434/v1", model = "qwen3:14b", requiresAPIKey = false)
        shot("25_home-machines", sheet = true) { PlacesManageScreen(WhereLocality.HOME, listOf(home), subtitle = { "ollama · 10.0.2.2" }, onAdd = {}, onEdit = {}, onDelete = {}, onBack = {}) }
    }
    @Test fun cloudKeyPicker() = shot("26_add-cloud-key", tall = 2600, sheet = true) { CloudKeyProviderPickerScreen(Provider.presets.filter { !it.name.contains("near", ignoreCase = true) }, onPickPreset = {}, onPickCustom = {}, onBack = {}) }

    // ── add / edit provider ─────────────────────────────────────────────────────────────────────────────────────────

    @Test fun addProvider() {
        val model = AddEditProviderModel(AddEditProviderModel.Mode.Add); model.selectedPresetName = "near.ai"
        shot("27_add-provider", tall = 2600, sheet = true) { AddEditProviderScreen(model, onDone = {}, focusOnOpen = false) }
    }
    @Test fun editProviderKeyRejected() {
        val near = Provider.nearAI.copy(id = "n", name = "near.ai glm 5.2")
        val model = AddEditProviderModel(AddEditProviderModel.Mode.Edit(near)).apply { apiKey = "sk-near-revoked-0000"; keyFieldError = failureMessage(EndpointModelCatalog.FailureKind.UNAUTHORIZED); keyFocusRequest = 0 }
        shot("28_edit-provider-key-rejected", tall = 2600, sheet = true) { AddEditProviderScreen(model, onDone = {}, focusOnOpen = false) }
    }
    @Test fun editProviderKeyUnchecked() {
        val near = Provider.nearAI.copy(id = "n", name = "near.ai glm 5.2")
        val model = AddEditProviderModel(AddEditProviderModel.Mode.Edit(near)).apply { apiKey = "sk-near-typed-offline" }
        shot("29_edit-provider-key-saved-not-checked", tall = 1400, sheet = true) {
            AddEditProviderScreen(model, onDone = {}, focusOnOpen = false)
            AlertFor(AlertSpec(AddEditProviderModel.KeySaveCopy.UNCHECKED_TITLE, AddEditProviderModel.KeySaveCopy.UNCHECKED, listOf("ok" to {}), onDismiss = {}))
        }
    }

    // ── model browser, local download, import ───────────────────────────────────────────────────────────────────────

    private val rows = listOf(
        KnownModel("zai-org/GLM-5.1-FP8", "GLM 5.1", "z-ai", "\$1.40/\$4.40", contextWindow = "1M", isNew = true),
        KnownModel("deepseek-ai/DeepSeek-V4-Flash", "DeepSeek V4 Flash", "DeepSeek", "\$0.17/\$0.35", contextWindow = "1M"),
        KnownModel("anthropic/claude-opus-4-6", "Claude Opus 4.6", "Anthropic", "\$15/\$75", contextWindow = "200K"),
    )
    @Test fun modelBrowser() = shot("30_model-browser", sheet = true) { ModelBrowserScreen(ModelBrowserDoor(models = rows, showsConfidentialityTags = true), onSelect = {}, onCancel = {}, selectedModel = "zai-org/GLM-5.1-FP8") }
    @Test fun modelDetail() {
        val m = KnownModel("deepseek-ai/DeepSeek-V4-Flash", "DeepSeek V4 Flash", "DeepSeek", "\$0.17/\$0.35", contextWindow = "1M", capabilities = setOf(ModelCapability.TOOLS),
            summary = "Large mixture-of-experts model, FP8-quantized, served in a TDX-confidential inference CVM.", features = listOf("tools", "reasoning", "json_mode"),
            samplingParameters = listOf("temperature", "top_p", "max_tokens", "seed"), maxOutputTokens = 32768, inputModalities = listOf("text"), huggingFaceURL = "https://huggingface.co/deepseek-ai/DeepSeek-V4-Flash")
        shot("31_model-detail", sheet = true) { ModelDetailScreen(m, confidentiality = "end-to-end encrypted", onCopyID = {}, onBack = {}) }
    }
    @Test fun ollamaDownload() {
        val home = Provider(id = "h", name = "second mac", endpoint = "http://10.0.2.2:11434/v1", model = "qwen3:14b", requiresAPIKey = false)
        val center = OllamaDownloadCenter(scope)
        shot("32_local-download", sheet = true) { OllamaDownloadScreen(home, center, onBack = {}) }
    }
    private val file = ImportFile("private-chat-export-2026-10-15.json", 24_300, null)
    private val summary = ai.teemoon.chat.imports.ImportSummary(6, 25, 1, 4, imagesImported = 1)
    private fun importShot(n: String, state: ChatImportUi) = shot(n, tall = 891, sheet = true) { NearImportScreen(state, onChooseFile = {}, onConfirm = {}, onDone = {}, onDismissFailure = {}, onBack = {}) }
    @Test fun importStart() = importShot("33_import-start", ChatImportUi.Idle)
    @Test fun importConfirm() = importShot("34_import-confirm", ChatImportUi.Confirm(summary, file))
    @Test fun importProgress() = importShot("35_import-importing", ChatImportUi.Importing(read = 4, total = 6))
    @Test fun importDone() = importShot("36_import-done", ChatImportUi.Finished(summary))
    @Test fun importFailed() = importShot("37_import-not-an-export", ChatImportUi.Failed(ChatImportUi.Failed.Reason.WRONG_FILE))

    // ── trust ───────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test fun trustEverydayGood() { val s = f.snapshot(incidents = false); shot("38_trust-everyday-good", tall = 2000, sheet = true) { TrustScreen(s, onBack = {}, onReverify = {}) } }
    @Test fun trustEverydayIncident() { val s = f.snapshot(); shot("39_trust-everyday-incident", tall = 2200, sheet = true) { TrustScreen(s, onBack = {}, onReverify = {}) } }
    @Test fun trustEverydayFailed() { val s = quoteFailed(); shot("40_trust-everyday-failed", tall = 2200, sheet = true) { TrustScreen(s, onBack = {}, onReverify = {}) } }
    @Test fun trustExpertGood() { val s = f.snapshot(incidents = false); shot("41_trust-expert-good", tall = 4200, sheet = true) { TrustScreen(s, onBack = {}, onReverify = {}, onCopyScript = {}, initialRung = TrustRung.EXPERT) } }
    @Test fun trustExpertIncident() { val s = f.snapshot(); shot("42_trust-expert-incident", tall = 4600, sheet = true) { TrustScreen(s, onBack = {}, onReverify = {}, onCopyScript = {}, initialRung = TrustRung.EXPERT, onShowExposed = {}) } }
    @Test fun trustExpertFailed() { val s = quoteFailed(); shot("43_trust-expert-failed", tall = 4200, sheet = true) { TrustScreen(s, onBack = {}, onReverify = {}, onCopyScript = {}, initialRung = TrustRung.EXPERT) } }

    @Test fun incidentSheet() {
        val s = f.snapshot(); val (_, p) = f.settled(); val (vm, d) = f.leaseChat(p)
        shot("44_incident-sheet", tall = 891) {
            CompositionLocalProvider(LocalTranscriptChrome provides TranscriptChromePx(title = 44, inset = 108 + JUMP_STRIP_MDPI)) {
                ChatScreen(focusOnEmpty = false, vm = vm, title = s.modelName, trust = s, hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                    whereModel = s.modelName, wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() }, exposureDivider = d)
            }
            Box(Modifier.fillMaxSize()) { IncidentSheetHost(s.incidentSheet, exposedCount = 3, onClosed = {}, onShowExposed = {}, animate = false) }
        }
    }
    @Test fun chatAfterIncident() {
        val s = f.snapshot(open = true, sheetSeen = true); val (_, p) = f.settled(); val (vm, d) = f.leaseChat(p, open = true)
        shot("45_chat-incident-divider", tall = 891) {
            CompositionLocalProvider(LocalTranscriptChrome provides TranscriptChromePx(title = 44, inset = 108 + JUMP_STRIP_MDPI)) {
                ChatScreen(focusOnEmpty = false, vm = vm, title = s.modelName, trust = s, hasProvider = true, onOpenSettings = {}, webSearchState = WebSearchChipState.OFF,
                    whereModel = s.modelName, wherePlace = "near.ai", whereLocality = WhereLocality.CLOUD, onOpenWhere = {}, pickImages = { _, _ -> emptyList() }, exposureDivider = d)
            }
        }
    }

    // ── alerts ──────────────────────────────────────────────────────────────────────────────────────────────────────

    @Composable private fun overChat(content: @Composable () -> Unit) { val (_, p) = f.settled(); val vm = remember(p) { richChatVm(p) }; chat(vm, f.snapshot(incidents = false)); content() }
    @Test fun alertNoKey() = shot("46_alert-no-api-key", tall = 891) { overChat {
        AlertFor(AlertSpec("no api key", "near.ai needs an api key, and none is saved on this phone. add one under setups, then send again.", listOf("add a key" to {}, "cancel" to {}), onDismiss = {})) } }
    @Test fun alertKeyRejected() = shot("47_alert-near-rejected-key", tall = 891) { overChat {
        val ask = E2EEAsk(ai.teemoon.confidential.TrustScopeText.KeyRejected.ASK_TITLE, ai.teemoon.confidential.TrustScopeText.KeyRejected.ASK_MESSAGE, listOf(E2EESendChoice.FixKey, E2EESendChoice.DontSend))
        SendAskAlert(ask, { it.label to {} }, onDismiss = {}) } }
    @Test fun alertEncryptionUnavailable() { val t = SendGateFixtures.snapshot(SendGateFixtures.nvidiaOutage); shot("48_alert-encryption-unavailable", tall = 891) { overChat {
        AlertFor(AlertSpec(t.alertTitle, t.alertMessage, t.sendChoices.map { it.label to {} }, onDismiss = {}, destructive = t.sendChoices.filter { it.isDestructive }.map { it.label }.toSet())) } } }
    @Test fun alertImageRefusal() = shot("49_alert-image-refusal", tall = 891) { overChat {
        AlertFor(AlertSpec(ai.teemoon.app.imaging.CantSeeRoute.alertTitle("glm-5.2"), ai.teemoon.app.imaging.CantSeeRoute.alertMessage(hasText = true),
            listOf(ai.teemoon.app.imaging.CantSeeRoute.ALERT_CHOOSE to {}, ai.teemoon.app.imaging.CantSeeRoute.ALERT_SEND_TEXT to {}, ai.teemoon.app.imaging.CantSeeRoute.CANCEL to {}), onDismiss = {})) } }

    @Test fun imageViewer() {
        val imgs = (1..3).map { chatImage(it) }
        shot("50_image-viewer", tall = 891) { ImageViewer(imgs, 0, bytes = { it.thumbnail }, onShare = {}, onDone = {}) }
    }
}

class DsTourLightSnapshotTest : DsTourLooks(light = true)
class DsTourDarkSnapshotTest : DsTourLooks(light = false)
