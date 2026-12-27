// ports: teemoon/Views/Settings/AddKeysView.swift @ iOS port pending (1.3)
//
// #65 D1/D2, "add several keys": one box takes any paste (the maintainer 2026-12-15: "i would env from mac terminal and
// paste the KV into this and it shd work"). It takes a paste and nothing else (the maintainer's call, 2026-12-23): "paste" reads the
// clipboard once, on its tap. There is no text field, so no keyboard, no autofill and no saved instance state ever holds the text. The
// moment it lands the box draws only the keys as text, masked — every other
// run of characters is a grey bar as wide as the run (KeyPaste.redact keeps no other characters) — a light band sweeps
// down, each key gets its tint as the band reaches its line, and the rows arrive in paste order (KeyDetectionTimeline;
// Reduce Motion: the redacted paste crossfades into the list). The raw paste is never redisplayed and never kept:
// it is parsed at once and dropped. Found keys are masked, the first few and the last four, with one tap to
// show them all (1.2.2, the maintainer's call, 2026-12-22; they were shown in full), until the app leaves the foreground
// (guardRevealedKey). Each key is checked only with its own provider (AddKeysModel). A row that asks (which service, which region, which of
// brave's keys) sends nothing until its answer is tapped; the answer the text suggests is outlined, never chosen. The save tap asks an
// address out of the paste about its key first, and stops if it says no.
package ai.teemoon.app

import ai.teemoon.providers.AddEditProviderModel
import ai.teemoon.providers.AddKeysModel
import ai.teemoon.providers.AddKeysModel.Check
import ai.teemoon.providers.AddKeysModel.Row.Notice
import ai.teemoon.providers.AddKeysModel.Row.Question
import ai.teemoon.providers.FirstRunScreensCopy
import ai.teemoon.providers.KeyAddCopy
import ai.teemoon.providers.KeyChoice
import ai.teemoon.providers.KeyMask
import ai.teemoon.providers.EndpointProbe
import ai.teemoon.providers.KeyPaste
import ai.teemoon.providers.KeyService
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.ui.semantics.text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The drawing a paste becomes until the list takes over: the redacted lines and where in the timeline it is. */
private data class Landing(val layout: KeyPaste.Layout, val timeline: KeyDetectionTimeline)

/** A longer paste is read off the main thread: 4,000 lines of what env prints (180,000 characters) took 113 ms, and 290 ms the
 * first time, on a desktop JVM (2026-12-22); this many characters take 2 ms. */
private const val READ_IN_PLACE = 4_000
/** Lines of a paste the box draws; it shows about twenty, and composing thousands stopped the sweep. */
private const val DRAWN_LINES = 60

/**
 * "autodetect keys": the one card on places & keys and on "add cloud key" (the maintainer, 2026-12-26). One tap reads the clipboard once; what
 * it brings is parsed here and goes on as [onFound], or the card says that there was nothing. Paste only, no field: an Android keyboard is an
 * app, and sees what is typed. Nothing of the text is kept here, and a read still out when the page is left is dropped.
 */
