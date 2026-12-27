@file:OptIn(ExperimentalComposeUiApi::class)

package ai.teemoon.app

import ai.teemoon.app.imaging.chooser
import ai.teemoon.app.imaging.clipData
import ai.teemoon.app.imaging.write
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ai.teemoon.chat.ChatDatabase
import ai.teemoon.chat.ChatRepository
import ai.teemoon.confidential.EncryptedModelCTA
import ai.teemoon.providers.ModelBrowserDoor
import ai.teemoon.providers.WhereProviderPresentation
import ai.teemoon.providers.ModelBrowserQuery
import ai.teemoon.providers.Provider
import ai.teemoon.providers.ProviderPresets
import ai.teemoon.chat.ThreadEntity
import ai.teemoon.chat.ThreadListTitle
import ai.teemoon.chat.search.TranscriptDeepLink
import ai.teemoon.confidential.AuditIndex
import ai.teemoon.confidential.ConfidentialSession
import ai.teemoon.inference.GroundingSource
import ai.teemoon.inference.LlmError
import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.CellularDownloadGate
import ai.teemoon.providers.KnownModel
import ai.teemoon.providers.ProviderCapability
import ai.teemoon.providers.ProviderHealing
import ai.teemoon.providers.WhereLocality
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Dp
import java.io.File
import java.net.URI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

internal sealed interface Route {
    data object Threads : Route
    data class Chat(val threadId: String) : Route
    data object Where : Route
    /** The where sheet's reasoning bar pushes here: the selected model's levels (developer mode, the maintainer 2026-11-13). */
    data object ReasoningLevels : Route
    data class Download(val providerId: String) : Route
    data object Trust : Route
    /** Guided add: a preset name, or a custom start. */
    data class AddPlace(val presetName: String?, val custom: AddEditProviderModel.CustomStart?) : Route
    data class EditPlace(val providerId: String) : Route
    data object Settings : Route
    data object Appearance : Route
    data object ChatsSettings : Route
    data object SystemPrompt : Route
    /** "import from near.ai" (NearImportScreen, Safari style): start, the file card, progress, done. */
    data object NearImport : Route
    data object Search : Route
    data object Credits : Route
    /** A dev build's own settings page ([DevPage], DevPages.all); no store build has one. */
    data class Dev(val key: String) : Route
    /**
     * [encryptedOnly]: the trust ladder's picker — near.ai filtered to what teemoon can SEAL. The button that opens
     * it reads "switch to an end-to-end encrypted model on near.ai"; the unfiltered browser it opened until 2026-09-22
     * listed near.ai's proxied Claude and GPT rows under that sentence.
     * [imagesOnly]: the paperclip's "find a model that reads images" — the server's browser with "reads images" on
     * (iOS, WhereSheetView.browseImagesIfAsked); cancel returns to the where sheet, as iOS's browser sheet does.
     * [showOnly]: a where-sheet row tapped with "show only" on opens its browser with the same filters (IMAGES.md §4e).
     */
    data class Browse(val providerId: String, val encryptedOnly: Boolean = false, val imagesOnly: Boolean = false, val showOnly: Set<ModelBrowserQuery.Filter> = emptySet()) : Route
    /** "places & keys": the paste card, the cloud setups and the computers, on one page (PlacesKeysScreen). */
    data object PlacesHub : Route
    /** "add cloud key": the paste card (not when places & keys pushed it) and the providers. The key form is the next push (CloudKeyProviderPickerScreen). */
    data object CloudKeyPicker : Route
    /** What a paste held, pushed by the card on either page. The paste itself is never in the route or in saved state (AddKeysScreen). */
    data object AddKeys : Route
}

/**
 * A sheet's detents, the first the one it opens at. The where sheet opens at full height at accessibility sizes, for
 * everyone (the maintainer 2026-11-13, "Do 1 and 3"): at half height its header controls left about one model row.
 */
internal fun sheetTops(top: Route?, whereFirstRun: Boolean, fontScale: Float, screenHeightDp: Int = Int.MAX_VALUE): List<Float> = when {
    top == Route.Trust -> listOf(SheetDetents.LARGE)
    // a key or an address is typed here: full height, above the keyboard, on whatever sheet the form was pushed into
    top is Route.AddPlace || top is Route.EditPlace -> listOf(SheetDetents.LARGE)
    (top == Route.Where || top == Route.ReasoningLevels) && (fontScale >= ComposerPanel.ACCESSIBILITY_SCALE || screenHeightDp <= SHORT_PHONE_DP) -> listOf(SheetDetents.LARGE)
    top == Route.Where && whereFirstRun -> listOf(SheetDetents.FIRST_RUN, SheetDetents.LARGE)
    // two thirds, not half (the maintainer 2026-11-13, "Ok make bigger"): 4-5 model rows under the header
    top == Route.Where || top == Route.ReasoningLevels -> listOf(SheetDetents.WHERE, SheetDetents.LARGE)
    else -> listOf(SheetDetents.MEDIUM, SheetDetents.LARGE)
}

/**
 * A phone this short opens the where sheet full for everyone (the maintainer 2026-11-13, "Yes yes"; iOS: height ≤ 667 pt, the SE
 * and mini): at half height its header controls leave about one model row. 640dp is the classic 360×640 phone class.
 */
const val SHORT_PHONE_DP = 640

/** Where the app goes when the chat that is open was deleted: the list stays up (iOS ChatsListView.deleteThread); beside a chat, the fresh one. */
internal fun Route?.afterOpenChatDeleted(fresh: String): Route = if (this == Route.Threads) Route.Threads else Route.Chat(fresh)

/** Whether something modal is over the chat (a sheet, the chats list): its composer gives its focus up and takes none until it closes. The inspector is not modal (#35 V2). */
internal fun coversChat(route: Route?, presentationA: DuoLayout.Presentation): Boolean = route != null && route !is Route.Chat && !DuoLayout.keepsFocus(presentationA)

/** A sheet page's depth: a move to a deeper page slides in from the right (a push), to a shallower one from the left (a pop). */
internal fun routeLevel(r: Route?): Int = when (r) {
    null, is Route.Chat -> 0
    Route.Threads, Route.Where, Route.Settings, Route.Trust -> 1
    Route.NearImport -> 3
    // pushed FROM places & keys (2), so it slides in from the right; no deeper than its opener, the push animated as a pop (from the left)
    Route.CloudKeyPicker -> 4
    Route.AddKeys -> 5
    // the forms are pushed from any of the pages above, so they are deeper than all of them
    is Route.AddPlace, is Route.EditPlace -> 6
    else -> 2
}

/** How a sheet's page changes: a push slides in from the right, a pop from the left, a swap to another stack just appears. */
internal enum class PageSwap { PUSH, POP, SWAP }

/** The page a back goes to: one page up in its own sheet, else the chat ([chat]). [firstRunPush]: the where sheet or first run opened "add cloud key". */
internal fun routeParent(r: Route, firstRunPush: Boolean, formParent: () -> Route, chat: () -> Route?): Route? = when (r) {
    Route.CloudKeyPicker -> if (firstRunPush) Route.Where else Route.PlacesHub
    // the card that took the paste: "add cloud key" has one only when the where sheet or first run opened it
    Route.AddKeys -> if (firstRunPush) Route.CloudKeyPicker else Route.PlacesHub
    is Route.Chat -> null
    Route.Appearance, Route.ChatsSettings, Route.Search, Route.Credits, Route.PlacesHub, is Route.Dev -> Route.Settings
    Route.SystemPrompt, Route.NearImport -> Route.ChatsSettings
    is Route.Browse -> if (r.encryptedOnly) Route.Trust else Route.Where
    is Route.AddPlace, is Route.EditPlace -> formParent()
    is Route.Download -> Route.Where
    Route.ReasoningLevels -> Route.Where
    else -> chat()
}

/**
 * A page's stack: the sheet root (level 1) its parent chain reaches. "show chats" after an import swapped settings ›
 * chats for the chat list, another stack, and the level drop animated it as a pop: the list slid in from a third off
 * the left while the import sheet closed (the maintainer's Pixel, 2026-11-07). Between stacks nothing slides.
 */
internal fun pageSwap(from: Route, to: Route, parentOf: (Route) -> Route?): PageSwap {
    fun root(r: Route): Route? {
        var at: Route = r
        repeat(8) { if (routeLevel(at) <= 1) return at; at = parentOf(at) ?: return null }
        return null
    }
    if (root(from) != root(to)) return PageSwap.SWAP
    return if (routeLevel(to) > routeLevel(from)) PageSwap.PUSH else PageSwap.POP
}

/**
 * The key form's opener. ONE SHEET AT A TIME (the maintainer's call, 2026-12-22): adding or editing a place, a key or a server is a page
 * of the sheet that is already up, pushed from the page that asked for it; back returns to that page. It was a second sheet, with
 * the first one's edge behind it. Asked for from the chat itself, with no sheet up, the form is the sheet.
 *
 * The opener is recorded, never guessed: the form's parent was once Where for every opener but Trust, and settings › cloud keys ›
 * edit › cancel landed on the Where sheet (the maintainer's Pixel, 2026-11-06).
 */
internal object FormOpener {
    /** The page back returns to. No opener recorded: the where sheet, which opens most forms. */
    fun parent(opener: Route?): Route = opener ?: Route.Where
    /**
     * Where a new setup's save goes; null is the chat. The where sheet's forms (first run's rows included) end there, on the place just
     * added; "add cloud key" ends on places & keys with the new row on it, past the provider picker; any other opener gets its
     * page back.
     */
    fun afterAdding(firstRunPush: Boolean, opener: Route?): Route? = when {
        firstRunPush || opener == null || opener == Route.Where || opener is Route.Chat -> null
        opener == Route.CloudKeyPicker -> Route.PlacesHub
        else -> opener
    }
    fun isForm(route: Route?): Boolean = route is Route.AddPlace || route is Route.EditPlace
    /** The page whose surface [sheetA] takes at expanded width (DuoLayout.presentation): a form's is its opener's. */
    fun surface(sheetA: Route?, opener: Route?): Route? = if (isForm(sheetA)) parent(opener) else sheetA
    /** Sheet A for a route: the one sheet, with the route as its page. */
    fun sheetA(route: Route?): Route? = when (route) {
        null, is Route.Chat -> null
        is Route.Browse, is Route.Download -> Route.Where
        // under the import's own sheet, the page that opened it
        Route.NearImport -> Route.ChatsSettings
        else -> route
    }
    /**
     * Sheet B, the full-height sheet over sheet A: the browser, a download — and the near.ai import, its
     * own full-height modal sheet (v9; iOS). In sheet A it opened at the settings sheet's half height, where "choose
     * file…" sat below the fold and the page didn't scroll to it (the emulator import run, 2026-11-06).
     */
    fun sheetB(route: Route?): Route? = when (route) {
        is Route.Browse, is Route.Download, Route.NearImport -> route
        else -> null
    }
}

/**
 * The settings pages: while one is up the user has not come back to the chat, and the pending search retry (#67,
 * AppState.returnedToChat) waits. The sheets over the chat (the list, where, trust) are not among them.
 *
 * The places pages are settings pages too — cloud keys and machines, the provider picker, and the add and edit forms
 * (1.2.1 audit F1). They were missing: a key Brave accepted first was re-asked the moment settings › places went a
 * page deeper, with the user still in settings and about to save a setup that becomes the current place. A form the
 * where sheet or the chat opened counts as well; nothing is armed there, so it only ever waits.
 *
 * A RULE, not a list of pages (pm 2026-12-16): the user is back on the chat only at the chat itself or a sheet that
 * sits directly over it — [backOnTheChat]. Every other route is a page pushed from one of those or from settings, and
 * waits. The list missed Download and Browse, which the edit form pushes: the re-ask fired when one opened, still in
 * settings. Navigation here is one `route`, with no stack to ask "is settings below this page", so the rule is the
 * complement: a page added later waits until someone says it is the chat, which only ever delays a re-ask and never
 * sends one from inside settings.
 */
internal object SettingsPages {
    fun contains(route: Route?): Boolean = !backOnTheChat(route)

    /** The chat, and the sheets over it that settings never pushes: the list, where (and its reasoning page), trust. */
    fun backOnTheChat(route: Route?): Boolean =
        route == null || route is Route.Chat || route == Route.Threads || route == Route.Where || route == Route.ReasoningLevels || route == Route.Trust
}

