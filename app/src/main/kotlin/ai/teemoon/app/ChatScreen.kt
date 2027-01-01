// ports: teemoon/Views/Chat/E2EETitleBlock.swift (iOS port pending (1.2.2); cause 3: TitleLockBreath, the verifying breath on the sealed lock while a re-verify runs; an unsealed chat's open lock stays open)
// ports: teemoon/Confidential/TitleLockTint.swift, teemoon/Views/Chat/E2EETitleBlock.swift (iOS v1.3.2; the title lock is the trust page hero's colour when verified; audit 1.2.0 pre-cut LOW, 2026-12-09)
// ports: teemoon/Views/Chat/E2EETitleBlock.swift (iOS v1.3.2; the title pill, TitlePill.kt), teemoon/Views/Chat/ConversationView.swift (iOS v1.3.2; the developer-mode title request card), docs/CHAT_TITLES.md (iOS, not in its public tree; ANDROID LEADS: a long-press on the title opens rename)
package ai.teemoon.app

import ai.teemoon.inference.ReasoningEffort
import android.os.SystemClock
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.testTag
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import ai.teemoon.chat.Arrival
import ai.teemoon.chat.SendPrep
import ai.teemoon.chat.TranscriptItemsPolicy
import ai.teemoon.confidential.TrustSendPolicy
import ai.teemoon.inference.LlmError
import ai.teemoon.providers.FirstRunScreensCopy
import ai.teemoon.providers.WhereLocality
import ai.teemoon.providers.KeyFixModel
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay

/**
 * The chip's level: the one a Think Harder request sent while it generates, else the pick — and only where a level shows
 * at all ([whereLevel] is null with developer mode off, or after a refusal), so Think Harder never adds one.
 */
internal fun shownChipLevel(whereLevel: String?, thinkHarderLevel: String?): String? = whereLevel?.let { thinkHarderLevel ?: it }

/** The title block's and the composer inset's heights in px, as a screenshot test pins them: see [LocalTranscriptChrome]. */
data class TranscriptChromePx(val title: Int, val inset: Int)

/**
 * The transcript's chrome heights for the FIRST composition. The app leaves it null: both start at 0 and are measured
 * (onGloballyPositioned), and the recomposition after that measure is what pads the transcript between them. A
 * screenshot test pins it, because Paparazzi does not always run that recomposition: in a full verify the frame was
 * drawn from the first composition — transcript padded by 8 dp under a 44 px title block, everything 44 px high — and
 * alone it was drawn from the second (DesignSnapshotTest.chat_transcript_dark, red in every full verify on CI and green
 * alone; traced 2026-11-19: the measure wrote 44 and 108 in both, only the alone run composed again). Pinned, the first
 * composition is already the settled one. A pin that no longer matches what is measured fails loudly rather than
 * drawing a frame no one sees.
 */
val LocalTranscriptChrome = androidx.compose.runtime.staticCompositionLocalOf<TranscriptChromePx?> { null }

/**
 * Whether the open's landing window (below, in [ChatScreen]) runs: ON in the app, always. Paparazzi snapshots turn it off
 * (SnapshotLanding.kt), and keep the open's first scrollToItem only. Under Paparazzi the window's `delay(50)` resumes on
 * wall-clock time while the frame is rendered, so how far it had moved the transcript when the frame was taken depended on
 * the machine's speed: CI run 46794375603 on a 2-core runner, and the Mac at load ~40, drew seven chat goldens scrolled
 * further than a quiet Mac did (fix/120-snapshot-landing, 2026-12-02).
 */
val LocalLandingWindow = androidx.compose.runtime.staticCompositionLocalOf { true }

