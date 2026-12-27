// ports: teemoon/Views/Settings/AddEditProviderView.swift (iOS v1.3.0; identity / preset / connection / model / edit
//        actions, section for section; the sheets, confirmations and the scheme chip — the actions themselves live
//        in AddEditProviderModel), teemoon/Views/Settings/ProviderModelSection.swift (iOS v1.3.0),
//        teemoon/Views/Settings/ProviderPresetSection.swift (iOS v1.2.1; rows, not tiles: fcf4d93 + cf251b5),
//        teemoon/Views/Settings/ProviderIdentityTile.swift (iOS v1.3.0), teemoon/Views/Settings/DownloadingModelRow.swift (iOS v1.3.0)
//
// This used to cite AddEditProviderView+Sections.swift and +Actions.swift, which iOS deleted in 9a87ab7 on
// 2026-08-30 — two days BEFORE the 2026-09-01 baseline this header pins to, so they never existed at the sha it
// claims. The successors above are where that content went, and all are mapped. Corrected 2026-09-22.
// Layout over AddEditProviderModel. The full form is a saved setup's edit: verify-first, one "fetch models" probe, pick a
// model, save. Adding draws one of AddPlaceForms' three instead (1.2.2). No branching lives here that the model does not
// already decide.
package ai.teemoon.app