@Composable
internal fun KeyPasteCard(
    onFound: (KeyPaste.Layout) -> Unit,
    /** Whether the host still shows this page: it is drawn while it slides away. */
    isShown: () -> Boolean = { true },
    /** Whether a back gesture has the page under its finger. It may be leaving: what a paste brought waits for the release, and is this page's only if it stays. */
    held: () -> Boolean = { false },
    /** Snapshots: a paste that brought nothing, or no key. */
    snapshotNothingArrived: Boolean = false,
    snapshotNoKeys: Boolean = false,
    /** The clipboard, or a long paste, being read: nothing else is read until it is done, and the page opens no menu a found page would come up under. */
    reading: androidx.compose.runtime.MutableState<Job?> = remember { mutableStateOf(null) },
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val sheetLeaving = LocalSheetLeaving.current
    var arrived by remember { mutableStateOf(!snapshotNothingArrived) }
    var noKeys by remember { mutableStateOf(snapshotNoKeys) }
    @Suppress("NAME_SHADOWING") var reading by reading
    var announced by remember { mutableStateOf<String?>(null) }
    fun here() = isShown() && sheetLeaving?.now != true
    /** A leave ended a paste that was still on its way: said when the page is in front again, never dropped in silence. */
    var cutOff by remember { mutableStateOf(false) }
    fun drop() { if (reading != null) cutOff = true; reading?.cancel(); reading = null }
    fun nothingArrived() { arrived = false; announced = "${FirstRunScreensCopy.NOTHING_ARRIVED}. ${FirstRunScreensCopy.NOTHING_ARRIVED_BODY}" }
    fun back() { if (cutOff && here()) { cutOff = false; nothingArrived() } }
    // one tap's read, in one visit: left by back, another page or the sheet let go, it is over, also when the page is shown again
    DisposableEffect(sheetLeaving) { val stop = sheetLeaving?.listen { if (it) drop() else back() }; onDispose { stop?.invoke() } }
    if (!isShown()) androidx.compose.runtime.SideEffect { drop() } else if (cutOff) androidx.compose.runtime.SideEffect { back() }
    fun paste() {
        if (reading != null || !here() || held()) return
        arrived = true; noKeys = false; announced = null; cutOff = false
        scope.launch(start = CoroutineStart.LAZY) {
            val mine = coroutineContext[Job]
            // it can land in the moment the page is left, ahead of the drop
            suspend fun over(): Boolean {
                if (held()) snapshotFlow { held() }.first { !it }
                return mine?.isActive != true || (!here()).also { if (it) cutOff = true }
            }
            try {
                val raw = try { readClipboardText(clipboard) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                if (over()) return@launch
                if (raw.isNullOrBlank()) { nothingArrived(); return@launch }
                // parsed once, for the rows and the drawing; the raw text is dropped here and never redisplayed
                val layout = if (raw.length <= READ_IN_PLACE) KeyPaste.redact(raw) else withContext(Dispatchers.Default) { KeyPaste.redact(raw) }
                if (over()) return@launch
                if (layout.result.found.isEmpty()) { noKeys = true; announced = "${FirstRunScreensCopy.NO_KEYS_FOUND}. ${FirstRunScreensCopy.NO_KEYS_FOUND_BODY}" } else onFound(layout)
            } finally { if (reading === mine) reading = null }
        }.also { reading = it; it.start() }
    }
    SectionLabel(FirstRunScreensCopy.AUTODETECT, first = true, modifier = Modifier.semantics { heading() })
    InsetGroup {
        Column(Modifier.testTag("addKeys.card")) {   // one child: the group rules between its children
            Text(FirstRunScreensCopy.PASTE_A_KEY, style = MaterialTheme.typography.bodyMedium, color = TeemoonColors.secondaryLabel, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp))
            Box(Modifier.padding(16.dp), contentAlignment = Alignment.Center) {
                // while it reads the ring stands in the word's place: the word keeps its room, undrawn, so the pill keeps its size at any text size
                val busy = reading != null
                PrimaryPill(FirstRunScreensCopy.PASTE_BUTTON, onClick = { paste() }, enabled = !busy, modifier = Modifier.testTag("key.paste").then(if (busy) Modifier.semantics { stateDescription = FirstRunScreensCopy.PASTE_READING } else Modifier),
                    label = if (!busy) null else ({ style, ink -> Box(contentAlignment = Alignment.Center) {
                        Text(FirstRunScreensCopy.PASTE_BUTTON, style = style, modifier = Modifier.alpha(0f).testTag("key.paste.word"))
                        androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp).testTag("addKeys.reading"), color = ink, strokeWidth = 2.dp)
                    } }))
            }
            if (!arrived) FormMessage(FirstRunScreensCopy.NOTHING_ARRIVED, listOf(FirstRunScreensCopy.NOTHING_ARRIVED_BODY), TeemoonColors.warningMark, titleColor = TeemoonColors.label, modifier = Modifier.testTag("addKeys.nothingArrived"))
            if (noKeys) FormMessage(FirstRunScreensCopy.NO_KEYS_FOUND, listOf(FirstRunScreensCopy.NO_KEYS_FOUND_BODY), TeemoonColors.warningMark, titleColor = TeemoonColors.label, modifier = Modifier.testTag("addKeys.none"))
        }
    }
    GroupFooter(FirstRunScreensCopy.CHECKS_KEYS)
    Announcer(announced)
}