@Composable
fun ChatScreen(
    vm: ChatViewModel = viewModel(),
    title: String = "teemoon",
    /** The chat's stored title (null when it has none): what the rename field starts with. [title] is the shown one, derived when none is stored. */
    /** What the rename field opens on (renameInitial: the name the chat shows, never a placeholder). */
    renameTo: String? = null,
    /** The trust chip and the send gate read this; null when no provider is configured. */
    trust: TrustSnapshot? = null,
    /** An empty thread focuses the prompt (ContentView); snapshots pass false — a focus request starts a handler thread the JVM renderer cannot. */
    focusOnEmpty: Boolean = true,
    /** Bumped by the root when a sheet closes: iOS re-focuses an empty thread's prompt each time the chat is back in front. */
    focusEpoch: Int = 0,
    /** A sheet or the chats list is over the chat: its empty composer takes no focus. */
    underSheet: Boolean = false,
    hasProvider: Boolean = true,
    /** Any setup at all, equipped or not (iOS `!providerStore.providers.isEmpty`): the first-run welcome's half. */
    hasAnySetup: Boolean = true,
    /** The active setup will send a key, or needs none (ProviderCredentials.hasCredential): false → "no api key". */
    hasKey: Boolean = true,
    /** False for a place saved without a model: a send opens [onChooseModel], its list, and the message stays in the composer. */
    hasModel: Boolean = true,
    onChooseModel: (() -> Unit)? = null,
    onBack: () -> Unit = {},
    /** The gear: the app settings. Null hides it (snapshots). */
    onOpenSettings: (() -> Unit)? = null,
    /** The where chip above the composer: the Where sheet. */
    onOpenWhere: (() -> Unit)? = null,
    /** The active setup's key form: the key-rejected ask's "fix key" (1.1.2). Null hides the row. */
    onFixKey: (() -> Unit)? = null,
    /** "no api key" › "add a key": the active setup's key form, over the chat. Without it, the where sheet. */
    onAddKey: (() -> Unit)? = null,
    /** What the where chip and the title glyph say: the active model, its place, and where it runs. */
    whereModel: String? = null, wherePlace: String? = null, whereLocality: WhereLocality? = null,
    whereProgress: Double? = null, whereNeedsDownload: Boolean = false,
    /** ChatView.arrivingWaitingLabel: the active download is parked waiting for wi-fi (CellularDownloadGate.waitingLabel). */
    whereProgressLabel: String? = null,
    /** The chip's long-press menu (ChatView chipMenuItems, iOS); null when no model is equipped. */
    onModelInfo: (() -> Unit)? = null, onCopyModelID: (() -> Unit)? = null,
    /** The provider answers one question at a time: a "starts fresh" rule above every follow-up question. */
    singleTurn: Boolean = false,
    onOpenTrust: () -> Unit = {},
    onRetryVerification: () -> Unit = {},
    /** Debug surfaces sit behind developer mode, as on iOS. */
    developerMode: Boolean = false,
    /** Developer mode's reasoning level for the where chip (ReasoningUi.chipLevel); null: the name alone. */
    whereLevel: String? = null,
    /** What another app shared (ShareIn): the new chat's draft, taken once — never sent. */
    sharedDraft: ai.teemoon.app.imaging.ShareIn.Draft? = null,
    onSharedDraftTaken: () -> Unit = {},
    webSearchState: WebSearchChipState = WebSearchChipState.DISABLED,
    onWebSearchChip: () -> Unit = {},
    /** False when the selected model can't take tools: the composer's web chip hides (COMPOSER_PANEL.md). */
    modelTakesTools: Boolean = true,
    /** [imageDownloadOffered]: the paperclip offers the general file for images; [onImageDownload] starts it. */
    imageDownloadOffer: Boolean = false,
    onImageDownload: () -> Unit = {},
    /** Where a failing request's user should go: (url, display name), or null. */
    consoleRecovery: (LlmError) -> Pair<String, String>? = { null },
    /** A 400 with the search tool attached is probably the tool: turn grounding off and ask again. Null when grounding was not attached. */
    onDisableWebSearchAndRetry: (() -> Unit)? = null,
    groundingAttached: Boolean = false,
    /** The place chosen now ([answering]). */
    chosenPlace: String? = null,
    onCopy: (String) -> Unit = {},
    /** A search hit to land on (TranscriptDeepLink): one-shot, scrolled to once the messages are in. */
    landing: ai.teemoon.chat.search.TranscriptDeepLink.Target? = null,
    /** D1: the exposure divider ([ai.teemoon.chat.ExposureFilter.divider]): after which message, and the incident that marked this chat. */
    exposureDivider: ai.teemoon.chat.ExposureFilter.Divider? = null,
    /** The chats setting; a send confirms with a tick (Android's confirm feedback, iOS's impact). */
    hapticsEnabled: Boolean = false,
    /**
     * IMAGES.md §4: opens the system photo picker for up to [max] images and returns each as the isolated decoder answered
     * (PickedImages). Null: no paperclip (snapshots, which have no activity to launch a picker from).
     */
    pickImages: (suspend (max: Int, chosen: (Int) -> Unit) -> List<ai.teemoon.app.imaging.ImageDecodeFrame>)? = null,
    /** The viewer's share: the user's own choice to send an image somewhere. Null: no share button. */
    onShareImage: ((ChatImage) -> Unit)? = null,
    onCopyImage: ((ChatImage) -> Unit)? = null,
    onSaveImage: ((ChatImage) -> Unit)? = null,
    /** IMAGES.md §4a: the system camera, its photo decoded in the isolated process. Null: no "take photo" (no camera app). */
    takePhoto: (suspend (taken: () -> Unit) -> ai.teemoon.app.imaging.ImageDecodeFrame?)? = null,
    /** A paste's image URIs, read at once (a clip's grant can end with the clip) and decoded as picked photos are. */
    pasteImages: (suspend (List<android.net.Uri>) -> List<ai.teemoon.app.imaging.ImageDecodeFrame>)? = null,
    /** A pasted data: URL through the import's data-URL gate and the isolated decoder (IMAGES.md §4c). */
    pasteDataUrl: (suspend (String) -> ai.teemoon.app.imaging.ImageDecodeFrame)? = null,
    /**
     * "choose an image-capable model" (IMAGES.md §4d, 1.1.0), from the attach sheet or the send-refused alert, and the
     * where chip with images attached: the where sheet at half size with "reads images" on. A pick there is a switch.
     */
    onChooseImageModel: () -> Unit = {},
    /** IMAGES.md §4b: the place is a phone model this phone can never fit for images; its refusal is the permanent line. */
    phoneImagesNever: Boolean = false,
    /** A smaller phone model that fits, by name, and switching to it: the permanent refusal's "use <smaller model>". */
    smallerPhoneModel: Pair<String, () -> Unit>? = null,
    /** Where the title band ends and the composer panel starts, in root pixels: the edge tests' regions. */
    onEdges: ((titleBottomPx: Int, panelTopPx: Int) -> Unit)? = null,
    /**
     * Rename this chat (the name, or null when cleared; the source is manual, CHAT_TITLES.md). When set, a long-press on the title opens
     * its menu ("rename") and the sheet; the title's tap stays the trust ladder.
     */
    onRename: ((String?) -> Unit)? = null,
    /**
     * The active phone model's id while the active setup is one (Provider.localModelID), else null. With it a send
     * during a running download holds (SendPrep.HOLD_UNTIL_DOWNLOADED, HeldSendMachine); [heldInstalled] says whether a
     * model RUNS on the phone — the ONE predicate the hold, the release and the stopped check all ask
     * (AppState.heldModelRunnable); [heldRecheck] re-reads the downloads into the holds before a release is taken.
     */
    heldModelID: String? = null,
    heldInstalled: (String) -> Boolean = { false },
    heldRecheck: () -> Unit = {},
    /** The empty chat's first-run card (FirstRunCardView), drawn in the moon's place; null keeps the moon. */
    firstRun: (@Composable () -> Unit)? = null,
    /** True when [firstRun] draws a card (FirstRunCard.State not Hidden): F2's key panel never stacks under it. */
    firstRunShown: Boolean = false,
    /** The fix-it card's model for the active setup (null: no cloud setup to fix); with it, "no api key" is a panel, not an alert. */
    keyFixFor: ((KeyFixModel.Kind) -> KeyFixModel?)? = null,
    keyFixStore: KeyFixModel.Store? = null,
    onOpenKeyPage: (String) -> Unit = {},
    /**
     * At expanded width: the sidebar toggle takes the leading slot in place of the ≡ (the list is on screen), and
     * the transcript and composer sit in one column — [readingGutter] and 24 dp each side — while the title bar still
     * spans the pane. [whereAnchor] is told where the where chip is, so the popover rises from it. On a phone all three are
     * their defaults (null, 0, null) and nothing here changes (DuoLayout.kt).
     */
    sidebarToggle: SidebarToggle? = LocalSidebarToggle.current,
    readingGutter: androidx.compose.ui.unit.Dp = LocalReadingGutter.current,
    whereAnchor: WhereChipAnchor? = LocalWhereAnchor.current,
) {
    val motion = Motion
    val haptic = LocalHapticFeedback.current
    var titleMenu by remember { mutableStateOf(false) }
    var renamingChat by remember { mutableStateOf(false) }
    // On the MAIN dispatcher, explicitly: the stream writes the view model's state from the transport's thread, and a
    // collector resumed there recomposes off the main thread. The app's own frame clock always dispatched to main; the
    // v1 Compose test rule's unconfined dispatcher did not, and crashed the app twice a suite on the Pixel
    // ("performMeasureAndLayout called during measure layout", 2026-10-05).
    val uiState by vm.state.collectAsStateWithLifecycle(context = Dispatchers.Main)
    // The transcript's rows (ChatView: `llm.superseding.visible(...)`): Think Harder's old reply until the new one shows
    // text, then not. Everything below reads the visible rows, so the follow and the reserve see what is on screen.
    val state = remember(uiState) { uiState.superseding.takeIf { it.swapped }?.let { s -> uiState.copy(messages = s.visible(uiState.messages)) } ?: uiState }
    // The draft survives leaving the chat for the trust screen or a sheet (iOS keeps it in the view's state; a
    // Compose route change would otherwise recreate this screen and drop it).
    // a share's text is the field's first value, not a frame later (no flash of an empty field; ShareIn)
    var prompt by rememberSaveable { mutableStateOf(sharedDraft?.text ?: "") }
    // what send's enabled state asks of the draft, as a derived state: its reader re-runs when the field empties or
    // fills, not on every key (the composer takes the draft itself as a read, ChatTypingRecomposeTest)
    val promptBlank by remember { derivedStateOf { prompt.isBlank() } }
    // Picked images, already decoded and re-encoded in the isolated process; their thumbnails are our own bytes.
    // on the view model, so a font-size rebuild keeps them as rememberSaveable keeps the text (ChatViewModel.draftImages)
    var picked by vm.draftImagesState
    var imageNote by vm.draftImageNoteState
    /** Photos on their way in (ChatViewModel.draftPending): a placeholder tile each; send waits. */
    val pending by vm.draftPendingState
    // a share's draft is the strip's FIRST value (see the share block below): set before the thumbnails are read
    remember(sharedDraft) { sharedDraft?.let { d -> picked = d.images; imageNote = d.note; vm.pendingStarted(d.pending) } }
    /** The viewer (IMAGES.md §5): a message's images and the one tapped. */
    var viewing by remember { mutableStateOf<Pair<List<ChatImage>, Int>?>(null) }
    /** Item 6: the not-sent question whose "remove" is being confirmed. */
    var removing by remember { mutableStateOf<String?>(null) }
    /** The composer chip's long-press menu (hoisted: it covers the chat, review of the pin-refusal round item 8). */
    var chipMenu by remember { mutableStateOf(false) }
    /** Menus open over the chat — a bubble's, a reply's, an image's (ReportMenu: balanced open/close). */
    var menusOpen by remember { mutableStateOf(0) }
    val pickScope = rememberCoroutineScope()
    val reverifyScope = rememberCoroutineScope()
    // one bitmap per picked image, kept while it stays picked: the composer keys its thumbnails by them, so only a new one
    // arrives with the motion and a removed one leaves with it (IMAGES.md §4d)
    val thumbCache = remember { java.util.IdentityHashMap<ai.teemoon.app.imaging.ImageDecodeFrame.Decoded, androidx.compose.ui.graphics.ImageBitmap>() }
    val thumbs = remember(picked) {
        thumbCache.keys.retainAll { k -> picked.any { it === k } }
        picked.mapNotNull { f -> thumbCache[f] ?: android.graphics.BitmapFactory.decodeByteArray(f.thumbnail, 0, f.thumbnail.size)?.asImageBitmap()?.also { thumbCache[f] = it } }
    }
    /** 10 to a cloud model, 4 on this phone until the probe (ImageCaps.perSend; iOS ChatComposer.imageLimit). */
    val imageLimit = ai.teemoon.app.imaging.ImageCaps.perSend(onDevice = whereLocality == WhereLocality.PHONE)
    /** Null when images can be added now; otherwise what the attach control says instead (the limit; §4d keeps it). */
    fun attachBlocked(): String? = if (picked.size + pending >= imageLimit) ai.teemoon.app.imaging.ImageCopy.upTo(imageLimit) else null
    fun cantSeeNow(): Boolean = !vm.imagesAllowed()
    /**
     * What an attach brings lands in ONE write with its tiles going (ChatViewModel.pendingLanded); a read that never
     * finishes (this screen went away mid-read) takes its tiles away rather than leaving send off for good.
     */
    suspend fun land(pendingN: Int, frames: suspend () -> List<ai.teemoon.app.imaging.ImageDecodeFrame>, note: (List<ai.teemoon.app.imaging.ImageDecodeFrame>) -> String? = { null }) {
        var landed = false
        try { val got = frames(); vm.pendingLanded(pendingN, got, imageLimit, note(got)); landed = true } finally { if (!landed) vm.pendingDropped(pendingN) }
    }
    // a share lands here as the draft: the text in the field, the photos in the strip, any note; nothing is sent. What it
    // already holds is the strip's FIRST value, as the text is the field's (set in a LaunchedEffect it came a frame after
    // the first draw, and the chat played a photo's arrival; MotionCheckShareTest). Photos still being read are a tile
    // each from that frame and land as they are read, with the share's own note (the chat opens at
    // once, not after the decode).
    val shareScope = rememberCoroutineScope()
    LaunchedEffect(sharedDraft) {
        val d = sharedDraft ?: return@LaunchedEffect
        prompt = d.text
        d.later?.let { later -> shareScope.launch { land(d.pending, { later.await() }) { got -> ai.teemoon.app.imaging.ShareIn.draft(d.text, got).note } } }
        onSharedDraftTaken()
    }
    var offerImageDownload by remember { mutableStateOf(false) }
    /** The machine's state: whether images are attached. */
    fun imagesState(): ai.teemoon.app.imaging.ComposerImagesMachine.State = if (picked.isEmpty()) ai.teemoon.app.imaging.ComposerImagesMachine.State.EMPTY else ai.teemoon.app.imaging.ComposerImagesMachine.State.ATTACHED
    val attachPresenter = LocalAttachPresenter.current
    val attachFocus = LocalFocusManager.current
    // fire() as the latest composition has it, for what comes back later — a pick — and for the attach sheet's buttons,
    // which fire() itself presents (local functions can't call ahead)
    val latestFire = remember { arrayOfNulls<(ai.teemoon.app.imaging.ComposerImagesMachine.Event, suspend () -> List<ai.teemoon.app.imaging.ImageDecodeFrame>, Int) -> Unit>(1) }
    /** The camera or the photo picker; what comes back is the machine's "picked". */
    fun pickThen(take: suspend (chosen: (Int) -> Unit) -> List<ai.teemoon.app.imaging.ImageDecodeFrame>) {
        attachBlocked()?.let { imageNote = it; return }
        pickScope.launch {
            // the tiles go up the moment the count is known (the picker closed, the shutter fired), before any read
            var n = 0
            val got = try { take { c -> n = c; vm.pendingStarted(c) } } catch (e: Throwable) { vm.pendingDropped(n); throw e }
            latestFire[0]?.invoke(ai.teemoon.app.imaging.ComposerImagesMachine.Event.PICKED, { got }, n) ?: vm.pendingDropped(n)
        }
    }
    fun attach() { val pick = pickImages ?: return; pickThen { chosen -> pick(ai.teemoon.app.imaging.ComposerImages.room(imageLimit, picked.size, pending), chosen) } }
    fun capture() { val take = takePhoto ?: return; pickThen { chosen -> listOfNotNull(take { chosen(1) }) } }
    /**
     * The attach sheet (IMAGES.md §4d): take photo, choose photos; full, it says so there. On a model that can't see
     * images it says so at its top, with "choose an image-capable model". The keyboard goes first: the sheet rises over
     * the composer, not the keyboard. With no root to present it (a test), the picker as before.
     */
    fun presentAttachSheet(cantSee: Boolean) {
        if (pickImages == null) return
        val present = attachPresenter ?: return attach()
        attachFocus.clearFocus()
        present(AttachSheetRequest(ai.teemoon.app.imaging.ImageCopy.attachSheet(hasCamera = takePhoto != null), attachBlocked(),
            act = { if (it == ai.teemoon.app.imaging.ImageCopy.TAKE_PHOTO) capture() else attach() },
            // a phone model this phone can never fit can see images; the phone can't hold them (IMAGES.md §4b)
            cantSee = if (!cantSee) null else if (phoneImagesNever) ai.teemoon.app.imaging.CantSeeRoute.permanent(whereModel) else ai.teemoon.app.imaging.CantSeeRoute.sheetLine(whereModel),
            chooseModel = { latestFire[0]?.invoke(ai.teemoon.app.imaging.ComposerImagesMachine.Event.ATTACH_SHEET_CHOOSE_MODEL, { emptyList() }, 0) }))
    }
    /**
     * One event through the machine (ComposerImagesMachine, IMAGES.md §4d): the table gives the next state and the effects,
     * and the composer runs them in that order — it decides nothing about images itself. [frames] reads what an attach
     * brings; [removeAt] is the image a remove names; [returned] is a returned question's images, all kept.
     */
    fun fire(event: ai.teemoon.app.imaging.ComposerImagesMachine.Event, frames: suspend () -> List<ai.teemoon.app.imaging.ImageDecodeFrame> = { emptyList() },
             removeAt: Int = -1, returned: List<ai.teemoon.app.imaging.ImageDecodeFrame.Decoded>? = null, pendingN: Int = 0) {
        val step = ai.teemoon.app.imaging.ComposerImagesMachine.next(imagesState(), event)
        if (step.effects.any(ai.teemoon.app.imaging.SheetFocus::dropsKeyboard)) attachFocus.clearFocus()
        for (effect in step.effects) when (effect) {
            ai.teemoon.app.imaging.ComposerImagesMachine.Effect.OPEN_ATTACH_SHEET -> presentAttachSheet(cantSee = false)
            ai.teemoon.app.imaging.ComposerImagesMachine.Effect.OPEN_ATTACH_SHEET_CANT_SEE -> presentAttachSheet(cantSee = true)
            ai.teemoon.app.imaging.ComposerImagesMachine.Effect.CLOSE_ATTACH_SHEET -> {}   // the sheet's own button closes it before it fires (AttachSheet)
            ai.teemoon.app.imaging.ComposerImagesMachine.Effect.OPEN_WHERE -> { imageNote = null; onChooseImageModel() }
            ai.teemoon.app.imaging.ComposerImagesMachine.Effect.OPEN_WHERE_PLAIN -> onOpenWhere?.invoke()
            ai.teemoon.app.imaging.ComposerImagesMachine.Effect.ATTACH -> if (returned != null) picked = returned else pickScope.launch { land(pendingN, frames) }
            ai.teemoon.app.imaging.ComposerImagesMachine.Effect.REMOVE -> { picked = picked.filterIndexed { k, _ -> k != removeAt }; imageNote = null }
            ai.teemoon.app.imaging.ComposerImagesMachine.Effect.REMOVE_ALL -> { picked = emptyList(); imageNote = null }
            // the send itself goes through the send gate as every send does: the caller sends after the event
            ai.teemoon.app.imaging.ComposerImagesMachine.Effect.SEND_IMAGES, ai.teemoon.app.imaging.ComposerImagesMachine.Effect.SEND_TEXT -> {}
            // the alert drawn below (ChatViewModel.imageRefusal); the images stay in the composer behind it
            ai.teemoon.app.imaging.ComposerImagesMachine.Effect.SHOW_REFUSED_ALERT -> vm.refuseImages()
        }
    }
    latestFire[0] = { e, frames, n -> fire(e, frames, pendingN = n) }
    /** The "+": always the attach sheet; on a model that can't see images it says so at the sheet's top. */
    fun openAttach() {
        if (pickImages == null) return
        if (imageDownloadOffer) { offerImageDownload = true; return }
        fire(if (cantSeeNow()) ai.teemoon.app.imaging.ComposerImagesMachine.Event.TAP_PLUS_BLIND else ai.teemoon.app.imaging.ComposerImagesMachine.Event.TAP_PLUS_SEES)
    }
    /** A pasted image enters as a picked one (the shared paste rule), on any model: send decides, not the paste. */
    fun pasted(mimeTypes: List<String>, items: List<ai.teemoon.app.imaging.ComposerPaste.Item>, dataUrl: String?) {
        val read = pasteImages ?: return
        val room = ai.teemoon.app.imaging.ComposerImages.room(imageLimit, picked.size, pending)
        val take = ai.teemoon.app.imaging.ComposerPaste.imageUris(mimeTypes, items, room)
        if (take.isEmpty()) return
        if (imageDownloadOffer) { offerImageDownload = true; return }
        attachBlocked()?.let { imageNote = it; return }
        // the image items, then the data: URL beside them, in one read so they land in item order; the URL is read only
        // while there is room (one past it already says "up to n images per message")
        val readUrl = pasteDataUrl?.takeIf { dataUrl != null && take.size <= room }
        val n = take.size + (if (readUrl != null) 1 else 0)
        vm.pendingStarted(n)
        fire(ai.teemoon.app.imaging.ComposerImagesMachine.Event.PASTE, frames = { read(take.map(android.net.Uri::parse)) + listOfNotNull(readUrl?.invoke(dataUrl!!)) }, pendingN = n)
    }
    /** A pasted data: URL is a picked photo too (IMAGES.md §4c). */
    fun pastedDataUrl(url: String) {
        val read = pasteDataUrl ?: return
        if (imageDownloadOffer) { offerImageDownload = true; return }
        attachBlocked()?.let { imageNote = it; return }
        vm.pendingStarted(1)
        fire(ai.teemoon.app.imaging.ComposerImagesMachine.Event.PASTE, frames = { listOf(read(url)) }, pendingN = 1)
    }
    var gate by remember { mutableStateOf<SendPrep?>(null) }
    // The gates the user raises, and what a Re-verify does when its wait ends — only for the gate it was tapped on.
    val reverifyGate = remember { ReverifyGate() }
    /** The gate above was raised by the RETRY glyph, not the composer: its bypass re-asks the question. */
    var gatedRetry by remember { mutableStateOf(false) }
    /** The gated retry is a Think Harder: the effort survives the confirm (iOS ChatView.pendingRetryEffort). */
    var gatedThinkHarder by remember { mutableStateOf(false) }
    /** The composer's message the gate above was raised for: its bypass sends this, not a draft typed since (GatedSend). */
    var gatedSend by remember { mutableStateOf<GatedSend<ai.teemoon.app.imaging.ImageDecodeFrame.Decoded>?>(null) }
    /** The fix-it card up over the composer, or null. Its model is the key's; the message stays (draft or transcript). */
    var keyFix by remember { mutableStateOf<KeyFixModel?>(null) }
    // a retry from the error card or the search offer found no place: the same alert the composer shows
    LaunchedEffect(state.needsPlace) { if (state.needsPlace) { gatedRetry = true; gate = SendPrep.BLOCKED_NO_PROVIDER; vm.placeRequestShown() } }
    val dropFocus = LocalFocusManager.current
    LaunchedEffect(state.needsModel) { if (state.needsModel) { dropFocus.clearFocus(); gate = SendPrep.BLOCKED_NO_MODEL; vm.placeRequestShown() } }
    // Still checking at the settle timeout, the seal in hand: the still-checking question over the question just asked;
    // "send anyway" asks it again (near-send-gate-rule, iOS hardwareConfirmRequested).
    // A declined still-checking question comes back (reply-machine.json composerReturn): the question first, a blank line,
    // then whatever was typed since; every image kept — over the limit, the note shows and send waits.
    fun takeReturnedQuestion() {
        val q = vm.state.value.returnedQuestion ?: return
        val back = ai.teemoon.chat.ComposerReturn.afterReturn(q.text, q.images, prompt, picked, imageLimit) { it.image }
        prompt = back.text
        fire(ai.teemoon.app.imaging.ComposerImagesMachine.Event.QUESTION_RETURNED, returned = back.images)
        vm.returnedQuestionTaken()
    }
    LaunchedEffect(state.returnedQuestion) { takeReturnedQuestion() }
    // keyed on which ask it is too: one raised again inside its own answer leaves hardwareConfirmRequested true throughout, and
    // the answer has just closed the alert (1.2.2)
    LaunchedEffect(state.hardwareConfirmRequested, state.askSerial) { if (state.hardwareConfirmRequested) { gatedRetry = true; gatedThinkHarder = false; gate = SendPrep.CONFIRM_E2EE } }
    // the checks it waited for ended: the question goes with them (the message is back in the composer)
    LaunchedEffect(state.askEnded) { if (state.askEnded > 0 && gate == SendPrep.CONFIRM_E2EE && !state.hardwareConfirmRequested) { gate = null; gatedRetry = false } }
    val focus = LocalFocusManager.current
    // Weights still arriving for the equipped place — iOS's ChatView.arrival, which it passes to
    // prepareSend at BOTH call sites as `arrival != nil`. A fraction means a pull is in flight; no
    // fraction with needsDownload means the file is not on the device at all. Copy is data: the
    // alert below renders Arrival.alertMessage verbatim and composes nothing.
    val arrival: Arrival? = whereModel?.let { name ->
        when {
            whereProgress != null -> Arrival(name, whereProgress, Arrival.Kind.PHONE)
            whereNeedsDownload -> Arrival(name, null, Arrival.Kind.PHONE)
            else -> null
        }
    }
    // a confirm already given for this record and reason doesn't ask again (near-send-gate-rule)
    val sendPolicy = trust?.composerPolicy ?: TrustSendPolicy.ALLOW
    // the same for a question the composer's own tap raised, whose message never left the composer: nothing asks any more ([questionIsOver])
    LaunchedEffect(trust?.checkedClean) {
        if (trust?.signatureHeld != true && questionIsOver(gate, trust?.checkedClean == true, askUp = state.hardwareConfirmRequested)) { gate = null; gatedSend = null; gatedRetry = false; gatedThinkHarder = false }
    }

    // A held place's question takes over from any other, so a turn still waiting on one is declined first, its question kept: one tap
    // never answers two questions, and no turn is left waiting on a card that is gone.
    val heldAsks = trust?.alertTitle == ai.teemoon.confidential.SignatureHoldCopy.TITLE
    LaunchedEffect(heldAsks, state.hardwareConfirmRequested) {
        if (!heldAsks || !state.hardwareConfirmRequested) return@LaunchedEffect
        val kept = vm.reverifyHeldTurn()
        gatedRetry = kept != null
        // a fresh send's question goes back to the composer (the next frame takes it), and leaves from there
        if (kept != null) gatedThinkHarder = kept == ReasoningEffort.THINK_HARDER else gatedSend = null
    }

    // Every entry point that can start a generation consults the session's ONE send policy.
    // EVERY SEND THAT STARTS LATER THAN ITS TAP compares the two (SendTap): the refetch below, the image recheck, a re-verify and the
    // key card's save. What a tap was for is read here, by the kind of tap; the decisions are the holders', tested on the JVM.
    val draftTap = { vm.draftTap(prompt, picked) }
    val imageRecheck = remember(vm) { ImageRecheckGate() }
    val keyFixTap = remember(vm) { KeyFixTap() }
    /** The place whose key the card just stored: [hasKey] is the host's, read when the place or the route changes, and neither has. */
    var keySavedAt by remember { mutableStateOf<TapPlace?>(null) }
    fun hasKeyNow() = hasKey || keySavedAt.let { it != null && it == draftTap().place }
    // The gate would ask from a failed fetch (sendgate.json sendRefetchRule 0.9.1, iOS ChatView.presentSend (iOS v1.3.2)): ask near.ai
    // again first, then re-read the gate ONCE, from the session, not this composition's [sendPolicy] (after-112 B_nearai).
    val sendRefetch = remember(vm) { SendRefetchGate(reverifyScope, vm.sendRefetchPort()) }
    // the held retry (gatedRetry, its effort) is the ask's to answer: the re-read retires it and a re-run that still asks holds it again
    fun refetchFirst(prep: SendPrep, refetched: Boolean, tap: () -> SendTap, again: (TrustSendPolicy) -> Unit): Boolean =
        sendRefetch.first(prep, refetched, tap, retireHeldRetry = { gatedRetry = false; gatedThinkHarder = false }, again = again)
    fun attemptSend(refetched: Boolean = false, policy: TrustSendPolicy = sendPolicy) {
        // over the place's image limit nothing is sent and nothing dropped: the note says how many
        if (ai.teemoon.app.imaging.ComposerImages.overLimitNote(picked.size, imageLimit) != null) return
        // no model at all: asked for first, not whether it sees the photo (iOS prepareSend); the message and the photo stay
        if (picked.isNotEmpty() && hasProvider && hasKeyNow() && !hasModel) { focus.clearFocus(); gatedRetry = false; gate = SendPrep.BLOCKED_NO_MODEL; return }
        // images to a model that can't see them: the machine keeps them and raises the alert; nothing is cleared or sent
        val imageEvent = ai.teemoon.app.imaging.ComposerSend.event(picked.isNotEmpty(), cantSeeNow())
        // before the alert, a home model's own machine is asked once (iOS): a yes sends; a second refusal while
        // it is asked goes straight to the alert, never a loop. The composer machine is unchanged.
        if (imageEvent == ai.teemoon.app.imaging.ComposerImagesMachine.Event.SEND_BLIND && !imageRecheck.running) {
            imageRecheck.ask(pickScope, draftTap, vm::recheckImages) { sees -> if (sees) attemptSend(policy = vm.composerPolicy()) else fire(imageEvent) }
            return
        }
        imageEvent?.let { e -> fire(e); if (e == ai.teemoon.app.imaging.ComposerImagesMachine.Event.SEND_BLIND) return }
        // A message of images alone is not an empty prompt: every other gate still applies to it.
        val prep = SendPrep.prepare(prompt.ifBlank { if (picked.isNotEmpty()) "image" else prompt }, hasProvider = hasProvider, hasModel = hasModel, isDownloading = arrival != null,
            canHold = vm.mayHold && ai.teemoon.chat.HeldSendMachine.canHold(arrival, heldModelID, heldInstalled), trust = policy, hasKey = hasKeyNow())
        // A running phone download holds the question in the chat; it goes by itself when the file lands (the release below).
        if (prep == SendPrep.HOLD_UNTIL_DOWNLOADED) {
            if (heldModelID != null && vm.hold(prompt, heldModelID, picked)) {
                prompt = ""; picked = emptyList(); imageNote = null; focus.clearFocus()
                if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            }
            return
        }
        // No key saved → the fix-it panel over the composer (it replaces the "no api key" alert); the draft stays.
        if (prep == SendPrep.BLOCKED_NO_KEY) keyFixFor?.invoke(KeyFixModel.Kind.MISSING)?.let { keyFix = it; return }
        if (prep == SendPrep.BLOCKED_NO_MODEL) focus.clearFocus()
        if (refetchFirst(prep, refetched, draftTap) { attemptSend(refetched = true, policy = it) }) return
        // The field clears on send (ChatInputBar), and only for one the view model took: a send it refuses keeps the draft and its
        // photos (a second send while one waits out a stopped reply). The draft survives a gate so a cancelled send loses nothing.
        // ChatView.performGenerate: `isPromptFocused = false` after the send — the keyboard leaves and the reply has the screen
        // a fresh send retires any older question's kept retry (iOS): a later "send anyway" never resends it
        if (prep == SendPrep.READY) { gatedRetry = false; gatedSend = null; if (vm.send(prompt, images = picked)) { prompt = ""; picked = emptyList(); imageNote = null; focus.clearFocus(); if (hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.Confirm) } } else if (prep != SendPrep.BLOCKED_EMPTY_PROMPT) { gatedRetry = false; gatedSend = GatedSend(prompt, picked); gate = prep; reverifyGate.raised() }
    }
    /** "send anyway" on a composer send: the gated message (GatedSend), with its images; a draft typed since stays. */
    fun sendGated(downgradeAskShown: Boolean, askedKey: String?) {
        val m = GatedSend.orComposer(gatedSend, prompt, picked) ?: return
        gatedSend = null
        if (!vm.send(m.prompt, acceptedDegrade = true, downgradeAskShown = downgradeAskShown, images = m.images, askedKey = askedKey)) return
        prompt = m.promptAfter(prompt); picked = m.imagesAfter(picked); if (picked.isEmpty()) imageNote = null; focus.clearFocus()
    }

    /**
     * A RETRY IS AN ENTRY POINT. iOS gates it identically (ChatView.swift:799-802 calls
     * prepareSend on the retry path), and SendPrep's own doc comment says the message row
     * "must not be a hole that resends the whole thread into a compromised or unverified
     * enclave". It was exactly that hole here: retry called the view model straight through,
     * so with a hard integrity break the composer refused and the retry glyph did not.
     * `requirePrompt = false` — the question is already in the transcript; nothing else differs.
     */
    fun attemptRetry(refetched: Boolean = false, policy: TrustSendPolicy = sendPolicy) {
        // a phone-only question's retry takes its phone model's checks, not the active place's (vm.retryPrep)
        val prep = vm.retryPrep { SendPrep.prepare("", hasProvider = hasProvider, hasModel = hasModel, isDownloading = arrival != null, trust = policy, requirePrompt = false, hasKey = hasKeyNow()) }
        if (refetchFirst(prep, refetched, { vm.questionTap() }) { attemptRetry(refetched = true, policy = it) }) return
        gatedThinkHarder = false   // a retry the no-place gate catches (needsPlace) re-runs as a plain one
        if (prep == SendPrep.READY) vm.retryLastTurn() else { gatedRetry = true; gate = prep; reverifyGate.raised() }
    }
    /** Not while the key card asks the provider about a key either: the retry it was tapped for goes when that ends. */
    fun canThinkHarderNow(replyId: String) = keyFix?.checking != true && vm.canThinkHarder(replyId)
    /** Think Harder is a retry, gated identically (ChatView.thinkHarder → retry(from:effort:)). */
    fun attemptThinkHarder(replyId: String, refetched: Boolean = false, policy: TrustSendPolicy = sendPolicy) {
        if (!canThinkHarderNow(replyId)) return
        val prep = vm.retryPrep(vm.question(answeredBy = replyId)) { SendPrep.prepare("", hasProvider = hasProvider, hasModel = hasModel, isDownloading = arrival != null, trust = policy, requirePrompt = false, hasKey = hasKeyNow()) }
        if (refetchFirst(prep, refetched, { vm.questionTap(vm.question(answeredBy = replyId), thinkHarder = true) }) { attemptThinkHarder(replyId, refetched = true, policy = it) }) return
        gatedThinkHarder = true
        if (prep == SendPrep.READY) vm.thinkHarder(replyId) else { gatedRetry = true; gate = prep; reverifyGate.raised() }
    }
    // The held send's release. A held question goes by itself when its model's file lands — also after a relaunch,
    // and on opening the chat — through the ordinary retry and its gate (iOS ChatView.releaseHeldQuestion → retry(from:)).
    // The machine hands it out at most once, one release at a time and never beside a live turn in any chat (rule 4), and
    // only while the active place is the held phone model (rule 1, re-checked where the turn reads its provider). Keyed on
    // what can make it due: the active phone model, whether it is still arriving, and the app-wide revision (any chat's
    // hold, any turn's end, a download that ended a hold). Nothing here navigates: a release never moves the user.
    val heldRevision by vm.heldRevision.collectAsStateWithLifecycle()
    // F1: a still-checking ask lives only while its chat is on screen; leaving declines it
    androidx.compose.runtime.DisposableEffect(vm) { vm.chatOpened(); onDispose { vm.chatClosed() } }
    // ...and while something of the chat's own covers it, or the app is not in front, an ask can't be seen: declined untapped
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var resumed by remember { mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) }
    // the chat's own sheets, dialogs and menus (the ask's own alert is not one of them: it is what is being asked)
    // ...the chip menu, a bubble's copy menu, and any root alert but the ask's own (gate is set to CONFIRM_E2EE BY the ask)
    val coveredInChat = ChatCovered.of(resumed = true, sheetsOrDialogs = titleMenu || renamingChat || viewing != null || removing != null || offerImageDownload ||
        keyFix != null || state.imageRefusal != null || chipMenu, menusOpen = menusOpen, rootAlertUp = gate != null, askUp = state.hardwareConfirmRequested)
    val coveredInChatNow by androidx.compose.runtime.rememberUpdatedState(coveredInChat)
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        // reported to the view model HERE as well, not only by the effect below: in the background nothing recomposes, and an
        // ask from a deferred re-entry (the stop window) must still find the chat covered (Fable, info a)
        val observer = androidx.lifecycle.LifecycleEventObserver { _, _ ->
            resumed = lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
            vm.chatCovered(!resumed || coveredInChatNow)
        }
        lifecycleOwner.lifecycle.addObserver(observer); onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val covered = !resumed || coveredInChat
    LaunchedEffect(covered) { vm.chatCovered(covered) }
    LaunchedEffect(heldModelID, arrival == null, heldRevision, state.loaded) {
        if (!state.loaded) return@LaunchedEffect
        // rule 3: a download that stopped without a job change (its landed file deleted) ends its holds before anything is taken
        heldRecheck()
        // rule 3: a hold that ended with its download shows its question as not sent, with the ordinary retry
        vm.showEndedHold()
        // Nothing is taken while the model is still arriving (the image model's second download, same id): its turn would meet
        // the download gate below and the question would be eaten. The release asks the same "runs here" as the hold.
        val release = vm.takeHeldRelease(heldModelID, downloading = arrival != null, installed = heldInstalled) ?: return@LaunchedEffect
        val prep = SendPrep.prepare("", hasProvider = hasProvider, hasModel = hasModel, isDownloading = arrival != null, trust = sendPolicy, requirePrompt = false, hasKey = hasKeyNow())
        // The routing is the view model's (routeHeldRelease, tested): the download gate or no place keeps the hold; a trust
        // gate ENDS it (never sent by itself, the not-sent line) and asks as for any retry ("send anyway" retries the same question).
        vm.routeHeldRelease(release, prep)
    }
    // The saved key was refused at send (401/403 from the provider): the fix-it card, the message kept for its retry.
    // It is about that send alone: the next message, of any turn, takes the card down, and what that one ends in says whether it is still true (2026-12-27)
    LaunchedEffect(state.lastError, state.isTurnUnderWay) {
        if (state.isTurnUnderWay) { keyFix = null; return@LaunchedEffect }
        val e = state.lastError ?: return@LaunchedEffect
        // the server that said it is not the one chosen now: that one's key was refused by nobody (its model doesn't matter)
        val said = state.lastErrorPlace?.substringBeforeLast('\n')
        if (said != null && chosenPlace != null && said != chosenPlace.substringBeforeLast('\n')) return@LaunchedEffect
        val refused = keyFixFor?.invoke(KeyFixModel.Kind.REJECTED)?.takeIf {
            KeyFixModel.kind(failed = true, fromProvider = e.source is LlmError.Source.Provider, httpStatus = e.httpStatus, provider = it.provider, hasKey = true) == KeyFixModel.Kind.REJECTED
        }
        if (keyFix?.kind == KeyFixModel.Kind.REJECTED && keyFix?.provider?.id != refused?.provider?.id) keyFix = null
        if (keyFix == null) keyFix = refused
    }
    // the card's setup was removed, or moved to another address in its form: the card asks for a key of an address that is gone
    LaunchedEffect(keyFixFor) { if (keyFix?.let { keyFixStore?.stands(it.provider) } == false) keyFix = null }
    // the list's prefetch with the far jump's own (JumpPrefetch.kt): the end's rows composed ahead of the snap
    val jumpPrefetch = remember { JumpPrefetch() }
    val listState = rememberTranscriptListState(jumpPrefetch)

    // The follow contract (TranscriptFollow, docs/UIKIT_TRANSCRIPT.md constraint 2): phase A anchors the last user
    // message near the top and lets the reply grow into reserved slack — the offset does not move while the reply fits;
    // phase B pins the end, throttled to the 40 ms floor. A real drag away stops it for the turn; the next send re-arms it;
    // a reader who left is HELD at their offset through the hand-off.
    // Its clock is SystemClock.uptimeMillis: on Android the same CLOCK_MONOTONIC as System.nanoTime (to the ms, below the
    // 40 ms floor), and the clock Robolectric steps, so the JVM tests see the follow at the frames they step. On
    // System.nanoTime a test stepped 16 ms frames in ~0.3 ms of wall time: one pin per ~130 frames, and
    // JumpToLatestScreenTest's follow check failed about one run in six (fix/120-jump-follow-flake, 2026-12-01).
    val follow = remember { TranscriptFollow { SystemClock.uptimeMillis() / 1e3 } }
    // FollowGlide: the glide is a display-link write on iOS, OWNED by the transcript, not by the update that started it.
    // Here it runs in its own scope: the pin effect restarts on every chunk, and a glide launched inside it was cancelled
    // a few ms in, then the 40 ms floor held the next pin — each pin covered a tenth of the gap and the follow fell ~500dp
    // behind a 17 s stream (FollowContractTest, 2026-09-07). A burst more than 28pt behind retargets it; a smaller one
    // lets it finish; sub-8pt deltas snap when no glide is moving. Since the settle pin glides too, and a glide in
    // flight is never cut short and snapped (FollowStep, StreamJumpReplayTest).
    val glideScope = rememberCoroutineScope()
    var glide by remember { mutableStateOf<Job?>(null) }
    // The live follow's glide (FollowGlider): one scroll stepped a frame at a time; a retarget re-aims it in flight
    // instead of cancelling it and starting an animation that stands still for its first frame.
    val glider = remember { FollowGlider() }
    fun followGlide(deltaPx: Float) {
        if (glide?.isActive == true && glider.active) { glider.aim(deltaPx.toDouble(), FollowGlide.FOLLOW_GLIDE_DURATION); return }
        glide?.cancel()
        glider.aim(deltaPx.toDouble(), FollowGlide.FOLLOW_GLIDE_DURATION)
        glide = glideScope.launch {
            try {
                listState.scroll {
                    var prev: Long? = null
                    while (glider.active) {
                        val now = withFrameNanos { it }
                        val step = glider.step(prev?.let { (now - it) / 1e9 } ?: FollowGlider.FIRST_FRAME)
                        prev = now
                        if (step != 0.0) scrollBy(step.toFloat())
                    }
                }
            } finally { glider.stop() }
        }
    }
    var placeholderPx by remember { mutableStateOf(0) }
    var anchoredPrompt by remember { mutableStateOf(-1) }   // the user message phase A has anchored this turn (see pin)
    // The activity chip's clock: once a second while a turn is in flight (iOS `TimelineView(.periodic(by: 1))`), so
    // "thinking... 12s" ticks through a silent reasoning phase — a chunk-driven recomposition alone froze it.
    var chipClockMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.isStreaming) { while (state.isStreaming) { chipClockMs = System.currentTimeMillis(); delay(1_000) } }
    var followInterrupted by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { follow.onInterruptionChanged = { followInterrupted = it } }
    val userDriving by remember { derivedStateOf { listState.isScrollInProgress } }
    LaunchedEffect(state.isStreaming) { follow.update(generating = state.isStreaming); TranscriptTrace.event(if (state.isStreaming) "turn-start" else "turn-end") }
    // Drag tracking: the delegate callbacks, from the list's own scroll state.
    val density = LocalDensity.current
    // UIScrollViewDelegate's drag phases: the FINGER, not any scroll. `isScrollInProgress` is also true under the follow's own
    // glide, and a swipe during a glide then never registered as a drag; the list's interaction source says when a finger is
    // down, and the deceleration after it lifts still counts as the user's until the list stops.
    var fingerDown by remember { mutableStateOf(false) }
    var decelerating by remember { mutableStateOf(false) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { i ->
            when (i) {
                is DragInteraction.Start -> { fingerDown = true; decelerating = false }
                is DragInteraction.Stop, is DragInteraction.Cancel -> { fingerDown = false; decelerating = true }
            }
        }
    }
    LaunchedEffect(listState) {
        var wasDriving = false
        // The offset as a continuous pixel value: LazyListState only knows the first visible item and its offset, so the
        // displacement is carried across items by tracking one visible item and re-anchoring when it leaves. (index ×
        // 10 000 + offset was NOT continuous: a 30dp nudge across an item boundary read as a page and tripped the 50dp rule.)
        var trackIndex = -1; var trackBase = 0.0; var y = 0.0
        snapshotFlow { Triple(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, listState.isScrollInProgress) }.collect { (_, _, scrolling) ->
            val info = listState.layoutInfo
            val visible = info.visibleItemsInfo
            val tracked = visible.firstOrNull { it.index == trackIndex }
            if (tracked != null) y = trackBase - tracked.offset
            else visible.getOrNull(visible.size / 2)?.let { mid -> trackIndex = mid.index; trackBase = y + mid.offset }
            val last = visible.lastOrNull()
            // in dp, not px: the 50 pt interruption rule is a distance on the screen, and 50 px is a 19 dp nudge on a 2.6× phone
            val distanceFromEnd = if (last != null && last.index == info.totalItemsCount - 1) ((last.offset + last.size + info.afterContentPadding - info.viewportEndOffset) / density.density).toDouble().coerceAtLeast(0.0) else Double.MAX_VALUE
            if (!scrolling) decelerating = false
            val driving = fingerDown || decelerating
            val yDp = y / density.density
            if (driving && !wasDriving) follow.onDragBegan(yDp)
            follow.onScrolled(yDp, distanceFromEnd, driving)
            if (!driving && wasDriving) follow.onDragEnded()
            wasDriving = driving
            if (ScrollTraceEnabled.value) {
                // the [scrolltrace] line, in dp. contentH is what iOS reports as contentSize + contentInset.bottom: the end of the
                // scrollable range — the phase-A slack included, as the reserved inset is on iOS — while it is laid out, else
                // the viewport's edge (a lazy list has no content size to read; past = 0 until the end is on screen)
                val visibleH = (info.viewportEndOffset - info.viewportStartOffset) / density.density.toDouble()
                val endRow = visible.firstOrNull { it.index == info.totalItemsCount - 1 } ?: visible.firstOrNull { it.index == info.totalItemsCount - 2 }?.takeIf { placeholderPx == 0 }
                val contentH = if (endRow != null) yDp + (endRow.offset + endRow.size + info.afterContentPadding) / density.density else yDp + visibleH
                TranscriptTrace.geometry(yDp, contentH, visibleH, visible.size, state.isStreaming, follow.interrupted, fingerDown, follow.intent() is TranscriptViewport.PinToEnd,
                    listState.firstVisibleItemIndex, info.totalItemsCount, if (distanceFromEnd == Double.MAX_VALUE) -1.0 else distanceFromEnd)
            }
        }
    }
    // A thread opens on its newest message (TranscriptView: the thread CHANGE arms the settle window that lands a cold open at
    // the end; "settle and thread-open still snap"). The list state is this screen's own, so a fresh thread starts at 0.
    //
    // A WINDOW, NOT ONE SCROLL: a single scrollToItem lands against ESTIMATED row heights — the rows above the end have
    // not been measured yet — and as they measure the end moves while the list holds its index. A 60-turn thread opened
    // from the list after a turn elsewhere landed nine replies short (ChatJourneysTest, 2026-10-05). So for a second the
    // last row's bottom is re-pinned to the viewport's end on every layout, as iOS's settle window does; the reader's
    // first drag ends it.
    TraceWhile("chat:loading", !state.loaded)
    val landingWindow = LocalLandingWindow.current
    val listTopInRoot = remember { FloatArray(1) }
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(state.loaded, landing) {
        if (!state.loaded || state.messages.isEmpty()) return@LaunchedEffect
        val matched = landing?.let { to -> state.messages.indexOfFirst { it.id == to.messageID } } ?: -1
        if (landing != null && matched >= 0) {
            follow.onSearchLanding(); glide?.cancel()
            SearchLanding(listState, view, { listTopInRoot[0] }, SearchLanding.CONTEXT_ABOVE_DP * density.density)
                .landOn(matched, landing, keepFor = if (landingWindow) SearchLanding.KEEP_MS else 0)
            return@LaunchedEffect
        }
        listState.scrollToItem(state.messages.lastIndex)
        if (!landingWindow) return@LaunchedEffect   // a Paparazzi snapshot: the first landing only (LocalLandingWindow)
        // NavTrace: the window, and how many times it moved the transcript (each move is one a reader can see)
        val trace = NavTrace.begin("chat:landing"); var moves = 1L
        var dragged = false
        val watch = launch { listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) dragged = true } }
        val until = SystemClock.uptimeMillis() + 1_000L   // the follow's clock (above)
        while (!dragged && SystemClock.uptimeMillis() < until) {
            val info = listState.layoutInfo
            val endIndex = state.messages.lastIndex   // the last message row, never the slack spacer after it
            val last = info.visibleItemsInfo.firstOrNull { it.index == endIndex }
            if (last == null) { listState.scrollToItem(endIndex); moves++ }
            else {
                val delta = (last.offset + last.size + info.afterContentPadding - info.viewportEndOffset).toFloat()
                if (delta > 0.5f) { listState.scrollBy(delta); moves++ }
            }
            delay(50)
        }
        watch.cancel()
        NavTrace.count("chat.landing.moves", moves); NavTrace.end("chat:landing", trace)
    }
    // A reader at the end STAYS at the end when the room under the title shrinks from below: the keyboard rising (imePadding
    // takes its height off the screen's foot) or a taller composer. The list holds its first row, so without this the last
    // reply slid behind the composer and the character, which sit over the transcript's foot (seen on a Pixel:
    // the characters looked bigger than needed with the keyboard up; it was the last bubble under the character,
    // LastBubbleClearTest). The room's loss is scrolled back, frame by frame as the keyboard slides; a reader scrolled up
    // keeps their place, and a drag in progress is never fought.
    //
    // "At the end" is the last ROW's bottom inside the room, never !canScrollForward: the phase-A slack (placeholderPx) is a
    // spacer after that row, re-sized as the viewport changes, so with the keyboard down a reader at the end can still scroll
    // forward into it. Read as the list's end, the keyboard's close (the slack grew to 605 px) cleared "at the end" and the
    // SECOND open left the last reply behind the character (KeyboardReopenTest, 2026-12-03: 260 dp, close, 340 dp); and a
    // reader scrolled up, whose (room, atEnd) pair the scroll never changed, kept a stale "at the end" and was carried 360 px
    // down by the first open. The scroll is the room's loss, at most what the row now overflows the room by (the whole loss
    // when the row fell out of the laid-out set).
    //
    // Not for a keyboard that comes up for the rename sheet over the chat (49a9d250's tour, every font size once its end-gap
    // check let it reach the rename: the sheet's field kept its focus, but its keyboard was put away 36 ms after it showed, the
    // new name never reached the field and save never closed the sheet; without this scroll the same run renamed — a
    // device bisect, 2026-12-03). The chat under a sheet stays where it was, as iOS's does.
    val sheetOverChat by rememberUpdatedState(renamingChat)
    LaunchedEffect(listState) {
        var prev: Pair<Int, Boolean>? = null   // the room (the viewport less its bottom padding), and whether the last row's bottom was in it
        fun overflow(): Int? = listState.layoutInfo.let { i ->   // how far the last row's bottom is below the room's; null when it is not laid out
            i.visibleItemsInfo.firstOrNull { it.index == i.totalItemsCount - 2 }?.let { it.offset + it.size - (i.viewportEndOffset - i.afterContentPadding) }
        }
        snapshotFlow { listState.layoutInfo.let { it.viewportEndOffset - it.afterContentPadding - it.viewportStartOffset } to (overflow()?.let { it <= 1 } ?: false) }
            .collect { (room, atEnd) ->
                val p = prev
                prev = room to atEnd
                val over = overflow() ?: Int.MAX_VALUE   // a keyboard landing in one frame pushes the row past the laid-out set: the loss
                if (p != null && p.second && room < p.first && over > 0 && !listState.isScrollInProgress && !sheetOverChat) {
                    listState.scrollBy(minOf(p.first - room, over).toFloat())
                    prev = room to true
                }
            }
    }
    // A RETRY MOVES NOTHING (iOS CardRoomLeft): the failure card goes in the tap's frame, and the list, shorter by the card, clamped and
    // dropped the chat by its height. Its room stays under the question instead, from the composition that takes the card out.
    var roomPx by remember { mutableIntStateOf(0) }
    val cardRoom = remember { arrayOfNulls<CardRoom>(1) }
    val cardUp = remember { arrayOfNulls<Pair<Int, String>>(1) }
    val spacing = with(density) { (LocalLightStyle.current?.turnGap ?: 16.dp).roundToPx() }
    run {
        val at = state.messages.indexOfLast { it.role == "user" }
        val question = if (at >= 0) at to state.messages[at].text else null
        val card = state.lastError != null || state.error != null
        if (!card && question != null && cardUp[0] == question) androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation {
            val i = listState.layoutInfo
            val end = i.viewportEndOffset - i.afterContentPadding
            val most = end - i.viewportStartOffset - i.beforeContentPadding - with(density) { CardRoom.QUESTION_SHOWN_DP.dp.roundToPx() }
            val foot = i.visibleItemsInfo.firstOrNull { it.index == at }?.let { it.offset + it.size }
            val room = CardRoom(question, (foot?.let { end - it } ?: most).coerceIn(0, most.coerceAtLeast(0)), SystemClock.uptimeMillis())
            cardRoom[0] = room
            roomPx = room.slack(ink = spacing, seen = room.below, driven = false, spare = with(density) { CardRoom.SPARE_DP.dp.roundToPx() })
        }
        else if (cardRoom[0]?.let { it.question != question } == true) { cardRoom[0] = null; roomPx = 0 }   // a new question takes the place
        cardUp[0] = question.takeIf { card }
    }
    val currentTurn by rememberUpdatedState(state)
    LaunchedEffect(listState) {
        /** What is drawn under the question and how far the visible end is below its foot; null while the question is not laid out. */
        fun read(room: CardRoom): Pair<Int, Int>? = listState.layoutInfo.let { i ->
            val foot = i.visibleItemsInfo.firstOrNull { it.index == room.question.first }?.let { it.offset + it.size } ?: return null
            val slack = i.totalItemsCount - 1
            val tail = i.visibleItemsInfo.lastOrNull { it.index in room.question.first until slack } ?: return null
            // rows past the visible end are not laid out: it is filled
            (if (tail.index < slack - 1) Int.MAX_VALUE else tail.offset + tail.size - foot + spacing) to i.viewportEndOffset - i.afterContentPadding - foot
        }
        snapshotFlow { Triple(listState.layoutInfo, currentTurn.isTurnUnderWay, fingerDown || decelerating) }.collect { (_, underWay, driven) ->
            val room = cardRoom[0] ?: return@collect
            val (ink, seen) = read(room) ?: return@collect
            if (underWay && room.filled(ink, seen)) { cardRoom[0] = null; roomPx = 0; return@collect }
            roomPx = room.slack(ink, seen, driven || follow.interrupted, with(density) { CardRoom.SPARE_DP.dp.roundToPx() })
        }
    }
    // The turn has landed (or none came): what is left goes in one ride. A reader above it is not moved.
    LaunchedEffect(state.isTurnUnderWay, state.lastError != null, state.error != null, state.messages.lastOrNull()?.role) {
        val room = cardRoom[0]
        if (state.isTurnUnderWay || room == null) return@LaunchedEffect
        delay(CardRoom.GRACE_MS)
        do {
            while (fingerDown || decelerating) delay(50)
            if (cardRoom[0] !== room) return@LaunchedEffect
            val i = listState.layoutInfo
            // of the slack, what is on screen past the reserve; with no reserve the last row's foot comes to rest on the end, as the settle puts it
            val over = i.visibleItemsInfo.lastOrNull { it.index == i.totalItemsCount - 1 }?.let { i.viewportEndOffset - i.afterContentPadding - it.offset - placeholderPx + if (placeholderPx == 0) spacing else 0 } ?: 0
            var gone = 0f
            // raw, not a scroll of its own: that would put the keyboard away under someone already typing
            if (over > spacing) androidx.compose.animation.core.animate(0f, over.toFloat(), animationSpec = motion.disclosure()) { v, _ -> if (!fingerDown) { listState.dispatchRawDelta(gone - v); gone = v } }
        } while (fingerDown)
        if (cardRoom[0] === room) { cardRoom[0] = null; roomPx = 0 }
    }
    // iOS re-reads anchorGeometry() on every layout pass. The keyed effect below sees the reply's text change, not the
    // layout under it: the developer card that appears after the hand-off, a row inside it opening, the sources chip
    // landing. Each grows the ink below the prompt and must shrink the reserve, or the band it reserved stands under the
    // card as a screen of nothing (Pixel 10 Pro, developer mode, 2026-09-17). Only the reserve is re-read here; the pin
    // is the keyed effect's, once per key change, as before.
    val currentState by rememberUpdatedState(state)
    // A section the reader opens or closes by hand (DisclosureTap) unfolds below what they tapped: until its motion ends, its growth
    // is not followed to the end, and a reserve the closed section will need again is held from the tap on. Without that the list is
    // shorter than the screen for a frame, clamps, and the prompt slides down. Its clock is the section's own spec on the frame clock.
    val disclosing = remember { arrayOfNulls<Job>(1) }
    val drags = remember { IntArray(1) }   // the reader's own scrolls
    LaunchedEffect(listState) { listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) drags[0]++ } }
    val reserveFloor = remember { IntArray(1) }
    val disclosureTap = remember(listState, motion) { DisclosureTap { id, lost, section, opens ->
        val s = currentState
        if (s.isStreaming) return@DisclosureTap false   // the live follow owns those frames
        val opening = section.takeIf { opens }
        // closing gives back what opening scrolled, in the same frames, unless the reader or a turn has moved the chat since
        val here = drags[0] * 10_000 + s.messages.size
        val back = section?.takeIf { !opens && it.place == here }?.scrolled ?: 0f
        val before = section?.takeIf { !opens && it.place == here }?.reserve ?: 0
        if (opens && section != null) { section.scrolled = 0f; section.from = section.line?.first; section.reserve = placeholderPx; section.place = here }
        follow.onDisclosure(); glide?.cancel(); disclosing[0]?.cancel()
        reserveFloor[0] = if (lost > 0 && (id == null || id == s.messages.lastOrNull()?.id)) transcriptReserve(listState.layoutInfo, s.messages, false, placeholderPx, lost)
            else if (opening != null) placeholderPx else 0   // held while it opens: the scroll below has its room from the first frame
        // the question is out of sight behind a long section, and nothing can be measured from it: the reserve it had before
        reserveFloor[0] = maxOf(reserveFloor[0], before)
        if (reserveFloor[0] > placeholderPx) placeholderPx = reserveFloor[0]
        disclosing[0] = glideScope.launch {
            // The one motion that goes with the unfolding: each frame the list has scrolled the share of the way that is unfolded, so the
            // two end together (at once with animations off). How far is worked out once, from the whole section. A finger takes it over.
            val reveal = opening?.let { section -> launch { listState.scroll {
                var far = -1f; var gone = 0f
                while (true) {
                    withFrameNanos { }
                    val whole = section.whole; val line = section.line
                    if (whole <= 0 || line == null) continue
                    val i = listState.layoutInfo; val top = listTopInRoot[0] + i.beforeContentPadding
                    if (far < 0f) far = openingScroll(line.first, line.second, whole, top, top + i.viewportEndOffset - i.afterContentPadding)
                    val shown = section.shown
                    val by = far * (shown.toFloat() / whole).coerceAtMost(1f) - gone
                    if (by > 0f) { scrollBy(by); gone += by; section.scrolled = gone }
                    if (far == 0f || shown >= whole) break
                }
            } } } ?: section?.takeIf { back > 0f && it.whole > 0 }?.let { closed -> launch { listState.scroll {
                val whole = closed.whole; var gone = 0f; var line = closed.line?.first
                // the list's own end coming in may have moved it already: only the rest of the frame's share
                while (gone < back - 0.5f) {
                    withFrameNanos { }
                    val at = closed.line?.first
                    if (at != null && line != null) gone += (at - line).coerceAtLeast(0f)
                    val by = (back * (1f - closed.shown.toFloat() / whole).coerceIn(0f, 1f) - gone).coerceAtLeast(0f)
                    if (by > 0f) { scrollBy(-by); gone += by }
                    line = at?.plus(by)
                }
                withFrameNanos { }
                val off = closed.line?.first?.let { l -> closed.from?.let { l - it } } ?: 0f
                if (kotlin.math.abs(off) <= 2f) scrollBy(off)   // the frames' own rounding: a pixel each time it was opened
            } } }
            repeat(2) { withFrameNanos { } }
            unfoldCalmly(0f, 1f, motion.disclosure()) { }   // on the section's own clock
            repeat(3) { withFrameNanos { } }
            reveal?.cancel()
            reserveFloor[0] = 0
            currentState.let { if (!it.isStreaming) placeholderPx = transcriptReserve(listState.layoutInfo, it.messages, false, placeholderPx) }
        }
        true
    } }
    LaunchedEffect(Unit) {
        snapshotFlow { listState.layoutInfo.let { info -> Triple(info.visibleItemsInfo.map { Triple(it.index, it.offset, it.size) }, info.totalItemsCount, info.viewportEndOffset - info.viewportStartOffset) } }
            .distinctUntilChanged()
            .collect { val s = currentState; val next = transcriptReserve(listState.layoutInfo, s.messages, s.isStreaming, placeholderPx).coerceAtLeast(if (s.isStreaming) 0 else reserveFloor[0]); if (next != placeholderPx) placeholderPx = next }
    }
    // THE END INCLUDES THE DEBUG CARD, AND THE CARD GROWS AFTER THE TURN. The keyed pin below runs on the reply's text and the
    // turn's flags, and after the turn it re-lands for ~1 s and rests. The developer card is in the last row, under the reply,
    // and it changes height with no key changing: on near.ai the chat's title request is its own sealed round trip, and its row
    // lands at the card's foot seconds after the reply ended — past the settle, so the card's foot was left under the composer
    // (seen on a Pixel with near.ai and the debug card;
    // FollowDebugCardTest). A fake local model answers the title inside the settle, which is why it never showed there.
    // So: a reader AT THE END (the last row's bottom within the follow's 50 dp band on the layout before, as iOS counts
    // it) is put back on the true end when that row grows under the same room. Not while a reply streams (the pin and
    // its glide own those frames), not against a glide, a finger or a fling, not for a reader the follow let go (interrupted,
    // or HELD through the hand-off), and never for one scrolled up: their last row's bottom was not in the room.
    // And when the row SHRINKS (developer mode turned off after the turn) the list clamps to its own end, past the
    // row by its item gap and the slack: the reader at the end is put back on the row's bottom, as a chat that never had the card.
    LaunchedEffect(listState) {
        var prev: TranscriptEndGrowth.Frame? = null
        snapshotFlow {
            val i = listState.layoutInfo
            val room = i.viewportEndOffset - i.afterContentPadding
            i.visibleItemsInfo.firstOrNull { it.index == i.totalItemsCount - 2 }?.let { TranscriptEndGrowth.Frame(it.index, it.size, it.offset + it.size - room, room - i.viewportStartOffset) }
        }.collect { now ->
            val before = prev
            prev = now
            if (now == null || before == null) return@collect
            val free = cardRoom[0] == null && !currentState.isStreaming && glide?.isActive != true && !listState.isScrollInProgress && !fingerDown &&
                !follow.interrupted && follow.intent() !is TranscriptViewport.Hold
            // what the list holds after the last row (its item gap and the slack spacer): all a shrink may scroll back
            val trailing = listState.layoutInfo.let { i -> i.visibleItemsInfo.firstOrNull { it.index == i.totalItemsCount - 1 }?.let { slack ->
                i.visibleItemsInfo.firstOrNull { it.index == now.index }?.let { row -> slack.offset + slack.size - (row.offset + row.size) } } } ?: 0
            if (now.size > before.size && disclosing[0]?.isActive == true) return@collect   // the reader's own opening (DisclosureTap)
            val by = TranscriptEndGrowth.scrollBy(before, now, free, density.density.toDouble(), trailing)
            if (by != 0) { listState.scrollBy(by.toFloat()); prev = now.copy(overflow = now.overflow - by) }
        }
    }
    // Phase A slack: reserve below the last user message so the reply grows without moving the offset (TranscriptAnchorGeometry).
    // The error card is a key too: it is appended under the prompt at the turn's end (ConversationView.items), and with
    // no reply row left (settle drops the empty placeholder) the reserve is 0 and the settle pin lands on the card.
    LaunchedEffect(state.isStreaming, state.messages.size, state.messages.lastOrNull()?.text?.length, state.lastError != null) {
        if (state.messages.isEmpty()) return@LaunchedEffect
        val info = listState.layoutInfo
        val userIndex = state.messages.indexOfLast { it.role == "user" }
        val userItem = info.visibleItemsInfo.firstOrNull { it.index == userIndex }
        // SLACK IS MEASURED FROM INK, NEVER FROM "A TURN IS LIVE" (TRANSCRIPT_ANCHOR.md, "the reserve must survive the
        // hand-off"): gating it on the streaming flag collapses the band at exactly the seam — the scrollable end falls
        // by the placeholder and the clamp shoves the anchored prompt back down the screen by that much, the hand-off
        // jump rebuilt out of the fix for it, invisible to every overscroll gate because offset and content move
        // together. Ink (the streaming reply, then the persisted row of the same height) is continuous across the seam
        // by construction. What keeps this from being the blank band is the CAP, not a flag: it cannot exceed the band
        // under the prompt, sits directly under drawn ink, and the reader is anchored at the top of it. It is re-sized
        // on the next send. (2026-09-09: 2bs's collapse at turn end was that jump — 575px on the anchor test.)
        placeholderPx = transcriptReserve(info, state.messages, state.isStreaming, placeholderPx)
        // One pin per key change while streaming; after the turn a followed reader gets the 1 s settle (TranscriptViewport:
        // PinToEnd(IMMEDIATE)) re-landed a few times across the hand-off's re-measures, and a reader who left is HELD.
        suspend fun pin(mode: PinMode) {
            // Phase A: the prompt near the top, set ONCE per turn. The reserve keeps the offset stable by construction (the
            // reply eats the placeholder), so nothing needs re-pinning per chunk — and re-pinning per chunk fought the
            // finger: a swipe was snapped back within 12 ms, before the 50dp interruption could latch (traced 2026-09-09,
            // intr=0 through a whole turn). Through the hand-off the reserve is still there, so the anchor holds untouched.
            //
            // The anchor GLIDES, as on iOS: there phase A is the pin to an end that includes the reserved slack, and a live
            // turn's pin over 8pt is a FollowGlide (0.12 s linear) — so the prompt travels up to the top. scrollToItem
            // teleported it: "when you submit a message, shouldn't the entire screen scroll up? it seems abrupt" (Pixel,
            // 2026-10-04). In the glide scope, so the next chunk's restart of this effect does not cancel it; a prompt not
            // laid out (the reader was far up the thread) still snaps, because there is no offset to glide by.
            if (placeholderPx > 0 && userIndex >= 0) {
                if (anchoredPrompt != userIndex) {
                    anchoredPrompt = userIndex
                    val prompt = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == userIndex }
                    val travel = prompt?.offset?.toFloat() ?: 0f
                    glide?.cancel()
                    if (prompt != null && mode == PinMode.THROTTLED && FollowGlide.shouldStart(travel / density.density.toDouble(), mode))
                        glide = glideScope.launch { listState.animateScrollBy(travel, if (FollowGlide.isJump(travel / density.density.toDouble())) motion.jump() else motion.follow()) }
                    else listState.scrollToItem(userIndex)
                }
                return
            }
            // phase B: the end. A wrap grows the content ~22pt, and snapping there is the "one line at a time" generation
            // scroll: wrap-sized deltas on the live stream glide over 0.12 s linear (FollowGlide).
            val info2 = listState.layoutInfo
            // THE END IS THE LAST ROW, NEVER THE SLACK SPACER BEHIND IT. Pinning to the list's last item landed the settle pin
            // on the phase-A spacer after a turn — a viewport full of nothing, the reader held inside a blank band (the
            // contract's NEVER BLANK, paid for again here on 2026-09-08: both chat captures came back empty).
            val endIndex = info2.totalItemsCount - 2
            if (endIndex < 0) return
            val last = info2.visibleItemsInfo.firstOrNull { it.index == endIndex }
            if (last == null) { glide?.cancel(); listState.scrollToItem(endIndex); return }   // bring the last row in; the next pass aligns its bottom
            val deltaPx = (last.offset + last.size + info2.afterContentPadding - info2.viewportEndOffset).toFloat()
            if (deltaPx <= 0f) return
            val deltaDp = deltaPx / density.density.toDouble()
            // FollowStep: a glide in flight is never cut short and snapped, and the hand-off's settle glides too
            when (FollowStep.of(deltaDp, mode, glideInFlight = glide?.isActive == true)) {
                FollowStep.Kind.NONE -> Unit   // let the one in flight finish
                FollowStep.Kind.SNAP -> { glide?.cancel(); listState.scrollBy(deltaPx) }
                FollowStep.Kind.GLIDE -> followGlide(deltaPx)
                FollowStep.Kind.JUMP_GLIDE -> { glide?.cancel(); glide = glideScope.launch { listState.animateScrollBy(deltaPx, motion.jump()) } }
            }
        }
        var passes = 0
        while (true) {
            when (val intent = follow.intent()) {
                is TranscriptViewport.Hold -> return@LaunchedEffect         // a reader who left is not moved by the hand-off
                is TranscriptViewport.PinToEnd -> if (follow.mayPin(intent.mode)) pin(intent.mode)
                TranscriptViewport.Free -> return@LaunchedEffect
            }
            if (state.isStreaming || ++passes >= 5) return@LaunchedEffect   // streaming: the next chunk restarts this; settled: a few re-lands, then rest
            delay(200)
        }
    }

    // Jump to the latest message (JumpToLatest.kt): the button shows past one screen from the end and hides back at it.
    // The distance is the last MESSAGE row's bottom below the visible end, never the slack spacer's.
    val jump = remember { JumpToLatestState() }
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo }.collect { info ->
            val last = info.visibleItemsInfo.firstOrNull { it.index == currentState.messages.lastIndex }
            // the last row below the fold and not laid out: far (a lazy list cannot measure what it has not composed)
            val dist = if (last != null) ((last.offset + last.size + info.afterContentPadding - info.viewportEndOffset) / density.density).toDouble().coerceAtLeast(0.0) else Double.MAX_VALUE
            jump.onGeometry(dist, (info.viewportEndOffset - info.viewportStartOffset) / density.density.toDouble(), hasRows = currentState.messages.isNotEmpty())
        }
    }
    // The tap: ONE animated scroll to where the follow holds the end, so a reply still streaming is followed again from
    // its next chunk (arriving within 50dp of the end clears the interruption, TranscriptFollow.onScrolled). Two ends:
    //  - phase A (a reserve below the reply, placeholderPx > 0): the end of the scrollable range, where the reserve puts
    //    the prompt at the top and the reply grows into the band below it — the follow's own anchor. Landing the reply's
    //    bottom on the composer instead left the reserve below the fold and the reply grew out of sight
    //    (JumpToLatestScreenTest: its end 104dp under the panel).
    //  - otherwise: the last row's bottom on the composer's edge, without knowing that row's height: the target is the
    //    slack spacer after it (always the list's last item), its top one item gap below the visible end. Aiming at the
    //    last row itself put its TOP at the top.
    // In the glide scope: the pin effect restarts on every chunk and would cancel it.
    //
    // A FAR jump snaps first, as iOS's does: to one screen above that same target with no animation, and glides only the
    // last screen. Animated the whole way, the list composed and measured every row on the way down in the glide's
    // frames — on the Pixel 10 Pro (2026-11-29, JumpFromTopTest: 40 turns with photos, tables, code and markdown, from the
    // top) the jump drew ~5 frames in 700 ms, each 230-380 ms, a visible stepping. "Far" is judged before anything moves,
    // from what is laid out: the end more than 1.5 screens below the visible end, the rows not yet laid out counted at
    // the visible rows' mean height. Under that, or when the estimate is wrong short, it glides from where it is — a snap
    // must never move the reader backwards.
    //
    // The button stays down from the tap until this glide ends or is cancelled (JumpToLatestState.onTap's token): the
    // glide's own frames read "far" and brought it back mid-jump (the same Pixel clip).
    /**
     * Where the snap puts the list, from the rows' measured heights: the row at the viewport's top and how far it is scrolled, so the
     * slack spacer (item [spacer]) lands [spacerTop] px below the viewport's start — where scrollToItem(spacer, target - viewport)
     * put it. The rows from the end up are composed ahead (JumpPrefetch) until they span that much. Null when a row cannot be
     * measured ahead, or the walk reaches a row on screen (then the jump is not far): the snap measures back from the spacer.
     */
    suspend fun snapPlace(spacer: Int, lastShown: Int, spacerTop: Int, spacing: Int, meanRow: Int): Pair<Int, Int>? {
        if (!jumpPrefetch.available) return null
        // ask once a frame is under way (the tap's reaction keeps them coming): asked between frames, with none scheduled,
        // Compose's scheduler reads the time as idle and composes a row whole, however long it takes; with a frame due, it
        // pauses a row's composition at the frame's deadline and goes on after it (the Pixel: the first, heaviest row took
        // 50-73 ms in one piece, the ones after it were split)
        androidx.compose.runtime.withFrameNanos { }
        // the rows the estimate says it takes, asked for at once (a short row can share a frame's idle time with the next), then waited on in turn
        val guess = (spacerTop / meanRow.coerceAtLeast(1)) + 2
        for (i in spacer - 1 downTo maxOf(lastShown + 1, spacer - 1 - guess)) jumpPrefetch.request(i)
        var span = 0L
        for (i in spacer - 1 downTo lastShown + 1) {
            span += (jumpPrefetch.measure(i) ?: return null) + spacing
            if (span >= spacerTop) return i to (span - spacerTop).toInt()
        }
        return null
    }

    fun jumpToLatest() {
        JumpTimeline.events.clear(); JumpTimeline.mark("tap")
        val token = jump.onTap()
        TranscriptTrace.event("jump-tap")
        glide?.cancel()
        glide = glideScope.launch {
            try {
                val end = currentState.messages.lastIndex
                if (end < 0) return@launch
                val info0 = listState.layoutInfo
                val lastItem = info0.totalItemsCount - 1
                val target = if (placeholderPx > 0) placeholderPx else -(info0.viewportEndOffset - info0.afterContentPadding + info0.mainAxisItemSpacing)
                val viewport = info0.viewportEndOffset - info0.viewportStartOffset
                val seen = info0.visibleItemsInfo
                val lastSeen = seen.lastOrNull()
                var snapped = false
                if (lastSeen != null && lastSeen.index < lastItem && viewport > 0) {
                    val mean = seen.sumOf { it.size } / seen.size + info0.mainAxisItemSpacing
                    val ahead = (lastSeen.offset + lastSeen.size - info0.viewportEndOffset).toLong() + mean.toLong() * (lastItem - 1 - lastSeen.index)
                    if (ahead > viewport * 3L / 2) {
                        // The snap's rows composed first, one per idle slot (JumpPrefetch): from the last row up until their
                        // measured heights reach the snap's place, then the snap names the row that tops it. Measuring back from
                        // the spacer instead composed both screens in the snap's frame (the Pixel: 260-313 ms on the UI thread).
                        // at most ~0.6 s of composing ahead: past it, the snap measures back from the end as before
                        val place = kotlinx.coroutines.withTimeoutOrNull(600) { snapPlace(lastItem, lastSeen.index, viewport - target, info0.mainAxisItemSpacing, mean) }
                        TranscriptTrace.event("jump-composed"); JumpTimeline.mark("composed")
                        if (place != null) listState.scrollToItem(place.first, place.second)
                        else listState.scrollToItem(lastItem, target - viewport)
                        TranscriptTrace.event("jump-snap"); JumpTimeline.mark("snap")
                        snapped = true
                    }
                }
                // After a snap the target is exactly one viewport below — the snap laid the list out backwards from the
                // target, so the distance is measured, not estimated: ONE glide of that distance, FollowGlide's jump
                // (0.4 s smoothstep). animateScrollToItem here searched for a target it had not laid out in sequential
                // spring animations, each ending in a sub-pixel tail: on the Pixel (2026-11-29) the last screen arrived in
                // three glides with ~120-140 ms of stillness between them, with no row changing height (the trace's
                // fromEnd fell exactly as the offset rose) and no follow pin in between.
                if (snapped) listState.animateScrollBy(viewport.toFloat(), motion.jump())
                else if (placeholderPx > 0) { listState.animateScrollToItem(lastItem, placeholderPx); return@launch }
                else listState.animateScrollToItem(lastItem, target)
                if (placeholderPx > 0) return@launch
                val info = listState.layoutInfo
                val last = info.visibleItemsInfo.firstOrNull { it.index == end } ?: return@launch
                val d = (last.offset + last.size + info.afterContentPadding - info.viewportEndOffset).toFloat()
                if (kotlin.math.abs(d) > 0.5f) listState.scrollBy(d)   // a rounding remainder, snapped
            } finally { jumpPrefetch.release(); jump.onJumpEnded(token) }
        }.also { it.invokeOnCompletion { TranscriptTrace.event("jump-end") } }
    }


    // The keyboard goes away as on iOS: a tap outside the field, or a scroll of the transcript (keyboardDismissMode = .interactive).
    LaunchedEffect(listState.isScrollInProgress) { if (listState.isScrollInProgress) focus.clearFocus() }
    // The title block's height and the composer inset's, measured, never assumed — one-line titles and the two-line
    // e2ee header are different heights.
    val chromePin = screenshotSeam(LocalTranscriptChrome.current)   // null in a release build
    var titleHeightPx by remember { mutableStateOf(chromePin?.title ?: 0) }
    var insetPx by remember { mutableStateOf(chromePin?.inset ?: 0) }
    var titleBottomRootPx by remember { mutableStateOf(0) }
    var panelTopRootPx by remember { mutableStateOf(0) }
    // the composer edge v2 (B; ComposerEdgeBlur.kt): blur, a solid fade with high-contrast text
    val edgeMode = rememberEdgeMode()
    // how far the transcript runs through the screen's bottom edge (the navigation bar), read in the layout phase: with the keyboard up the view ends at it
    val navInsets = WindowInsets.navigationBars; val imeInsets = WindowInsets.ime
    // and up through the status bar (fix/120-title-band-top: iOS 26's soft edge blurs the chat through the status bar's strip)
    val statusInsets = WindowInsets.statusBars
    val extendTopPx: () -> Int = remember(edgeMode, density, statusInsets) { if (edgeMode == EdgeMode.BLUR) ({ statusInsets.getTop(density) }) else ({ 0 }) }
    val extendPx: () -> Int = remember(edgeMode, density, navInsets, imeInsets) { if (edgeMode == EdgeMode.BLUR) ({ (navInsets.getBottom(density) - imeInsets.getBottom(density)).coerceAtLeast(0) }) else ({ 0 }) }
    // the title bar's divider: only while the transcript has content scrolled up under it
    // the theme's mascot (ThemeDecor.kt, MascotPlacement): its size here, and whether the band leaves room for it. The band
    // is the window less the bars (never the keyboard), the title block and the composer without the mascot's strip.
    // The jump character (JumpCharacter.kt, the character axis) stands where the mascot did; a character with mascot slots IS
    // the mascot: one composable, so a mascot never sits over a jump button.
    val chatTheme = LocalThemeAxes.current   // its id and character: the saved theme's while the row previews colours
    // A re-theme keeps the end where it is (as iOS's row picker 1cac9c86): hovering a theme with another face
    // (teemoon's system font, the animals' M PLUS Rounded) reflows every row, and the list, which holds its FIRST row, moved
    // the end by the reflow — the last reply slid 48 dp down behind the character (ThemeRowTest.aFontChangeKeepsTheEndWhereItIs).
    // A list at its end before the re-theme (the last row's bottom on the room's) is put back at its end after it, through
    // the layouts that follow for a moment (a face's glyphs can land a pass later); a reader scrolled up is not moved, and a
    // drag is never fought.
    //
    // A TURN of the phone is the same reflow (2026-12-06, RotationJourneysTest#rotatingWithTheKeyboardUpHoldsTheKeyboardAndThePlace,
    // red 4 of 4 on the AVD: keyboard up, landscape and back, and the last line came back 242 px lower, under the composer).
    // MainActivity takes the rotation itself (configChanges), so this list state lives through it and sees its WIDTH change:
    // every row reflows below the first row the list holds, the room shrinks to nothing in landscape (the keyboard-room
    // collector above scrolls that loss on) and grows back in portrait, which nothing gave back. A list at its end when the
    // width changes is held at its end as a re-theme's is, and every hold runs on while the room is still moving (the
    // keyboard re-lays itself out for the new orientation over the frames after the turn), until it has been still for
    // [END_HOLD_MS]. RotationKeepsTheEndTest (JVM) holds the mechanism.
    val shownThemeId by rememberUpdatedState(chatTheme.id)
    LaunchedEffect(listState) {
        var theme: ThemeId? = null; var width = -1; var room = Int.MIN_VALUE; var atEnd = false; var holdUntil = 0L
        snapshotFlow { listState.layoutInfo }.collect { i ->
            val last = i.visibleItemsInfo.firstOrNull { it.index == i.totalItemsCount - 2 }
            val over = last?.let { it.offset + it.size - (i.viewportEndOffset - i.afterContentPadding) }
            val now = android.os.SystemClock.uptimeMillis()
            val w = i.viewportSize.width; val r = i.viewportEndOffset - i.afterContentPadding - i.viewportStartOffset
            if (atEnd && ((theme != null && shownThemeId != theme) || (width >= 0 && w != width))) holdUntil = now + END_HOLD_MS
            else if (now < holdUntil && r != room) holdUntil = now + END_HOLD_MS
            // a room of nothing given back, however late the keyboard settles after the turn: the list had clamped to its own end, past
            // the last row by its gap, and stayed there, 16 dp off through the turn back (TurnKeepsTheComposerTest)
            else if (atEnd && room <= 0 && room != Int.MIN_VALUE && r > 0) holdUntil = now + END_HOLD_MS
            theme = shownThemeId; width = w; room = r
            if (now < holdUntil && over != null && kotlin.math.abs(over) > 1 && !listState.isScrollInProgress) { listState.scrollBy(over.toFloat()); return@collect }
            // a room of nothing (the AVD's landscape keyboard leaves the transcript none: the composer right under the title)
            // lays out no last row and says nothing of where the reader is: "at the end" is kept for the turn back
            if (now >= holdUntil && !(over == null && r <= 0)) atEnd = over != null && kotlin.math.abs(over) <= 1
        }
    }
    val decorAllowed = themeDecorAllowed()
    val character = chatTheme.character?.takeIf { decorAllowed }
    // one size in every state (JumpCharacterGeometry.natural): the empty chat's and the chat's, keyboard down and up
    val mascotSize = character?.let { JumpCharacterGeometry.natural(it) }
    val characterState = remember { JumpCharacterState() }
    // rest when idle (JumpCharacterRest; iOS): the transcript's scroll (the reader's or the follow's) and a reply
    // starting, streaming or ending wake the character. A wake while it moves writes no observed State, so a scroll's
    // per-frame wakes recompose nothing.
    LaunchedEffect(characterState, listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }.collect { characterState.wake() }
    }
    LaunchedEffect(state.isStreaming) { characterState.wake() }
    if (state.isStreaming) SideEffect { characterState.wake() }
    // the composer's height without the strip, measured (the strip in force is [appliedReserve], set as it is composed)
    var insetBasePx by remember { mutableStateOf(chromePin?.inset ?: 0) }
    val appliedReserve = remember { intArrayOf(0) }
    // read only with a mascot: the insets (the keyboard's every frame) and the measured heights recompose nothing otherwise
    val bandDp = if (mascotSize == null) 0f else run {
        val windowDp = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.toFloat()
        // never the keyboard: the keyboard opening or closing never changes the character's size
        val barsDp = with(density) { (WindowInsets.statusBars.getTop(this) + WindowInsets.navigationBars.getBottom(this)).toDp().value }
        windowDp - barsDp - with(density) { (titleHeightPx + insetBasePx).toDp().value }
    }
    // the jump character never hides when the band is short (it is the jump and the theme switch): it shrinks
    // its seat (theme data): a creature peeks from behind the composer, an object stands whole on it
    val seat = character?.seat ?: CharacterSeat.STAND
    // and its own depth (theme data): the animals the kit's 0.78, teemoon's moon a moonrise (ThemeCharacter.peek)
    val peek = character?.peek ?: MascotPlacement.PEEK
    val fittedMascot = mascotSize?.let { JumpCharacterGeometry.fit(it, bandDp, seat, peek) }
    // nothing eases: the first send no longer changes the size (one size everywhere; before, it eased empty → chat),
    // so the fit is what is drawn
    val shownMascot = fittedMascot
    // where the theme row (ThemeRow.kt) sits: the panel and its corner, as laid out; the app's chat only, never a miniature
    val rowAnchor = LocalThemeSwitcher.current?.anchor?.takeIf { LocalCharacterIdles.current && character != null }
    val panelRadiusPx = with(density) { drawnShape().panelRadius.toPx() }
    val mascotReserve = shownMascot?.let { JumpCharacterGeometry.visible(it, seat, peek) } ?: 0.dp
    appliedReserve[0] = with(density) { mascotReserve.roundToPx() }
    // The list's padding: the title block and the composer inset, measured. The bottom runs on through the screen's edge ([extendPx]), read
    // where the list measures, so the keyboard's frames re-measure and never recompose.
    val sideMargin = if (sidebarToggle != null) DuoLayout.COLUMN_EDGE else LocalLightStyle.current?.transcriptMargin ?: 16.dp
    val listTop = with(density) { titleHeightPx.toDp() } + 8.dp
    val listBottom = with(density) { insetPx.toDp() } + ComposerEdge.LIST_GAP
    val listPadding = remember(sideMargin, readingGutter, listTop, listBottom, extendPx, extendTopPx, density) { EdgeListPadding(sideMargin + readingGutter, sideMargin + readingGutter, listTop, listBottom, { with(density) { extendTopPx().toDp() } }) { with(density) { extendPx().toDp() } } }
    // The panel is glass (85% fill) in the blur mode. A peeker's hidden part is not drawn under it (peekAboveEdge, ComposerEdgeBlur.kt;
    // The panel hides the character as it hides the transcript).
    // and opaque in the wide layout, where the card slides over a transcript that stands still: its frost is drawn with the transcript
    val panelMode = if (!FrameCostArms.opaquePanel && edgeMode == EdgeMode.BLUR && sidebarToggle == null) EdgeMode.BLUR else EdgeMode.SOLID
    // only the default dark panel is glass: the Lift light panel is an opaque surface over the character
    val clipsPeek = panelMode == EdgeMode.BLUR && character != null && seat == CharacterSeat.PEEK && LocalLightStyle.current == null
    // the default dark panel is iOS's glass as drawn (ComposerGlass): the plain ground under it, ComposerGlass.fill at 85% over that
    val glassPanel = panelMode == EdgeMode.BLUR && LocalLightStyle.current == null
    // no transcript host (the empty chat, the thread being read): the ground alone stands under the panel, over the dots
    val hosted = state.loaded && !(state.messages.isEmpty() && state.lastError == null && state.error == null && state.notice == null)
    val panelGround = TeemoonColors.background
    CompositionLocalProvider(LocalEdgeMode provides panelMode, LocalPanelGlass provides glassPanel) {
    Box(Modifier.fillMaxSize().background(TeemoonColors.background).themePattern().statusBarsPadding().navigationBarsPadding().imePadding()
        .pointerInput(Unit) { detectTapGestures(onTap = { focus.clearFocus() }) }) {
        // The empty transcript: today's moon, and nothing else (ConversationView). Not before the thread is read — the
        // moon flashing over a thread that is about to fill is not a state iOS has (SwiftData reads synchronously).
        // the colour crossfade over the transcript only, as iOS's (ThemeCrossfadeBox): the title bar and the composer re-colour at once
        ThemeCrossfadeBox(Modifier.fillMaxSize()) {
        if (!state.loaded) Unit
        else if (state.messages.isEmpty() && state.lastError == null && state.error == null && state.notice == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            // Nothing set up, or the phone model still arriving: the first-run card in the moon's place
            if (firstRun != null && firstRunShown) firstRun() else MoonGlyph(modifier = Modifier.clearOfThemeArt().testTag("chat.moon")) }
        else
        ComposerEdgeHost(edgeMode, EdgeGeometry(titleHeightPx = { titleHeightPx }, belowPanelTopPx = { (insetPx - appliedReserve[0] - with(density) { ComposerEdge.BLOCK_TOP.roundToPx() }).coerceAtLeast(0) },
            panelFrost = if (glassPanel) ({ with(density) { PanelFrost(16.dp.toPx(), 8.dp.toPx(), panelRadiusPx) } }) else null),
            extendPx = extendPx, ground = TeemoonColors.background, extendTopPx = extendTopPx) {
        // the row's stable inputs (TranscriptRow): one holder for the screen's actions, the image actions, the slot keys
        val rowActions = remember { TranscriptRowActions() }
        SideEffect { rowActions.retry = { attemptRetry() }; rowActions.retryQuestion = { id -> vm.retryQuestion(id) }; rowActions.removeQuestion = { id -> removing = id }; rowActions.copyMenu = { open -> menusOpen = (menusOpen + if (open) 1 else -1).coerceAtLeast(0) }; rowActions.thinkHarder = { id -> attemptThinkHarder(id) }; rowActions.canThinkHarder = { id -> canThinkHarderNow(id) }; rowActions.view = { images, i -> viewing = images to i } }
        val imageActions = remember(onCopyImage, onSaveImage, onShareImage, hapticsEnabled) { ImageActions(onCopyImage, onSaveImage, onShareImage, haptics = hapticsEnabled,
            menu = { open -> menusOpen = (menusOpen + if (open) 1 else -1).coerceAtLeast(0) }) }
        val slotKeys = remember { HashMap<String, String>() }
        // the error whose card has faded in: scrolled away and back, the card is there, as every other (AppearFade)
        val errorArrived = remember { arrayOfNulls<ai.teemoon.inference.LlmError>(1) }
        // one breath a turn: the chip moves from the empty reply to the reply's foot, and breathes on
        val breathSince = remember(state.turnStartedAtMs) { SystemClock.uptimeMillis() }
        val activity = ActivityState.of(state.isExecutingTools, state.sources.size, state.waitingOn, thinkingHarder = state.superseding.isActive, gateWaiting = state.waitingForVerification, busy = state.providerBusy,
            loadLine = if (state.turnOnDevice) EngineLoadObserver.shared.line(state.turnStartedAtMs, chipClockMs) else null)
        val chipSaysThinking = activity == ActivityState.Thinking
        val chip: @Composable () -> Unit = { ActivityChip(activity, state.turnStartedAtMs?.let { (chipClockMs - it) / 1000.0 }, breathSince = breathSince) }
        // keys, reply numbers and fresh starts: once per change of the messages (TranscriptRows)
        val rows = remember(state.messages, uiState.messages, state.superseding, singleTurn) { TranscriptRows.of(state.messages, uiState.messages, state.superseding, singleTurn, slotKeys) }
        // ThinkFoldAnchor: a reasoning block folding wholly above the reader takes its height off the row's scroll offset
        // in the same measure pass, so the answer under the reader stays put. The reader's first pixel is the list's top plus
        // its top content padding (the title block's height), in root px.
        val thinkFold = remember(listState) { ThinkFold { id, blockBottom, lost ->
            val index = currentState.messages.indexOfFirst { it.id == id }
            val info = listState.layoutInfo
            ThinkFoldAnchor.offsetAfterFold(rowIsFirstVisible = index >= 0 && listState.firstVisibleItemIndex == index, firstVisibleOffset = listState.firstVisibleItemScrollOffset,
                blockBottom = blockBottom, viewportTop = listTopInRoot[0] + info.beforeContentPadding, lostPx = lost)?.let { offset ->
                val following = glide?.isActive == true
                listState.requestScrollToItem(index, offset)
                // the request ends a follow glide in flight: once the fold is laid out, the glide goes on from where it left the list
                if (following) glideScope.launch {
                    withFrameNanos { }
                    val i = listState.layoutInfo
                    val last = i.visibleItemsInfo.firstOrNull { it.index == i.totalItemsCount - 2 } ?: return@launch
                    val d = (last.offset + last.size + i.afterContentPadding - i.viewportEndOffset).toFloat()
                    if (d > 0f && follow.intent() is TranscriptViewport.PinToEnd) followGlide(d)
                }
            }
        } }
        CompositionLocalProvider(LocalThinkFold provides thinkFold, LocalDisclosureTap provides disclosureTap) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().onGloballyPositioned { listTopInRoot[0] = it.positionInRoot().y }
                .semantics { testTagsAsResourceId = true }.testTag(SearchLanding.TRANSCRIPT_TAG),   // XCUIApplication.transcript
            // The title block and the composer inset are measured and become the list's content padding: at rest the
            // transcript sits between them, and what scrolls past either edge goes under its solid ground.
            // light (Lift) reads at 22dp margins and 24dp between turns; dark keeps 16 / 16
            contentPadding = listPadding,
            verticalArrangement = Arrangement.spacedBy(LocalLightStyle.current?.turnGap ?: 16.dp),   // a user bubble adds 20dp more below itself (iOS: 36pt to the reply)
        ) {
            // ONE ROW READS ITS OWN MESSAGE (the send glide, 2026-12-07): every row is keyed by its message and reads only the values
            // it draws, never the screen's whole state. The row lambda captured `state`, so each streamed partial recomposed EVERY
            // row on screen — the earlier replies' markdown, their menus, their sentinels — and the stub arm of SendGlideJankTest
            // (no trust work at all) went 0.3% → 22% janky frames over five sends on the Pixel at 120 Hz, p50 7 → 15 ms, as the
            // screen filled with earlier turns. A partial now recomposes the streaming row alone (StreamRowCompositionsTest).
            val lastUserIndex = rows.lastUserIndex
            val lastIndex = state.messages.lastIndex
            // the error card has its question's retry, the chat's last (vm.retryTarget), and is a failed turn's one block (ErrorCard). A line with
            // no card (state.error alone) leaves the retry under the question; a not-sent one has its own
            val retryTargetId = vm.retryTarget()?.id
            // M1: phone-only questions not held and not running, each with its note and "retry on <model>" (read on the revision)
            val notSent = heldRevision.let { vm.notSent() }
            // phone replies no cloud request carries: "kept on this phone" under each (read on the revision, as above)
            val keptOnPhone = heldRevision.let { vm.keptOnPhone() }
            itemsIndexed(state.messages, key = { i, _ -> rows.keys[i] }, contentType = { _, m -> m.role }) { index, m ->
                TranscriptRow(m, rowActions, vm, onCopy, imageActions, motion,
                    freshStart = index in rows.freshStarts, developerMode = developerMode,
                    lastQuestion = index == lastUserIndex,
                    userRetry = m.id == retryTargetId && state.lastError == null && state.error != null && !state.isTurnUnderWay,
                    notSent = m.id in notSent && !state.isTurnUnderWay,
                    keptOnPhone = m.id in keptOnPhone,
                    swapActive = state.superseding.isActive, dimmed = state.superseding.isDimmed(m.id),
                    // the turn's live values reach the streaming row only: a finished row never reads them
                    live = if (m.streaming) RowLive(state.isExecutingTools, state.awaitingModel, state.turnOnDevice, state.turnStartedAtMs, chipClockMs, chip, chipSaysThinking, state.isReplyFinished) else null,
                    offersThinkHarder = index == lastIndex && !state.isTurnUnderWay && !m.streaming,
                    // a cut-off reply's retry is the ordinary retry: drawn only when one would act (none while the key is unreadable)
                    // a stopped phone-only question that is "not sent" has its own retry under it
                    offersMarkerRetry = index == lastIndex && !state.isTurnUnderWay && retryTargetId != null && !(m.marker == ai.teemoon.chat.ReplyMarker.STOPPED.rawValue && retryTargetId in notSent),
                    failedInCard = index == lastIndex && state.lastError != null,
                    divider = exposureDivider?.takeIf { m.id == it.afterId },
                    debug = if (developerMode && index == lastIndex && !m.streaming && state.lastError == null) state.lastRequestDebugInfo to state.titleRequestFor(m.id) else null,
                    offer = state.offers[m.id]?.takeIf { TranscriptItemsPolicy.showsOffer(webSearchState.searchConfigured, offered = true) })
            }
            // ConversationView.items: the error card is the last item, under the transcript it belongs to.
            state.lastError?.let { err ->
                item(key = "error") {
                    // about the model that answered, so only while its place is the chosen one; a search service's own 400 is not about it
                    val toolLikely400 = err.httpStatus == 400 && err.source is LlmError.Source.Provider && groundingAttached && state.lastErrorPlace == chosenPlace
                    // a key that is wrong or missing is refused again: the key card asks for one and sends then. A 403 can be about the model alone
                    val keyCardAsks = err.httpStatus == 401 && keyFix?.kind == KeyFixModel.Kind.REJECTED
                    val arrives = errorArrived[0] !== err
                    SideEffect { errorArrived[0] = err }
                    AppearFade(err, "chat.errorCard", appearOnFirst = arrives) { ErrorCard(it, consoleRecovery(it), onDisableWebSearch = if (toolLikely400) onDisableWebSearchAndRetry else null, onCopy = onCopy,
                        onRetry = if (retryTargetId != null && !state.isTurnUnderWay && !keyCardAsks) ({ rowActions.retry() }) else null, retryLabel = retryTargetId?.let(vm::retryLabel) ?: "retry") }
                }
            } ?: state.error?.let { item(key = "error") { Panel {
                // the card's key refused at another place is a state of the question, not an error
                if (it == ChatViewModel.SEARCH_RETRY_NOT_SENT) Text(it, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel)
                else Text("error: $it", Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = TeemoonColors.red) } } }
            // a line with no retry on any row: what it is about went back to the composer (ChatUiState.notice). Its "retry" is
            // a control: the composer's own send of what is in the composer now, through every gate (attemptSend)
                ?: state.notice?.let { n -> item(key = "error") { Panel {
                    val lead = n.removeSuffix("retry")
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("error: $lead", style = MaterialTheme.typography.bodySmall, color = TeemoonColors.red, modifier = Modifier.weight(1f, fill = false))
                        // where the question was meant to go: its phone model, on the phone route (vm.retryNotice) — never the
                        // active place. That model not usable: the control is off, with its reason
                        val blocked = vm.noticeRetryBlocked()
                        if (lead != n) Text("retry", style = MaterialTheme.typography.bodySmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                            color = if (blocked == null) TeemoonColors.tint else TeemoonColors.secondaryLabel,
                            modifier = Modifier.clickable(enabled = blocked == null) {
                                if (vm.retryNotice(prompt, picked)) { prompt = ""; picked = emptyList(); imageNote = null; focus.clearFocus() }
                            }.semantics { contentDescription = blocked ?: "retry" }.testTag("chat.noticeRetry"))
                    }
                    vm.noticeRetryBlocked()?.takeIf { it != "nothing to retry" }?.let { why ->
                        Text(why, Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp).testTag("chat.noticeRetryBlocked"),
                            style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel)
                    }
                } } }
            // The reserved slack under the anchored prompt (phase A). Capped by the geometry; never a blank band the reader is held inside.
            // (tagged so the end-gap checks can tell the reserved room from the list's end: SmokeTourTest, EndInsetTest)
            item(key = "slack") { Spacer(Modifier.height(with(LocalDensity.current) { maxOf(placeholderPx, roomPx).toDp() }).testTag("chat.slack")) }
        }
        }   // LocalThinkFold
        }   // ComposerEdgeHost
        }   // ThemeCrossfadeBox


        // The bottom edge (docs/ANDROID_NATIVE.md, "Transcript edges"): solid ground from the panel down and on both sides
        // of it, and a short fade above it that is whole at the panel's top. iOS frosts both edges; a dim with no blur
        // under it left the text readable beside the panel and under the title (2026-09-08, again 2026-11-13).
        if (onRename != null) Box(Modifier.align(Alignment.TopCenter).padding(top = 44.dp)) {
            RowsMenu(titleMenu, { titleMenu = false }, chatTitleMenu(onRename = { renamingChat = true }), tag = "chat.titleMenu")
        }
        // Its ground starts at the PANEL's top, not the block's: the character's strip above the panel has no ground of its
        // own, so the transcript runs on behind the character and fades at the composer's top edge, as on iOS (as was
        // reported: Android showed a fade line above the character where iOS correctly fades at the
        // composer). At rest the list's content padding still keeps the last row above the character.
        if (edgeMode == EdgeMode.SOLID) BottomEdge(insetPx - with(density) { mascotReserve.roundToPx() }, marginDim = if (systemReducesTransparency()) 1.0 else ChatGlassFade.SOLID_MARGIN_DIM, Modifier.align(Alignment.BottomCenter).fillMaxWidth())

        // The title block, over the transcript: list.bullet / title + the trust caption / gear. The caption is the chip's own copy (§9.5).
        // E2EETitleBlock: the locality glyph, the thread's title (or "chat"), the chevron, and the trust caption as the
        // subtitle — the chip's own copy (§9.5). ONE button: the whole block opens the trust ladder, in every state
        // (the chevron is "the tap-affordance for the attestation sheet"); the where sheet is the chip's, below.
        // The title bar: Material's default — solid, the page's own black,
        // no hairline and no tint on scroll; its ground reaches 8 dp below the round buttons, so scrolled text goes under
        // cleanly instead of running into them. Light (Lift) keeps the solid band: its round buttons float on it with their
        // shadows (the title has no capsule), and no reply text shows inside it (ChatEdgesLightTest; round 2b's mock faded the band's foot, which let
        // the transcript show through its lower half once scrolled).
        Column(Modifier.align(Alignment.TopCenter).slides(LocalChatSlide.current).fillMaxWidth().testTag("chat.titleBar").then(if (edgeMode == EdgeMode.BLUR) Modifier else Modifier.background(TeemoonColors.background).themePattern().titleRunOut(TeemoonColors.background))
            // the wide layout's band: DuoLayout.BAR tall, the sidebar's header the same, items centred on its line
            .padding(bottom = if (sidebarToggle != null) 0.dp else TITLE_GROUND_BELOW_BUTTONS)
            .onGloballyPositioned { check(chromePin == null || chromePin.title == it.size.height) { "LocalTranscriptChrome pins the title block at ${chromePin?.title} px; it measures ${it.size.height}" }; titleHeightPx = it.size.height; titleBottomRootPx = (it.positionInRoot().y + it.size.height).toInt(); onEdges?.invoke(titleBottomRootPx, panelTopRootPx) }) {
        NavBar(modifier = if (sidebarToggle != null) Modifier.height(DuoLayout.BAR).testTag("chat.band") else Modifier,
            title = title, wordArtTitle = true,
            // AttestationState.captionColor: secondary unless degraded (orange); a hard block or mismatch reads red.
            // Verified is NOT green here — the chip carries the word, the caption is quiet.
            subtitle = trust?.chip?.label,
            subtitleColor = when (trust?.chip?.tone) { TrustTone.ADVISORY -> TeemoonColors.orange; TrustTone.FAILED -> TeemoonColors.red; else -> TeemoonColors.secondaryLabel },
            // lockView: iphone on device, lock.laptopcomputer self-hosted, otherwise the (verifying) lock — one glyph, never two.
            // The near.ai incident does not colour it (the incident notice is informational and shouldn't
            // turn it orange; the attestation lock and the title lock have the same colour): the lock is the trust page hero's colour.
            titleLeading = when (whereLocality) {
                WhereLocality.PHONE -> ({ LocalityGlyph(WhereLocality.PHONE, tint = TeemoonColors.label, sizeDp = 16.dp) })
                WhereLocality.HOME -> ({ LaptopLockGlyph(TeemoonColors.label, sizeDp = 18.dp) })
                WhereLocality.CLOUD -> {
                    // a user re-verify's fetch in flight: every attested lock breathes as verifying (TitleLockBreath)
                    if (trust != null && TitleLockBreath.of(trust.chip.tone, trust.reverifying, trust.chip.sealed)) ({ VerifyingLock(verifying = true, hero = trust.heroTone) })
                    else when (trust?.chip?.tone) {
                        TrustTone.OK, TrustTone.VERIFYING -> ({ VerifyingLock(verifying = trust.chip.tone == TrustTone.VERIFYING, hero = trust.heroTone) })
                        TrustTone.FAILED -> ({ Icon(Icons.Filled.Lock, null, tint = TitleLockTint.of(TrustTone.FAILED, trust.heroTone, TeemoonColors.palette)!!, modifier = Modifier.size(16.dp)) })
                        // sealed but the hardware not confirmed: the closed lock, in orange (trust-caption-sealed); else lock.open.fill
                        TrustTone.ADVISORY -> if (trust.chip.sealed) ({ Icon(Icons.Filled.Lock, null, tint = TitleLockTint.advisoryLock(TeemoonColors.palette), modifier = Modifier.size(16.dp).testTag("title.lock")) })
                            else ({ Box(Modifier.testTag("title.lockOpen")) { LockGlyph(open = true, tint = TeemoonColors.label, sizeDp = 16.dp) } })
                        // a plain chat (nothing to attest, Kimi K3) draws no lock, an incident or not
                        else -> null
                    }
                }
                null -> null
            },
            titleChevron = true, onTitle = onOpenTrust, onTitleLong = onRename?.let { { titleMenu = true } },
            // the title and its caption in one pill: the buttons' glass with the ground at 85% over it, the solid ground where the screen draws no glass (TitlePill)
            titlePill = edgeMode,
            // wide: the toggle is the band's leading edge — the sidebar header's while the list shows, here while it
            // is folded, with compose beside it (the sidebar's compose went with the list); settings is this bar's trailing item
            // in both states, on the band's line. A phone keeps its ≡.
            leading = {
                if (sidebarToggle == null) CircleButton(Icons.AutoMirrored.Filled.List, "chats", onBack)
                else if (sidebarToggle.folded) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircleButton(sidebarToggle.glyph, sidebarToggle.label, sidebarToggle.onToggle, Modifier.testTag("chat.sidebarToggle"))
                    sidebarToggle.onNew?.let { CircleButton(SidebarGlyphs.compose, SidebarGlyphs.NEW_CHAT, it, Modifier.testTag("chat.compose")) }
                }
            },
            trailing = { onOpenSettings?.let { CircleButton(Icons.Filled.Settings, "settings", it, Modifier.testTag("chat.settings")) } },
        )

        }

        gate?.let { prep ->
            when (prep) {
                // ONE WAY IN, and it is the same one the chip offers — no "open
                // settings" button, which is the route this redesign demotes. It
                // deep-links into Where rather than dropping the user on a list
                // that is empty by definition.
                //
                // PHONE, COMPUTER, CLOUD — the app's one ordering for the three
                // tiers. The order is an argument, not a list: it runs
                // cheapest-and-most-private first. The phone needs no key and no
                // other machine; a computer needs a machine but still no account;
                // the cloud needs both a key and trusting someone else with the
                // text. Android said "pick a place in settings first." with an ok
                // button, which taught neither the order nor the way in.
                SendPrep.BLOCKED_NO_PROVIDER -> AlertFor(chooseWhereAlert(onOpenWhere?.let { open -> { gate = null; open() } }, { gate = null }))
                // The weights are still on their way. Arrival owns the sentence (copy is data); the draft stays
                // in the field so the question can be sent the moment the file lands.
                // "no api key". Straight to the key field of THIS setup — not the
                // settings root, not the places list two taps away.
                //
                // Blocked HERE rather than at the wire: an unauthenticated request
                // surfaces as an authentication failure, which is a worse place to
                // learn it and gives the user nothing to act on.
                SendPrep.BLOCKED_NO_KEY -> AlertFor(AlertSpec(
                    "no api key",
                    "${wherePlace?.lowercase() ?: "this provider"} needs an api key, and none is saved on this phone. " +
                        "add one under setups, then send again.",
                    listOfNotNull(
                        (onAddKey ?: onOpenWhere)?.let { open -> "add a key" to { gate = null; open() } },
                        "cancel" to { gate = null },
                    ),
                    onDismiss = { gate = null }))
                // "still downloading". Restarting is offered HERE and not only in
                // the Where sheet: an interrupted download is discovered at the
                // moment of sending, and making the user navigate away to fix it
                // is a detour through a screen that would tell them the same thing.
                //
                // RESTART IS NOT WIRED YET. iOS shows it when the download has no
                // fraction — stalled rather than progressing — and calling it needs
                // a downloader handle this screen does not have; threading one
                // through MainActivity is its own change. The button is
                // deliberately absent rather than present and dead.
                SendPrep.BLOCKED_DOWNLOADING -> arrival?.let { a ->
                    AlertFor(stillDownloadingAlert(a, onOpenWhere?.let { open -> { gate = null; open() } }, { gate = null }))
                } ?: run { gate = null }
                // A held send is no alert — attemptSend holds the question in the chat (HeldSendMachine).
                SendPrep.HOLD_UNTIL_DOWNLOADED -> run { gate = null }
                // no alert either: the place's own list, to pick from or type into
                SendPrep.BLOCKED_NO_MODEL -> LaunchedEffect(Unit) { gate = null; gatedRetry = false; (onChooseModel ?: onOpenWhere)?.invoke() }
                // HARD integrity break: no bypass — re-verify or don't send. The send option appears ONLY for soft degrades
                // (E2EESendChoice.choices). "don't send" is a named row, not only a tap outside: it closes the question,
                // keeps the draft and sends nothing (iOS).
                SendPrep.CONFIRM_E2EE, SendPrep.BLOCKED_E2EE -> if (trust != null) {
                    val pendingAsk = state.hardwareConfirmRequested
                    // read live: a hard verdict that lands while the question is up turns it into the hard choices (iOS)
                    val blockedNow = trust.composerPolicy == TrustSendPolicy.BLOCK
                    val asking = asksStillChecking(pendingAsk, trust.composerPolicy, trust.sendPending)
                    // WHICH ask is drawn now (1.1.1 audit cut review item 1): the tier can flip while another ask is open, and the
                    // alert redraws live, so the flag comes from the ask this composition draws, never from when the alert was raised.
                    // Only the tier-downgrade ask's "send anyway" is the downgrade consent (SealedModels.accept).
                    val downgradeAskShown = downgradeAskOnScreen(askingStillChecking = asking, askIsTierDowngrade = trust.askIsTierDowngrade)
                    // the settle timeout's question: the hardware kind is the only one that holds a send (1.1.2)
                    val ask = if (asking) E2EEAsk.make(hardFailure = false, pendingAsk = state.pendingAskKind,
                        softButSealed = true, cause = null) else E2EEAsk(trust.alertTitle, trust.alertMessage, trust.sendChoices, trust.alertLead)
                    // The record and reason this ask shows, read when its words appear; "send anyway" answers that one only. Words and key are one
                    // snapshot's: when the check ends under the question both change, and a tap on the old words is no answer to the new
                    val shownKey = remember(gate, pendingAsk, ask) { trust.askKey }
                    SendAskAlert(ask, actionFor = { choice ->
                        // any answer but a send takes an unused "send" on a held place back
                        fun no() = vm.revokeSignatureRelease()
                        when (choice) {
                            // iOS retryE2EEAndGenerate (5638261c): a held turn is
                            // declined first, so a re-verify never leaves it live — a fresh send's question goes back to the
                            // composer, a retry or think harder stays pending. After the re-verify the alert comes back (blocked,
                            // or still asking) and its "send anyway" resends what was kept; a clean state runs it.
                            E2EESendChoice.RetryVerification -> choice.label to {
                                no()
                                gate = null
                                val wasHard = vm.reverifyTappedOnABlock(drawnBlocked = blockedNow)
                                if (pendingAsk) {
                                    val kept = vm.reverifyHeldTurn()
                                    gatedRetry = kept != null
                                    if (kept != null) gatedThinkHarder = kept == ReasoningEffort.THINK_HARDER
                                    // a fresh send's question went back to the composer: that is what a later "send anyway" sends
                                    // (now, not a frame later: the tap below is for the composer with it)
                                    else { gatedSend = null; takeReturnedQuestion() }
                                }
                                val captured = vm.reverifyCapture()
                                val resend = gatedRetry; val harder = gatedThinkHarder
                                val tap = { if (resend) vm.questionTap(thinkHarder = harder) else draftTap() }
                                val ticket = reverifyGate.tapped(tap())
                                onRetryVerification()
                                reverifyScope.launch {
                                    when (reverifyGate.then(vm.afterReverify(wasHard, captured), ticket, tap(), gatedRetry = resend, onScreen = resumed)) {
                                        ReverifyGate.Then.SHOW_BLOCKED -> gate = SendPrep.BLOCKED_E2EE
                                        ReverifyGate.Then.SHOW_ASK -> gate = SendPrep.CONFIRM_E2EE
                                        ReverifyGate.Then.RESEND_RETRY -> vm.retryLastTurn(effort = if (harder) ReasoningEffort.THINK_HARDER else ReasoningEffort.CHAT_DEFAULT)
                                        // the gate as the wait left it: this closure's own policy is the one that raised the alert
                                        ReverifyGate.Then.SEND_COMPOSER -> attemptSend(policy = vm.composerPolicy())
                                        ReverifyGate.Then.NOTHING -> Unit
                                    }
                                }
                            }
                            // "send anyway" is the user accepting THIS degrade: the view model may honour a CONFIRM that
                            // is still a CONFIRM after prepareTurn settles, never a BLOCK. A gated RETRY re-asks the
                            // question (iOS generateBypassing's pendingRetryMessage) — sending the empty composer did nothing.
                            is E2EESendChoice.SendAnyway -> if (prep == SendPrep.CONFIRM_E2EE && !blockedNow) choice.label to {
                                gate = null
                                // the still-checking question is answered on the turn that is waiting for it (the kit's confirm)
                                if (pendingAsk) vm.answerStillChecking(sendIt = true, askedKey = shownKey)
                                else if (gatedRetry) vm.retryLastTurn(acceptedDegrade = true, downgradeAskShown = downgradeAskShown, effort = if (gatedThinkHarder) ReasoningEffort.THINK_HARDER else ReasoningEffort.CHAT_DEFAULT, askedKey = shownKey) else sendGated(downgradeAskShown, shownKey)
                            } else null
                            // "don't send" to the still-checking question is the kit's decline: the waiting reply ends stopped
                            E2EESendChoice.DontSend -> choice.label to { no(); gate = null; gatedSend = null; if (pendingAsk) vm.answerStillChecking(sendIt = false) }
                            // the seal holds; the send asks once per record and reason (the view model remembers it)
                            E2EESendChoice.SendSealedUnconfirmed -> if (prep == SendPrep.CONFIRM_E2EE && !blockedNow) choice.label to {
                                gate = null
                                if (pendingAsk) vm.answerStillChecking(sendIt = true, askedKey = shownKey)
                                else {
                                    // a re-shown or composer still-checking alert: this answer covers the pending ask too
                                    vm.confirmStillChecking(shownKey)
                                    if (gatedRetry) vm.retryLastTurn(acceptedDegrade = true, downgradeAskShown = downgradeAskShown, effort = if (gatedThinkHarder) ReasoningEffort.THINK_HARDER else ReasoningEffort.CHAT_DEFAULT, askedKey = shownKey) else sendGated(downgradeAskShown, shownKey)
                                }
                            } else null
                            E2EESendChoice.Wait -> choice.label to { no(); gate = null; gatedSend = null; if (pendingAsk) vm.answerStillChecking(sendIt = false) else vm.hardwareConfirmShown() }
                            // near.ai rejected the key (1.1.2): the setup's key form, the draft kept. No form to open, no row.
                            E2EESendChoice.FixKey -> onFixKey?.let { open -> choice.label to { no(); gate = null; gatedSend = null; open() } }
                            // a held place, its new check passed: this one turn goes, read by every gate as any other is
                            E2EESendChoice.SignatureSend -> choice.label to {
                                gate = null
                                vm.sendAfterSignatureCheck(asks = { gate == SendPrep.CONFIRM_E2EE || gate == SendPrep.BLOCKED_E2EE }) {
                                    if (!gatedRetry) attemptSend(refetched = true, policy = vm.composerPolicy())
                                    else if (gatedThinkHarder) vm.retryLastTurn(effort = ReasoningEffort.THINK_HARDER)
                                    else attemptRetry(refetched = true, policy = vm.composerPolicy())
                                }
                            }
                            E2EESendChoice.SignatureDontSend -> choice.label to { no(); gate = null; gatedSend = null }
                            // the card stays and says it is checking
                            E2EESendChoice.SignatureCheckAgain -> choice.label to { vm.checkSignatureHoldAgain() }
                            E2EESendChoice.SignatureChangeModel -> onOpenWhere?.let { open -> choice.label to { gate = null; gatedSend = null; open() } }
                        }
                    },
                    // a question not sent is not kept for a later one: the draft stays in the composer, the gate forgets it
                    onDismiss = { vm.revokeSignatureRelease(); gate = null; gatedSend = null; if (pendingAsk) vm.answerStillChecking(sendIt = false) else vm.hardwareConfirmShown() })
                }
                else -> gate = null
            }
        }

        // The composer block: one panel (ChatInputBar).
        val composerTraceId = remember { java.util.UUID.randomUUID().hashCode() }
        // the character sits on the panel's top edge at the right, in the strip the composer block reserves for it (the
        // Column's top padding): a stander whole, drawn after the block (in front); a peeker drawn before it, its part below
        // the edge covered by the opaque panel
        // The composer block with the character it carries: the drawing, then the touch target (above the edge, over the
        // drawing's visible part), both placed from the block's own top, so neither waits a frame for a measured inset (a
        // snapshot drew the moon at the screen's foot before the inset was measured) and both ride with the composer.
        // The composer is the phone's card in the wide layout too, list and panel or not (the one row it had left the
        // message too little room and hid the web button), on the message column's edges rather than a fixed 16, and it slides with the
        // list's; the character's trailing edge is the column's (no extra MascotPlacement.END in the wide layout)
        val wide = sidebarToggle != null
        val composerSide = if (wide) sideMargin else 16.dp
        val characterEnd = if (wide) sideMargin else 16.dp + MascotPlacement.END
        Box(Modifier.align(Alignment.BottomCenter).slides(LocalChatSlide.current, column = true).fillMaxWidth().padding(horizontal = readingGutter)) {
        val characterArt: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {
            if (shownMascot != null) JumpCharacterArt(chatTheme, shownMascot, jumpAvailable = jump.visible, state = characterState,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = ComposerEdge.BLOCK_TOP, end = characterEnd))
        }
        // the glass panel with no transcript host under it: the ground stands under the panel's shape (the host's backdrop's, without a transcript to frost)
        if (glassPanel && !hosted) Box(Modifier.matchParentSize().padding(start = composerSide, end = composerSide, top = ComposerEdge.BLOCK_TOP + mascotReserve, bottom = 8.dp)
            .clip(ContinuousCornerShape(with(density) { panelRadiusPx.toDp() })).background(panelGround))
        // a peeker: beneath the composer block, which covers its lower part
        if (seat == CharacterSeat.PEEK) {
            if (clipsPeek) Box(Modifier.matchParentSize().peekAboveEdge { with(density) { ComposerEdge.BLOCK_TOP.toPx() } + appliedReserve[0] }.testTag("chat.peekClip")) { characterArt() }
            else characterArt()
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .onGloballyPositioned { check(chromePin == null || chromePin.inset == it.size.height) { "LocalTranscriptChrome pins the composer inset at ${chromePin?.inset} px; it measures ${it.size.height}" }; insetPx = it.size.height; insetBasePx = it.size.height - appliedReserve[0]; ComposerTrace.geometry(composerTraceId, it.positionInRoot().y, it.size.height, picked.size) }
            .padding(start = composerSide, end = composerSide,
                top = ComposerEdge.BLOCK_TOP + mascotReserve, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Above the composer, F2's / F1's fix-it card (never under the first-run card) and the held-send line.
            keyFix?.let { fix ->
                // FirstRunCard.keyPanelShows: in a thread, or with no first-run card up — never stacked under the card
                if ((state.messages.isNotEmpty() || !firstRunShown) && keyFixStore != null)
                    KeyFixCard(fix, keyFixStore, hapticsEnabled = hapticsEnabled,
                        onSaveTapped = { keyFixTap.tapped(if (fix.kind == KeyFixModel.Kind.MISSING) draftTap() else vm.questionTap(), card = fix.provider) },
                        onSaved = {
                            keyFix = null
                            val missing = fix.kind == KeyFixModel.Kind.MISSING
                            val now = if (missing) draftTap() else vm.questionTap()
                            keySavedAt = now.place?.takeIf { it.id == fix.provider.id }
                            if (keyFixTap.saved(now)) { if (missing) attemptSend(policy = vm.composerPolicy()) else attemptRetry(policy = vm.composerPolicy()) }
                        },
                        onSomethingElse = { keyFix = null; onOpenWhere?.invoke() },
                        onClose = { keyFix = null },
                        onOpenKeyPage = onOpenKeyPage)
            }
            // read against the app-wide revision here, so the line follows a hold that changed in another chat or a download
            heldRevision.let { vm.heldLine(whereProgress, heldModelID) }?.let { line -> HeldSendLine(line, sending = vm.heldReleasing()) }
            // One panel (COMPOSER_PANEL.md (iOS v1.3.2)): the where chip and the web chip are its bottom row's, beside "+"
            // and send; no first-run line above it: "choose where" is the prompt.
            var chipLanded by remember { mutableStateOf(false) }
            val whereChip: @Composable (Boolean) -> Unit = { iconOnly -> Box {
                WhereChip(model = whereModel, place = wherePlace, locality = whereLocality, onClick = onOpenWhere?.let { { fire(ai.teemoon.app.imaging.ComposerImagesMachine.Event.TAP_WHERE_CHIP) } }, modifier = Modifier.testTag("chat.whereChip").then(if (whereAnchor != null) Modifier.onGloballyPositioned { whereAnchor.bounds = it.boundsInRoot() } else Modifier), progress = whereProgress, progressLabel = whereProgressLabel, needsDownload = whereNeedsDownload,
                    onLongClick = if (onModelInfo != null) ({ chipMenu = true }) else null, iconOnly = iconOnly, drawsPlace = !wide, cutsMiddle = wide, onLanded = { chipLanded = it },
                    // a Think Harder turn shows the level it sent, then the pick again (only where a level shows at all)
                    level = shownChipLevel(whereLevel, state.thinkHarderLevel))
                // Two items deliberately (iOS: a lone entry renders as an oversized pill, and is better as a direct action).
                // The keyboard goes before the page covers the composer, as the where sheet's does (iOS): a menu on the page brought it back over it.
                if (onModelInfo != null) ChipMenu(expanded = chipMenu, onDismiss = { chipMenu = false }, onModelInfo = { attachFocus.clearFocus(); onModelInfo() }, onCopyModelID = { onCopyModelID?.invoke() })
            } }
            // hidden when the selected model can't take tools; the row closes the gap (new on both apps)
            val webChip: (@Composable (Boolean) -> Unit)? = if (ComposerPanel.Item.WEB in ComposerPanel.bottomRow(modelTakesTools)) ({ iconOnly -> WebSearchChip(webSearchState, onClick = onWebSearchChip, iconOnly = iconOnly) }) else null
            // ContentView: `if currentThread?.messages.isEmpty != false { isPromptFocused = true }` — an empty thread opens with the prompt focused.
            val composerFocus = remember { FocusRequester() }
            // A chat that opened under the near.ai incident sheet (focusOnEmpty off while it is up) focuses only on a tap, also
            // after "got it": iOS's chat has no keyboard there (the incident-sheet proof clip).
            var heldBySheet by remember(vm) { mutableStateOf(false) }
            if (!focusOnEmpty) heldBySheet = true
            // under a sheet or the chats list nothing here takes the focus (the open chat deleted from the list left a fresh one behind it, and the
            // keyboard rose over the list, 2026-12-26); once it closes, [focusEpoch] asks again, as for any empty chat
            val sheetNow by rememberUpdatedState(underSheet)
            LaunchedEffect(state.loaded, state.messages.isEmpty(), focusEpoch, focusOnEmpty) { if (state.loaded && state.messages.isEmpty() && focusOnEmpty && !heldBySheet && !sheetNow) runCatching { composerFocus.requestFocus() } }   // not before the thread is read: an unread thread is not an empty one
            // ChatComposer's imageNote: a caption above the field, left-aligned, never an alert (IMAGES.md §4 "the
            // paperclip is disabled and says why"; a modal here read as a refusal of the whole chat).
            // THE DRAFT IS READ IN ITS OWN SCOPE, never in this body — and in that scope only as whether it is blank; the
            // composer reads the draft itself in its effects (`draft = { prompt }`), so a key re-runs none of the panel. Read here (the field's value, send's enabled state) it made
            // every keystroke re-run the whole chat screen — the title bar, the transcript's list, the composer block — and
            // ~40% of the Pixel's 120 Hz frames were late while typing, in every chat (2026-11-29; iOS's same bug, 8dc80d62,
            // was the refusal alert reading the draft in ChatView.body). ChatTypingRecomposeTest counts what a key re-runs.
            val plusAnchor = LocalPlusAnchor.current
            DraftScope {
            Composer(modifier = Modifier.testTag("chat.panel").onGloballyPositioned { c -> panelTopRootPx = c.positionInRoot().y.toInt(); onEdges?.invoke(titleBottomRootPx, panelTopRootPx)
                    rowAnchor?.let { a -> a.panel = c.boundsInRoot(); a.radius = panelRadiusPx }
                    plusAnchor?.let { a -> a.bounds = c.boundsInRoot().let { b -> b.copy(left = b.left + with(density) { ComposerSpacing.ROW_EDGE.toPx() }) } } },
                draft = { prompt }, onValueChange = { prompt = it; characterState.typed() }, streaming = state.isAnswering, onSend = { attemptSend() }, onStop = vm::stop,
                // over the place's image limit, send waits until enough are removed (never dropped)
                canSend = ai.teemoon.app.imaging.ComposerImages.canSend(promptBlank, picked.size, pending, imageLimit), pendingImages = pending, focusRequester = composerFocus,   // ChatComposer: .disabled(isPromptEmpty) — with or without a place
                onAttach = if (pickImages != null) ::openAttach else null,   // tint on every model (§4d): it always opens the sheet
                images = thumbs, onRemoveImage = { i -> fire(if (picked.size == 1) ai.teemoon.app.imaging.ComposerImagesMachine.Event.REMOVE_LAST else ai.teemoon.app.imaging.ComposerImagesMachine.Event.REMOVE_ONE, removeAt = i) },
                onPasteImages = if (pasteImages != null) ::pasted else null, onPasteDataUrl = if (pasteDataUrl != null) ::pastedDataUrl else null,
                note = ai.teemoon.app.imaging.ComposerImages.overLimitNote(picked.size, imageLimit) ?: imageNote,
                whereChip = whereChip, webChip = webChip,
                // a status on the where chip: web goes icon-only to give it room (COMPOSER_PANEL.md (iOS v1.3.2))
                // web goes glyph-only for a status, and for the level so the model's name stays whole
                whereStatus = whereProgress != null || whereNeedsDownload || whereLevel != null, whereNeedsDp = ComposerPanel.whereNeeds(nothingSetUp = whereModel == null, downloading = whereProgress != null, parked = whereProgress != null && whereProgressLabel != null, landed = chipLanded || LocalChipLanded.current),
                keptAbove = if (wide) DuoLayout.BAR + ComposerPanel.CHAT_KEPT else 0.dp)
            }
            // A choice, so an alert (the reasons above are captions): download, or not now.
            // 1.0.6's card, as the mobile-data and E2EE choices beside it.
            if (offerImageDownload) AlertFor(AlertSpec(ai.teemoon.app.imaging.ImageCopy.OFFER_DOWNLOAD_TITLE, ai.teemoon.app.imaging.ImageCopy.OFFER_DOWNLOAD_BODY,
                listOf(ai.teemoon.app.imaging.ImageCopy.OFFER_DOWNLOAD to { offerImageDownload = false; onImageDownload() },
                    ai.teemoon.app.imaging.ImageCopy.OFFER_NOT_NOW to { offerImageDownload = false }),
                onDismiss = { offerImageDownload = false }))
            // item 6: "remove" asks first; the question and its own replies go, nothing is sent
            removing?.let { id -> AlertFor(AlertSpec(ai.teemoon.chat.HeldSendMachine.Copy.REMOVE_CONFIRM_TITLE, ai.teemoon.chat.HeldSendMachine.Copy.REMOVE_CONFIRM_BODY,
                listOf(ai.teemoon.chat.HeldSendMachine.Copy.REMOVE to { removing = null; vm.removeQuestion(id) }, "cancel" to { removing = null }),
                onDismiss = { removing = null }, destructive = setOf(ai.teemoon.chat.HeldSendMachine.Copy.REMOVE))) }
            viewing?.let { (images, start) -> ImageViewer(images, start, vm::imageBytesFor, onShareImage, onDone = { viewing = null }, onCopy = onCopyImage, onSave = onSaveImage, hapticsEnabled = hapticsEnabled) }
            // The send refused (IMAGES.md §4d): the alert stays; its button opens the where sheet filtered to models that
            // read images, and the images stay attached so the person sends again.
            // "send without images" (DRAFT, ab914c3e) only when there is text to send.
            // short, all DRAFT; a phone model this phone can never fit says so instead (IMAGES.md §4b)
            state.imageRefusal?.let { if (phoneImagesNever) AlertFor(AlertSpec(ai.teemoon.app.imaging.CantSeeRoute.permanent(whereModel), "",
                    listOfNotNull(smallerPhoneModel?.let { (name, use) -> ai.teemoon.app.imaging.CantSeeRoute.useSmaller(name) to { vm.imageRefusalShown(); use() } },
                        ai.teemoon.app.imaging.CantSeeRoute.OK to vm::imageRefusalShown), onDismiss = vm::imageRefusalShown))
                else AlertFor(AlertSpec(ai.teemoon.app.imaging.CantSeeRoute.alertTitle(whereModel), ai.teemoon.app.imaging.CantSeeRoute.alertMessage(hasText = prompt.isNotBlank()),
                listOfNotNull(ai.teemoon.app.imaging.CantSeeRoute.ALERT_CHOOSE to { vm.imageRefusalShown(); fire(ai.teemoon.app.imaging.ComposerImagesMachine.Event.ALERT_CHOOSE_MODEL) },
                    (ai.teemoon.app.imaging.CantSeeRoute.ALERT_SEND_TEXT to { vm.imageRefusalShown(); fire(ai.teemoon.app.imaging.ComposerImagesMachine.Event.SEND_WITHOUT_IMAGES); attemptSend() }).takeIf { prompt.isNotBlank() },
                    ai.teemoon.app.imaging.CantSeeRoute.CANCEL to vm::imageRefusalShown), onDismiss = vm::imageRefusalShown)) }
        }
        // a stander, whole, AFTER the composer block so it draws in front of it (part of the character,
        // the moon for one, was covered by the composer): its foot on the panel's top edge, in the strip the block reserves
        if (seat == CharacterSeat.STAND) characterArt()
        // the character's target: its foot on the panel's top (the block's top padding and the strip), at least 48dp, centred
        // on the drawing and covering all of it above the edge (never a peeker's part behind the composer)
        if (character != null && shownMascot != null) {
            val w = JumpCharacterGeometry.targetWidth(shownMascot, seat, peek)
            JumpCharacterTarget(chatTheme, shownMascot, jumpAvailable = jump.visible, onJump = ::jumpToLatest, state = characterState, hapticsEnabled = hapticsEnabled,
                // its foot on the edge to the pixel: a box as tall as the block's top padding (the same dp, so the same rounding),
                // the target hung from its bottom (a peeker's strip, PEEK × its size, is not a whole pixel; an offset rounded apart
                // from the target's own height left its foot a pixel off the edge)
                modifier = Modifier.align(Alignment.TopEnd).padding(end = (characterEnd - (w - shownMascot) / 2).coerceAtLeast(0.dp))
                    .height(ComposerEdge.BLOCK_TOP + mascotReserve).wrapContentHeight(Alignment.Bottom, unbounded = true))
        }
        }
        // Jump to the latest message: the fade and the button, centred above the whole composer block (never over its
        // chips row); their foot is the panel's top (the inset less the block's 4dp top padding).
        // With a jump character standing (every theme's, off a trust surface, when the band has room for it) the character is
        // the control, its target's foot on the panel's top; otherwise the plain button.
        // (its long press opens the theme row along the composer, drawn over the whole app by ThemeRowHost at the root)
        if (character == null || shownMascot == null) JumpToLatestLayer(jump.visible, bottom = with(density) { insetPx.toDp() } - ComposerEdge.BLOCK_TOP, onClick = ::jumpToLatest)
        // the rename sheet, over everything; the field opens on the name the chat shows, all selected (renameInitial)
        if (renamingChat && onRename != null) RenameSheet(visible = true, state = remember { RenameState(renameTo) }, onDismiss = { renamingChat = false }, onSave = { onRename(it.title) })
    }
    }   // LocalEdgeMode
}