/** The route as saved state: the app comes back where it was after process death (docs/ANDROID_NATIVE.md). */
internal object RouteCodec {
    fun encode(r: Route): String = when (r) {
        Route.Threads -> "threads"; Route.Where -> "where"; Route.Trust -> "trust"; Route.Settings -> "settings"
        Route.ReasoningLevels -> "reasoning"
        Route.Appearance -> "appearance"; Route.ChatsSettings -> "chats"; Route.SystemPrompt -> "systemprompt"; Route.NearImport -> "nearimport"; Route.Search -> "search"; Route.Credits -> "credits"; Route.PlacesHub -> "placeshub"; Route.CloudKeyPicker -> "cloudkeypicker"; Route.AddKeys -> "addkeys"
        is Route.Chat -> "chat:" + r.threadId; is Route.Download -> "download:" + r.providerId; is Route.EditPlace -> "edit:" + r.providerId
        is Route.Browse -> if (r.showOnly.isNotEmpty()) "showonly:" + r.showOnly.joinToString(",") { it.name } + "|" + r.providerId
            else (if (r.encryptedOnly) "sealedbrowse:" else if (r.imagesOnly) "imagebrowse:" else "browse:") + r.providerId
        is Route.AddPlace -> "add:" + (r.presetName ?: "") + "|" + (r.custom?.name ?: "")
        is Route.Dev -> "dev:" + r.key
    }
    fun decode(s: String): Route? {
        val (k, v) = s.split(":", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        return when (k) {
            "threads" -> Route.Threads; "where" -> Route.Where; "trust" -> Route.Trust; "settings" -> Route.Settings
            "reasoning" -> Route.ReasoningLevels
            "appearance" -> Route.Appearance; "chats" -> Route.ChatsSettings; "systemprompt" -> Route.SystemPrompt; "nearimport" -> Route.NearImport; "search" -> Route.Search; "credits" -> Route.Credits; "placeshub" -> Route.PlacesHub; "cloudkeypicker" -> Route.CloudKeyPicker; "addkeys" -> Route.AddKeys
            "chat" -> Route.Chat(v); "download" -> Route.Download(v); "edit" -> Route.EditPlace(v); "browse" -> Route.Browse(v); "sealedbrowse" -> Route.Browse(v, encryptedOnly = true); "imagebrowse" -> Route.Browse(v, imagesOnly = true)
            "showonly" -> v.split("|", limit = 2).takeIf { it.size == 2 }?.let { (fs, id) ->
                Route.Browse(id, showOnly = fs.split(",").mapNotNull { f -> runCatching { ModelBrowserQuery.Filter.valueOf(f) }.getOrNull() }.toSet()) }
            "manage" -> Route.PlacesHub   // the two lists behind it, saved before an update
            "dev" -> Route.Dev(v).takeIf { DevPages.all.any { p -> p.key == v } }
            "add" -> v.split("|").let { val name = it[0].ifEmpty { null }
                // a provider no longer offered (saved before an update): the form its address is typed into
                if (name != null && Provider.presets.none { p -> p.name == name }) Route.AddPlace(null, AddEditProviderModel.CustomStart.CLOUD_KEY)
                else Route.AddPlace(name, it.getOrNull(1)?.ifEmpty { null }?.let { c -> runCatching { AddEditProviderModel.CustomStart.valueOf(c) }.getOrNull() }) }
            else -> null
        }
    }
    val saver = Saver<Route?, String>(save = { it?.let(::encode) ?: "" }, restore = { if (it.isEmpty()) null else decode(it) })

    /**
     * One encoded sample of every route, for the screen crawl (RouteCrawlTest).
     *
     * Coverage here comes from the ROUTE TABLE rather than from someone remembering to script a path, which is the
     * difference between this and ParityCaptureTest: add a screen and it is crawled, screenshotted and checked
     * without anyone deciding to. `encode` above is an exhaustive `when`, so a new Route breaks the build a few
     * lines up — which is the prompt to add it here too.
     *
     * The ids are what UiTestSeeding seeds, so a crawl run lands on real rows rather than empty states.
     */
    internal val CRAWL_SAMPLES: List<String> = listOf(
        "threads", "where", "reasoning", "trust", "settings", "appearance", "chats", "nearimport", "search", "credits", "placeshub",
        "manage:CLOUD", "manage:HOME", "cloudkeypicker", "add:|", "add:near.ai|", "browse:A0000000-0000-0000-0000-000000000001", "sealedbrowse:A0000000-0000-0000-0000-000000000001",
        "imagebrowse:A0000000-0000-0000-0000-000000000004",
    )
}

/** Whether the user is looking at the app. Read when a turn ends, to decide whether finishing is news. */
private var foreground = false

class MainActivity : ComponentActivity() {
    /** Set from the `seed_route` launch extra on a debuggable build; null on every normal launch. */
    private var seedRoute: Route? = null