/**
 * A paste on its way from the card to its page, given once, and then the page's found keys, with what was picked there. A turn of the phone, a fold
 * or a dark mode change can draw the page anew, in another window or another column: it finds them here (2026-12-27). In memory only: a ViewModel
 * outlives the activity's own remake and nothing else, so a process the system closed takes them along, and nothing is written. [count] tells one
 * paste's page from the next.
 */
internal class PasteHandoff : androidx.lifecycle.ViewModel() {
    private var layout: KeyPaste.Layout? = null
    private var keys: FoundKeys? = null
    var count by mutableIntStateOf(0); private set
    fun land(paste: KeyPaste.Layout) { drop(); layout = paste; count += 1 }
    fun take(): KeyPaste.Layout? = layout.also { layout = null }
    /** This paste's keys: the ones its page had before it was drawn anew, else [make]'s. */
    fun keys(make: () -> FoundKeys): FoundKeys = keys ?: make().also { keys = it }
    /** The page of [left] is left: so are its keys. A paste that came since is the next page's. */
    fun gone(left: FoundKeys) { left.model.clear(); if (keys === left) keys = null }
    private fun drop() { layout = null; keys?.let(::gone) }
    /** Drawings of the page now: one that is sliding out can still be caught and shown again. */
    var drawn = 0
    /** Another page is the one to show: a paste that never got its page goes, and keys nothing draws. */
    fun elsewhere() { layout = null; if (drawn == 0) keys?.let(::gone) }
    override fun onCleared() = drop()
}

/** One paste's keys and where they are saved. */
internal class FoundKeys(private val app: AppState, catalog: EndpointProbe.Catalog = app.probeCatalog()) {
    private val before = app.providers.value.mapTo(HashSet()) { it.id }
    val model = AddKeysModel(catalog).also {
        it.store = app.addKeysStore; it.webSearchKey = { app.braveKey().orEmpty() }
        it.saveWebSearchKey = { k -> app.setBraveKey(k)?.let { e -> throw IllegalStateException(e) } }
    }
    /** Saved on the way to a chat: that chat runs on what was just added. */
    fun use() = app.selectAdded(before)
}

/**
 * The page of found keys, one per paste: back and another paste while this page still slides away bring the same page back, which would
 * show the last paste's rows and ask for its dropped keys again.
 */
@Composable
internal fun FoundKeysPage(pasted: PasteHandoff, make: () -> FoundKeys, isShown: () -> Boolean, onDone: (FoundKeys) -> Unit, onBack: () -> Unit, hapticsEnabled: Boolean = false) =
    androidx.compose.runtime.key(pasted.count) {
        val keys = remember { pasted.keys(make) }
        DisposableEffect(Unit) { pasted.drawn += 1; onDispose { pasted.drawn -= 1 } }
        // the save tap asks a pasted address about its key first: left by then, it saves nothing (AddKeysModel.leave)
        val left = !isShown() || LocalSheetLeaving.current?.now == true
        androidx.compose.runtime.SideEffect { if (left) keys.model.leave() else keys.model.returned() }
        AddKeysScreen(keys.model, onDone = { onDone(keys) }, onBack = onBack, handed = pasted::take, hapticsEnabled = hapticsEnabled, isShown = isShown, onGone = { pasted.gone(keys) })
    }