import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.graphicsLayer
import ai.teemoon.providers.KeyAddCopy
import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.EndpointScheme
import ai.teemoon.providers.FirstRunScreensCopy
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.NearAIModelCatalog
import ai.teemoon.providers.OllamaDownloadCenter
import ai.teemoon.providers.Provider
import ai.teemoon.providers.metaLabel
import ai.teemoon.providers.presetDescription
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.NonSkippableComposable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ai.teemoon.providers.ProviderCapability
import ai.teemoon.providers.WhereLocality
import ai.teemoon.providers.WhereProviderPresentation
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import java.net.URI
import kotlin.math.sin

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddEditProviderScreen(
    model: AddEditProviderModel, onDone: () -> Unit,
    /** snapshots pass false: Paparazzi cannot host a focus request */
    focusOnOpen: Boolean = true,
    /** Ollama's server-side pull (ProviderSheets.showDownloadSheet). Null when the setup has no id yet to route by. */
    onDownload: (() -> Unit)? = null,
    /** In-flight pulls, every endpoint; the screen keeps the ones for THIS host (`downloadingHere`). */
    downloads: List<OllamaDownloadCenter.Download> = emptyList(),
    onCancelDownload: (String) -> Unit = {},
    /** The where sheet's filters when it opened this form (IMAGES.md §4e "Into a provider's models"): the model rows carry them. */
    showOnly: Set<ai.teemoon.providers.ModelBrowserQuery.Filter> = emptySet(),
    /** The chats setting's haptics switch: #65's one haptic per step (OnboardingMotion) plays only with it on. */
    hapticsEnabled: Boolean = false,
    /** A page of the sheet that is already up: its way out is back. False where the form is the sheet itself (the chat asked): "cancel". */
    pushed: Boolean = true,
    /** Back, or "cancel": to the page that opened the form. [onDone] is after a save, or a delete. */
    onCancel: () -> Unit = onDone,
    /** Pulls a model onto the computer on an add form, before it is saved (ollama). Null: no "download a model" row there. */
    downloadCenter: OllamaDownloadCenter? = null,
    /** Snapshots: "advanced" already open. */
    advancedOpen: Boolean = false,
    /** The host still shows this form: a sheet brought back up with another page in it (back, during its slide out) is not this form's return. */
    isShown: () -> Boolean = { true },
) {
    val motion = Motion
    // The model is plain Kotlin; a version counter re-reads it after every mutation. The counter only invalidates THIS
    // scope — the sections below take the model by reference and are marked non-skippable, or a fetch result would
    // never reach the screen (strong skipping compares the unchanged instance and skips them).
    var version by remember { mutableIntStateOf(0) }
    // AddEditProviderView.task: "only focus the url in custom mode" — a new custom place raises the keyboard on the host field after 0.4s
    val hostFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (focusOnOpen && !model.isEditing && (model.form == AddEditProviderModel.Form.COMPUTER || model.form == AddEditProviderModel.Form.CUSTOM_SERVER)) { delay(400); runCatching { hostFocus.requestFocus() } } }
    fun mutate(block: () -> Unit) { block(); version++ }
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    val context = LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboard.current
    remember { model.loadInitialValues(); model.onAnimatedChange = { it(); version++ }; model }
    // Leaving ends what is still out: this screen stays drawn while its sheet slides away, and a check that answered then
    // saved the setup behind a "cancel" (AddEditProviderModel.leave). The host says so for back and a route change; here for
    // "cancel", and when the screen goes.
    androidx.compose.runtime.DisposableEffect(model) { model.returned(); onDispose { model.leave() } }
    // ...and its sheet, let go to leave (IosSheet): from the release, not the end of the slide; caught and brought back, it has not left
    val sheetLeaving = LocalSheetLeaving.current
    val shownNow by androidx.compose.runtime.rememberUpdatedState(isShown)
    androidx.compose.runtime.DisposableEffect(model, sheetLeaving) {
        val stop = sheetLeaving?.listen { if (it) model.leave() else if (shownNow()) model.returned() }
        onDispose { stop?.invoke() }
    }
    val cancel = { model.leave(); onCancel() }
    @Suppress("UNUSED_VARIABLE") val tick = version
    var endpointFocused by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var keyCopied by remember { mutableStateOf(false) }
    var savedWithNotice by remember { mutableStateOf(false) }
    // the model browser and the download screen open over the form, which keeps everything typed
    var browsing by remember { mutableStateOf<ai.teemoon.providers.ModelBrowserDoor?>(null) }
    var downloadingTo by remember { mutableStateOf<Provider?>(null) }
    val preset = model.initialPreset
    // #65 motion: the save button is its own progress; one success on its checkmark, one error per refused key; a probe the
    // user asked for is felt (success / error) and said once (TalkBack); a probe the form starts while typing settles is silent.
    val play = rememberOnboardingHaptic(hapticsEnabled)
    var saveButtonWas by remember { mutableStateOf(model.saveButton) }
    LaunchedEffect(model.saveButton) { play(OnboardingHaptics.saveButton(saveButtonWas, model.saveButton)); saveButtonWas = model.saveButton }
    var rejectionsWere by remember { mutableIntStateOf(model.keyRejections) }
    LaunchedEffect(model.keyRejections) { play(OnboardingHaptics.onCount(rejectionsWere, model.keyRejections, OnboardingMotion.Haptic.ERROR)); rejectionsWere = model.keyRejections }
    var connWas by remember { mutableStateOf(model.conn) }
    var probeSaid by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(model.conn) {
        val h = FirstRunMotion.probeHaptic(connWas, model.conn, asked = model.lastProbeWasAsked)
        play(h)
        if (h != null) probeSaid = if (model.conn == AddEditProviderModel.ConnState.Connected) FirstRunMotion.announceConnected(model.askedAddress, model.localKind)
            else model.nothingAnswered?.let { FirstRunMotion.announceNothingAnswered(model.askedAddress) }
        connWas = model.conn
    }
    Announcer(probeSaid)
    /** On the checkmark, dismiss after the moment it needs to be seen (iOS dismissAfterSaved, 0.6 s); a no-credit warning is read first. */
    suspend fun afterSaved() { if (model.keySavedNotice == null) { delay(AddEditProviderModel.DISMISS_AFTER_SAVED_MS); onDone() } else savedWithNotice = true }
    fun checkedSave() = scope.launch { val saved = model.saveChecked(); version++; if (saved) afterSaved() }
    fun uncheckedSave() = scope.launch { val saved = model.saveWithoutChecking(); version++; if (saved) afterSaved() }
    fun ask(select: String? = null) = scope.launch { model.probe(select = select, userInitiated = true); version++ }

    browsing?.let { door ->
        androidx.activity.compose.BackHandler { browsing = null }
        ModelBrowserScreen(door, selectedModel = model.model, onSelect = { m -> mutate { model.pickStartingModel(m) }; browsing = null }, onCancel = { browsing = null }, onBack = { browsing = null }, hapticsEnabled = hapticsEnabled)
        return
    }
    val pulls = downloadCenter?.downloads?.collectAsState()?.value ?: downloads
    val here = downloadsHere(model, pulls)
    // a pull this form's computer finished: ask it again, on that model
    var pulling by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(here.firstOrNull()?.id) {
        val now = here.firstOrNull()?.id
        if (now != null) pulling = now
        else pulling?.let { was -> pulling = null; if (model.form == AddEditProviderModel.Form.COMPUTER && model.conn == AddEditProviderModel.ConnState.Connected) ask(was) }
    }
    downloadingTo?.let { p ->
        androidx.activity.compose.BackHandler { downloadingTo = null }
        OllamaDownloadScreen(provider = p, center = downloadCenter ?: return@let, onBack = { downloadingTo = null })
        return
    }

    // navTitle
    val title = when {
        model.isEditing && model.scope == AddEditProviderModel.Scope.SERVER_AND_KEY -> if (model.isSelfHosted) "computer" else "cloud key"
        model.form == AddEditProviderModel.Form.CUSTOM_SERVER -> FirstRunScreensCopy.CUSTOM_SERVER
        model.isEditing -> "provider"
        preset != null -> "add ${preset.name.lowercase()} key"
        model.startsCustom -> model.customStart.title
        else -> "add provider"
    }
    val titleInBar = titleFitsBar(title, pushed)
    GroupedPage(header = { NavBar(if (titleInBar) title else "", leading = { if (pushed) BackButton(cancel) else PillButton("cancel", cancel) },
            // 1.1.2: save checks the key once first (AddEditProviderModel.saveChecked); a key it couldn't check saves and says so before closing
            // #65 MOTION 3: the button stays in place and becomes its own spinner, then a checkmark, then the screen goes
            trailing = { SaveControl(model, onSave = { checkedSave() }) }) }) {
        if (!titleInBar) Text(title, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold), color = TeemoonColors.label, modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp).semantics { heading() })
        // 1.2.2: adding asks for one thing first, each form its own (AddPlaceForms); what follows here is the full form
        val formDownloads = FormDownloads(here, onCancel = { downloadCenter?.cancel(it) ?: onCancelDownload(it) }, onDownload = if (downloadCenter == null) onDownload else ({ downloadingTo = model.computerToDownloadTo }))
        when (model.form) {
            AddEditProviderModel.Form.PROVIDER_KEY -> { ProviderKeyForm(model, ::mutate, onSave = { checkedSave() }, onSaveUnchecked = { uncheckedSave() }, onBrowse = { browsing = model.startingModelDoor() }, advancedOpen = advancedOpen); return@GroupedPage }
            AddEditProviderModel.Form.COMPUTER -> { ComputerForm(model, ::mutate, onConnect = { ask() }, onSave = { checkedSave() }, onSaveUnchecked = { uncheckedSave() }, formDownloads, hostFocus, hapticsEnabled, advancedOpen); return@GroupedPage }
            AddEditProviderModel.Form.CUSTOM_SERVER -> {
                if (model.isEditing) { IdentitySection(model, onConsole = { uri.openUri(it) }); Spacer(Modifier.height(12.dp)) }
                CustomServerForm(model, ::mutate, onConnect = { ask() }, onSave = { checkedSave() }, onSaveUnchecked = { uncheckedSave() }, formDownloads, hostFocus, hapticsEnabled, advancedOpen)
                if (model.isEditing) EditActions(model, ::mutate, onDelete = { showDeleteConfirm = true })
                return@GroupedPage
            }
            AddEditProviderModel.Form.FULL -> Unit
        }

        // formCore, in order: identity (edit) · preset grid (add, nothing named yet) · connection · model · edit actions
        if (model.isEditing) IdentitySection(model, onConsole = { uri.openUri(it) })
        if (!model.isEditing && preset == null && !model.startsCustom) PresetSection(model) { mutate { model.applyPresetChange(model.selectedPresetName, it) }; endpointFocused = it.isEmpty() }

        // connectionSection: label / scheme + host / key. The footer says where the key goes.
        InsetGroup(Modifier.padding(top = 12.dp)) {
            InsetField(model.name, { mutate { model.name = it } }, "label")
            Row(Modifier.fillMaxWidth().keepsRowAboveKeyboard().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SchemeChip(model, ::mutate)
                val style = MaterialTheme.typography.bodyLarge.copy(color = TeemoonColors.label)   // the host is a plain 17pt field; only the scheme chip is monospaced
                BasicTextField(model.endpointHost, { mutate { model.endpointEdited(it) } },
                    modifier = Modifier.weight(1f).focusRequester(hostFocus).onFocusChanged { endpointFocused = it.isFocused },
                    textStyle = style, singleLine = true, cursorBrush = SolidColor(TeemoonColors.tint),
                    // a URL, not a credential — no password autofill; no autocorrect
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = androidx.compose.ui.text.input.ImeAction.Go),
                    // #65 4e: Return asks the address (a probe the user asked for: felt and said)
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { scope.launch { model.probe(userInitiated = true); version++ } }),
                    // at rest a value wider than the field ends in an ellipsis, as the other rows' values do (1.2.2 visual QA, the
                    // maintainer's call 2026-12-19: "api.anthropic.com/v1/messages" was cut mid-letter at the field's edge); the
                    // field itself, the value TalkBack reads, stays under it and takes the tap; focused, it is the plain field
                    decorationBox = { inner -> Box {
                        if (model.endpointHost.isEmpty()) Text(model.endpointPlaceholder, style = style, color = TeemoonColors.secondaryLabel)
                        val atRest = !endpointFocused && model.endpointHost.isNotEmpty()
                        Box(if (atRest) Modifier.graphicsLayer { alpha = 0f } else Modifier) { inner() }
                        if (atRest) {
                            val shown = remember { arrayOfNulls<androidx.compose.ui.text.TextLayoutResult>(1) }
                            Text(model.endpointHost, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis, onTextLayout = { shown[0] = it },
                                modifier = Modifier.matchParentSize().clearAndSetSemantics {
                                    testTag = "provider.endpointShown"
                                    getTextLayoutResult { out -> shown[0]?.let { out.add(it); true } ?: false }
                                })
                        }
                    } })
            }
            if (model.endpointHost.isNotBlank() && model.fullEndpointURL == null)
                Text("that doesn't look like a valid url", style = MaterialTheme.typography.bodySmall, color = TeemoonColors.red, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
            // Autocomplete from previously-saved endpoints — while the field is being edited, and only while adding (the model offers an edit none).
            if (endpointFocused) model.endpointSuggestions.forEach { sg ->
                InsetRow(sg.hostPath.lowercase(), onClick = { mutate { model.applySuggestion(sg) } }, leading = { RefreshGlyph(TeemoonColors.secondaryLabel, sizeDp = 14.dp) })
            }
            if (model.showKeyField) {
                // The refusal lands ON this row (ProviderConnectionSection, iOS): red prompt, mark, one shake, focus.
                val keyFocus = remember { FocusRequester() }
                val shake = remember { Animatable(0f) }
                LaunchedEffect(model.keyFocusRequest) {
                    if (model.keyFocusRequest == 0) return@LaunchedEffect
                    runCatching { keyFocus.requestFocus() }
                    shake.snapTo(0f); shake.animateTo(1f, motion.shake())
                }
                val whole = guardRevealedKey(model.showAPIKey && model.apiKey.isNotEmpty(), onMask = { mutate { model.showAPIKey = false } })
                InsetField(model.apiKey, { mutate { model.enterKey(it) } }, model.apiKeyPlaceholder, secret = !whole, sensitive = true, singleLine = !whole,
                    // ShakeEffect: 8pt · sin(t · 3π) across the 0.4 s — one horizontal "no"
                    modifier = Modifier.graphicsLayer { translationX = 8.dp.toPx() * sin(shake.value * Math.PI.toFloat() * 3f) },
                    placeholderColor = if (model.keyFieldError != null) TeemoonColors.red else TeemoonColors.secondaryLabel, focusRequester = keyFocus, trailing = {
                    // #65 B1: the clipboard is read only inside the chip's tap
                    if (model.apiKey.isEmpty()) PasteChip { scope.launch { readClipboardText(clipboard).let { t -> mutate { model.paste(t) } } } }
                    if (model.keyFieldError != null) Box(Modifier.testTag("provider.keyFieldErrorMark").semantics { contentDescription = "key required" }) { FilledCircleGlyph("!", TeemoonColors.red, size = 18.dp) }
                    // the key row ends in square.on.square (a checkmark for 1.5 s once copied) and the eye
                    if (model.apiKey.isNotEmpty()) Box(Modifier.clickable { Clipboard.copySensitive(context, model.apiKey); keyCopied = true; scope.launch { delay(1_500); keyCopied = false } }.semantics { contentDescription = A11yLabels.COPY_KEY }) {
                        if (keyCopied) SelectedCheck() else CopyGlyph(rowIconTint())
                    }
                    val eye = if (model.showAPIKey) A11yLabels.HIDE_KEY else A11yLabels.SHOW_KEY   // read here, as in KeyRow
                    Box(Modifier.clickable { mutate { model.showAPIKey = !model.showAPIKey } }.semantics { contentDescription = eye }) { EyeGlyph(open = !model.showAPIKey, tint = rowIconTint()) }
                })
                // WHERE TO GET THE VALUE, next to the field asking for it — gated on the FIELD BEING EMPTY, not on adding:
                // with a key present the identity tile's quieter "{vendor} console" takes over.
                if (model.apiKey.isBlank()) model.providerConsoleURL?.let { url ->
                    InsetRow("get ${model.consoleDisplayName.lowercase()} api key", onClick = { uri.openUri(url) }, titleColor = TeemoonColors.tint, leading = { OpenLinkGlyph(rowIconTint()) })
                }
            }
        }
        // The refusal's sentence takes the keystore sentence's place in the footer, in red.
        // #65 B3: a key the provider refused gets the checklist and "check again" in place of the bare red line
        if (model.showsRejectedChecklist) {
            // shown from nothing, or it never fades: visible = true on the first composition is already there
            val still = onboardingStill()
            AnimatedVisibility(remember { androidx.compose.animation.core.MutableTransitionState(still) }.apply { targetState = true }, enter = fadeIn(OnboardingMotion.snappy())) { RejectedKeyChecklist(model.consoleDisplayName.lowercase(), onCheckAgain = { checkedSave() }) }
        } else if (model.couldNotCheckKey) {
            // offline and so on: nothing was saved, and the form asks (1.2.2), as the add forms do
            InsetGroup(Modifier.padding(top = 12.dp)) {
                Column {
                    FormMessage(FirstRunScreensCopy.couldNotCheck(model.providerWord), listOf(FirstRunScreensCopy.COULD_NOT_CHECK_BODY), TeemoonColors.warningMark, titleColor = TeemoonColors.label, modifier = Modifier.testTag("key.couldNotCheck"))
                    UncheckedActions(model.canSaveUnchecked, onTryAgain = { checkedSave() }, onSaveUnchecked = { uncheckedSave() })
                }
            }
        }
        else (model.keyFieldError ?: model.keyRefusal?.line)?.let { GroupFooter(it.lowercase(), color = TeemoonColors.red, modifier = Modifier.testTag("provider.keyFieldError")) }
        GroupFooter(buildString {
            // Arriving with the preset chosen hides the preset section and, with it, the description that section's
            // footer shows — including brave's line that it needs a different key than the grounding api. Said here
            // instead, beside the field it is about (iOS).
            model.initialPreset?.presetDescription?.let { append(it).append("\n") }
            if (model.scheme == EndpointScheme.HTTP) append(FirstRunScreensCopy.HTTP_WARNING).append(" ")
            // Every clause checked against Keystore.kt, as iOS checks its own against Keychain.swift: the master key is in the
            // Android Keystore, the wrapped secret in the app's private files; nothing writes it to the config. Under a key the
            // rows above call refused or unchecked it is "nothing was saved" instead (AddEditProviderModel.fullFormKeyFooter).
            model.fullFormKeyFooter?.let { append(it) }
            // a check that would prove nothing says so here, not in an alert after the save
            if (model.apiKey.isNotBlank()) model.notCheckedLine?.let { append("\n").append(it.removeSuffix(".")).append(".") }
            if (model.awaitingFirstModel) append(" waiting for the endpoint to answer — teemoon picks a model from what it serves, and saves once it has one.")
        }.trim())

        // modelSection: only once there is an endpoint to ask; a fixed-answer endpoint shows a connection check instead
        if (model.scope == AddEditProviderModel.Scope.FULL && model.fullEndpointURL != null) {
            if (model.fixedModelID != null) ConnectionCheckSection(model) { scope.launch { model.probe(userInitiated = true); version++ } }
            else ModelListSection(model, downloads, onCancelDownload, onDownload, showOnly,
                onPick = { m -> mutate { model.model = m.id; model.autofillPlaceLabel() } },
                onProbe = { scope.launch { model.probe(userInitiated = true); version++ } },
                onManualModel = { mutate { model.model = it } },
                onAskDelete = { mutate { model.pendingDelete = it } })
        }

        if (model.isEditing) EditActions(model, ::mutate, onDelete = { showDeleteConfirm = true })
    }

    // ProviderConfirmations
    if (showDeleteConfirm) AlertFor(AlertSpec("delete this provider?", "", listOf("delete provider" to { showDeleteConfirm = false; if (model.deleteProvider()) onDone() }, "cancel" to { showDeleteConfirm = false }), onDismiss = { showDeleteConfirm = false }))
    model.pendingDelete?.let { m ->
        AlertFor(AlertSpec("delete model?", "delete “${m.displayName}” from the server? this frees disk and can't be undone.",
            listOf("delete" to { scope.launch { model.performDelete(m); version++ } }, "cancel" to { mutate { model.pendingDelete = null } }), onDismiss = { mutate { model.pendingDelete = null } }))
    }
    // Surfaced rather than swallowed: the provider is saved but has no credential, and silence there only reappears later
    // as an unexplained unauthorized request.
    if (savedWithNotice) model.keySavedNotice?.let { notice ->
        val close = { savedWithNotice = false; model.keySavedNotice = null; onDone() }
        AlertFor(AlertSpec(AddEditProviderModel.KeySaveCopy.NO_CREDIT_TITLE, notice, listOf("ok" to close), onDismiss = close))
    }
        if (model.keySaveError) AlertFor(AlertSpec(KeyAddCopy.COULD_NOT_SAVE_KEY, "", listOf("ok" to { mutate { model.keySaveError = false } }), onDismiss = { mutate { model.keySaveError = false } }))
    model.modelDeleteError?.let { reason -> AlertFor(AlertSpec("couldn't delete the model", reason, listOf("ok" to { mutate { model.modelDeleteError = null } }), onDismiss = { mutate { model.modelDeleteError = null } })) }
}