/**
 * The ground under the composer ([insetPx]: the composer block's height less the character's strip, which has no ground): from the
 * PANEL's top to the bottom of the host, across the full width, so nothing of the transcript shows beside or under the panel. Nothing
 * above the panel: the text is sharp to its top (the 12 dp ramp went with the blur band, iOS). In the margin under the panel
 * the ground is [marginDim] ([ChatGlassFade.solidBottomStops]): faint in layoutlib so the text shows faded, whole (hidden) for the
 * Reduce Transparency stand-in, as iOS.
 */
@Composable
private fun BottomEdge(insetPx: Int, marginDim: Double, modifier: Modifier) {
    val bg = TeemoonColors.background
    val density = LocalDensity.current
    // the composer block's 4 dp top padding sits between the inset's top and the panel's
    val height = with(density) { insetPx.toDp() } - ComposerEdge.BLOCK_TOP
    if (height <= 0.dp) return
    val stops = ChatGlassFade.solidBottomStops(height.value.toDouble(), ComposerEdge.PANEL_BOTTOM_GAP.value.toDouble(), marginDim)
    // the theme's pattern goes on over the edge's ground (nothing for a theme without one)
    Canvas(modifier.height(height).themePattern(fadeTop = 0.0001f).testTag("chat.bottomEdge")) {
        drawRect(Brush.verticalGradient(colorStops = stops.map { it.location.toFloat() to bg.copy(alpha = it.dim.toFloat().coerceIn(0f, 1f)) }.toTypedArray()))
    }
}