/**
 * What a paste held, each key checked with its own provider: pushed by [KeyPasteCard] with [handed], which gives the paste once. It is in
 * memory only: with none to show (the app was closed under the page) the page goes back to where a paste begins.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddKeysScreen(
    model: AddKeysModel,
    onDone: () -> Unit,
    onBack: () -> Unit,
    handed: () -> KeyPaste.Layout? = { null },
    hapticsEnabled: Boolean = false,
    /** Whether the host still shows this page: a sheet caught on its way out then has not left. */
    isShown: () -> Boolean = { true },
    /** The host keeps [model] for a page that is only drawn anew, and this lets it go: called when the page is left. Null: whatever takes the page off the screen drops its keys. */
    onGone: (() -> Unit)? = null,
    /** Snapshots: a paste already landed (the list), with no timeline. */
    snapshotPaste: String? = null,
    /** Snapshots: the found keys shown in full. */
    snapshotShowKeys: Boolean = false,
) {
    var landing by remember { mutableStateOf(handed()?.let { l -> model.apply(l.result); Landing(l, KeyDetectionTimeline(l.result.found.size, l.lines.size)) }) }
    val brought = remember { landing != null }
    // drawn anew with its keys: the list as it stood
    val again = remember { !brought && model.rows.isNotEmpty() }
    var version by remember { mutableIntStateOf(0) }
    remember(model) { model.onChange = { version++ }; model }
    @Suppress("UNUSED_VARIABLE") val tick = version
    val reduce = LocalReduceMotion.current
    val play = rememberOnboardingHaptic(hapticsEnabled)
    val scope = rememberCoroutineScope()
    var notStored by remember { mutableStateOf(false) }
    /** 1f: the one TalkBack sentence for the paste, through a polite live region (announceForAccessibility is deprecated). */
    var announced by remember { mutableStateOf<String?>(null) }
    /** Found keys are masked until this is on; it goes back off when the app leaves the foreground. */
    var showKeys by remember { mutableStateOf(snapshotShowKeys) }
    val drawnWhole = guardRevealedKey(showKeys, onMask = { showKeys = false })
    /** The found row whose provider's list is open over the page, which stays as it is: this is no way out of it (model.leave). */
    var browsing by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(snapshotPaste) { if (model.rows.isEmpty()) snapshotPaste?.let { model.apply(KeyPaste.parse(it)) } }
    LaunchedEffect(Unit) { if (brought) model.checkAll() else if (snapshotPaste == null && model.rows.isEmpty() && isShown()) onBack() }
    // The timeline: the sweep's light ticks (one per key), then the list.
    // The drawn paste is gone before the first row is drawn: crossfading them laid one text over the other for a moment.
    val leaving = remember { Animatable(1f) }
    LaunchedEffect(landing) {
        val l = landing ?: return@LaunchedEffect
        leaving.snapTo(1f)
        if (KeyDetectionTimeline.phases(reduce).contains(KeyDetectionTimeline.Phase.SWEEPING)) {
            val keyLines = l.layout.lines.withIndex().filter { (_, line) -> line.segments.any { it is KeyPaste.RedactedLine.Segment.Key && it.found != null } }.map { it.index }
            var at = 0.0
            for (line in keyLines) { val d = l.timeline.sweepDelay(line); delay(((d - at) * 1000).toLong()); at = d; play(OnboardingMotion.Haptic.LIGHT_IMPACT) }
            delay(((KeyDetectionTimeline.SWEEP_DURATION - at) * 1000).toLong().coerceAtLeast(0))
            leaving.animateTo(0f, OnboardingSpecs.leave())
        } else delay((KeyDetectionTimeline.REDUCED_HOLD * 1000).toLong())
        landing = null
        announced = model.announcement
    }
    // its sheet, let go to leave (IosSheet): from the release, not the end of the slide, as the key form hears it
    val sheetLeaving = LocalSheetLeaving.current
    val shownNow by androidx.compose.runtime.rememberUpdatedState(isShown)
    // the page is gone: so are its keys, whatever still holds the page (Compose keeps its last drawing until the next one). Still the page to show, it is
    // drawn anew somewhere else: its keys stay, and what this drawing's scope was checking is cut off and made afresh there
    DisposableEffect(model) { onDispose { if (onGone == null) model.clear() else if (shownNow() && sheetLeaving?.now != true) model.leave() else onGone() } }
    DisposableEffect(model, sheetLeaving) {
        val stop = sheetLeaving?.listen { if (it) model.leave() else if (shownNow()) model.returned() }
        onDispose { stop?.invoke() }
    }
    // shown again while it slid away: the checks that leaving stopped
    LaunchedEffect(model.returns) { if (model.returns > 0) model.checkAll() }
    // ONE success when every check from the paste has finished; one error per batch with a rejection
    var finished by remember { mutableIntStateOf(model.checksFinished) }
    var rejected by remember { mutableIntStateOf(model.rejections) }
    LaunchedEffect(model.checksFinished) { play(OnboardingHaptics.onCount(finished, model.checksFinished, OnboardingMotion.Haptic.SUCCESS)); finished = model.checksFinished }
    LaunchedEffect(model.rejections) { play(OnboardingHaptics.onCount(rejected, model.rejections, OnboardingMotion.Haptic.ERROR)); rejected = model.rejections }

    val pageScroll = androidx.compose.foundation.rememberScrollState()
    /** The rows have risen in once: back from a list they are simply there. */
    var risen by remember { mutableStateOf(snapshotPaste != null || again) }
    val browsed = browsing?.let { id -> model.rows.firstOrNull { it.id == id } }
    val door = browsed?.let(model::modelDoor)
    // no list to show any more: it must not open by itself when one is there again
    androidx.compose.runtime.SideEffect { if (door == null) browsing = null }
    if (browsed != null && door != null) {
        androidx.activity.compose.BackHandler { browsing = null }
        androidx.compose.runtime.SideEffect { risen = true }
        ModelBrowserScreen(door, selectedModel = model.startingModel(browsed)?.id.orEmpty(), onSelect = { m -> model.chooseModel(browsed.id, m); browsing = null },
            onCancel = { browsing = null }, onBack = { browsing = null }, hapticsEnabled = hapticsEnabled)
        return
    }

    GroupedPage(topInset = 12.dp, scrollState = pageScroll, header = { NavBar(FirstRunScreensCopy.AUTODETECT, leading = { BackButton(onBack) }) }) {
            val drawing = landing != null
            if (drawing) Column(Modifier.graphicsLayer { alpha = leaving.value }.semantics { set(MotionAlpha, leaving.value) }.testTag("addKeys.paste")) {
                InsetGroup(Modifier.padding(top = 8.dp)) {
                    // room for its lines, so the sweep passes every key it found
                    landing?.let { l -> Box(Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 160.dp, max = 360.dp)) { RedactedPaste(l, reduce) } }
                }
            } else Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel(KeyAddCopy.FOUND, modifier = Modifier.weight(1f), first = true)
                    if (model.rows.any { it.found.key.isNotEmpty() }) FormButton(if (showKeys) FirstRunScreensCopy.HIDE_ALL else FirstRunScreensCopy.SHOW_ALL, onClick = { showKeys = !showKeys }, modifier = Modifier.padding(end = 16.dp).testTag("addKeys.showAll"))
                }
                val firstModelRow = model.rows.firstOrNull { model.startingModel(it) != null }?.id
                InsetGroup {
                    model.rows.forEachIndexed { i, row ->
                        val delayMs = if (reduce) 0 else (KeyDetectionTimeline(model.rows.size, 1).arrivalDelay(i) * 1000).toInt()
                        var shown by remember(row.id, model.rows.size) { mutableStateOf(risen) }
                        LaunchedEffect(row.id) { shown = true }
                        AnimatedVisibility(shown, enter = fadeIn(OnboardingSpecs.entrance(delayMs)) + (if (reduce) androidx.compose.animation.EnterTransition.None else slideInVertically(OnboardingSpecs.rise(delayMs)) { -it / 3 })) {
                            FoundRow(model, row, shown = drawnWhole, divider = i < model.rows.lastIndex, scope = scope, saysModel = row.id == firstModelRow, onBrowse = { browsing = row.id })
                        }
                    }
                }
                model.ignoredLine?.let { GroupFooter(it) }
                model.notTakenLine?.let { GroupFooter(it, modifier = Modifier.testTag("addKeys.notTaken")) }
                val waits = model.chooseModelLine
                // it can come long after the found keys were announced, and at the save tap for an address from the text
                LaunchedEffect(waits) { waits?.let { announced = it } }
                PrimaryPill(KeyAddCopy.saveN(model.saveCount), enabled = model.canSave, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp).then(if (waits != null) Modifier.semantics { stateDescription = waits } else Modifier).testTag("addKeys.save"),
                    label = { style, ink -> SaveCount(model.saveCount, style, ink) }, onClick = {
                        scope.launch { try { if (model.checkAndSave() > 0) onDone() } catch (e: CancellationException) { throw e } catch (_: Exception) { notStored = true } }
                    })
                Text(KeyAddCopy.PASTE_AGAIN, style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.tint, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).clickable { showKeys = false; onBack() }.padding(vertical = 14.dp).testTag("addKeys.again"))
            }
    }
    Announcer(announced)
    // the keystore refused: the found keys stay on the page, and nothing of the system's own words
    if (notStored) AlertFor(AlertSpec(KeyAddCopy.COULD_NOT_SAVE_KEY, "", listOf("ok" to { notStored = false }), onDismiss = { notStored = false }))
}