/** editActionsSection: use it, clear its key, or delete it — under a saved setup's form, whichever form that is. */
@Composable
@NonSkippableComposable   // reads the plain model by reference: strong skipping would compare the same instance and skip the change
private fun EditActions(model: AddEditProviderModel, mutate: (() -> Unit) -> Unit, onDelete: () -> Unit) {
    val pid = model.editingProviderID
    val store = model.store
    if (model.scope == AddEditProviderModel.Scope.FULL && pid != null && store != null) {
        // "use this provider" SELECTS — the one button here that changes what the next question goes to
        val active = store.currentProviderID == pid
        InsetGroup(Modifier.padding(top = 16.dp)) { InsetRow(if (active) "active provider" else "use this provider", onClick = { mutate { store.currentProviderID = pid; model.onPlayHaptic?.invoke() } }, trailing = { if (active) SelectedCheck() }) }
    }
    // TWO destructive actions, because they are different sizes: revoking a key at the vendor means clearing it here
    if (model.apiKey.isNotBlank()) {
        InsetGroup(Modifier.padding(top = 16.dp)) { InsetRow("remove key", onClick = { mutate { model.apiKey = "" } }, titleColor = DestructiveInk.of(TeemoonColors.palette)) }
        GroupFooter("clears the key and keeps the setup — save to apply.")
    }
    // Names what LEAVES: "delete provider" is a data-model word for a row the user thinks of as a key or a computer.
    InsetGroup(Modifier.padding(top = 16.dp)) { InsetRow(if (model.isSelfHosted) "forget this computer" else "delete this setup", onClick = onDelete, titleColor = DestructiveInk.of(TeemoonColors.palette)) }
    GroupFooter(if (model.isSelfHosted) "removes it from teemoon. the machine and its models are untouched." else "removes the endpoint, its key, and the models equipped on it.")
}