/**
 * A recompose scope of its own for [content]: a composable lambda run by a non-inline composable restarts by itself, so a
 * state read inside it (the composer's draft) re-runs only it, not the screen around it. Column and Box are inline and
 * give no such scope — a read in their content is a read in the caller's body.
 */
@Composable
private fun DraftScope(content: @Composable () -> Unit) = content()

/**
 * The SOLID title bar's run-out (the high-contrast stand-in, layoutlib): below the bar's solid ground the ground fades to nothing over
 * [TitleEdgeBands.SOLID_RUN_OUT] dp, so the transcript slides out from under it without a cut line (no blur here to soften one). Drawn outside the
 * bar's bounds, over the transcript.
 */
internal fun Modifier.titleRunOut(ground: Color): Modifier = drawBehind {
    val run = TitleEdgeBands.SOLID_RUN_OUT.dp.toPx()
    drawRect(Brush.verticalGradient(listOf(ground, ground.copy(alpha = 0f)), startY = size.height, endY = size.height + run),
        topLeft = androidx.compose.ui.geometry.Offset(0f, size.height), size = androidx.compose.ui.geometry.Size(size.width, run))
}

/** How far the title bar's solid ground reaches below its 44 dp round buttons. */
internal val TITLE_GROUND_BELOW_BUTTONS = 8.dp