/** "save 3 keys": the number rolls as checks finish and picks change (KeyAddCopy.saveN's own words around it). */
@Composable
private fun SaveCount(n: Int, style: androidx.compose.ui.text.TextStyle, ink: Color) {
    val words = KeyAddCopy.saveN(n); val at = words.indexOf(n.toString())
    Row(Modifier.clearAndSetSemantics { this.text = androidx.compose.ui.text.AnnotatedString(words) }) {
        Text(words.take(at), style = style, color = ink); RollingText(n.toString(), style, ink); Text(words.drop(at + n.toString().length), style = style, color = ink)
    }
}

/** 1a/1b: the pasted lines, keys as text and masked as the rows mask them, every other run a grey bar; the sweep tints each key as it passes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RedactedPaste(l: Landing, reduce: Boolean) {
    val sweep = remember(l) { Animatable(0f) }
    LaunchedEffect(l) { if (!reduce) sweep.animateTo(1f, OnboardingSpecs.sweep()) }
    Column(Modifier.fillMaxWidth().testTag("addKeys.redacted"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        l.layout.lines.take(DRAWN_LINES).forEachIndexed { i, line ->
            val reached = !reduce && sweep.value * (l.layout.lines.size - 1).coerceAtLeast(1) >= i
            FlowRow(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                line.segments.forEach { seg ->
                    when (seg) {
                        is KeyPaste.RedactedLine.Segment.Bar -> Box(Modifier.padding(vertical = 3.dp).width((seg.width.coerceAtMost(40) * 5).dp).height(10.dp)
                            .background(TeemoonColors.fill, RoundedCornerShape(5.dp)))
                        KeyPaste.RedactedLine.Segment.Space -> Spacer(Modifier.width(5.dp))
                        is KeyPaste.RedactedLine.Segment.Key -> Text(KeyMask.masked(seg.key), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = TeemoonColors.label,
                            modifier = Modifier.background(if (reached && seg.found != null) TeemoonColors.tintFill.copy(alpha = 0.3f) else Color.Transparent, RoundedCornerShape(4.dp)))
                    }
                }
            }
        }
    }
}

/** One found key: its place, the key, masked unless [shown], and what there is to say or ask about it; the pick and the replace inline. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FoundRow(model: AddKeysModel, row: AddKeysModel.Row, shown: Boolean, divider: Boolean, scope: kotlinx.coroutines.CoroutineScope, saysModel: Boolean, onBrowse: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).testTag("addKeys.row.${row.id}"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(row.title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold), color = TeemoonColors.label, modifier = Modifier.weight(1f))
            if (model.needsPick(row) || model.needsTurningOn(row)) { val on = model.isPicked(row); val called = row.title
                Text(if (on) "●" else "○", color = rowIconTint(), modifier = Modifier.selectable(on, role = if (model.needsPick(row)) Role.RadioButton else Role.Checkbox) { model.pick(row.id); scope.launch { model.readLists() } }
                    .semantics { contentDescription = called }.testTag("addKeys.pick.${row.id}")) }
        }
        val said = KeyAddCopy.keyIsShown(row.title)   // TalkBack, and whatever else reads the screen, is never given the key
        // a key that can't chat is not kept, so there is none to draw
        if (row.found.key.isNotEmpty()) Text(if (shown) row.found.key else KeyMask.masked(row.found.key), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = TeemoonColors.secondaryLabel,
            modifier = if (shown) Modifier.clearAndSetSemantics { contentDescription = said } else Modifier)
        status(row).forEach { (line, tone) ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (line == KeyAddCopy.WORKS) GreenCheck(null, 14.dp)
                Text(line, style = MaterialTheme.typography.bodySmall, color = tone)
            }
        }
        if (!model.isPicked(row)) model.pickLine(row)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel) }
        if (row.choices.isNotEmpty()) FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            row.choices.forEachIndexed { i, choice ->
                AnswerButton(answer(choice, row), (choice as? KeyChoice.Region)?.address?.host, suggested = choice == row.preselected, onClick = { scope.launch { model.answer(row.id, choice) } },
                    modifier = Modifier.testTag("addKeys.answer.${row.id}.$i"))
            }
        }
        // said once, under the first row that asks it
        if (row.question is Question.Region && model.rows.first { it.question is Question.Region }.id == row.id) Text(KeyAddCopy.REGION_NOTE, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel)
        model.replaceQuestion(row)?.let { q ->
            if (row.check.let { it == Check.Works || it == Check.NoCredit || it == Check.CouldNotCheck || it is Check.NotCheckedFor }) {
                Text(q, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.label)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Capsule(KeyAddCopy.REPLACE_YES, onClick = { model.decideReplace(row.id, true); scope.launch { model.readLists() } }, filled = model.replaceAnswer(row) == true, raised = model.replaceAnswer(row) != true)
                    Capsule(KeyAddCopy.KEEP_SAVED, onClick = { model.decideReplace(row.id, false) }, filled = model.replaceAnswer(row) == false, raised = model.replaceAnswer(row) != false)
                }
            }
        }
        model.startingModel(row)?.let { start ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onBrowse).testTag("addKeys.model.${row.id}"), verticalAlignment = Alignment.CenterVertically) {
                Text(start.name, style = MaterialTheme.typography.bodyLarge, color = if (start.needsPick) TeemoonColors.tint else TeemoonColors.label, modifier = Modifier.weight(1f))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = TeemoonColors.tertiaryLabel, modifier = Modifier.size(20.dp))
            }
            // said once, under the first row that shows one
            if (saysModel) Text(FirstRunScreensCopy.STARTING_MODEL, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel)
        }
    }
    if (divider) InsetDivider()
}

/** An answer to a row's question: the form's small button, with a second line for a region's host; outlined when the text [suggested] it. */
@Composable
private fun AnswerButton(text: String, detail: String?, suggested: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(16.dp)   // a pill on one line; a circle's ends cut into three lines at the largest text
    Column(modifier.clip(shape).background(TeemoonColors.fill).let { if (suggested) it.border(1.5.dp, TeemoonColors.label, shape) else it }
        .clickable(role = Role.Button, onClick = onClick).semantics { if (suggested) stateDescription = KeyAddCopy.SUGGESTED }
        .heightIn(min = 32.dp).padding(horizontal = 14.dp, vertical = if (detail == null) 4.dp else 6.dp), verticalArrangement = Arrangement.Center) {
        Text(text, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = TeemoonColors.label)
        detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel) }
    }
}