/** SchemeChipView: lock / open lock, the scheme, up-down chevrons; a menu switches it. */
@Composable
@NonSkippableComposable
internal fun SchemeChip(model: AddEditProviderModel, mutate: (() -> Unit) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Capsule(model.scheme.prefix, onClick = { menu = true }, leading = { LockGlyph(open = model.scheme != EndpointScheme.HTTPS, tint = if (model.scheme == EndpointScheme.HTTPS) TeemoonColors.verified else TeemoonColors.secondaryLabel) }, tint = TeemoonColors.label, background = TeemoonColors.fill)
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            val other = if (model.scheme == EndpointScheme.HTTPS) EndpointScheme.HTTP else EndpointScheme.HTTPS
            DropdownMenuItem(
                text = { Text(if (other == EndpointScheme.HTTP) "use http (insecure)" else "switch back to https") },
                leadingIcon = { LockGlyph(open = other == EndpointScheme.HTTP, tint = TeemoonColors.label) },
                onClick = { menu = false; mutate { model.switchScheme(other) } })
        }
    }
}

/** identitySection — edit mode: the identity tile, the name and host, a quiet "{vendor} console" for cloud presets. */
@Composable
@NonSkippableComposable   // reads the plain model by reference: strong skipping would compare the same instance and skip the fetch result
private fun IdentitySection(model: AddEditProviderModel, onConsole: (String) -> Unit) {
    InsetGroup {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            ProviderIdentityTile(name = model.name.ifEmpty { "?" }, isSelfHosted = model.isSelfHosted)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(model.name.lowercase(), style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)   // .title2.weight(.semibold)
                Text(model.fullEndpointURL?.host ?: model.endpointHost, style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.secondaryLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        model.providerConsoleURL?.let { url -> InsetRow("${model.consoleDisplayName.lowercase()} console", onClick = { onConsole(url) }, titleColor = TeemoonColors.secondaryLabel, leading = { OpenLinkGlyph(TeemoonColors.secondaryLabel) }) }
    }
}

/** ProviderIdentityTile: a 58pt rounded tile — a logo when there is one, server.rack for a machine, else the monogram. No logo assets here yet. */
@Composable
fun ProviderIdentityTile(name: String, isSelfHosted: Boolean, size: Dp = 58.dp) {
    Box(Modifier.size(size).clip(ContinuousCornerShape(size * 0.28f)).background(TeemoonColors.fill), contentAlignment = Alignment.Center) {
        if (isSelfHosted) LocalityGlyph(WhereLocality.HOME, tint = TeemoonColors.secondaryLabel, sizeDp = size * 0.4f)
        else Text(name.trim().take(1).lowercase(), style = MaterialTheme.typography.headlineLarge, color = TeemoonColors.secondaryLabel)
    }
}

/**
 * presetSection: provider marks — one labelled line above the fields it fills. The filled tile IS the selection, and
 * editing the endpoint moves it to custom; a wrapping grid so every mark, "custom" included, is always visible.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
@NonSkippableComposable   // reads the plain model by reference: strong skipping would compare the same instance and skip the fetch result
private fun PresetSection(model: AddEditProviderModel, onSelect: (String) -> Unit) {
    // Rows, like every other list of things to pick in the app — the Where sheet's `get` section in particular, which
    // offers the same presets (iOS + cf251b5). The tile grid this replaces was the one surface that looked like
    // a different app. One glyph for every hosted provider, brave included: the row is a place you send a key to, and
    // the caption says what comes back. Tapping a row fills the fields below; editing the endpoint moves to custom.
    InsetGroup(Modifier.padding(top = 12.dp), dividerInset = 52.dp) {
        Provider.presets.forEach { p ->
            val selected = model.selectedPresetName == p.name
            InsetRow(p.name.lowercase(), subtitle = WhereProviderPresentation.presetCaption(p)?.lowercase(),
                onClick = { if (!selected) onSelect(p.name) },
                leading = { LocalityGlyph(WhereLocality.CLOUD, tint = rowIconTint()) },
                titleTags = if (p.claimsEndToEndEncryption) ({ E2EETag() }) else null,
                trailing = { if (selected) SelectedCheck() })
        }
        InsetRow(FirstRunScreensCopy.CUSTOM_SERVER, subtitle = FirstRunScreensCopy.CUSTOM_CAPTION, onClick = { if (model.selectedPresetName.isNotEmpty()) onSelect("") },
            leading = { CodeGlyph(rowIconTint()) },
            trailing = { if (model.selectedPresetName.isEmpty()) SelectedCheck() })
    }
    val desc = Provider.presets.firstOrNull { it.name == model.selectedPresetName }?.presetDescription
    GroupFooter(desc ?: "tap a provider to fill the fields below, or enter any endpoint serving /v1/chat/completions")
}

/** connectionCheckSection — fixed-model providers: no picker, no fetch; just whether the key works. */
@Composable
@NonSkippableComposable   // reads the plain model by reference: strong skipping would compare the same instance and skip the fetch result
private fun ConnectionCheckSection(model: AddEditProviderModel, onProbe: () -> Unit) {
    SectionLabel("connection", style = MaterialTheme.typography.titleMedium)   // this Form's headers are prominent, as the web search page's
    InsetGroup {
        when (val c = model.conn) {
            AddEditProviderModel.ConnState.Testing -> SpinnerRow("checking…")
            // No retry on success: "check again" next to a green tick makes the tick look provisional.
            AddEditProviderModel.ConnState.Connected -> InsetRow("key accepted", titleColor = TeemoonColors.secondaryLabel, leading = { Box(Modifier.size(18.dp).clip(CircleShape).background(TeemoonColors.verified), contentAlignment = Alignment.Center) { Text("✓", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = TeemoonColors.background) } })
            else -> {
                val blocked = model.probeBlockedOnMissingKey
                InsetRow("test connection", onClick = if (blocked) null else onProbe, titleColor = TeemoonColors.tint, leading = { RefreshGlyph(rowIconTint()) }, modifier = Modifier.alpha(if (blocked) 0.4f else 1f))
                if (c is AddEditProviderModel.ConnState.Failed) InlineError(model.failureMessage(c.kind))
            }
        }
    }
    GroupFooter("this endpoint answers directly — there is no model to choose")
}

/** modelListSection — the verify-first heart: the fetch button that doubles as the connection test, the picker, one inline line on failure. */
@Composable
@NonSkippableComposable   // reads the plain model by reference: strong skipping would compare the same instance and skip the fetch result
private fun ModelListSection(
    model: AddEditProviderModel, downloads: List<OllamaDownloadCenter.Download>, onCancelDownload: (String) -> Unit, onDownload: (() -> Unit)?,
    showOnly: Set<ai.teemoon.providers.ModelBrowserQuery.Filter>,
    onPick: (KnownModel) -> Unit, onProbe: () -> Unit, onManualModel: (String) -> Unit, onAskDelete: (KnownModel) -> Unit,
) {
    var showAll by remember { mutableStateOf(false) }
    val host = model.fullEndpointURL?.host
    val downloadingHere = downloads.filter { d -> host != null && runCatching { URI(d.baseUrl).host }.getOrNull() == host }
    val blocked = model.probeBlockedOnMissingKey
    SectionLabel("model", style = MaterialTheme.typography.titleMedium)
    // the where sheet's filter, in its own words, so a short list says why it is short
    if (showOnly.isNotEmpty()) GroupFooter("≡ " + ai.teemoon.providers.WhereFilter.control(showOnly))
    InsetGroup {
        downloadingHere.forEach { d -> DownloadingModelRow(d) { onCancelDownload(d.id) } }   // in-flight pulls sit at the TOP — the most active item
        val fetchRow: @Composable () -> Unit = {
            InsetRow(if (model.fetchedModels.isEmpty()) "fetch models" else "refresh models", onClick = if (blocked) null else onProbe, titleColor = TeemoonColors.tint,
                leading = { RefreshGlyph(rowIconTint()) }, modifier = Modifier.alpha(if (blocked) 0.4f else 1f))   // EXPLICIT DIM: 40%, one dim across the app meaning "you cannot tap this"
        }
        val picker: @Composable () -> Unit = {
            val shown = model.shownModels(showAll, showOnly)
            shown.forEach { m -> ModelRow(m, selected = m.id == model.model, warm = m.id in model.loadedModelIDs, showTier = model.showsInlineTiers, onPick = { onPick(m) }, onDelete = if (model.isOllama) ({ onAskDelete(m) }) else null) }
            // "all N models" opens the catalogue browser on iOS; here the group expands in place (docs/ANDROID_NATIVE.md)
            val count = model.modelCount(showOnly)
            if (count > 3) InsetRow(if (showAll) "fewer" else "all $count models", onClick = { showAll = !showAll }, chevron = !showAll)
        }
        when (val c = model.conn) {
            AddEditProviderModel.ConnState.Testing -> SpinnerRow("connecting…")
            AddEditProviderModel.ConnState.Connected -> {
                // Connected with nothing installed — a fresh ollama. Say so rather than showing an empty picker.
                // #65 3a: "connected to ollama — it has no models yet"
                if (model.fetchedModels.isEmpty()) Text(model.emptyServerLine ?: "this server returned no models", style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp).testTag("provider.emptyServer"))
                else picker()
                fetchRow()   // acts as "refresh models"
                if (model.offersServerDownload && onDownload != null) InsetRow(model.serverDownloadLabel, onClick = onDownload, titleColor = TeemoonColors.tint, leading = { DownloadGlyph(rowIconTint()) })
            }
            else -> {
                if (model.fetchedModels.isEmpty()) {
                    // NOTHING YET until the user has asked; a browsable preset's model comes from the catalogue, never a raw field;
                    // otherwise the manual fallback (soft-gate): type a model even without a fetch
                    if (model.hasProbed && !model.supportsModelBrowsing) InsetField(model.model, onManualModel, "model", monospace = true)
                } else picker()
                fetchRow()
                // nothing answered at a computer's address → what to check; a refused key is already said on the key
                val help = model.nothingAnswered
                if (help != null) FormMessage(help.title, help.steps, TeemoonColors.red, modifier = Modifier.testTag("computer.nothingAnswered"))
                else if (c is AddEditProviderModel.ConnState.Failed && !model.showsRejectedChecklist) InlineError(model.failureMessage(c.kind))
            }
        }
    }
    // #65 3a: why save is grey
    model.whySaveIsGrey?.let { GroupFooter(it, modifier = Modifier.testTag("provider.whySaveIsGrey")) }
    // The row above is the SELECTION, not a fixed recommendation — so the note is conditional on the two coinciding.
    model.recommendedModelID?.takeIf { it == model.model }?.let { GroupFooter("recommended for this provider.") }
}