/** The bottom edge's lengths. A reply pinned to the end stops [LIST_GAP] above the composer block, [BLOCK_TOP] above the panel. */
internal object ComposerEdge {
    val BLOCK_TOP = 4.dp
    val LIST_GAP = 8.dp
    /** At most 16 dp (the design), and exactly the resting gap, so the last line of a pinned reply is never in it. */
    val FADE = BLOCK_TOP + LIST_GAP
    /** The margin under the panel: the composer block's bottom padding. */
    val PANEL_BOTTOM_GAP = 8.dp
}

/**
 * The anchor reserve for this layout (TranscriptAnchorGeometry.placeholder), with iOS's `inkBelow`: everything drawn
 * below the prompt (TranscriptInk). The four cases, as before: a reply below a visible prompt measures; the send
 * (last row the user's) is 0 — re-sized when the reply's ink exists; the prompt off screen at the turn's end is 0 —
 * the reader left, or phase B pinned a reply taller than the band, and a lazy list cannot measure off-screen ink so it
 * must not keep the last size it saw; the prompt off screen mid-turn keeps the last size. The viewport spans the
 * chrome (content padding); the usable band is what is under the title and above the composer — with 0/0 a short
 * reply and its sources chip grew under the composer (2026-09-09). [inkLost]: ink about to go (a section closing).
 */