private fun answer(choice: KeyChoice, row: AddKeysModel.Row): String = when (choice) {
    is KeyChoice.Service -> choice.service.displayName
    KeyChoice.OtherCompatible -> KeyAddCopy.OTHER_COMPATIBLE
    KeyChoice.Hinted -> KeyAddCopy.hintYes(row.found.hint?.label ?: "")
    KeyChoice.BothBrave -> KeyAddCopy.BRAVE_BOTH
    is KeyChoice.Region -> region(choice.address)
}

private fun region(address: ai.teemoon.providers.KeyServer.Address): String = if (address.region == "china") KeyAddCopy.REGION_CHINA else KeyAddCopy.REGION_INTERNATIONAL

/** The row's lines under its key: its notice first, then the question it asks or what its check said. */
@Composable
private fun status(row: AddKeysModel.Row): List<Pair<String, Color>> {
    val quiet = TeemoonColors.secondaryLabel; val name = row.placeName ?: ""
    val check: Pair<String, Color>? = when (val c = row.check) {
        Check.Idle, Check.WaitingForAnswer -> null
        Check.Checking -> KeyAddCopy.checking(name) to quiet
        Check.Works -> KeyAddCopy.WORKS to TeemoonColors.verified
        Check.Rejected -> KeyAddCopy.rejectedTitle(name) to TeemoonColors.red
        // Android (#66): a real key with no credit saves, and says what will happen
        Check.NoCredit -> AddEditProviderModel.KeySaveCopy.NO_CREDIT to TeemoonColors.warning
        Check.CouldNotCheck -> KeyAddCopy.couldNotCheck(name) to TeemoonColors.warning
        is Check.NotCheckedFor -> when (c.why) {
            AddKeysModel.NotChecked.NVIDIA -> KeyAddCopy.NOT_CHECKED_NVIDIA
            AddKeysModel.NotChecked.BRAVE_ANSWERS -> KeyAddCopy.NOT_CHECKED_BRAVE_ANSWERS
            AddKeysModel.NotChecked.WEB_SEARCH -> KeyAddCopy.NOT_CHECKED_WEB_SEARCH
        } to TeemoonColors.warning
        Check.AlreadySaved -> KeyAddCopy.ALREADY_SAVED to quiet
        Check.Mismatch -> KeyAddCopy.MISMATCH to TeemoonColors.warning
        Check.Unknown -> KeyAddCopy.UNKNOWN to quiet
        Check.NotHere -> KeyAddCopy.OTHER_COMPATIBLE_NOT_HERE to quiet
    }
    when (val n = row.notice) {
        is Notice.NotAChatKey -> return listOf(KeyAddCopy.notAChatKey(n.never) to quiet)
        is Notice.BadAddress -> return listOf(KeyAddCopy.badAddress(n.problem) to TeemoonColors.warning)
        is Notice.FromPaste -> return listOfNotNull(row.keyOfAnotherProvider?.let { KeyAddCopy.keyOfAnother(it, sentTo = name) to TeemoonColors.warning }) +
            if (n.waiting) listOf(KeyAddCopy.CHECKED_ON_SAVE to quiet) else listOfNotNull(KeyAddCopy.ADDRESS_FROM_TEXT to quiet, check)
        Notice.NewGoogleKeyRefused -> return listOf(KeyAddCopy.NEW_GOOGLE_KEY_REFUSED to TeemoonColors.red)
        null -> {}
    }
    return when (val q = row.question) {
        is Question.Service -> listOfNotNull(KeyAddCopy.WHICH_SERVICE to quiet, q.hint?.let { KeyAddCopy.hintNote(it.label) to quiet })
        Question.Brave -> listOf(KeyAddCopy.WHICH_BRAVE to quiet)
        // an outlined region says why, in the hint's own line, only when the text says that region: not for an address or a Chinese name
        is Question.Region -> listOfNotNull(KeyAddCopy.whichRegion(q.server.label) to quiet, q.picked?.takeIf { q.said }?.let { KeyAddCopy.hintNote(region(it)) to quiet })
        null -> listOfNotNull(check)
    }
}