@Composable
private fun SpinnerRow(text: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(Modifier.size(16.dp), color = TeemoonColors.secondaryLabel, strokeWidth = 2.dp)
        EllipsisText(text, style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.secondaryLabel)
    }
}

/** The failure, stated. NO retry button — the refresh button is already there, and two controls a line apart read as two remedies. */
@Composable
private fun InlineError(message: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(14.dp).clip(CircleShape).background(TeemoonColors.red), contentAlignment = Alignment.Center) { Text("!", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = TeemoonColors.background) }
        Text(message, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel)
    }
}

/**
 * A fetched model, the browser's one-line layout: name → tier badge → warm → price·context on the right → the check on
 * the chosen one. Ollama rows offer "delete" on a trailing swipe (iOS: `.swipeActions`, Ollama only) and on a long press,
 * confirmed before anything happens.
 */
@Composable
internal fun ModelRow(m: KnownModel, selected: Boolean, warm: Boolean, showTier: Boolean, onPick: () -> Unit, onDelete: (() -> Unit)?) {
    val row: @Composable () -> Unit = { InsetRow(m.displayName.lowercase(), titleMaxLines = 2, onClick = onPick, onLongClick = onDelete, trailing = {
        if (showTier) ConfidentialityTag(NearAIModelCatalog.confidentiality(m.id))
        if (warm) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) { WarmDot(); Text("warm", style = MaterialTheme.typography.labelSmall, color = TeemoonColors.secondaryLabel) }
        Spacer(Modifier.width(6.dp))
        val sub = m.metaLabel
        if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel, maxLines = 1)
        if (selected) SelectedCheck()
    }) }
    // iOS ProviderModelSection: `.swipeActions(edge: .trailing, allowsFullSwipe: false)` — a full swipe only opens
    if (onDelete != null) TrailingSwipe("delete", onDelete, allowsFullSwipe = false, content = row) else row()
}