private fun transcriptReserve(info: LazyListLayoutInfo, messages: List<ChatMessage>, isStreaming: Boolean, current: Int, inkLost: Int = 0): Int {
    if (messages.isEmpty()) return current
    if (messages.last().role == "user") return 0
    val userIndex = messages.indexOfLast { it.role == "user" }
    val userItem = info.visibleItemsInfo.firstOrNull { it.index == userIndex } ?: return if (isStreaming) current else 0
    val slackIndex = info.totalItemsCount - 1
    val lastTail = info.visibleItemsInfo.filter { it.index > userIndex && it.index < slackIndex }.maxByOrNull { it.index }
    val ink = TranscriptInk.below(
        promptBottom = (userItem.offset + userItem.size).toDouble(),
        lastVisibleTailEnd = lastTail?.let { (it.offset + it.size).toDouble() },
        tailContinuesPastViewport = lastTail != null && lastTail.index < slackIndex - 1,
    )
    return TranscriptAnchorGeometry(userHeight = userItem.size.toDouble(), visibleHeight = (info.viewportEndOffset - info.viewportStartOffset).toDouble(),
        topFade = info.beforeContentPadding.toDouble(), chrome = info.afterContentPadding.toDouble(), inkBelow = (ink - inkLost).coerceAtLeast(0.0)).placeholder.toInt()
}