    /**
     * The thread a "reply ready" notification was tapped for (TurnService.open puts it on the intent). Read on a cold
     * start AND on onNewIntent — the notification's SINGLE_TOP|CLEAR_TOP delivers to the running activity — and
     * consumed by Root, which opens that chat. Until 2026-09-24 nothing read it: the tap brought the app forward on
     * whatever screen it had been left on.
     */
    private val openThread = MutableStateFlow<String?>(null)
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent)
        intent.getStringExtra(TurnService.EXTRA_OPEN_THREAD)?.let { openThread.value = it }
        receiveExport(intent); receiveShare(intent)
    }

    /** A share of photos, text or a URL (ShareIn): the draft a new chat opens with. Root takes it. */
    private val incomingShare = MutableStateFlow<ai.teemoon.app.imaging.ShareIn.Draft?>(null)

    /**
     * Share to teemoon (ShareIn, SHARE_IN.md (iOS v1.3.0)): photos are read NOW, while this activity holds the share's read
     * grant, through the picker's path (PickedImages → the isolated decoder); over a cap nothing is read and the new chat
     * says so. The import keeps its intents (receiveExport): a single .json is never a draft.
     */
    private fun receiveShare(intent: Intent?) {
        intent ?: return
        val streams: List<android.net.Uri> = when (intent.action) {
            ai.teemoon.app.imaging.ShareIn.ACTION_SEND_MULTIPLE -> androidx.core.content.IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, android.net.Uri::class.java).orEmpty()
            ai.teemoon.app.imaging.ShareIn.ACTION_SEND -> listOfNotNull(androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, android.net.Uri::class.java))
            else -> emptyList()
        }
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
        val type = intent.type ?: streams.firstOrNull()?.let { contentResolver.getType(it) }
        val kind = ai.teemoon.app.imaging.ShareIn.kind(intent.action, type, streams.size, streams.firstOrNull()?.scheme, text.isNotEmpty())
        // offered to teemoon but nothing to take: a new chat says so, never the old chat without a word (design review)
        if (ai.teemoon.app.imaging.ShareIn.unusable(intent.action, kind)) { incomingShare.value = ai.teemoon.app.imaging.ShareIn.unusableDraft(); return }
        if (kind != ai.teemoon.app.imaging.ShareIn.Kind.DRAFT) return
        // Before the composer appears (backlog #52, iOS ContentView.onOpenURL (iOS v1.3.0)): the photo's send waits on this check,
        // not on a fetch started at the tap. A no-op when ON_START already asked (a fetch in flight is never doubled).
        (application as? TeemoonApplication)?.state?.session?.refreshOnReturn()
        lifecycleScope.launch(Dispatchers.IO) {
            // 1.1.1 audit B9: a stream that is not another app's content URI is not opened at all, not even for its size
            val sizes = streams.map { uri -> if (!ai.teemoon.app.imaging.PickedImages.sharedStream(uri.scheme, uri.authority, packageName)) null
                else runCatching { contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length.takeIf { n -> n >= 0 } } }.getOrNull() }
            incomingShare.value = if (ai.teemoon.app.imaging.ShareIn.overCap(streams.size, sizes, text.length)) ai.teemoon.app.imaging.ShareIn.overCapDraft(ai.teemoon.app.imaging.ShareIn.overCapNote(streams.size, sizes, text.length))
                else if (streams.isEmpty()) ai.teemoon.app.imaging.ShareIn.draft(text, emptyList())
                // the chat opens NOW with a tile per photo; the reads run on while this activity holds the share's grant
                else ai.teemoon.app.imaging.ShareIn.Draft(text, emptyList(), null, pending = streams.size,
                    later = lifecycleScope.async(Dispatchers.IO) { streams.map { uri -> ai.teemoon.app.imaging.PickedImages.readShared(contentResolver, uri, packageName, shareDecoder) } })
        }
    }
    private val shareDecoder by lazy { ai.teemoon.app.imaging.IsolatedImageDecoder(applicationContext) }

    /** An export opened from Files or shared to teemoon (IncomingExport): how to read its cached copy. Root imports it. */
    private val incomingExport = MutableStateFlow<IncomingExport.Arrival?>(null)

    /**
     * Copies the export to the cache NOW, while this activity holds the URI's read grant (IncomingExport). A copy that
     * fails still reaches the import, as a read that throws: the import's "can't open" card says so, never silence.
     */
    private fun receiveExport(intent: Intent?) {
        intent ?: return
        val uri = (if (intent.action == Intent.ACTION_SEND) androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, android.net.Uri::class.java) else intent.data) ?: return
        if (!IncomingExport.accepts(intent.action, intent.type ?: contentResolver.getType(uri), uri.scheme)) return
        lifecycleScope.launch(Dispatchers.IO) {
            // the card's name/size/date, asked while the grant holds; the copy's own name is ours, not the user's
            val about = ImportFileInfo.of(contentResolver, uri)
            incomingExport.value = runCatching { IncomingExport.copy({ contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException(uri.toString()) }, cacheDir) }
                .fold(onSuccess = { copy -> IncomingExport.Arrival({ copy.inputStream() }, about, copy) }, onFailure = { e -> IncomingExport.Arrival({ throw e }, about, null) })
        }
    }

    // teemoonApp's scenePhase `.active` (iOS): launch and every return to the foreground. Backgrounding evicts
    // the engine (TeemoonApplication.onTrimMemory), so coming back with the same on-device provider was a cold engine
    // until the first message. Warm it now — idempotent when resident (one build per key), and it stands down behind a
    // running turn (LocalGenerationGate).
    override fun onStart() { super.onStart(); foreground = true; (application as? TeemoonApplication)?.state?.let { it.session.cameToFront(); it.warmUp(it.selected) } }
    // the config and the saved lists are on disk before the process can be reclaimed (their writes are queued off the main thread: AppState.flushStores)
    override fun onStop() { super.onStop(); foreground = false; ai.teemoon.inference.OpenAiTransport.endQuietReads(); (application as? TeemoonApplication)?.state?.let { it.session.leftFront(); it.flushStores() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Edge-to-edge with bar icons for the resolved appearance (settings → appearance → mode), not the system's alone:
        // a phone in light mode with teemoon in dark would otherwise draw dark icons over the black ground.
        applyBars()
        super.onCreate(savedInstanceState)
        // Every return to the foreground asks near.ai again for a record that failed as unavailable, so the header stops
        // reading the offline answer without a manual re-verify (device review 2026-11-27), and now also for a record past its
        // hour or missing its key: the refetch the next send would start, started at the return (backlog #52, iOS
        // teemoonApp scenePhase .active → refreshOnReturn (iOS v1.3.0)). ConfidentialSession.refreshOnReturn keeps both rules.
        lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_START) (application as? TeemoonApplication)?.state?.session?.refreshOnReturn()
        })
        if (savedInstanceState == null) intent?.getStringExtra(TurnService.EXTRA_OPEN_THREAD)?.let { openThread.value = it }
        if (savedInstanceState == null) { receiveExport(intent); receiveShare(intent) }
        val opened = ChatDatabase.open(this)
        val chatDb = when (opened) { is ChatDatabase.Open.Ready -> opened.db; is ChatDatabase.Open.Failed -> opened.db }
        val dao = chatDb.chatDao()
        // ONE AppState per process, as iOS has one for the app's life: it owns the on-device engine. A second MainActivity
        // (the system recreating the screen, a launch into a fresh task) used to build a second AppState — a second
        // engine cache — and the next on-device turn refused with "not enough free memory (needs 3482 MB, 2506 MB
        // available)" while the first engine was still resident (Pixel 10 Pro, 2026-10-03). Built from the APPLICATION
        // context, so outliving an activity leaks none.
        val holder = application as? TeemoonApplication
        val app = holder?.state ?: AppState(applicationContext, dao).also { holder?.state = it }
        // the store failed to open: the app runs on an in-memory stand-in, and no held-send cleanup or release runs against it
        app.heldSends.standIn = opened is ChatDatabase.Open.Failed
        // iOS's `--uitesting` seeding: a debuggable build launched with the extras configures its places from
        // host key files pushed into the app's private directory, before the first frame (LaunchSeeding, UiTestSeeding).
        // once per launch: the scripts' marker is spent by the launch it arms (UiTestSeeding.consumeArm). A release build
        // compiles the no-op LaunchSeeding of src/seedingOff: it never reads the extras (tools/check_release_seeds.py).
        val seedingArmed = LaunchSeeding.armed(this, intent)
        if (seedingArmed && savedInstanceState == null) LaunchSeeding.beforeRepo(this, app, intent)
        // after a delete the store scrubs its files (ChatDatabase.maintenance): deleted text must not stay readable there
        // a dev build's restore being settled holds the sweep (DevStartup; a store build's never does)
        val attachmentFiles = ai.teemoon.chat.AttachmentFiles(java.io.File(filesDir, "attachments"), io = Dispatchers.IO,
            held = { DevStartup.holdsAttachments(applicationContext) })
        val repo = ChatRepository(dao, app.search, maintenance = ChatDatabase.maintenance(chatDb, CoroutineScope(Dispatchers.IO)), files = attachmentFiles)
        // Image files no row names, and anything an interrupted import or send left pending (IMAGES.md §1).
        if (savedInstanceState == null) CoroutineScope(Dispatchers.IO).launch { runCatching { repo.sweepAttachmentFiles() } }
        // a delete the last process was killed in the middle of is finished now, off the main thread (ChatDeletion.resume)
        // also when the activity is restored in a new process; once per process (resume's own). Not over the stand-in store, which holds none of them
        if (opened !is ChatDatabase.Open.Failed) app.chatDeletion.resume(store = repo::delete, gone = { gone -> repo.visibleThreads().first { l -> l.none { it.id == gone } } },
            after = { app.forgetKeptConversations() }, stillStored = repo::hasThread)
        // A record a reply went out on while it was still being checked has settled: the stored marks follow it
        // (SentBeforeConfirmed.settle — a pass clears, a hard fail marks), and so do the chats on screen.
        app.session.onRecordSettled = { key, raw ->
            val outcome = ai.teemoon.chat.SentBeforeConfirmed.Outcome.entries.firstOrNull { it.rawValue == raw }
            if (outcome != null && outcome != ai.teemoon.chat.SentBeforeConfirmed.Outcome.UNSETTLED) {
                app.openChats.values.forEach { it.resolveSentMarks(key, outcome) }
                CoroutineScope(Dispatchers.IO).launch { runCatching { repo.settleSentBeforeConfirmed(key, outcome) } }
            }
        }
        // The long-thread seed needs the repository, so it runs here rather than in the block above.
        if (seedingArmed && savedInstanceState == null) LaunchSeeding.afterRepo(this, app, repo, intent)?.let { seedRoute = it }
        // A saved near.ai setup can outlive its model: move it to what near.ai serves (iOS ContentView's .task,
        // guarded the same way — a UI test's world is seeded and must not be rewritten by a live list). Outside the
        // debuggable block above: a release build is where the retired setups are.
        val uiTesting = seedingArmed && LaunchSeeding.uiTestingFlag(intent)
        if (!uiTesting) app.healRetiredNearAIModelsFromLive()
        val storeFailure = (opened as? ChatDatabase.Open.Failed)?.reason
        val startRoute = seedRoute
        setContent {
            val appearance by app.settings.appearanceChanges.collectAsState()
            @Suppress("UNUSED_VARIABLE") val v = appearance
            // settings → appearance → mode: automatic follows the phone, dark / light override it (resolvesDark)
            val dark = resolvesDark(app.settings.appAppearanceMode, isSystemInDarkTheme())
            // the bars follow the resolved appearance, so a mode picked in settings restyles them at once
            LaunchedEffect(dark) { applyBars(dark) }
            // the theme (1.2.0): theme cards replace the tint, so the tint is no longer passed (a saved one maps to a theme, AppSettings.appTheme)
            // the chat's quick theme switch (JumpCharacter.kt) previews over the saved theme and saves through the same setter
            // as the appearance page's theme cards
            val themeSwitcher = remember { ThemeSwitcher(saved = { app.settings.appTheme }, save = { app.settings.appTheme = it }) }
            TeemoonTheme(dark = dark, theme = themeSwitcher.shownSpec, materialFrom = themeSwitcher.savedSpec, fontDesign = app.settings.appFontDesign, fontSize = app.settings.appFontSize, fontWidth = app.settings.appFontWidth) {
                CompositionLocalProvider(LocalThemeSwitcher provides themeSwitcher) { ThemeRowHost { Root(app, repo, storeFailure, startRoute, openThread, incomingExport, incomingShare) } }
            }
        }
    }

    private companion object {
        /** Transparent bars with light icons, regardless of the system theme. */
        val DARK_BARS: SystemBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        /** Transparent bars with dark icons, for the light ground. */
        val LIGHT_BARS: SystemBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
    }

    /** The mode against the system's uiMode now; before AppState exists (the very first frame) the mode reads as automatic. */
    private fun resolvedDark(): Boolean {
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val mode = (application as? TeemoonApplication)?.state?.settings?.appAppearanceMode ?: AppAppearanceMode.AUTOMATIC
        return resolvesDark(mode, systemDark)
    }

    private fun applyBars(dark: Boolean = resolvedDark()) {
        val style = if (dark) DARK_BARS else LIGHT_BARS
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        // the manifest theme's ground is dark (the launch frame); the window takes the mode's own at once
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(if (dark) 0xFF000000.toInt() else 0xFFF5F4F2.toInt()))
        applySplashTheme()
    }

    /**
     * The launch frame follows the mode (no black flash in light, no white flash in dark). Before the app runs only the
     * theme draws: automatic reads values / values-night; a mode picked in settings tells the system which theme the NEXT
     * start's splash takes (docs/ANDROID_NATIVE.md).
     */
    private fun applySplashTheme() {
        val mode = (application as? TeemoonApplication)?.state?.settings?.appAppearanceMode ?: return
        runCatching { splashScreen.setSplashScreenTheme(splashThemeFor(mode)) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyBars()   // uiMode changed: automatic re-reads it; a picked mode keeps its bars
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Root(app: AppState, repo: ChatRepository, storeFailure: String? = null, startRoute: Route? = null,
                 openThread: MutableStateFlow<String?> = remember { MutableStateFlow(null) },
                 incomingExport: MutableStateFlow<IncomingExport.Arrival?> = remember { MutableStateFlow(null) },
                 incomingShare: MutableStateFlow<ai.teemoon.app.imaging.ShareIn.Draft?> = remember { MutableStateFlow(null) }) {
    // iOS: the chat is the root; the chats list, the Where sheet and settings are sheets over it. The current
    // thread is the newest one on launch (or a fresh one when there is none) and follows the user's picks.
    var currentThreadId by rememberSaveable { mutableStateOf<String?>(null) }
    // ChatsListView's "+" posts .teemoonNewChat so ChatView's private draft clears: a new chat never inherits the
    // composer. Here the chat screen is keyed by (thread, this count) — the draft carried into the new chat before
    // (the B10 journey, 2026-10-04), and "new chat" from an empty chat keeps its thread id, so the id alone is not enough.
    var newChatCount by rememberSaveable { mutableStateOf(0) }
    var route by rememberSaveable(stateSaver = RouteCodec.saver) { mutableStateOf<Route?>(startRoute) }
    // #35 (A2) at expanded width (DuoLayout.kt): the list is a sidebar beside the chat. Its fold is ours, saved like the route,
    // so a rotation or a process death comes back folded or not as it was; back never touches it.
    val sidebarFold = rememberSaveable(saver = SidebarFold.saver) { SidebarFold() }
    val windowDensity = LocalDensity.current
    val expanded = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.let { w -> with(windowDensity) { DuoLayout.expanded(w.width.toDp().value, w.height.toDp().value) } }
    JankScreenState(route?.let { RouteCodec.encode(it).substringBefore(':') } ?: "launch")   // debug builds only: names the screen in JankStats lines
    var focusEpoch by remember { mutableStateOf(0) }   // bumped each time the chat comes back in front (ChatScreen.focusEpoch)
    // A tapped "reply ready" notification: open its chat, over whatever was showing.
    val tappedThread by openThread.collectAsState()
    LaunchedEffect(tappedThread) {
        val id = tappedThread ?: return@LaunchedEffect
        currentThreadId = id; route = Route.Chat(id); openThread.value = null
    }
    // An import, from the picker or an export opened/shared to teemoon: one dry run for both, then the page's confirm
    // (IMPORT_NEAR.md §5; iOS ChatImportModel.check, cdea210c). Nothing is written before the tap on "import".
    val importContext = LocalContext.current
    // the activity Play's review card is shown over (StoreReview); LocalContext may be a wrapper around it
    val reviewActivity = remember(importContext) { generateSequence(importContext) { (it as? android.content.ContextWrapper)?.baseContext }.firstNotNullOfOrNull { it as? android.app.Activity } }
    // #35: a vertical hinge that separates the window (WindowInfoTracker's FoldingFeature: the Duo's gap, a half-opened book
    // foldable) carries the split (DuoLayout.split); none, and the list is 320 dp
    val hinge by produceState<DuoLayout.Hinge?>(null, reviewActivity, windowDensity) {
        val activity = reviewActivity ?: return@produceState
        androidx.window.layout.WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).collect { info ->
            value = info.displayFeatures.filterIsInstance<androidx.window.layout.FoldingFeature>()
                .firstOrNull { it.orientation == androidx.window.layout.FoldingFeature.Orientation.VERTICAL && it.isSeparating }
                ?.let { f -> with(windowDensity) { DuoLayout.Hinge(f.bounds.left.toDp().value, f.bounds.right.toDp().value, vertical = true) } }
        }
    }
    fun checkImport(open: () -> java.io.InputStream, about: ImportFile, delete: (() -> Boolean)? = null) = app.chatImport.check(open = open, store = repo, about = about, delete = delete,
        // IMAGES.md §3: an export's data: images through the isolated decoder; payloads set aside while the file streams.
        images = repo.attachmentFiles?.let { ai.teemoon.app.imaging.ImportImageIngest(ai.teemoon.app.imaging.IsolatedImageDecoder(importContext), it) },
        spillDir = java.io.File(importContext.cacheDir, "import-spill"))
    // An export that arrived by intent (IncomingExport) opens the import page at its confirm: the dry run reads it and
    // writes nothing, so a file shared from another app never writes chats without a tap in teemoon (pm 2026-11-01).
    val arrived by incomingExport.collectAsState()
    LaunchedEffect(arrived) {
        val arrival = arrived ?: return@LaunchedEffect
        incomingExport.value = null
        // one import at a time (iOS onOpenURL's `guard !isBusy`): a file arriving mid-check or mid-import is dropped,
        // and the running import's copy is left for it to read
        if (!IncomingExport.receive(arrival.copy, app.chatImport.isBusy, importContext.cacheDir)) return@LaunchedEffect
        app.chatImport.dismiss(); app.chatImport.opened(ChatImportRunner.Opener.ARRIVAL); route = Route.NearImport; checkImport(arrival.open, arrival.about)
    }
    // the offer to delete the export, asked once the import page has closed (v9, D4), over whatever it closed to
    val exportDelete by app.chatImport.exportDelete.collectAsState()
    ExportDeleteAlert(exportDelete, onDelete = app.chatImport::deleteExport, onNotNow = app.chatImport::keepExport, onDismissFailure = app.chatImport::dismissDeleteFailure)
    fun toChat() { route = currentThreadId?.let { Route.Chat(it) } ?: Route.Threads }
    /** The import flow left (cancel, back, or done) back to what opened it: settings › chats, or the chat a file arrived over. */
    fun importLeft(to: ChatImportRunner.Opener) { if (to == ChatImportRunner.Opener.ARRIVAL) toChat() else route = Route.ChatsSettings }
    // The chats that have a message, as the store last said (null until it has): new chat's "is this chat empty?".
    val storedWithMessages = remember { arrayOfNulls<Set<String>>(1) }
    // New chat returns its id at once and writes the row off the main thread (ChatStoreWork.newChat, 1.2.2: this ran
    // repo.newOrCurrentThread under runBlocking and held the frame for a read and an insert). The current chat is
    // reused while it is empty by the store's list AND by its open screen (a question just asked is on screen before
    // the store's list hears of it), as newOrCurrentThread reused it, so a tap never piles up empty rows.
    fun newChat(): String {
        val id = app.chatStoreWork.newChat(currentThreadId, now = System.currentTimeMillis(),
            isEmpty = { cur -> storedWithMessages[0]?.contains(cur) == false && app.openChats[cur]?.state?.value?.messages.isNullOrEmpty() },
            newId = { "t-" + System.currentTimeMillis() }, create = { tid, at -> repo.createThread(tid, at) })
        currentThreadId = id; return id
    }
    // A share (ShareIn) opens a NEW chat on the last-used place with the shared items as its draft, never sent.
    var sharedDraft by remember { mutableStateOf<ai.teemoon.app.imaging.ShareIn.Draft?>(null) }
    val shared by incomingShare.collectAsState()
    LaunchedEffect(shared) {
        val draft = shared ?: return@LaunchedEffect
        incomingShare.value = null
        sharedDraft = draft; newChatCount++; route = Route.Chat(newChat())
    }
    // WhereSheetView.firstRunPush: a first-run row pushed settings' own screens. While it is up, back returns to the
    // sheet (not places & keys) and a SAVE ends the sheet in chat (iOS).
    var firstRunPush by rememberSaveable { mutableStateOf(false) }
    // The page that opened the key form, which it returns to (FormOpener). Trust's "add a near.ai key" returns to the trust
    // sheet, where the button has flipped to "switch" in place (iOS
    // testAddingAKeyFlipsTheEncryptedModelCTAWithoutReopeningTheSheet; the E8 journey, 2026-10-04); settings' cloud keys
    // and home machines do the same (2026-11-06).
    var formOpener by rememberSaveable(stateSaver = RouteCodec.saver) { mutableStateOf<Route?>(null) }
    fun formParent(): Route = FormOpener.parent(formOpener)
    // The one way to a form: it says who asked. The opener is not cleared when the form goes: the page sliding out still needs its
    // parent, or its pop reads as a swap to another stack and nothing slides.
    fun openForm(form: Route, from: Route?, firstRun: Boolean = false) { firstRunPush = firstRun; formOpener = from; route = form }
    // A paste on its way from the card to its page, and that page's keys: in memory, never saved, and gone when the page is left (FoundKeysPage).
    val pasted: PasteHandoff = viewModel()
    androidx.compose.runtime.SideEffect { if (route != Route.AddKeys) pasted.elsewhere() }
    fun found(paste: ai.teemoon.providers.KeyPaste.Layout) { pasted.land(paste); route = Route.AddKeys }
    // ChatView's showActiveModelDetail: the active model's card, presented large over the chat.
    var activeModelCard by remember { mutableStateOf<Pair<KnownModel, ModelBrowserDoor>?>(null) }
    var activeModelShown by remember { mutableStateOf<Pair<KnownModel, ModelBrowserDoor>?>(null) }
    activeModelCard?.let { activeModelShown = it }
    val parentOf: (Route) -> Route? = { r ->
        routeParent(r, firstRunPush, ::formParent) { currentThreadId?.let { Route.Chat(it) } }
    }
    var showStoreFailure by remember { mutableStateOf(storeFailure != null) }
    if (showStoreFailure) AlertFor(storeFailureAlert(storeFailure) { showStoreFailure = false })
    // `remember`, because `.map` in composition builds a NEW Flow on every recomposition, which restarts
    // collectAsState and drops back to the `false` initial — so the "threads have loaded" edge below could fire
    // more than once, and the first-launch branch re-runs `newChat()`. Lint names it FlowOperatorInvokedInComposition.
    val threadsFlow = remember(repo) { repo.threads().map { it to true } }
    val threadsLoaded by threadsFlow.collectAsState(initial = emptyList<ThreadEntity>() to false)
    val threads = threadsLoaded.first
    val visibleFlow = remember(repo) { repo.visibleThreads().onStart { app.chatDeletion.ready() }.map { it to true } }
    val visibleLoaded by visibleFlow.collectAsState(initial = emptyList<ThreadEntity>() to false)
    if (visibleLoaded.second) storedWithMessages[0] = visibleLoaded.first.mapTo(HashSet()) { it.id }
    // a delete-all takes every row off at the tap and a single delete takes its own row off at the tap; the store work
    // follows off the main thread (ChatStoreWork.wipeAll, ChatDeletion, 1.2.2). Both hide sets apply: listedChats
    val wipingThreads by app.chatStoreWork.wiping.collectAsState()
    val deletingThreads by app.chatDeletion.hidden.collectAsState()
    val visibleThreads = remember(visibleLoaded, wipingThreads, deletingThreads) { listedChats(visibleLoaded.first, app.chatStoreWork, app.chatDeletion) }
    val wipeFailed by app.chatStoreWork.wipeFailed.collectAsState()
    wipeFailed?.let { f -> AlertFor(AlertSpec(ChatStoreWork.WIPE_FAILED_TITLE, ChatStoreWork.wipeFailedMessage(f), listOf("ok" to app.chatStoreWork::dismissWipeFailure), onDismiss = app.chatStoreWork::dismissWipeFailure)) }
    LaunchedEffect(threadsLoaded.second) {
        if (!threadsLoaded.second || route != null) return@LaunchedEffect
        currentThreadId = threads.maxByOrNull { it.timestamp }?.id ?: newChat()
        toChat()
    }
    // Back: a sheet pops to its parent; the chat (the root on iOS, which has no back) opens the list; the list exits.
    // Predictive: while the gesture is in flight the current screen follows the finger (a sheet sinks, a push
    // slides toward its edge, the chat recedes); a completed gesture navigates, a cancelled one springs back.
    var backProgress by remember { mutableStateOf(0f) }
    var backActive by remember { mutableStateOf(false) }
    var backFromRight by remember { mutableStateOf(false) }
    // at expanded width back from the chat is the activity's: it never reopens a folded list (DuoLayout.backEnabled)
    PredictiveBackHandler(enabled = DuoLayout.backEnabled(route, expanded)) { progress ->
        try {
            backActive = true
            progress.collect { backProgress = it.progress; backFromRight = it.swipeEdge == androidx.activity.BackEventCompat.EDGE_RIGHT }
            // the import page's gesture leaves it as its back button does: before 2026-11-01 it skipped leave(), holding a
            // confirmed file and the arrival's cached copy past the flow's end
            // the import page's gesture leaves it as its cancel does: back to what opened it
            if (route == Route.NearImport) importLeft(app.chatImport.cancel(importContext.cacheDir))
            // #35 V2: at expanded width a page the two-column settings list opened goes back to the chat (the list is beside it)
            else when (val r = route) { is Route.Chat -> route = Route.Threads; null -> Unit; else -> if (expanded && DuoLayout.settingsColumnRoot(r)) toChat() else parentOf(r)?.let { route = it } }
        } finally { backActive = false; backProgress = 0f }
    }
    // the back gesture's offset settles on the quick spring (teemoon's: Compose's default spring(), unchanged)
    val backOffset by animateFloatAsState(backProgress, Motion.quick(), label = "back")
    val providers by app.providers.collectAsState()
    val selectedId by app.selectedId.collectAsState()
    val catalogRevision by app.catalogStore.revision.collectAsState()
    val problem by app.configProblem.collectAsState()
    val place = providers.firstOrNull { it.id == selectedId }
    // The session bumps `changes` on every mutation (iOS: @Observable); the snapshot is re-read exactly then.
    val sessionVersion by app.session.changes.collectAsState()
    // The audit index is observable on iOS; here its revision re-keys the snapshot, so a fetch landing redraws the ladder.
    val auditRevision by AuditIndex.shared.revision.collectAsState()
    // TrustLadderView's 8 s "can't reach verifier" timer: never while a check is still running (VerifierTimeout).
    var verifierTimedOut by remember { mutableStateOf(false) }
    LaunchedEffect(app.session) { VerifierTimeout.follow(app.session) { verifierTimedOut = it } }
    val reverify = { verifierTimedOut = false; app.reverify() }
    val retryVerification = { verifierTimedOut = false; app.retryVerification() }
    // The snapshot reads "now" for its ages ("refreshed 1 min ago", "checked just now"): remembered without a clock it
    // said "1 min ago" for days (pm audit-index sweep 2026-11-06, #3). A minute's tick re-reads it.
    val minute by produceState(0L) { while (true) { kotlinx.coroutines.delay(60_000); value += 1 } }
    // the one-time incident sheet's "seen" (IncidentSheetSeen): a close re-derives the sheet and the lock in the snapshot
    val incidentSeenRevision by app.incidentSheets.revision.collectAsState()
    val trust = remember(sessionVersion, place, auditRevision, verifierTimedOut, minute, incidentSeenRevision, currentThreadId) {
        place?.let { trustSnapshot(app.session, it, timedOut = verifierTimedOut, audit = AuditIndex.shared, incidentSeen = app.incidentSheets::isSeen, openChat = currentThreadId) } }
    val networkSatisfied by app.network.isSatisfied.collectAsState()
    val mergeNotice by app.mergeNotice.collectAsState()
    val pulls by app.downloads.downloads.collectAsState()
    val localJobs by app.localDownloads.jobs.collectAsState()
    // #65 1a/4a: what the empty chat shows (FirstRunCard decides), and its rows' actions (today's routes and the one-tap get)
    val deviceCatalog = remember { ai.teemoon.providers.LocalModelCatalog.forDevice(app.socModelForUi) }
    var firstRunAsk by remember { mutableStateOf<FirstRunCard.InlineAsk?>(null) }
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    val firstRunState = run {
        val arrivingModel = place?.localModelID?.let { id -> deviceCatalog.firstOrNull { it.id == id } }?.takeIf { !app.localStorage.isInstalled(it) }
        FirstRunCard.state(hasSetups = providers.isNotEmpty(), loadFailed = false,
            arriving = arrivingModel?.let { m -> FirstRunCard.Arriving(m, localJobs[m.id]?.fraction, localJobs[m.id]?.let { j -> CellularDownloadGate.waitingLabel(j.network, j.parked) }) },
            catalog = deviceCatalog, totalBytes = app.totalMemBytes(), enabled = FirstRunRedesign.ON, installed = app.localStorage::isInstalled)
    }
    val firstRunActions = FirstRunActions(
        onPhone = {
            (firstRunState as? FirstRunCard.State.SetUp)?.phone?.let { phone ->
                when (val tap = FirstRunCard.tap(phone, app.network.isMobileData, app.network.isConstrained)) {
                    FirstRunCard.Tap.Use, is FirstRunCard.Tap.Start -> { firstRunAsk = null; app.startAndSelect(phone.model) }
                    // the question expands in the card, not an alert
                    is FirstRunCard.Tap.Ask -> firstRunAsk = FirstRunCard.inlineAsk(tap.reason, phone.model)
                }
            }
        },
        onComputer = { openForm(Route.AddPlace(null, AddEditProviderModel.CustomStart.COMPUTER), from = route, firstRun = true) },
        onCloud = { firstRunPush = true; route = Route.CloudKeyPicker },
        onDownloadAnyway = { (firstRunState as? FirstRunCard.State.SetUp)?.phone?.let { app.startAndSelect(it.model); app.answerCellularDownload(firstRunAsk?.downloadNetwork) }; firstRunAsk = null },
        onWaitForWiFi = { (firstRunState as? FirstRunCard.State.SetUp)?.phone?.let { app.startAndSelect(it.model); app.answerCellularDownload(firstRunAsk?.waitNetwork) }; firstRunAsk = null },
        onElsewhere = { route = Route.Where },
        onRestart = { (firstRunState as? FirstRunCard.State.Downloading)?.download?.model?.let { app.startAndSelect(it) } },
    )
    val residentEngines by app.residentEngines.collectAsState()
    val cellularPrompt by app.pendingCellularDownload.collectAsState()
    val localRunnable by app.localRunnable.collectAsState()
    // What is on disk, read once per launch and whenever the downloader's jobs change (a job ending is a file landing or failing).
    LaunchedEffect(localJobs.keys) { app.refreshLocalRunnable() }
    val localFailures by app.localDownloads.failures.collectAsState()
    var deleteFailure by remember { mutableStateOf<String?>(null) }
    val hostContext = LocalContext.current
    val previews by repo.previews().collectAsState(initial = emptyList())
    val firstUsers by repo.firstUserTexts().collectAsState(initial = emptyList())
    val developerMode by app.developerMode.collectAsState()
    // 1.1.2 exposure filter (4A / D1 / Q1): the published, unheld near.ai incidents, and which chats the rule marks — read off the
    // main thread from the chats with a sealed message inside a window; re-read when the index or the list changes, and each minute
    val exposureIncidents = remember(auditRevision) { ai.teemoon.chat.ExposureFilter.incidents(AuditIndex.shared) }
    var exposure by remember { mutableStateOf(ai.teemoon.chat.ExposureFilter.State.NONE) }
    // The filter is offered to any near.ai user (iOS; the maintainer, pm 2026-12-06 12:30): a near.ai place or key, a sealed
    // message, or an imported near.ai chat. The store is read even with no incident loaded: history alone loads the audits index too.
    val hasNearAI = providers.any { it.isNearAI }
    var nearaiHistory by remember { mutableStateOf(ai.teemoon.chat.NearAIHistory.History(sealed = false, imported = false)) }
    LaunchedEffect(visibleThreads, minute) { nearaiHistory = withContext(Dispatchers.IO) { repo.nearAIHistory() } }
    val nearaiUser = ai.teemoon.chat.ExposureFilter.isNearAIUser(configured = hasNearAI, sealedHistory = nearaiHistory.sealed, importedHistory = nearaiHistory.imported)
    LaunchedEffect(exposureIncidents, visibleThreads, minute, nearaiUser) {
        val now = System.currentTimeMillis()
        exposure = if (exposureIncidents.isEmpty()) ai.teemoon.chat.ExposureFilter.State.NONE
        else withContext(Dispatchers.IO) { ai.teemoon.chat.ExposureFilter.state(exposureIncidents, repo.exposureCandidates(ai.teemoon.chat.ExposureFilter.windows(exposureIncidents, now)), nearaiUser = nearaiUser, nowMs = now) }
    }
    // The incident sheet and the filter read the audits index the trust sheet loads (same host, its 1 h TTL and ETag): a near.ai
    // setup or near.ai history loads it with the chat, not only when the trust sheet opens, or a published incident never reaches the chat or the list
    LaunchedEffect(nearaiUser) { if (nearaiUser) app.loadAuditIndex() }
    val deleteScope = rememberCoroutineScope()
    // a key Brave accepted in settings › search re-asks the offer's question once the user is back on the chat (#67): the
    // chat or a sheet over it (the list, where, trust). Every other page waits; returnedToChat is a no-op until a key was accepted.
    val onSettingsPage = SettingsPages.contains(route)
    LaunchedEffect(currentThreadId, onSettingsPage) { if (!onSettingsPage) app.returnedToChat() }
    // Q1: the expert view's incidents row opens the list already filtered; any other way in opens it unfiltered
    // (ChatsListEntry: the incident sheet's and the expert row's link open it on the exposure filter; ChatFilterBTest drives it)
    val listEntry = remember { ChatsListEntry() }
    // at expanded width the sidebar keeps the entry's filter: the list is still on screen after the redirect below
    LaunchedEffect(route) { if (route != Route.Threads && !expanded) listEntry.left() }
    // #35: at expanded width the list is the sidebar, not a sheet: a way to it (the incident sheet's link, the expert row,
    // a rotation from a phone-width list) unfolds the sidebar and shows the chat beside it
    LaunchedEffect(expanded, route) {
        if (expanded && route == Route.Threads) { sidebarFold.show(); route = currentThreadId?.let { Route.Chat(it) } ?: Route.Chat(newChat()) }
    }
    val reasoningPicks by app.reasoningPicks.collectAsState()
    // developer mode's reasoning for the selected model: the chip's level, the where sheet's bar, the levels page
    val reasoningUi = remember(place, developerMode, reasoningPicks, catalogRevision) { app.reasoningUi(place, developerMode) }
    val groundingEnabled by app.groundingEnabled.collectAsState()

    // Sheets as on iOS (ContentView / ChatView / E2EETitleBlock): the chat is always underneath; the chats list, Where,
    // settings and trust are bottom sheets over it — medium then large detents, trust at large, a grabber on the list
    // and Where; Where's children (add, edit, browse, download) stack a second, full sheet. A push inside the
    // settings sheet slides horizontally.
    val chatRoute = currentThreadId?.let { Route.Chat(it) }
    val sheetA: Route? = FormOpener.sheetA(route)
    // The where sheet's "show only" for this open (IMAGES.md §4e): none from the chip, "reads images" from the can't-see
    // routes; kept while the sheet's own screens (a browser, a key form) come and go, cleared when it goes down.
    var whereShowOnly by remember { mutableStateOf(emptySet<ModelBrowserQuery.Filter>()) }
    LaunchedEffect(sheetA == null) { if (sheetA == null) whereShowOnly = emptySet() }
    // WhereSheetView's .task runs on EVERY presentation. Here the sheet's content stays composed while it is hidden, so
    // its LaunchedEffect(Unit) refreshed the machines once per process: a model the server had since unloaded still
    // read "warm" on the next open (the C6 journey, 2026-10-04). Each showing is counted, and the refresh keys on it.
    var whereShowings by remember { mutableIntStateOf(0) }
    LaunchedEffect(sheetA == Route.Where) { if (sheetA == Route.Where) whereShowings++ }
    val sheetB: Route? = FormOpener.sheetB(route)
    // #35: how sheet A presents — today's sheet below expanded width; at expanded width where is a popover, trust a dialog
    val surfaceA = FormOpener.surface(sheetA, formOpener)
    val presentationA = DuoLayout.presentation(surfaceA, sheetB, expanded, firstRunPush)
    val whereAnchor = remember { WhereChipAnchor() }
    // #35 V2: where "+" is, for the attach card above it at expanded width
    val plusAnchor = remember { WhereChipAnchor() }
    val backKind = backPreview(route, sheetA, sheetB, parentOf)
    // new chat from the list's "+" / the sidebar's compose — and, folded at expanded width, the chat bar's compose (#35 call 6)
    val newChatFromList: () -> Unit = { newChatCount++; route = Route.Chat(newChat())
        // ask for a review if appropriate (iOS's "+"): Play's card in the Play bundle, nothing in the GitHub APK
        ChatListBuckets.requestReviewIfAppropriate(app.settings) { reviewActivity?.let(StoreReview::request) } }
    // the chats list: the sheet on a phone, the sidebar at expanded width (#35) — one call, so both get every rule
    val threadsList: @Composable (Boolean) -> Unit = { asSidebar -> androidx.compose.runtime.key(if (asSidebar) listEntry.opens else 0) { ThreadsScreen(
            sidebar = asSidebar, selectedId = if (asSidebar) currentThreadId else null,
            threads = visibleThreads,
            // the list's filters (ChatFilter): the exposure filter is the first and only one; the incidents row and the sheet open on it
            exposure = exposure, filters = listOf(exposure.chatFilter()),
            initialFilter = listEntry.initialFilter,
            // "delete these chats", confirmed: each goes as a single delete does (the open chat cleared first)
            onDeleteMany = { ids ->
                // off the main thread (audit 2026-11-26): the open turns are told first, then the store deletes on IO, then the
                // kept conversations are forgotten and an open deleted chat is replaced — the single delete's order
                deleteScope.launch {
                    app.deletingThreads += ids
                    // a failure mid-list (#65 lows2): the chats still stored are the user's again — unmarked, so they can send without a relaunch
                    // what follows runs for the chats that went, a failed delete's too (#65 lows3), before its error goes on
                    ExposureDelete.run(ids, tellOpen = { id -> app.openChats[id]?.threadDeleted() }, delete = { id -> repo.delete(id) }, io = Dispatchers.IO,
                        stillStored = repo::hasThread, survived = { left -> app.deletingThreads -= left; left.forEach { app.openChats[it]?.threadRestored() } },
                        deleted = { gone ->
                            app.forgetKeptConversations()
                            app.heldSends.forget(gone)   // #65 4a rule 5: a deleted chat's hold goes with it
                            if (currentThreadId in gone) { currentThreadId = null; route = route.afterOpenChatDeleted(newChat()) }
                        })
                }
            },
            onOpen = { currentThreadId = it; route = Route.Chat(it) },
            onNew = newChatFromList,
            onClose = { toChat() },
            hapticsEnabled = app.settings.shouldPlayHaptics,
            onSearch = app::searchThreads,
            onFallbackSearch = { q -> repo.fallbackThreadsMatching(q) },
            // ChatsListView.deleteThread: deleting the OPEN chat clears it first (a fresh chat under the list, which stays up) so the
            // transcript never sits on a thread the store no longer has.
            onDelete = { id ->
                // a chat still answering is told first: its turn stops and writes nothing to the deleted thread (A4)
                app.deletingThreads += id   // every send guard of the chat reads it from the tap on, landed or not
                app.openChats[id]?.threadDeleted()
                // the row leaves now and the store delete runs off the main thread (ChatDeletion: it ran under runBlocking
                // here and held the frame for the whole delete; 1.2.2, the maintainer 2026-12-17); a failed one comes back with an alert
                app.chatDeletion.delete(id, store = repo::delete,
                    gone = { gone -> repo.visibleThreads().first { l -> l.none { it.id == gone } } },
                    after = { app.forgetKeptConversations(); app.heldSends.forget(setOf(id)) },   // its text must not outlive it in a kept on-device conversation (iOS); nor its hold (#65 4a rule 5)
                    failed = { app.deletingThreads -= id; app.openChats[id]?.threadRestored() }, stillStored = repo::hasThread)
                if (id == currentThreadId) { currentThreadId = null; route = route.afterOpenChatDeleted(newChat()) }
            },
            deleteFailed = app.chatDeletion.failed.collectAsState().value, onDismissDeleteFailure = app.chatDeletion::dismissFailure,
            // the row menu's rename (the maintainer's pick, via pm, 2026-11-30): the name, or none when cleared, source manual
            onRename = { id, name -> deleteScope.launch { repo.rename(id, name) } },
            previews = previews.associate { it.threadId to ai.teemoon.inference.BraveAnswersFormat.cleanSaved(it.content) },
            firstUsers = firstUsers.associateBy { it.threadId },
            initialQuery = app.listSearchMemory.query, onQueryChanged = { app.listSearchMemory.query = it }, freshOpen = app.listSearchMemory.freshOpens,
            onOpenHit = { id, hit ->
                // The transcript lands where the match is: the fraction is computed against the message's content, read
                // by id off the main thread (ChatStoreWork.openHit, 1.2.2: this read every message of the chat under
                // runBlocking to find one).
                app.chatStoreWork.openHit(hit, content = repo::messageContent) { fraction ->
                    app.deepLink.deposit(id, hit.messageID, fraction)
                    currentThreadId = id; route = Route.Chat(id)
                }
            },
        ) } }
    val screen: @Composable (Route?) -> Unit = { r -> NavTrace.section("screen:" + NavTrace.name(r)) { when (r) {
        null -> Unit   // the store has not answered yet
        Route.Threads -> threadsList(false)

        is Route.Chat -> androidx.compose.runtime.key(r.threadId, newChatCount) {
            val vm: ChatViewModel = viewModel(key = r.threadId) {
                // The place is read at SEND time from the store, never captured: this lambda outlives the composition that
                // created the view model, and a captured `place` sent a turn to the previous provider after a switch.
                ChatViewModel(repo = repo, threadId = r.threadId, provider = { app.providers.value.firstOrNull { it.id == app.selectedId.value } }, credential = app::credentialFor, groundingKey = app::groundingKey, searchKeyTurnedOff = app::searchKeyTurnedOff, localContextTokens = app::localContextTokens, session = app.session, onFirstToken = app::recordUse,
                    systemPrompt = { app.settings.systemPrompt }, onBraveKey = { app.setBraveKey(it) }, makeTransport = app::transportFor,
                    // generated titles (CHAT_TITLES.md): the setting read per use; the chat's own transport (cloud only in 1.2.0)
                    generatedTitlesEnabled = { app.settings.generatedTitlesEnabled }, makeTitleTransport = app::titleTransportFor, searchRetry = app.searchRetry,
                    reasoningControl = app::reasoningControl, beforeSend = app.firstSendKind::beforeSend,
                    canSeeImages = app::canSeeImages, recheckHomeImages = app::recheckHomeImages, isOnline = { app.network.isSatisfied.value }, imageBytes = { repo.attachmentBytes(it.path) },
                    keyRevision = app.credentials::keyRevision,
                    threadReady = { app.chatStoreWork.ready(r.threadId) },
                    // #65 4a: the app's one held-send machine
                    heldSends = app.heldSends,
                    // rule 4: a held release never starts while any chat's turn is live
                    anyTurnLive = { app.openChats.filterKeys { it != r.threadId }.values.any { it.turnLive() } },   // ANOTHER chat's turn, a stopping one too (turnLive)
                    // a phone-only question's own retry goes to its phone model: its place, when it runs here and is not arriving
                    phonePlace = { id -> app.providers.value.firstOrNull { it.localModelID == id }
                        ?.takeIf { app.heldModelRunnable(id) && id !in app.localDownloads.jobs.value.keys } },
                    // item 6: a model in this phone's catalogue can run here (once downloaded); one that is not, never
                    phoneCanRun = { id -> app.localCatalog.any { it.id == id } },
                    isDeleted = { r.threadId in app.deletingThreads },
                    // a place deleted or edited under a waiting send is not the one tapped for (1.2.2)
                    placeStands = { p -> app.providers.value.any { TapPlace.of(it) == TapPlace.of(p) } },
                    addressStands = { p -> app.providers.value.any { it.id == p.id && it.endpoint == p.endpoint } })
                    .also { created -> app.openChats[r.threadId] = created; created.onCleared = { app.openChats.remove(r.threadId, created) } }
            }
            // A turn outlives the foreground: the service holds the process up while it runs, and says so when it
            // lands. TurnNotificationPolicy decides what is said; this only supplies the facts.
            val appContext = hostContext.applicationContext
            // ASKED IN CONTEXT, at the first send — not at launch. The value is only legible once there is a turn
            // to outlive the foreground, and teemoon has never asked for a permission before, so the first one
            // should arrive attached to the thing it buys. Denying it costs only the telling: the service still
            // runs and the turn still finishes, which is why nothing here re-asks or blocks on the answer.
            val askNotifications = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()) { }
            var asked by rememberSaveable { mutableStateOf(false) }
            // The title request that follows a reply keeps the reply's service until it ends (fix/120-bg-title); released only if held.
            val titleHeld = remember(vm) { java.util.concurrent.atomic.AtomicBoolean(false) }
            vm.onTitleWork = { holding ->
                if (holding) titleHeld.set(TurnService.holdForTitle())
                else if (titleHeld.getAndSet(false)) TurnService.releaseTitle(appContext)
            }
            // Opening the chat, or coming back to it from the background, retries a title that dropped on the wire, once (ON_START is
            // replayed when the observer is added, so the open counts).
            androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_START) { vm.retryDroppedTitle() }
            vm.onTurn = { inFlight, outcome, _ ->
                if (TurnNotificationPolicy.serviceRuns(inFlight)) {
                    if (!asked && appContext.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        asked = true
                        askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    }
                    TurnService.start(appContext)
                }
                else TurnService.finish(appContext,
                    TurnNotificationPolicy.notification(false, foreground, outcome), r.threadId)
            }
            // null until Room answers: an `emptyList()` initial restored an empty thread first, so every thread opened on the
            // moon for a beat and the cold-open landing had nothing to land on
            val persisted by repo.messages(r.threadId).collectAsState(initial = null)
            LaunchedEffect(persisted?.size) { persisted?.let { vm.restore(it) } }
            val images by repo.attachments(r.threadId).collectAsState(initial = emptyList())
            LaunchedEffect(images, persisted?.size) { if (images.isNotEmpty()) vm.applyAttachments(images) }
            val landing = remember(r.threadId) { app.deepLink.consume(r.threadId) }
            // IMAGES.md §4: the system photo picker (no media permission), each pick decoded in the isolated process.
            val imageDecoder = remember { ai.teemoon.app.imaging.IsolatedImageDecoder(appContext) }
            var pendingPick by remember { mutableStateOf<kotlinx.coroutines.CompletableDeferred<List<android.net.Uri>>?>(null) }
            val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(ai.teemoon.app.imaging.ImageCaps.CLOUD_PER_SEND)) { uris ->
                pendingPick?.complete(uris); pendingPick = null
            }
            // IMAGES.md §4a: the system camera writes into our FileProvider (no CAMERA permission is declared, so none is
            // asked); the photo is decoded in the isolated process like any pick, and the capture file is deleted after.
            var pendingShot by remember { mutableStateOf<kotlinx.coroutines.CompletableDeferred<Boolean>?>(null) }
            val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> pendingShot?.complete(ok); pendingShot = null }
            val hasCamera = remember { android.content.Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).resolveActivity(hostContext.packageManager) != null }
            val saveScope = rememberCoroutineScope()
            // not while the near.ai incident sheet is up: the keyboard would rise over it (it focuses once the sheet closes)
            ChatScreen(focusEpoch = focusEpoch, underSheet = coversChat(route, presentationA) && presentationA != DuoLayout.Presentation.SIDEBAR, focusOnEmpty = trust?.incidentSheet == null, vm = vm, sharedDraft = sharedDraft, onSharedDraftTaken = { sharedDraft = null },
                takePhoto = if (!hasCamera) null else ({ taken ->
                    val dir = java.io.File(hostContext.cacheDir, "camera").apply { mkdirs() }
                    val shot = java.io.File(dir, java.util.UUID.randomUUID().toString() + ".jpg")
                    try {
                        val uri = androidx.core.content.FileProvider.getUriForFile(hostContext, hostContext.packageName + ".files", shot)
                        val ok = kotlinx.coroutines.CompletableDeferred<Boolean>().also { pendingShot = it }
                        camera.launch(uri)
                        if (ok.await() && shot.length() > 0) { taken(); ai.teemoon.app.imaging.PickedImages.read(hostContext.contentResolver, uri, imageDecoder) } else null
                    } finally { shot.delete() }
                }),
                onShareImage = { img ->
                    repo.attachmentFiles?.resolve(img.path)?.takeIf { it.isFile }?.let { file ->
                        val uri = androidx.core.content.FileProvider.getUriForFile(hostContext, hostContext.packageName + ".files", file)
                        // ClipData, the type and a read grant: the Sharesheet then previews it (ImageShare); the plain sheet, nothing added
                        hostContext.startActivity(ai.teemoon.app.imaging.ImageShare.of(uri.toString(), img.mime).chooser())
                    }
                },
                onCopyImage = { img ->
                    repo.attachmentFiles?.resolve(img.path)?.takeIf { it.isFile }?.let { file ->
                        val uri = androidx.core.content.FileProvider.getUriForFile(hostContext, hostContext.packageName + ".files", file)
                        Clipboard.copy(hostContext, ai.teemoon.app.imaging.ImageClip.of(uri.toString(), img.mime).clipData())
                    }
                },
                onSaveImage = { img ->
                    repo.attachmentFiles?.resolve(img.path)?.takeIf { it.isFile }?.let { file ->
                        saveScope.launch(Dispatchers.IO) {
                            // a file that can't be read is a failed save, as a refused write is: nothing new shows (the maintainer 2026-11-07)
                            val saved = runCatching { file.readBytes() }.getOrNull()?.let { ai.teemoon.app.imaging.ImageSave.of(img.id, img.mime).write(hostContext.contentResolver, it) } != null
                            ai.teemoon.app.imaging.ImageSave.toastAfter(saved)?.let { words ->
                                kotlinx.coroutines.withContext(Dispatchers.Main) { android.widget.Toast.makeText(hostContext, words, android.widget.Toast.LENGTH_SHORT).show() }
                            }
                        }
                    }
                },
                pasteDataUrl = { url -> kotlinx.coroutines.withContext(Dispatchers.IO) {
                    ai.teemoon.app.imaging.ComposerPaste.dataUrlBytes(url)?.let { imageDecoder.decode(it) }
                        ?: ai.teemoon.app.imaging.ImageDecodeFrame.Rejected(ai.teemoon.app.imaging.ImageRejection.UNSUPPORTED_FORMAT)
                } },
                pasteImages = { uris -> kotlinx.coroutines.withContext(Dispatchers.IO) { ai.teemoon.app.imaging.PickedImages.readPasted(appContext.contentResolver, uris, appContext.packageName, imageDecoder, Clipboard.ownImageCopies) } },
                pickImages = { max, onChosen ->
                    val chosen = kotlinx.coroutines.CompletableDeferred<List<android.net.Uri>>().also { pendingPick = it }
                    photoPicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    // The launcher's ceiling is fixed when it is registered, so it is the larger limit; the composer passes
                    // what is left under the limit that applies (4 on this phone's model). One past it is read so that
                    // ComposerImages says "up to n images per message"; the rest are not read at all.
                    // the count goes to the composer before any read: its tiles show while the photos are read and decoded
                    val uris = chosen.await().take(max + 1); onChosen(uris.size)
                    uris.map { ai.teemoon.app.imaging.PickedImages.read(appContext.contentResolver, it, imageDecoder) }
                },
                // ChatView.chatTitle (iOS): the same rule as the list row (kit rowtitle), else "chat". The place lives in the where chip.
                title = ThreadListTitle.header(threads.firstOrNull { it.id == r.threadId }?.title, firstUsers.firstOrNull { it.threadId == r.threadId }),
                renameTo = renameInitial(threads.firstOrNull { it.id == r.threadId }?.title, firstUsers.firstOrNull { it.threadId == r.threadId }),
                onRename = { name -> deleteScope.launch { repo.rename(r.threadId, name) } },
                whereModel = place?.let { WhereProviderPresentation.chipLabel(it, app.catalogStore) },
                wherePlace = place?.let { WhereProviderPresentation.chipPlace(it) },
                whereLocality = place?.let { WhereLocality.of(it) },
                whereProgress = place?.localModelID?.let { id -> localJobs[id]?.fraction },
                whereProgressLabel = place?.localModelID?.let { id -> localJobs[id]?.let { j -> CellularDownloadGate.waitingLabel(j.network, j.parked) } },
                // The chip's long-press menu (iOS): the card for the model answering now, and its id.
                onModelInfo = if (place?.model?.isNotEmpty() == true) ({ activeModelCard = app.activeModelCard() }) else null,
                onCopyModelID = { place?.model?.let { Clipboard.copy(hostContext, it) } },
                whereNeedsDownload = place?.localModelID?.let { id -> localJobs[id] == null && id !in localRunnable } ?: false,
                trust = trust, hasProvider = place != null, hasAnySetup = providers.isNotEmpty(),
                // #65 4a: hold while the active phone model downloads; release when its file is on the phone
                heldModelID = place?.localModelID,
                heldInstalled = app::heldModelRunnable,
                heldRecheck = app::recheckHeldDownloads,
                // #65 1a/4a: the empty chat's card
                firstRun = { FirstRunCardView(firstRunState, firstRunActions, ask = firstRunAsk) },
                firstRunShown = firstRunState != FirstRunCard.State.Hidden,
                // #65 F1/F2: the fix-it card for the active cloud setup
                keyFixFor = { kind -> place?.takeIf { it.requiresAPIKey && !it.isLocal && !it.isSelfHosted }?.let { ai.teemoon.providers.KeyFixModel(kind, it, app.probeCatalog()) } },
                keyFixStore = app.keyFixStore,
                onOpenKeyPage = { url -> runCatching { uriHandler.openUri(url) } },
                // Re-read when the place or the route changes: a key is saved from a settings route, never mid-chat.
                hasKey = remember(place, route) { place?.let(app.credentials::hasCredential) ?: true },
                onBack = { route = Route.Threads },
                // D1: the exposure divider after this chat's last marked message (the incident's one-time sheet is the root's, below)
                exposureDivider = remember(persisted, exposureIncidents, minute) { persisted?.let { ai.teemoon.chat.ExposureFilter.divider(it, exposureIncidents, System.currentTimeMillis()) } },
                onOpenSettings = { route = Route.Settings },
                onOpenWhere = { route = Route.Where },
                hasModel = place?.model?.isNotBlank() ?: true,
                // a computer's models are the where sheet's rows; a cloud place's list opens, where an id can also be typed
                onChooseModel = { route = if (place != null && WhereLocality.of(place) == WhereLocality.CLOUD) Route.Browse(place.id) else Route.Where },
                // "no api key" › "add a key": THIS setup's form, over the chat; save and cancel return to the chat (iOS ChatView,
                // keylessProviderToEdit). It opened the where sheet, and the form's save landed there (proof clip, 2026-11-28).
                onAddKey = place?.let { p -> { openForm(Route.EditPlace(p.id), from = route) } },
                // near.ai rejected the key (1.1.2): the active setup's form, which holds its key; save and cancel return to the chat
                onFixKey = place?.let { p -> { openForm(Route.EditPlace(p.id), from = route) } },
                singleTurn = place?.answersSingleTurnOnly == true,
                onOpenTrust = { route = Route.Trust },
                onRetryVerification = retryVerification,
                developerMode = developerMode,
                whereLevel = reasoningUi.chipLevel,
                webSearchState = webSearchChipState(hasProvider = place != null, hasKey = app.hasBraveKey(), groundingEnabled = groundingEnabled),
                modelTakesTools = place?.modelSupportsTools != false,
                // Same as iOS: no key → the search settings; a key → toggle.
                onWebSearchChip = { if (!app.hasBraveKey()) route = Route.Search else app.setGroundingEnabled(!groundingEnabled) },
                // Re-read when a download starts or ends: the general file landing beside the NPU bundle ends the offer.
                imageDownloadOffer = remember(place, localRunnable, localJobs) { place != null && imageDownloadOffered(app.localImagesNeedSecondDownload(place), downloading = place.localModelID?.let { localJobs[it] } != null) },
                onImageDownload = { place?.let(app::startImageModelDownload) },
                consoleRecovery = { e -> ProviderPresets.consoleRecovery(
                    isBraveGrounding = e.source is LlmError.Source.BraveGrounding,
                    errorHost = e.url?.let { runCatching { URI(it).host }.getOrNull() },
                    sourceLabel = (e.source as? LlmError.Source.Provider)?.name, activeProvider = place) },
                groundingAttached = groundingEnabled && place?.let { ProviderCapability.BUILT_IN_GROUNDING in it.capabilities } == false,
                chosenPlace = place?.answering,
                onDisableWebSearchAndRetry = { app.setGroundingEnabled(false); vm.disableWebSearchAndRetry() },
                onCopy = { text -> Clipboard.copy(hostContext, text) },
                scrollToMessageId = landing?.messageID,
                hapticsEnabled = app.settings.shouldPlayHaptics,
                // the can't-see state (IMAGES.md §4d): the where sheet, half size, "reads images" on
                onChooseImageModel = { whereShowOnly = setOf(ModelBrowserQuery.Filter.VISION); route = Route.Where },
                phoneImagesNever = place?.let(app::imagesRefused) == true,
                // the permanent refusal's "use <smaller model>": an equipped phone model that fits this phone
                smallerPhoneModel = place?.takeIf(app::imagesRefused)?.let { here -> providers.firstOrNull { p -> p.isLocal && p.id != here.id && app.canSeeImages(p) } }
                    ?.let { p -> WhereProviderPresentation.modelLabel(p) to { app.select(p.id) } },
            )
        }

        Route.Where -> WhereSheet(
            providers = providers, selectedId = selectedId, problem = problem, onSelect = app::select, hasKey = app::hasKey,
            // read the resident set here so a load or an eviction behind the sheet redraws warm/cold
            phoneWarm = residentEngines.let { { p: Provider -> app.isPhoneWarm(p) } },
            // the catalogue revision: a list that lands behind the sheet adds or drops "· images"
            readsImages = catalogRevision.let { { p: Provider -> app.canSeeImages(p) } },
            imagesOnDevice = ai.teemoon.providers.LocalModelCatalog.phoneReadsImages(waitingOnSecondDownload = providers.any(app::localImagesNeedSecondDownload)),
            imagesRefused = app::imagesRefused, phoneFits = app::phoneImagesFit,
            onDownload = { id -> route = Route.Download(id) },
            recents = app.recentlyUsed(),
            // WhereSheetView.selectRecent: activate, then dismiss — as a ready row does (onActivate below). This only
            // activated, and the sheet stayed up over the chat it had just switched (Pixel, 2026-10-06).
            onActivateRecent = { app.activateRecent(it); toChat() },
            onAddPlace = { preset, custom -> openForm(Route.AddPlace(preset, custom), from = Route.Where) },
            onFirstRunPush = { push ->
                if (push == FirstRunPush.CLOUD_KEY) { firstRunPush = true; route = Route.CloudKeyPicker }
                else openForm(Route.AddPlace(null, AddEditProviderModel.CustomStart.COMPUTER), from = Route.Where, firstRun = true)
            },
            onEdit = { id -> openForm(Route.EditPlace(id), from = Route.Where) },
            // A keyed preset's "browse" row opens the model browser (WhereSheetView.openBrowse); the parameter's default is
            // the edit screen, and leaving it unset sent "browse near.ai" to "edit place" — caught by the screen audit.
            onBrowse = { id -> route = Route.Browse(id) },
            onBrowseShowOnly = { id, f -> route = Route.Browse(id, showOnly = f) },
            initialShowOnly = whereShowOnly, onShowOnlyChange = { whereShowOnly = it },

            // the filter's "k of n": the saved list through the browser's own predicate; the revision redraws it
            listCount = catalogRevision.let { { p: Provider, f: Set<ModelBrowserQuery.Filter> -> app.listCount(p, f) } },
            onBack = { app.dismissProblem(); toChat() },
            // Read the store's revision here so a count that lands behind the sheet redraws its row.
            policyFor = { f -> catalogRevision; app.getPolicy(f) },
            networkSatisfied = networkSatisfied,
            mergeNotice = mergeNotice, onDismissMergeNotice = app::dismissMergeNotice,
            pulls = pulls, onCancelPull = { app.downloads.cancel(it) },
            onActivate = { row -> app.activate(row.modelID, row.provider); toChat() },
            onUnequip = { row -> app.unequip(row.modelID, row.provider) },
            onDeleteFromServer = { row -> app.deleteFromServer(row) { deleteFailure = it } },
            onRefreshHome = app::refreshHome, refreshKey = whereShowings, onRetryPull = { ref, base -> app.downloads.start(ref, base) },
            deleteFailure = deleteFailure, onDismissDeleteFailure = { deleteFailure = null },
            downloads = localJobs.mapValues { it.value.fraction }, downloadNames = localJobs.mapValues { it.value.model.displayName }, downloadFailures = localFailures,
            installed = app.localStorage::isInstalled, localModelFor = app.localStorage::catalogEntry,
            installedBytesFor = { app.localStorage.installedBytes(it.id) }, availableMB = app.availableMBForUi(), totalMemBytes = app.totalMemBytes(),
            // On mobile data the sheet asks first and stays open (WhereSheetView+Actions); otherwise back to the chat.
            onStartDownload = { if (app.startAndSelect(it) && app.pendingCellularDownload.value == null) toChat() }, onCancelDownload = { app.localDownloads.cancel(it) }, onDeleteWeights = app::deleteWeights,
            cellularPrompt = cellularPrompt, onAnswerCellular = { net -> app.answerCellularDownload(net); if (net != null) toChat() },
            parkedDownloads = localJobs.filterValues { it.parked }.keys,
            reasoningBar = reasoningUi.bar, onOpenReasoning = { route = Route.ReasoningLevels },
            // #35 V2: the inspector closes by its circled X, as the sheet does
            showClose = true,
        )

        Route.ReasoningLevels -> {
            val choice = place?.let { app.reasoningChoice(it) }
            // no level here any more (developer mode turned off, another model): back to the where sheet
            if (choice == null || reasoningUi.bar == null) route = Route.Where
            else ReasoningLevelsPage(reasoningUi, onPick = { level -> choice.pick(level.takeIf { it != choice.setup.control.let(ai.teemoon.inference.ReasoningLevel::defaultLevel) }) }, onBack = { route = Route.Where })
        }

        is Route.AddPlace -> {
            val model = remember(r) {
                AddEditProviderModel(AddEditProviderModel.Mode.Add,
                    startsCustom = r.custom != null, customStart = r.custom ?: AddEditProviderModel.CustomStart.COMPUTER,
                    initialPreset = r.presetName?.let { n -> Provider.presets.firstOrNull { it.name == n } }).also { it.store = app.providerStore; it.catalogStore = app.catalogStore; it.probeCatalog = app.probeCatalog() }
            }
            // A setup SAVED from a first-run push ends the sheet, not just the push: the user came to start chatting, and
            // the composer with the chip naming their new model is that (the save made it current). Popping to the picker
            // asked them to pick again; popping to the sheet showed a list of one. Cancel still pops (parentOf).
            // opened from a filtered where sheet, its model rows carry the filters (IMAGES.md §4e "Into a provider's models")
            // ...and so does one saved from a form the where sheet itself opened (1.2.2: save, a checkmark, then the chat). Settings' own
            // list and the trust ladder get their page back, the new row on it (FormOpener.afterAdding). Back goes back one page, as the gesture does.
            val pulls by app.downloads.downloads.collectAsState()
            // back, or any other way off this route: the form is still drawn while it slides away, and a save's check still out must not save (AddEditProviderModel.leave)
            val gone = route != r || LocalSheetLeaving.current?.now == true   // ...its sheet let go to leave (IosSheet) included
            androidx.compose.runtime.SideEffect { if (gone) model.leave() else model.returned() }
            AddEditProviderScreen(model, onDone = { FormOpener.afterAdding(firstRunPush, formOpener).let { to -> firstRunPush = false; if (to == null) toChat() else route = to } },
                onCancel = { parentOf(r)?.let { route = it } }, pushed = formParent() !is Route.Chat, downloads = pulls, downloadCenter = app.downloads, showOnly = whereShowOnly, hapticsEnabled = app.settings.shouldPlayHaptics, isShown = { route == r })
        }

        is Route.EditPlace -> {
            val p = providers.firstOrNull { it.id == r.providerId }
            if (p == null) route = Route.Where
            else {
                val model = remember(r) { AddEditProviderModel(AddEditProviderModel.Mode.Edit(p)).also { it.store = app.providerStore; it.catalogStore = app.catalogStore; it.probeCatalog = app.probeCatalog() } }
                val pulls by app.downloads.downloads.collectAsState()
                val gone = route != r || LocalSheetLeaving.current?.now == true   // ...its sheet let go to leave (IosSheet) included
                androidx.compose.runtime.SideEffect { if (gone) model.leave() else model.returned() }
                AddEditProviderScreen(model, onDone = { route = formParent() }, pushed = formParent() !is Route.Chat, onDownload = { route = Route.Download(p.id) }, downloads = pulls, onCancelDownload = { app.downloads.cancel(it) }, showOnly = whereShowOnly, hapticsEnabled = app.settings.shouldPlayHaptics, isShown = { route == r })
            }
        }

        Route.Trust -> {
            // TrustLadderView's .task: fetch the audit index so digest-gated miniaudits can appear (no entry → no link).
            LaunchedEffect(Unit) { app.loadAuditIndex() }
            val t = trust
            if (t == null) toChat()
            else {
                val context = LocalContext.current
                // backlog #60: the card's X. The dismissal is read here, at the root, and nowhere in the snapshot: the lock, tint,
                // verdict, sheet and send gate are built without it (IncidentCardDismissalTest's scan).
                val cardDismissals by app.incidentCards.revision.collectAsState()
                val incidentCard = remember(t, cardDismissals) { IncidentCardDismissal.card(t.incidents, app.incidentCards::isDismissed) }
                TrustScreen(snapshot = t, onBack = { toChat() }, onReverify = reverify,
                    incidentCard = incidentCard, onDismissIncidentCard = app.incidentCards::dismiss,
                    onShowExposed = if (exposure.reachableFromExpert) ({ listEntry.showExposed(); route = Route.Threads }) else null,
                    onCopyScript = { script ->
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        cm.setPrimaryClip(ClipData.newPlainText("teemoon_verify.py", script))
                    },
                    // The way out of a chat that cannot be attested. Resolved here because only this side knows
                    // whether a USABLE near.ai key exists — EncryptedModelCTA gates on exactly that, and a keyless
                    // setup must NOT open the picker: the pick would die at send with "no api key", which is a
                    // worse place to learn it than the button.
                    // Re-read whenever the route comes back here, not only when the list changes: saving a KEY on the
                    // form over this sheet leaves the provider list as it was, and the button kept saying "add a key"
                    // until the sheet was reopened — iOS's build 36-38 regression, reproduced here by the E8 journey.
                    encryptedModelCTA = remember(providers, route) {
                        val nearAI = ProviderHealing.nearAIProvider(providers, selectedId)
                        EncryptedModelCTA.resolve(nearAI, hasKey = nearAI != null && app.credentials.facts(nearAI).byID)   // the sealed yes/no, not the key
                    },
                    onEncryptedModelCTA = { cta ->
                        when (cta) {
                            is EncryptedModelCTA.SwitchToNearAI -> route = Route.Browse(cta.provider.id, encryptedOnly = true)
                            // No usable key: the key form, editing the legacy setup when there is one.
                            is EncryptedModelCTA.AddNearAIKey -> openForm(cta.existing?.let { Route.EditPlace(it.id) } ?: Route.AddPlace(Provider.nearAI.name, null), from = Route.Trust)
                        }
                    })
            }
        }

        Route.Settings -> SettingsRootScreen(
            managedCount = WhereLocality.managed(providers).size, developerMode = developerMode, onSetDeveloperMode = app::setDeveloperMode,
            onOpenAppearance = { route = Route.Appearance }, onOpenChats = { route = Route.ChatsSettings }, onOpenSearch = { route = Route.Search },
            onOpenPlaces = { route = Route.PlacesHub }, onOpenCredits = { route = Route.Credits }, onBack = { toChat() },
            versionLine = VersionLine.current(hostContext), onCopyVersion = { Clipboard.copy(hostContext, it) }, haptics = app.settings.shouldPlayHaptics,
            devPages = DevPages.all.map { p -> p.label to { route = Route.Dev(p.key) } },
            // #35 V2: the two-column list marks the open page's category
            selected = if (expanded) DuoLayout.settingsCategory(surfaceA) else null)
        Route.Appearance -> AppearanceSettingsScreen(app.settings, onBack = { route = Route.Settings })
        // ChatsSettingsView.deleteAll: `currentThread = nil` — the chat under the sheet starts fresh, never left showing a
        // transcript the store no longer has (the delete-all journey caught it still drawn behind "no chats yet", 2026-10-04).
        // Delete all moves at once: every row leaves the list on the tap and the wipe runs off the main thread (ChatStoreWork.
        // wipeAll, 1.2.2: it ran under runBlocking here); the fresh chat's row is written after the wipe, in the same queue.
        // A failed wipe brings back what the store still holds and says how many chats are left.
        Route.ChatsSettings -> ChatsSettingsScreen(app.settings, onDeleteAllChats = {
                app.openChats.values.forEach { it.threadDeleted() }
                app.forgetLastPassing()   // which near.ai host and model were used, and when, goes with the chats (audit L4)
                val wiping = threads.mapTo(HashSet()) { it.id }
                app.deletingThreads += wiping
                app.chatStoreWork.wipeAll(wiping, store = repo::deleteAll,
                    remaining = { repo.visibleThreads().first().mapTo(HashSet()) { it.id } },
                    gone = { ids -> repo.threads().first { l -> l.none { it.id in ids } } },
                    after = { survivors ->
                        app.forgetKeptConversations()   // a deleted chat's text must not outlive it in a kept on-device conversation
                        // #65 4a rule 5: nor its hold — the chats wiped, never a hold made in a new chat while the wipe ran
                        // (review of the pin-refusal round, item 7). The raw key goes only when unreadable and every chat is gone.
                        app.heldSends.afterDeleteAll(wiping, survivors)
                        app.deletingThreads -= survivors
                        survivors.forEach { app.openChats[it]?.threadRestored() }
                    })
                currentThreadId = null; newChat()
            }, onBack = { route = Route.Settings },
            onImport = { app.chatImport.opened(ChatImportRunner.Opener.SETTINGS); route = Route.NearImport }, onOpenSystemPrompt = { route = Route.SystemPrompt })
        Route.NearImport -> {
            val context = LocalContext.current
            val importState by app.chatImport.state.collectAsState()
            val importScope = rememberCoroutineScope()
            // The system picker, presented from the page (IMPORT_NEAR.md §5). near's export is .json; a file manager that
            // labels it octet-stream still offers it, and a file that is not an export is refused by its first element.
            val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) {
                    app.chatImport.dismiss()
                    // only a picked file may be offered for deletion; an arrival (share, open-with) never is
                    importScope.launch(Dispatchers.IO) { checkImport({ context.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException(uri.toString()) }, ImportFileInfo.of(context.contentResolver, uri),
                        ImportFileInfo.deleter(context, uri)) }
                }
            }
            // An arrival's cached copy goes when the flow ends, as iOS deletes its Inbox copy (7a259ec5); never mid-import.
            fun end() { app.chatImport.close(); IncomingExport.discard(context.cacheDir) }
            NearImportScreen(importState, onChooseFile = { pick.launch(arrayOf("application/json", "application/octet-stream")) },
                // "done" closes the whole flow, back to what opened it (iOS dismiss): Settings › chats, or the chat for an arrival
                onConfirm = app.chatImport::confirm,
                onDone = { app.chatImport.done()?.let { IncomingExport.discard(context.cacheDir); importLeft(it) } },
                onDismissFailure = ::end,
                onBack = { importLeft(app.chatImport.cancel(context.cacheDir)) })
        }
        Route.SystemPrompt -> SystemPromptScreen(app.settings, onBack = { route = Route.ChatsSettings })
        Route.Search -> SearchSettingsScreen(
            activeProviderHasBuiltInGrounding = place?.let { ProviderCapability.BUILT_IN_GROUNDING in it.capabilities } == true,
            storedKey = app.braveKey(), groundingEnabled = groundingEnabled, onSaveKey = { app.setBraveKey(it) }, onSetEnabled = app::setGroundingEnabled, onKeyAccepted = app::braveKeyAccepted,
            onCopySensitive = { Clipboard.copySensitive(hostContext, it) }, onBack = { route = Route.Settings })
        Route.Credits -> CreditsScreen(onBack = { route = Route.Settings })
        is Route.Dev -> DevPages.all.firstOrNull { it.key == r.key }?.content?.invoke { route = Route.Settings }
        Route.PlacesHub -> PlacesKeysScreen(
            cloud = providers.filter { WhereLocality.of(it) == WhereLocality.CLOUD }, home = providers.filter { WhereLocality.of(it) == WhereLocality.HOME },
            subtitle = { p -> placeManageSubtitle(p, app.storedKind(p), app.hasKey(p) || app.credentialForEndpoint(p.endpoint).isNotBlank()) },
            onFound = { firstRunPush = false; found(it) },
            // the provider first (CloudKeyProviderPickerScreen): a form already filled in for one nobody had chosen was undone before anything else
            onPickProvider = { firstRunPush = false; route = Route.CloudKeyPicker },
            onConnectComputer = { openForm(Route.AddPlace(null, AddEditProviderModel.CustomStart.COMPUTER), from = r) },
            onEdit = { openForm(Route.EditPlace(it), from = r) }, onDelete = app::remove, onBack = { route = Route.Settings }, isShown = { route == r }, held = { backActive })
        Route.CloudKeyPicker -> CloudKeyProviderPickerScreen(
            presetsWithoutKey = app.credentials.presetsWithoutKey(),
            onPickPreset = { name -> openForm(Route.AddPlace(name, null), from = Route.CloudKeyPicker, firstRun = firstRunPush) },
            onPickCustom = { openForm(Route.AddPlace(null, AddEditProviderModel.CustomStart.CLOUD_KEY), from = Route.CloudKeyPicker, firstRun = firstRunPush) },
            onBack = { parentOf(r)?.let { route = it } }, onFound = if (firstRunPush) ::found else null, isShown = { route == r }, held = { backActive })
        Route.AddKeys -> FoundKeysPage(pasted, { FoundKeys(app) }, isShown = { route == r },
            onDone = { keys -> if (firstRunPush) { keys.use(); firstRunPush = false; toChat() } else route = Route.PlacesHub },
            onBack = { parentOf(r)?.let { route = it } }, hapticsEnabled = app.settings.shouldPlayHaptics)
        is Route.Browse -> {
            val p = providers.firstOrNull { it.id == r.providerId } ?: Provider.presets.firstOrNull { it.id == r.providerId }
            if (p == null) route = Route.Where
            // A restored "sealedbrowse:" route can name any setup: only near.ai on the chat wire takes an encrypted pick (1.2.2).
            else if (r.encryptedOnly && !EncryptedModelCTA.acceptsEncryptedPick(p)) route = Route.Trust
            else if (r.encryptedOnly) {
                // TrustLadderView+None's picker: what near.ai last answered with, filtered to what teemoon can seal,
                // and the fresh answer behind it so the sheet is right even on a first run (c3fb76d).
                val key = app.browseCredential(p)
                val door = ModelBrowserDoor.encryptedPicker(p, key, app.catalogStore,
                    refresh = { app.catalogStore.refresh(p, key, maxAgeMs = 3_600_000L) })
                // No selectedModel: the picker opens with no pick.
                ModelBrowserScreen(door,
                    onSelect = { m -> if (EncryptedModelCTA.acceptsEncryptedPick(p)) app.applyBrowseSelection(p, m); toChat() }, onCancel = { route = Route.Trust },
                    onCopyID = { Clipboard.copy(hostContext, it) }, developerMode = developerMode)
            }
            // What this server last answered with first, the live list behind it (WhereSheetView+Actions.browseSheet).
            // There is no shipped catalogue to fall back to: a server that has never answered opens empty and fills.
            else ModelBrowserScreen(app.browseDoor(p), selectedModel = p.model,
                // pushed from the where sheet (WhereSheetView.swift:350's .navigationDestination): back pops to it, no cancel (#17)
                onSelect = { m -> app.applyBrowseSelection(p, m); toChat() }, onCancel = { route = Route.Where }, onBack = { route = Route.Where },
                onCopyID = { Clipboard.copy(hostContext, it) },
                initialQuery = ModelBrowserQuery(filters = r.showOnly + (if (r.imagesOnly) setOf(ModelBrowserQuery.Filter.VISION) else emptySet())),
                carriedFilters = r.showOnly, developerMode = developerMode)
        }

        is Route.Download -> {
            val p = providers.firstOrNull { it.id == r.providerId }
            if (p == null) route = Route.Where
            // equipArriving: an arriving pull goes on the list immediately and is selected, as tapping a phone model in `get` does
            else OllamaDownloadScreen(provider = p, center = app.downloads, onBack = { route = Route.Where }, readsImages = ModelBrowserQuery.Filter.VISION in whereShowOnly, onStarted = { ref -> app.activate(ref, p) }, onCompleted = { ref -> app.activate(ref, p) })
        }
    } } }

    // The sheet is its own window and does not see the activity's navigation-bar inset: read it here and pad inside.
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // The sources sheet (SourceStackChipView's .sheet): the chip asks, the root presents, as every sheet here.
    var sourcesSheet by remember { mutableStateOf<List<GroundingSource>?>(null) }
    // The attach sheet (IMAGES.md §4d): the "+" asks, the root presents; a button dismisses it before acting.
    var attachSheet by remember { mutableStateOf<AttachSheetRequest?>(null) }
    var attachShown by remember { mutableStateOf<AttachSheetRequest?>(null) }
    attachSheet?.let { attachShown = it }
    var sourcesShown by remember { mutableStateOf<List<GroundingSource>>(emptyList()) }
    sourcesSheet?.let { sourcesShown = it }
    BoxWithConstraints(Modifier.fillMaxSize().background(TeemoonColors.background)) {
        val screenHeightDp = maxHeight.value
        val windowWidthDp = maxWidth.value
        // UIKit at the large detent: the presenter recedes — scaled to 0.92 from its top edge, pushed down under the
        // sheet's top, 10pt corners — so the chat's bar is not visible above a large sheet (measured on the tag).
        val sheetLift = remember { mutableFloatStateOf(0f) }
        val liftPush = with(LocalDensity.current) { 56.dp.toPx() }
        // Behind a presented sheet the chat is scenery: hidden from accessibility, as UIKit's presentation makes the
        // presenter (TalkBack read the transcript under the chats list; the structure audit saw it too, 2026-09-09).
        // (the where popover leaves the list and the chat usable, so they stay readable under it, #35)
        Box(Modifier.fillMaxSize().semantics { if (DuoLayout.chatIsScenery(presentationA)) hideFromAccessibility() }.graphicsLayer {
            val l = sheetLift.floatValue
            // and a back gesture on the chat (it opens the list) recedes it with the finger (motion-pass item 1)
            val b = if (backKind == BackPreview.CHAT) backOffset else 0f
            val s = (1f - 0.08f * l) * (1f - (1f - CHAT_BACK_SCALE) * b)
            scaleX = s; scaleY = s
            transformOrigin = TransformOrigin(0.5f, 0f)
            translationY = liftPush * l
            // the chat under an open sheet is clipped every frame the sheet scrolls: Android's native round rect, not the continuous
            // path (HWUI's fast path; the maintainer 2026-12-09: "Lets just use Androids native primatives for the corners that are causibf slowdown")
            if (l > 0f || b > 0f) { shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp); clip = true }
        }) { CompositionLocalProvider(LocalSourcesPresenter provides { sourcesSheet = it }, LocalAttachPresenter provides { attachSheet = it }) {
            // #35 (A2): at expanded width the list is a sidebar beside the chat (ListDetailPaneScaffold, DuoScaffold.kt); #35 V2:
            // "who can read this?" and the where sheet share the trailing inspector beside the chat, which folds the sidebar while the chat would fall
            // under 400 dp. The chat is composed in one place for both layouts, so a fold or a turn keeps it whole (DuoChatFrame).
            val inspectorOpen = presentationA == DuoLayout.Presentation.INSPECTOR
            CompositionLocalProvider(LocalWhereAnchor provides whereAnchor.takeIf { expanded }, LocalPlusAnchor provides plusAnchor.takeIf { expanded }) {
                DuoChatFrame(expanded, sidebarFold, DuoLayout.split(windowWidthDp, hinge),
                    forceFold = inspectorOpen && DuoLayout.inspectorFoldsSidebar(windowWidthDp, hinge),
                    // where and trust share the column: a route change between them swaps its page
                    inspector = if (inspectorOpen) ({ Box(Modifier.semantics { if (sheetB != null) hideFromAccessibility() }) {
                        sheetA?.let { page0 -> SheetPages(page0, parentOf, seeking = backActive && backKind == BackPreview.PAGE, progress = backProgress, fromRightEdge = backFromRight) { page -> screen(page) } }
                    } }) else null,
                    inspectorTitle = if (surfaceA == Route.Trust) "who can read this?" else "where",
                    list = { threadsList(true) }, chat = { screen(chatRoute) }, onNew = newChatFromList, onForcedShow = { toChat() })
            }
        } }
        // Every sheet is presented on the ELEVATED palette (Theme.kt: what UIKit resolves inside a sheet in dark mode).
        // ContentView: "Resign focus when the sheet opens" — the keyboard leaves before a sheet rises over the composer.
        val focusManager = LocalFocusManager.current
        // the inspector is not modal: the keyboard stays with it (#35 V2, DuoLayout.keepsFocus)
        val sheetOpen = coversChat(route, presentationA)
        LaunchedEffect(sheetOpen) { if (sheetOpen) focusManager.clearFocus() else focusEpoch++ }
        val elevated = TeemoonColors.palette.elevated()
        var sheetAShown by remember { mutableStateOf<Route?>(null) }; var sheetBShown by remember { mutableStateOf<Route?>(null) }
        // sheet A as a sheet: everything below expanded width; at expanded width not the popover, the inspector, the settings
        // columns or the sidebar (#35)
        val sheetAAsSheet = sheetA.takeIf { presentationA == DuoLayout.Presentation.SHEET }
        sheetAAsSheet?.let { sheetAShown = it }; sheetB?.let { sheetBShown = it }
        val whereFirstRun = providers.isEmpty()   // WhereSheetView: showsFirstRun → detents [.fraction(0.76), .large]
        // iOS 26 sheets with their measured detents (IosSheet.kt); every sheet on the elevated palette.
        CompositionLocalProvider(LocalTeemoonPalette provides elevated) {
            val top = sheetAAsSheet
            // the provider list pushed from the where sheet stays at the where sheet's height
            val tops = sheetTops(if (firstRunPush && (top == Route.CloudKeyPicker || top == Route.AddKeys)) Route.Where else top, whereFirstRun, androidx.compose.ui.platform.LocalDensity.current.fontScale, androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp)
            IosSheet(visible = top != null, tops = tops, onDismiss = { toChat() }, grabber = top == Route.Threads || top == Route.Where || top == Route.ReasoningLevels, containerColor = TeemoonColors.groupedBackground, lift = sheetLift, back = { if (backKind == BackPreview.SHEET) backOffset else 0f }, traceLabel = "sheet:" + NavTrace.name(top ?: sheetAShown)) {
                // under the child sheet (the model browser over the where sheet) this sheet is scenery too
                Box(Modifier.semantics { if (sheetB != null) hideFromAccessibility() }) {
                (top ?: sheetAShown)?.let { page0 ->
                    SheetPages(page0, parentOf, seeking = backActive && backKind == BackPreview.PAGE, progress = backProgress, fromRightEdge = backFromRight) { page -> screen(page) }
                }
                }
            }
            // #35 V2 at expanded width:
            // settings take the window as two columns (the list, the open page's row marked | the page, no "‹" on it)
            // browse models (sheet B over where) is the popover off the chip — a small picker; a tap outside returns to where
            val presentationB = DuoLayout.presentationB(sheetB, expanded)
            WherePopover(visible = presentationB == DuoLayout.Presentation.POPOVER, anchor = whereAnchor.bounds, onDismiss = { (route as? Route.Browse)?.let { r -> parentOf(r)?.let { route = it } } },
                title = ai.teemoon.providers.ModelListTitle.spoken((sheetB as? Route.Browse)?.let { b -> providers.firstOrNull { it.id == b.providerId } ?: Provider.presets.firstOrNull { it.id == b.providerId } }?.let(ai.teemoon.providers.ModelListTitle::name)), width = 420.dp, heightMax = 560.dp) {
                sheetB?.let { screen(it) }
            }
            if (presentationA == DuoLayout.Presentation.COLUMNS) Box(Modifier.semantics { if (sheetB != null) hideFromAccessibility() }) {
                TwoColumnSettings(list = { screen(Route.Settings) }, page = {
                    DuoLayout.settingsPage(sheetA)?.let { page0 -> SheetPages(page0, parentOf, seeking = backActive && backKind == BackPreview.PAGE, progress = backProgress, fromRightEdge = backFromRight) { page ->
                        CompositionLocalProvider(LocalSettingsColumnRoot provides DuoLayout.settingsColumnRoot(page)) { screen(page) }
                    } }
                })
            }
            val child = sheetB
            IosSheet(visible = child != null && presentationB != DuoLayout.Presentation.POPOVER, tops = listOf(SheetDetents.LARGE), onDismiss = { if (route == Route.NearImport) importLeft(app.chatImport.cancel(importContext.cacheDir)) else route?.let(parentOf)?.let { route = it } }, grabber = false, scrimAlpha = 0.3f, containerColor = TeemoonColors.groupedBackground, back = { if (backKind == BackPreview.CHILD) backOffset else 0f }, traceLabel = "sheet:" + NavTrace.name(child ?: sheetBShown)) {
                (child ?: sheetBShown)?.let { screen(it) }
            }
            ModelCardSheet(visible = activeModelCard != null, onDismiss = { activeModelCard = null }) {
                activeModelShown?.let { (model, door) ->
                    ModelDetailScreen(model, confidentiality = model.confidentialityNote, onCopyID = { Clipboard.copy(hostContext, it) }, onBack = { activeModelCard = null },
                        liveLoader = door.liveLoader?.let { load -> suspend { load()?.firstOrNull { it.id == model.id } } },
                        offersLoader = door.offersLoader?.let { load -> suspend { load(model.id) } },
                        developerMode = developerMode)
                }
            }
            // presentationDragIndicator(.visible); detents by count (sourcesSheetTops)
            IosSheet(visible = sourcesSheet != null, tops = sourcesSheetTops(sourcesShown.size, screenHeightDp), onDismiss = { sourcesSheet = null }, grabber = true, containerColor = TeemoonColors.groupedBackground, traceLabel = "sheet:sources") {
                GroundingSourcesView(sourcesShown, onClose = { sourcesSheet = null })
            }
            // natural height, about half (a detent sized to its content); the drag indicator shown
            // #35 V2: at expanded width the attach card hangs above "+" (no scrim; a tap outside or a swipe down closes it)
            IosSheet(visible = attachSheet != null && !expanded, tops = attachSheetTops(screenHeightDp), onDismiss = { attachSheet = null }, grabber = true, containerColor = TeemoonColors.groupedBackground, traceLabel = "sheet:attach") {
                attachShown?.let { AttachSheet(it, onDismiss = { attachSheet = null }) }
            }
            AttachCard(visible = attachSheet != null && expanded, anchor = plusAnchor.bounds, onDismiss = { attachSheet = null }) {
                attachShown?.let { AttachSheet(it, onDismiss = { attachSheet = null }) }
            }
        }
        // The near.ai incident's one-time sheet (1.1.2, the maintainer's pick "B + lock tweak", the planning notes): over
        // a near.ai chat (any model) while this device hasn't seen it, on the chat's own palette as the picked render has it. Every way
        // out counts as seen (IncidentSheetSeen); "show chats that may have been exposed" opens the list filtered, as the expert row does.
        val incidentSheet = trust?.incidentSheet?.takeIf { route is Route.Chat && sourcesSheet == null && attachSheet == null && activeModelCard == null }
        IncidentSheetHost(incidentSheet, exposedCount = exposure.count, onClosed = { app.incidentSheets.markSeen(it) },
            onShowExposed = { listEntry.showExposed(); route = Route.Threads })
    }
}


/** The store couldn't open, as data (AlertSpec): one "ok"; outside tap or back is "ok" (pm 2026-12-09, match iOS: AlertFor, was Material's). */
internal fun storeFailureAlert(storeFailure: String?, onOk: () -> Unit) = AlertSpec("couldn't open your conversations",
    "your chat history is still on this device — nothing was deleted — but this build couldn't open it, so it is running without history. error: ${storeFailure ?: "unknown"}",
    listOf("ok" to onOk), onDismiss = onOk)