/** The "ink ladder": e2ee is filled + shield (proven), attested-third-party a hairline outline, proxied bare text. */
@Composable
fun ConfidentialityTag(tier: NearAIModelCatalog.Confidentiality) {
    val small = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium)
    when (tier) {
        NearAIModelCatalog.Confidentiality.TEE_OWN -> Row(Modifier.clip(CircleShape).background(TeemoonColors.verified.copy(alpha = 0.12f)).padding(horizontal = 6.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("✓", style = small, color = TeemoonColors.verified); Text("e2ee", style = small, color = TeemoonColors.verified)
        }
        // NOT "unverified": it IS attested, just on hardware that isn't near.ai's own. Name the fact, not a verdict.
        NearAIModelCatalog.Confidentiality.TEE_THIRD_PARTY -> Text("tee · third-party", style = small, color = TeemoonColors.secondaryLabel, modifier = Modifier.border(1.dp, TeemoonColors.secondaryLabel.copy(alpha = 0.35f), CircleShape).padding(horizontal = 6.dp, vertical = 3.dp))
        NearAIModelCatalog.Confidentiality.PROXIED -> Text("proxied", style = small, color = TeemoonColors.secondaryLabel)
        // Claims nothing, as proxied reads: the catalogue has not tiered it yet (iOS; the words are pending
        // the maintainer's review). It comes from the tier's own label, so the tag and the section header cannot disagree.
        NearAIModelCatalog.Confidentiality.UNKNOWN -> Text(tier.label, style = small, color = TeemoonColors.secondaryLabel)
    }
}