/**
 * E2EETitleBlock.VerifyingLock (iOS): while verifying the lock breathes, 1 to 0.45 and back over 0.85 s each way, in the
 * secondary colour; verified, it eases to solid in the verified green rather than cutting (motion-pass item 4: "the app's
 * core trust moment" was a hard cut). The breath is a loop that ends when verification does — never an infinite
 * animation left running behind a verified chat — and with animations off there is no breath at all: the lock is solid.
 */
/**
 * The title pill's E2EE lock tint per trust state: a failure is red whatever else holds; verifying is the secondary grey the lock
 * breathes in; verified is
 * the trust page's sealing-step check green (TeemoonColors.verified, the chain's OK node), so the two read as one signal
 * only when the trust page's [hero] is green: the hero's orange (a warning review, unchecked provenance, an
 * flagged run) and red (a failed run) carry to it, so the title is never greener than the trust page
 * (iOS TitleLockTint (iOS v1.3.2)), nor more orange: a near.ai incident is informational and tints neither. ADVISORY and NEUTRAL draw other glyphs (the sealed orange lock, the open lock, none), so they are not this lock: null.
 */
/**
 * Whether the title lock is the breathing [VerifyingLock] (iOS port pending (1.2.2)): while verifying, as always, and while a
 * user re-verify's fetch runs ([TrustSnapshot.reverifying]) on every closed lock an attested chat draws (verified, failed, the sealed
 * orange; never the open lock, which a closed one would contradict), so the tap shows it is working and the old verdict does not read as the answer. The existing breath, no new glyph or
 * string. A plain chat (NEUTRAL) draws no lock, re-verify or not. Display only.
 */