/** WarmDot: ambient "loaded in the server's memory" — a green dot breathing between full and 45%, not a badge. */
@Composable
fun WarmDot() {
    // with animations off the transition stays on its target: a still dot is drawn whole
    val a = if (LocalReduceMotion.current) 1f else rememberInfiniteTransition(label = "warm").animateFloat(1f, 0.45f, Motion.breath(1300), label = "warmAlpha").value
    Box(Modifier.size(6.dp).clip(CircleShape).background(TeemoonColors.verified.copy(alpha = a)))
}

/** DownloadingModelRow: an in-flight pull as a disabled progress row in the model list; orange = reconnecting (degraded). */
@Composable
fun DownloadingModelRow(d: OllamaDownloadCenter.Download, onCancel: (() -> Unit)?) {
    val name = d.id.substringAfterLast('/')
    val reconnecting = d.phase == OllamaDownloadCenter.Download.Phase.Reconnecting
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(name.lowercase(), style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.secondaryLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val f = d.fraction
            if (f != null && !reconnecting) LinearProgressIndicator(progress = { f.toFloat() }, modifier = Modifier.fillMaxWidth().height(4.dp), color = TeemoonColors.tintFill, trackColor = TeemoonColors.fill)
            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(4.dp), color = if (reconnecting) TeemoonColors.warning else TeemoonColors.tintFill, trackColor = TeemoonColors.fill)
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            EllipsisText(if (reconnecting) "reconnecting…" else "downloading", style = MaterialTheme.typography.labelSmall, color = TeemoonColors.secondaryLabel)
            d.bytes?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = TeemoonColors.secondaryLabel) }
        }
        onCancel?.let { Box(Modifier.size(22.dp).clip(CircleShape).background(TeemoonColors.secondaryLabel).clickable(onClick = it), contentAlignment = Alignment.Center) { Text("×", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = TeemoonColors.background) } }
    }
}

/** SF `arrow.down.circle`: a circle with a down arrow. */
@Composable
fun DownloadGlyph(tint: Color = TeemoonColors.tint, sizeDp: Dp = 20.dp) {
    Canvas(Modifier.size(sizeDp)) {
        val w = size.width; val h = size.height; val s = 1.5.dp.toPx(); val cap = StrokeCap.Round
        drawCircle(tint, radius = w * 0.44f, style = Stroke(s))
        drawLine(tint, Offset(w * 0.5f, h * 0.28f), Offset(w * 0.5f, h * 0.7f), s, cap)
        drawLine(tint, Offset(w * 0.34f, h * 0.55f), Offset(w * 0.5f, h * 0.7f), s, cap)
        drawLine(tint, Offset(w * 0.66f, h * 0.55f), Offset(w * 0.5f, h * 0.7f), s, cap)
    }
}