internal object TitleLockBreath {
    fun of(tone: TrustTone?, reverifying: Boolean, sealed: Boolean): Boolean = when (tone) {
        TrustTone.VERIFYING -> true
        TrustTone.OK, TrustTone.FAILED -> reverifying
        // the sealed orange lock breathes; the OPEN lock (not sealed) stays open: a closed lock would claim the seal
        TrustTone.ADVISORY -> reverifying && sealed
        TrustTone.NEUTRAL, null -> false
    }
}

internal object TitleLockTint {
    fun of(tone: TrustTone, hero: TrustTone, palette: TeemoonPalette): androidx.compose.ui.graphics.Color? = when {
        tone == TrustTone.FAILED -> palette.red
        tone != TrustTone.OK && tone != TrustTone.VERIFYING -> null
        tone == TrustTone.VERIFYING -> palette.secondaryLabel
        // verified: the trust page hero's colour (TrustSnapshot.heroTone, computed once) — green only when the hero is (audit 2026-12-09)
        else -> when (hero) {
            // the hero's MARK colour: its orange state is the one warning orange, as the hero's shield draws it, so lock == hero
            TrustTone.OK, TrustTone.ADVISORY, TrustTone.FAILED -> hero.markColor(palette)
            TrustTone.NEUTRAL, TrustTone.VERIFYING -> palette.label
        }
    }

    /**
     * The sealed lock of an ADVISORY chip: the one warning orange, [Palette.warningMark]. It was the
     * text orange (TeemoonColors.orange, #A84D08 in light); the subtitle beside it is text and keeps that.
     */
    fun advisoryLock(palette: TeemoonPalette): androidx.compose.ui.graphics.Color = Palette.warningMark.of(palette.dark)
}

/** The verifying lock's breath, until cancelled: to 0.45 and back, 0.85 s each way. */
internal suspend fun lockBreath(pulse: androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>, half: androidx.compose.animation.core.FiniteAnimationSpec<Float>): Nothing {
    while (true) { pulse.animateTo(0.45f, half); pulse.animateTo(1f, half) }
}

@Composable
internal fun VerifyingLock(verifying: Boolean, hero: TrustTone = TrustTone.OK) {
    // the E2EE lock is a trust moment: teemoon's motion whatever the theme (TrustMotion)
    val motion = TrustMotion
    val pulse = remember { androidx.compose.animation.core.Animatable(1f) }
    val weight by androidx.compose.animation.core.animateFloatAsState(if (verifying) 1f else 0f, motion.change(), label = "verifying")
    LaunchedEffect(verifying) {
        val still = (coroutineContext[androidx.compose.ui.MotionDurationScale]?.scaleFactor ?: 1f) == 0f
        // an endless loop goes through the InfiniteAnimationPolicy, as an infinite transition does, so a UI test can idle
        if (verifying && !still) coroutineContext[androidx.compose.ui.platform.InfiniteAnimationPolicy]?.onInfiniteOperation { lockBreath(pulse, motion.breathHalf()) } ?: lockBreath(pulse, motion.breathHalf())
        else pulse.animateTo(1f, motion.change())
    }
    val alpha = pulse.value
    val palette = TeemoonColors.palette
    val tint = androidx.compose.ui.graphics.lerp(TitleLockTint.of(TrustTone.OK, hero, palette)!!, TitleLockTint.of(TrustTone.VERIFYING, hero, palette)!!, weight)
    Icon(Icons.Filled.Lock, null, tint = tint,
        modifier = Modifier.size(16.dp).graphicsLayer { this.alpha = alpha }.testTag("title.lock").semantics { motionAlpha = alpha })
}

/**
 * Every send-gate question (E2EEAsk), drawn the one way: its choices in order, each with the action [actionFor] gives it (null leaves
 * the row out: an action with nothing behind it is not drawn), the destructive rows red.
 */
@Composable
fun SendAskAlert(ask: E2EEAsk, actionFor: (E2EESendChoice) -> Pair<String, () -> Unit>?, onDismiss: () -> Unit) {
    // the send gate and the E2EE asks are trust screens: the chat under them draws no mascot or pattern (ThemeEngine.kt)
    TrustSurface()
    androidx.compose.runtime.CompositionLocalProvider(LocalOnTrustSurface provides true) {
        AlertFor(AlertSpec(ask.title, ask.message, ask.choices.mapNotNull(actionFor), onDismiss = onDismiss, lead = ask.lead,
            destructive = ask.choices.filter { it.isDestructive }.map { it.label }.toSet()))
    }
}

/** The transcript's rows entering composition, counted for the jump's frame check (JumpSnapFrameTest). Never read by the app. */
object TranscriptRowCompositions { @Volatile var composed: Int = 0 }

/** Sending with nothing set up: the button's words are the chip's, "choose where", the step that gets the user on (1.2.2, DRAFT). */
internal fun chooseWhereAlert(onChoose: (() -> Unit)?, onCancel: () -> Unit) = AlertSpec(FirstRunScreensCopy.CHOOSE_WHERE_TITLE, FirstRunScreensCopy.CHOOSE_WHERE_BODY,
    listOfNotNull(onChoose?.let { FirstRunScreensCopy.CHOOSE_WHERE to it }, "cancel" to onCancel), onDismiss = onCancel, prominent = FirstRunScreensCopy.CHOOSE_WHERE)

/** Sending while the model downloads: the draft stays in the composer (Arrival's own sentence). */
internal fun stillDownloadingAlert(a: Arrival, onChoose: (() -> Unit)?, onWait: () -> Unit) =
    AlertSpec("still downloading", a.alertMessage, listOfNotNull(onChoose?.let { "choose another" to it }, "wait" to onWait), onDismiss = onWait)

/** How long a list at its end is held there after a re-theme or a turn, and after the room last moved during one (ms). */
private const val END_HOLD_MS = 600L

/**
 * Whether something of the chat's own covers it, so an ask could not be seen (ChatViewModel.chatCovered): the app below
 * RESUMED, a sheet or dialog of the chat's, any menu open over it, or a root alert other than the ask's own — the ask sets
 * the gate to CONFIRM_E2EE itself, so the gate counts only while no ask is up. Pure, for the JVM (final lows, 8).
 */
internal object ChatCovered {
    fun of(resumed: Boolean, sheetsOrDialogs: Boolean, menusOpen: Int, rootAlertUp: Boolean, askUp: Boolean): Boolean =
        !resumed || sheetsOrDialogs || menusOpen > 0 || (rootAlertUp && !askUp)
}
