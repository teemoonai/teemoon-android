// ports: teemoon/Views/Chat/ErrorMessageView.swift (iOS v1.3.0), teemoon/Views/Chat/RequestDebugView.swift (iOS v1.3.0; the card),
//        teemoon/Views/Chat/ConversationView.swift (iOS v1.3.0; the developer-mode 'title request', folded into the turn's card as a row: pm 2026-11-30)
//        teemoon/Views/Chat/DebugComponents.swift (iOS v1.3.0), teemoon/Views/Chat/GroundingSourcesView.swift (iOS v1.3.0),
//        teemoon/Views/Chat/GenerationActivityChipView.swift (iOS v1.3.0; + the provider wait of 9e090f8, the load line's loadingModel of afc4327), teemoon/Views/Chat/WebSearchChip.swift (iOS v1.3.0),
//        teemoon/Views/Chat/ChatView.swift (iOS v1.3.0; webSearchState), teemoon/Views/Chat/StreamingMessageView.swift (iOS v1.3.0; chipState)
//
// The cards and chips that sit in the transcript. Every string they show is
// either a value's own copy (LlmError.userMessage, the console recovery) or a
// pure function here with a test; the composables only lay it out.
package ai.teemoon.app

import androidx.compose.animation.Crossfade
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.delay
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.onGloballyPositioned
import ai.teemoon.inference.ProviderWait
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Spacer
import ai.teemoon.inference.GroundingSource
import ai.teemoon.inference.LlmError
import ai.teemoon.inference.ToolCallDebugFormat
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.border
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.Icons
import ai.teemoon.providers.ModelCatalog
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray

// MARK: - Pure

/** ErrorMessageView's derived text. */
object ErrorCardText {
    fun sourceLabel(error: LlmError): String = when (val s = error.source) {
        is LlmError.Source.Provider -> s.name
        LlmError.Source.BraveGrounding -> "brave search"
    }

    /** The one action a status earns: a key problem goes to the key page, an empty balance to billing. Everything else has no button. */
    fun consoleAction(error: LlmError, recovery: Pair<String, String>?): Pair<String, String>? {
        val (url, name) = recovery ?: return null
        return when (error.httpStatus) {
            401 -> "manage api key at $name" to url
            402 -> "add credits at $name" to url
            else -> null
        }
    }

    fun messageCount(error: LlmError): Int =
        error.messageHistory?.let { runCatching { (Json.parseToJsonElement(it) as? JsonArray)?.size }.getOrNull() } ?: 0

    /** The copied form: redacted URL and headers, everything else verbatim except a stored key wherever it appears. */
    fun debugText(error: LlmError): String {
        val parts = ArrayList<String>()
        parts += "=== ${sourceLabel(error)} Error ==="
        error.httpStatus?.let { parts += "HTTP $it" }
        parts += error.userMessage
        error.url?.let { parts += "\n--- URL ---\n${DebugHeaderRedaction.copyURLString(it)}" }
        error.requestHeaders?.takeIf { it.isNotEmpty() }?.let { parts += "\n--- Headers ---\n${DebugHeaderRedaction.copyHeaderBlock(it)}" }
        error.requestBodyJson?.let { parts += "\n--- Request Body ---\n$it" }
        error.messageHistory?.let { parts += "\n--- Message History ---\n$it" }
        error.responseBody?.takeIf { it.isNotEmpty() }?.let { parts += "\n--- Response ---\n$it" }
        error.underlyingError?.let { parts += "\n--- Underlying Error ---\n$it" }
        // a provider can echo the key in its body or message: any stored key left anywhere is masked here
        // and no photo's bytes, in the request, its history or an answer that quotes them
        return DebugHeaderRedaction.scrubStoredSecrets(ai.teemoon.app.imaging.ImageBodyText.summarize(parts.joinToString("\n")))
    }
}

/**
 * NOTHING EQUIPPED means grounding cannot run whatever the setting says, and
 * this is the only state that dims. It is what frees the dim to mean "you
 * cannot tap this" — while anything else is using it, the signal is spent.
 */
enum class WebSearchChipState { UNCONFIGURED, ON, OFF, DISABLED;
    /** A Brave key exists (on or off): the transcript's offer cards go (TranscriptItemsPolicy, iOS). */
    val searchConfigured: Boolean get() = this == ON || this == OFF
}

/**
 * IMAGES.md §4b: the paperclip offers the second download (instead of saying "not yet") when the phone's model is an NPU
 * bundle alone, and not while that download is already running — the chip shows its progress then.
 */
fun imageDownloadOffered(needsSecondDownload: Boolean, downloading: Boolean): Boolean = needsSecondDownload && !downloading

fun webSearchChipState(hasProvider: Boolean, hasKey: Boolean, groundingEnabled: Boolean): WebSearchChipState {
    if (!hasProvider) return WebSearchChipState.DISABLED
    if (!hasKey) return WebSearchChipState.UNCONFIGURED
    return if (groundingEnabled) WebSearchChipState.ON else WebSearchChipState.OFF
}

/**
 * StreamingMessageView's TRAILING chip: once a reply has text on screen, the leading chip is gone, and nothing else says
 * teemoon is still working while the model does something the screen is not showing. The rule is pure so it is testable:
 * text on screen, plus some form of unshown work. These are the COMPLETE inputs — scroll state is not one of them:
 * hiding a progress indicator from the one reader who scrolled away to wait is backwards (iOS removed it in 047e4fc,
 * re-added it by accident in 47ef09b, and the code and its comment disagreed for four days).
 *
 * `awaitingModel` is the load-bearing input. A model that writes a preamble BEFORE calling a tool leaves text on
 * screen and then a follow-up round trip plus prefill with nothing moving — measured on iOS: DeepSeek V4 Flash, a
 * 3.0 s blind window per tool round; a second web-search round on a real generation sat still for 13.7 s.
 */
object TrailingActivityChip {
    fun visible(hasText: Boolean, stalled: Boolean, executingTools: Boolean, awaitingModel: Boolean): Boolean =
        hasText && (stalled || executingTools || awaitingModel)

}

/**
 * The stall half of [TrailingActivityChip.visible]: when a reply that has text PAUSES, and for how long the chip stays.
 *
 * WAS a 1 s timer re-armed by every text change (iOS's stallDelay; before that 3 s). A model that pauses mid-turn after
 * text has arrived is covered by nothing else — a 93 s DeepSeek generation went static at 72.36 s and the chip returned
 * at 75.43 s; sampled 507 times, normal static periods were median 0.18 s, p99 0.20 s, max 0.37 s. That held for
 * providers that stream tokens. It did not for one that streams CHUNKS slowly: near.ai at ~10 tok/s sends 24-character
 * chunks 0.5–1.3 s apart, and every gap over 1 s put a breathing "thinking… Ns" row under the reply and took it away
 * again — every few seconds, for the whole reply (the maintainer, 2026-10-25). A false positive is not benign when it repeats.
 *
 * So a pause earns nothing until [SHOW_AFTER_MS] of silence — past any chunk cadence, well inside the pauses it exists
 * for (tool rounds show the chip at once anyway, through executingTools / awaitingModel). Once shown it stays at least
 * [MIN_SHOWN_MS], and goes [FLOWING_MS] after text resumes, so it never blinks. Pure, so it is tested against arrival
 * times (StallChipTest); the view feeds it text changes and a clock.
 */
data class StallChip(val shownAtMs: Long? = null, val resumedAtMs: Long? = null) {
    val visible: Boolean get() = shownAtMs != null

    /** Text changed at [now]. */
    fun onText(now: Long): StallChip = if (shownAtMs != null && resumedAtMs == null) copy(resumedAtMs = now) else this

    /** The clock reads [now]; the text last changed at [lastTextAt]. */
    fun tick(now: Long, lastTextAt: Long): StallChip = when {
        shownAtMs == null -> if (now - lastTextAt >= SHOW_AFTER_MS) StallChip(shownAtMs = now) else this
        // stalled again after a chunk or two: stay up rather than blink off and back on
        resumedAtMs != null && now - lastTextAt >= SHOW_AFTER_MS -> copy(resumedAtMs = null)
        // hidden at max(shownAt + 1 s, resumedAt + 0.5 s) — after one chunk too, as iOS's StallIndicator does
        resumedAtMs != null && now - shownAtMs >= MIN_SHOWN_MS && now - resumedAtMs >= FLOWING_MS -> StallChip()
        else -> this
    }

    companion object {
        const val SHOW_AFTER_MS = 3_000L
        const val MIN_SHOWN_MS = 1_000L
        const val FLOWING_MS = 500L
        /** How often the view reads the clock while a reply streams; state is written only when it changes. */
        const val TICK_MS = 100L
    }
}

sealed interface ActivityState {
    data object Thinking : ActivityState
    /** Think Harder, while the old reply waits dimmed above. */
    data object ThinkingHarder : ActivityState
    data object Searching : ActivityState
    data class SourcesFound(val count: Int) : ActivityState
    /** A request is out, or about to go, and its model has written nothing yet (ChatUiState.waitingOn). */
    data class WaitingForProvider(val providerName: String) : ActivityState
    /** An on-device engine loading for this turn: the load line's own words (EngineLoadLine), in place of thinking. */
    data class LoadingModel(val line: String) : ActivityState
    /** The attestation gate holds the send: nothing has left yet (S32; iOS GenerationActivityChipView (iOS v1.3.0)). */
    data object WaitingForVerification : ActivityState
    /** near.ai was too busy, and the message is being tried again (BusyRetry). */
    data object Busy : ActivityState

    companion object {
        /** StreamingMessageView.chipState: a running tool wins, then what holds the send, then a model that has not started ([waitingOn]), then thinking. */
        fun of(isExecutingTools: Boolean, sourceCount: Int, waitingOn: String? = null, thinkingHarder: Boolean = false, loadLine: String? = null,
               gateWaiting: Boolean = false, busy: Boolean = false): ActivityState = when {
            isExecutingTools && sourceCount > 0 -> SourcesFound(sourceCount)
            isExecutingTools -> Searching
            // ConversationView.pendingChip: the engine's load line stands in for thinking (and thinking harder) while it shows
            loadLine != null -> LoadingModel(loadLine)
            // S32: while prepareTurn holds the send nothing has left, so it never reads thinking (TLA+ ThinkingOnlyAfterSend)
            gateWaiting -> WaitingForVerification
            busy -> Busy
            waitingOn != null -> WaitingForProvider(waitingOn)
            thinkingHarder -> ThinkingHarder
            else -> Thinking
        }
    }
}

/**
 * What the reply placeholder says before any text arrives (iOS PendingReplyPhase (iOS v1.3.0)). Nothing has been sent while
 * the gate waits, so it never reads thinking then (TLA+ ThinkingOnlyAfterSend); nor before the model's first text (2026-12-26, android leads).
 * [ActivityState.of] draws it.
 */
enum class PendingReplyPhase {
    WAITING_FOR_VERIFICATION, WAITING_FOR_PROVIDER, THINKING, THINKING_HARDER, LOADING_MODEL;

    companion object {
        /** [gateWaiting]: prepareTurn is holding this turn's send. [loadLine]: an on-device engine load (EngineLoadLine). */
        fun of(gateWaiting: Boolean, loadLine: String?, thinkingHarder: Boolean, waitingOn: String? = null): PendingReplyPhase = when {
            loadLine != null -> LOADING_MODEL
            gateWaiting -> WAITING_FOR_VERIFICATION
            waitingOn != null -> WAITING_FOR_PROVIDER
            thinkingHarder -> THINKING_HARDER
            else -> THINKING
        }
    }
}

/** The approved words (the maintainer 2026-11-07T22:37:08Z; the ellipsis character 22:46Z, as every chip label). */
const val WAITING_FOR_VERIFICATION_LABEL = "waiting for verification\u2026"

fun activityLabel(state: ActivityState, elapsedSeconds: Double?): String = when (state) {
    // the ellipsis character (the maintainer 2026-11-07T22:46Z, iOS S32): every chip label, the thinking header and the provider wait
    ActivityState.Thinking -> if (elapsedSeconds != null && elapsedSeconds >= 1) "thinking\u2026 ${elapsedSeconds.toInt()}s" else "thinking\u2026"
    ActivityState.ThinkingHarder -> if (elapsedSeconds != null && elapsedSeconds >= 1) "thinking harder\u2026 ${elapsedSeconds.toInt()}s" else "thinking harder\u2026"
    ActivityState.Searching -> "searching\u2026"
    is ActivityState.SourcesFound -> "${state.count} source${if (state.count == 1) "" else "s"}"
    // The counter is the whole turn's (the maintainer), in every state.
    is ActivityState.WaitingForProvider -> ProviderWait.label(state.providerName, (elapsedSeconds ?: 0.0).toInt())
    is ActivityState.LoadingModel -> state.line
    // no clock: the wait is for the checks, not the model
    ActivityState.WaitingForVerification -> WAITING_FOR_VERIFICATION_LABEL
    ActivityState.Busy -> BusyCopy.WAITING
}

fun sourcesChipLabel(count: Int) = "$count source${if (count == 1) "" else "s"}"

/** SourceRowView.pathCrumb: the path, 40 characters at most. */
fun sourcePathCrumb(url: String): String? {
    val path = runCatching { URI(url).path }.getOrNull() ?: return null
    if (path.length <= 1) return null
    val trimmed = path.take(40)
    return if (trimmed.length < path.length) "$trimmed…" else trimmed
}

// MARK: - Composables

private val mono = FontFamily.Monospace

// Light (1.1.2 light polish, the maintainer 2026-11-28, "Park themes, fix light"; variant "1 white card", picked from
// the planning notes): the developer card is a white card with a 1 dp edge on the grey ground,
// not a grey panel on it; row labels are sans in the label ink, subtitles sans in the secondary; monospace stays only on
// data (the url, the stats, header / body / json). Dark ([LocalLightStyle] null) draws every row as it did through 1.1.1.

/** The request and error cards' surface: light's white card (with [LightStyle.panelEdge] when [edge]), or dark's [Panel]. */
@Composable
private fun DebugPanel(modifier: Modifier, edge: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val ls = LocalLightStyle.current ?: return Panel(modifier, content)
    val shape = ContinuousCornerShape(12.dp)
    Column(modifier.fillMaxWidth().clip(shape).background(ls.cardSurface).then(if (edge) Modifier.border(1.dp, ls.panelEdge, shape) else Modifier), content = content)
}

@Composable
private fun DebugRowLabel(text: String) =
    if (LocalLightStyle.current != null) Text(text, style = MaterialTheme.typography.labelMedium, color = TeemoonColors.label)
    else Text(text, style = MaterialTheme.typography.labelSmall.copy(fontFamily = mono), color = TeemoonColors.secondaryLabel)

/**
 * The debug rows' expand control. iOS (`CollapsibleDebugRow`) draws SF Symbols `chevron.right` collapsed /
 * `chevron.down` expanded. Android used a text triangle prefix, which reads as a bullet, not a control. This is the
 * same chevron the thinking disclosure draws (`MessageViews.Chevron`). iOS tints it `.quaternary`, a notch fainter
 * than the label; kept at the label's `onSurfaceVariant` here because the reported problem was that the control was
 * hard to see and not obviously tappable (2026-09-17). A one-notch tint deviation from iOS, flagged for both platforms.
 */
@Composable
private fun DisclosureChevron(expanded: Boolean) {
    val color = TeemoonColors.secondaryLabel
    // right turned a quarter is down; read in the draw phase only
    val turn = animateFloatAsState(if (expanded) 90f else 0f, Motion.disclosure(), label = "chevron")
    Canvas(Modifier.size(10.dp)) {
        val w = size.width; val h = size.height; val st = 1.4.dp.toPx(); val cap = StrokeCap.Round
        rotate(turn.value) {
            drawLine(color, Offset(w * 0.4f, h * 0.2f), Offset(w * 0.66f, h * 0.5f), st, cap)
            drawLine(color, Offset(w * 0.66f, h * 0.5f), Offset(w * 0.4f, h * 0.8f), st, cap)
        }
    }
}

/** A card section's open state. A tap tells the transcript before the height changes ([DisclosureTap]), so the card's top stays put. */
private class Disclosure(open: Boolean, private val tap: DisclosureTap?) {
    var open by mutableStateOf(open); private set
    val section = OpeningSection()
    /** On the row that is tapped. */
    val header = Modifier.onGloballyPositioned { section.header = it }
    fun toggle() { tap?.toggled(null, if (open) section.whole else 0, section, !open); open = !open }
    /** Something inside the open section changed its height. */
    fun resized() { tap?.toggled(null, 0, null, opens = true) }
}

@Composable
private fun rememberDisclosure(key: Any? = null, open: Boolean = false): Disclosure {
    val tap = LocalDisclosureTap.current
    return remember(key, tap) { Disclosure(open, tap) }
}

/** What a disclosure shows: it unfolds downward from its top edge as it fades in, and folds back the same way (iOS `motion.disclosure`). */
@Composable
private fun Disclosed(d: Disclosure, content: @Composable ColumnScope.() -> Unit) {
    val spec = Motion.disclosure<Float>()
    var part by remember(d) { mutableFloatStateOf(if (d.open) 1f else 0f) }
    var drawn by remember(d) { mutableStateOf(d.open) }
    LaunchedEffect(d, d.open) {
        if (part == (if (d.open) 1f else 0f)) return@LaunchedEffect
        if (d.open) drawn = true
        unfoldCalmly(part, if (d.open) 1f else 0f, spec) { part = it }
        if (!d.open) drawn = false
    }
    if (d.open || drawn) Column(Modifier.onGloballyPositioned { d.section.part = it }.unfolding { part }.onGloballyPositioned { d.section.full = it }, content = content)
}

@Composable
private fun CollapsibleRow(label: String, content: String, initiallyExpanded: Boolean = false) {
    val section = rememberDisclosure(open = initiallyExpanded)
    HorizontalDivider(Modifier.padding(horizontal = 12.dp))
    Row(section.header.fillMaxWidth().clickable { section.toggle() }.padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { DisclosureChevron(section.open); DebugRowLabel(label) }
    Disclosed(section) { Text(remember(content) { ai.teemoon.app.imaging.ImageBodyText.summarize(content) }, style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono), modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp)) }
}

@Composable
private fun InlineRow(label: String, value: String) {
    HorizontalDivider(Modifier.padding(horizontal = 12.dp))
    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
        DebugRowLabel(label)
        // light: the value wraps whole (a one-line sideways scroll read as cut); dark keeps its one scrolling line
        if (LocalLightStyle.current != null) Text(value, style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono, color = TeemoonColors.label))
        else Text(value, style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono), maxLines = 1, modifier = Modifier.horizontalScroll(rememberScrollState()))
    }
}

/** The request body under E2EE: what went over the wire, and what this device held and never sent in that form. */
// "encrypted", "on the wire" and the header's "E2EE" are the trust.ok role, the verified green, as iOS draws them: a claim the
// session established, never the tint (pm 2026-11-29, from iOS's design inventory).
@Composable
private fun EncryptedBodyRow(body: String, sealed: String?) {
    val content = remember(body) { ai.teemoon.app.imaging.ImageBodyText.summarize(body) }
    val section = rememberDisclosure()
    var full by remember { mutableStateOf(false) }
    HorizontalDivider(Modifier.padding(horizontal = 12.dp))
    Row(section.header.fillMaxWidth().clickable { section.toggle() }.padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        DisclosureChevron(section.open); DebugRowLabel("request body"); Text("encrypted", style = MaterialTheme.typography.labelSmall.copy(fontFamily = mono), color = TeemoonColors.verified)
    }
    Disclosed(section) { Column(Modifier.padding(horizontal = 12.dp)) {
        Row { TextButton(onClick = { section.resized(); full = false }) { Text(if (full) "compact" else "[compact]") }; TextButton(onClick = { section.resized(); full = true }) { Text(if (full) "[full]" else "full") } }
        if (sealed != null) {
            Text("on the wire", style = MaterialTheme.typography.labelSmall.copy(fontFamily = mono), color = TeemoonColors.verified)
            Text(if (full) sealed else ToolCallDebugFormat.compactRequestBody(sealed), style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono), modifier = Modifier.padding(bottom = 8.dp))
            Text("on this device — never sent in this form", style = MaterialTheme.typography.labelSmall.copy(fontFamily = mono), color = TeemoonColors.warning)
            Text(content, style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono), modifier = Modifier.padding(bottom = 8.dp))
        } else Text(if (full) content else ToolCallDebugFormat.compactRequestBody(content), style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono), modifier = Modifier.padding(bottom = 8.dp))
    } }
}

@Composable
private fun ToolCallRow(label: String, subtitle: String?, rawJson: String?, processedForLLM: String) {
    val section = rememberDisclosure()
    HorizontalDivider(Modifier.padding(horizontal = 12.dp))
    Row(section.header.fillMaxWidth().clickable { section.toggle() }.padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { DisclosureChevron(section.open); DebugRowLabel(label) }
    subtitle?.let {
        val light = LocalLightStyle.current != null
        Text(it, style = if (light) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelSmall.copy(fontFamily = mono),
            color = if (light) TeemoonColors.secondaryLabel else TeemoonColors.secondaryLabel, modifier = Modifier.padding(start = 28.dp, end = 12.dp, bottom = 4.dp))
    }
    Disclosed(section) { Column(Modifier.padding(start = 12.dp)) {
        rawJson?.let { CollapsibleRow("raw json", it) }
        CollapsibleRow("processed for llm", processedForLLM)
    } }
}


/**
 * The developer card header's layouts, the first that fits wins (iOS near-import-request-header, ios 2026-11-13): one line
 * with the id middle-cut between the provider and the status; two lines, the provider and the status over the id; three
 * lines, provider / status / id. The id counts as [ID_MIN] wide for the test, so at default sizes it is one line and the
 * id simply truncates.
 */
enum class RequestHeaderLayout {
    ONE_LINE, TWO_LINES, THREE_LINES;
    companion object {
        val ID_MIN = 60.dp
        fun choose(available: Int, provider: Int, status: Int, gap: Int, idMin: Int): RequestHeaderLayout = when {
            provider + gap + idMin + gap + status <= available -> ONE_LINE
            provider + gap + status <= available -> TWO_LINES
            else -> THREE_LINES
        }
    }
}

/**
 * The developer card under the last reply: the turn's, with the chat's title request folded in as one collapsed row ("Bug debug
 * shows twice", the maintainer's iPhone 2026-11-30; pm's call for both platforms). The title never takes the turn's place or its figures.
 */
@Composable
fun LastReplyDebugCards(turn: LastRequestDebugInfo?, title: LastRequestDebugInfo?, onCopy: (String) -> Unit) {
    // iOS: the reply cell and the debug cell each carry .padding() — 32pt from the text to the card, not a row's 8
    AppearFade(turn, "chat.debugCard") { RequestDebugCard(it, onCopy = onCopy, modifier = Modifier.padding(top = 32.dp), titleRequest = title) }
}

/** RequestDebugView: the developer card under a reply. Long-press copies the redacted form. */
@Composable
fun RequestDebugCard(info: LastRequestDebugInfo, onCopy: (String) -> Unit, modifier: Modifier = Modifier,
    /** Test seam: each header token's line count and whether it was cut ("provider", "model", "status", "e2ee", "copy"). */
    onHeaderToken: ((token: String, lines: Int, ellipsized: Boolean) -> Unit)? = null,
    /** Test seam: which of the header's layouts this width took. */
    onHeaderLayout: ((RequestHeaderLayout) -> Unit)? = null,
    /** The card's test tag. */
    tag: String = "chat.debugCard",
    /** The chat's title request (iOS `titleRequestCard`), drawn as one collapsed row at the card's foot; never the turn's data. */
    titleRequest: LastRequestDebugInfo? = null) {
    val light = LocalLightStyle.current != null
    DebugPanel(modifier.testTag(tag)) {
    Column {
        // The header both apps agreed (pm 2026-11-13, after the maintainer's Pixel: a long near.ai id broke "HTTP 200" into
        // "HTT / P / 200" and stood "E2EE" one letter a line), in iOS's three layouts (RequestHeaderLayout): the
        // provider and the status tokens keep their own width and one line; the model id is cut in the middle. The full
        // id is in the body and the copied text.
        val tokenStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = mono, color = if (light) TeemoonColors.secondaryLabel else TeemoonColors.secondaryLabel)
        // light: the provider in the label ink, SemiBold — the card's title
        val providerStyle = if (light) MaterialTheme.typography.labelMedium.copy(color = TeemoonColors.label, fontWeight = FontWeight.SemiBold)
            else MaterialTheme.typography.labelMedium.copy(color = TeemoonColors.secondaryLabel)
        val copyStyle = MaterialTheme.typography.labelSmall.copy(color = TeemoonColors.tint)
        val model = if (info.modelID.isNotEmpty() && info.url != null) ModelCatalog.displayName(info.modelID) else null
        val status = if (info.url == null) "on-device" else "HTTP 200"
        @Composable fun token(name: String, text: String, style: androidx.compose.ui.text.TextStyle, modifier: Modifier = Modifier) =
            Text(text, style = style, maxLines = 1, softWrap = false, modifier = modifier,
                onTextLayout = { r -> onHeaderToken?.invoke(name, r.lineCount, r.hasVisualOverflow) })
        @Composable fun statusGroup() = Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            token("status", status, tokenStyle)
            if (info.isE2EEActive) token("e2ee", "E2EE", tokenStyle.copy(color = TeemoonColors.verified), Modifier.testTag("chat.debugCard.e2ee"))
            token("copy", "  copy", copyStyle, Modifier.clickable { onCopy(RequestDebugText.debugText(info)) })
        }
        @Composable fun modelId(modifier: Modifier) = model?.let { m -> Text(m, style = tokenStyle, maxLines = 1, softWrap = false,
            overflow = androidx.compose.ui.text.style.TextOverflow.MiddleEllipsis, modifier = modifier,
            onTextLayout = { r -> onHeaderToken?.invoke("model", r.lineCount, false) }) }
        BoxWithConstraints(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            val measurer = rememberTextMeasurer()
            val density = androidx.compose.ui.platform.LocalDensity.current
            val gap = with(density) { 6.dp.roundToPx() }
            fun w(text: String, style: androidx.compose.ui.text.TextStyle) = measurer.measure(text, style, softWrap = false, maxLines = 1).size.width
            val statusWidth = w(status, tokenStyle) + (if (info.isE2EEActive) w("E2EE", tokenStyle) + gap else 0) + gap + w("  copy", copyStyle)
            val layout = RequestHeaderLayout.choose(available = constraints.maxWidth, provider = w("🔧 ${info.providerName}", providerStyle),
                status = statusWidth, gap = gap, idMin = if (model == null) -gap else with(density) { RequestHeaderLayout.ID_MIN.roundToPx() })
            onHeaderLayout?.invoke(layout)
            when (layout) {
                RequestHeaderLayout.ONE_LINE -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    token("provider", "🔧 ${info.providerName}", providerStyle); modelId(Modifier.weight(1f)); statusGroup()
                }
                RequestHeaderLayout.TWO_LINES -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) { token("provider", "🔧 ${info.providerName}", providerStyle); Spacer(Modifier.weight(1f).widthIn(min = 6.dp)); statusGroup() }
                    modelId(Modifier)
                }
                // the provider alone may be too wide here: it is cut at its end, the status never
                RequestHeaderLayout.THREE_LINES -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("🔧 ${info.providerName}", style = providerStyle, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        onTextLayout = { r -> onHeaderToken?.invoke("provider", r.lineCount, false) })
                    statusGroup(); modelId(Modifier)
                }
            }
        }
        info.url?.let { InlineRow("url", it) }
        info.cardTimingLine?.let { timing ->
            HorizontalDivider(Modifier.padding(horizontal = 12.dp))
            // Timing chain, then effort and cache (the maintainer, card-one-line; iOS). It WRAPS to a second line
            // rather than truncating; only when two lines are not enough does it scale down, floored at 0.75 of its
            // size, as iOS's `.lineLimit(2)` with `.minimumScaleFactor(0.75)`. (Before: one line that scaled to fit —
            // a long chain was once clipped, near.ai's "… · 11282tok · " losing its tok/s, user-reported 2026-09-23.)
            val statsStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = mono, color = if (light) TeemoonColors.label.copy(alpha = 0.78f) else TeemoonColors.secondaryLabel)
            // On-device turns lead with the speed line (decode · prefill · backend), the timings under it — no divider
            // between: one measurement in two rows, at ONE size, so the rows never render at two sizes.
            val lines = listOfNotNull(info.localStatsLine?.let { it to 1 }, timing to 2)
            BoxWithConstraints(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                val measurer = rememberTextMeasurer()
                val maxPx = constraints.maxWidth
                val size = remember(lines, maxPx) {
                    var sp = statsStyle.fontSize.value
                    val floor = sp * 0.75f
                    while (sp > floor && lines.any { (line, max) -> measurer.measure(line, statsStyle.copy(fontSize = sp.sp), maxLines = max, constraints = androidx.compose.ui.unit.Constraints(maxWidth = maxPx)).hasVisualOverflow }) sp -= 0.25f
                    sp.coerceAtLeast(floor).sp
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    lines.forEachIndexed { n, (line, max) ->
                        BasicText(line, style = statsStyle.copy(fontSize = size), maxLines = max, softWrap = max > 1,
                            modifier = if (n == 0 && info.localStatsLine != null) Modifier.testTag("chat.debug.localStats") else Modifier.testTag("chat.debugCard.timing"))
                    }
                }
            }
        }
        info.promptBudget?.takeIf { it.looksTruncated }?.let { budget ->
            HorizontalDivider(Modifier.padding(horizontal = 12.dp))
            Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                Text("⚠ context truncated", style = MaterialTheme.typography.labelSmall.copy(fontFamily = mono), color = TeemoonColors.warning)
                Text("server evaluated ${budget.evaluated} of ~${budget.sentEstimate} input tokens — it dropped the front of the prompt (system prompt and question first). raise its context window; ollama: OLLAMA_CONTEXT_LENGTH",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = mono), color = TeemoonColors.warning)
            }
        }
        info.requestHeaders?.takeIf { it.isNotEmpty() }?.let { headers ->
            CollapsibleRow("headers (${headers.size})", headers.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}: ${DebugHeaderRedaction.value(it.value, it.key)}" })
        }
        info.requestBodyJson?.let { if (info.isE2EEActive) EncryptedBodyRow(it, info.sealedBodyJson) else CollapsibleRow("request body", it) }
        info.toolCalls.forEach { tc ->
            ToolCallRow("tool: ${ToolCallDebugFormat.toolCallSignature(tc.name, tc.arguments, tc.result)}", ToolCallDebugFormat.toolCallSubtitle(tc.name, tc.arguments), ToolCallDebugFormat.sourcesJSONString(tc.result), tc.displayResult)
        }
        info.responseBody?.takeIf { it.isNotEmpty() }?.let { CollapsibleRow("response", it) }
        titleRequest?.let { TitleRequestRow(it) }
    }
    }
}

/**
 * The title request inside the turn's card: "title request · 0.5s · 11tok", collapsed; opened, its own url, headers, body and
 * response, as the turn's rows draw them. Its figures are its own and never reach the turn's timing row.
 */
@Composable
private fun TitleRequestRow(title: LastRequestDebugInfo) {
    val section = rememberDisclosure()
    Column(Modifier.testTag("chat.debugCard.titleRequest").semantics { stateDescription = if (title.isE2EEActive) "E2EE" else "not-e2ee" }) {
        HorizontalDivider(Modifier.padding(horizontal = 12.dp))
        Row(section.header.fillMaxWidth().clickable { section.toggle() }.padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            DisclosureChevron(section.open); DebugRowLabel(LastRequestDebugInfo.titleRowLabel(title))
        }
        Disclosed(section) {
            title.url?.let { InlineRow("url", it) }
            title.requestHeaders?.takeIf { it.isNotEmpty() }?.let { headers ->
                CollapsibleRow("headers (${headers.size})", headers.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}: ${DebugHeaderRedaction.value(it.value, it.key)}" })
            }
            title.requestBodyJson?.let { if (title.isE2EEActive) EncryptedBodyRow(it, title.sealedBodyJson) else CollapsibleRow("request body", it) }
            title.responseBody?.takeIf { it.isNotEmpty() }?.let { CollapsibleRow("response", it) }
        }
    }
}

/**
 * ErrorMessageView: what went wrong in one line, what to do about it, and everything technical folded under "details" (the maintainer's call,
 * 2026-12-23; iOS port pending (1.2.2)): the status, the request and the provider's own answer, as the developer wants to read them.
 *
 * THE ONE FAILURE BLOCK of a turn: with [onRetry] it carries the turn's retry, and the ring under the question and the reply's "didn't
 * finish" line are not drawn beside it ([ai.teemoon.app.TranscriptRow]). A chat opened again later has no card, and that line has the retry.
 */
@Composable
fun ErrorCard(error: LlmError, consoleRecovery: Pair<String, String>?, onDisableWebSearch: (() -> Unit)?, onCopy: (String) -> Unit, modifier: Modifier = Modifier,
              onRetry: (() -> Unit)? = null, retryLabel: String = "retry", detailsOpen: Boolean = false) {
    val uri = LocalUriHandler.current
    val details = rememberDisclosure(error, detailsOpen)
    // ErrorMessageView: the debug surface stroked in orange at 35%, the triangle in orange — not the grey separator
    // light: the request card's white card, its edge this orange one
    DebugPanel(modifier.border(0.5.dp, TeemoonColors.warning.copy(alpha = 0.35f), ContinuousCornerShape(12.dp)).testTag("chat.error"), edge = false) {
        Column {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("⚠", style = MaterialTheme.typography.labelMedium, color = TeemoonColors.warning)
                Text(error.userMessage, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            }
            ErrorCardText.consoleAction(error, consoleRecovery)?.let { (title, url) ->
                TextButton(onClick = { uri.openUri(url) }, modifier = Modifier.padding(horizontal = 4.dp)) { Text("↗ $title") }
                Text(url, style = MaterialTheme.typography.labelSmall.copy(fontFamily = mono), color = TeemoonColors.secondaryLabel, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                HorizontalDivider()
            }
            onDisableWebSearch?.let {
                TextButton(onClick = it, modifier = Modifier.padding(horizontal = 4.dp).testTag("chat.disableSearch")) { Text("🔍 this model can't search the web — turn off & retry", color = TeemoonColors.warning) }
                HorizontalDivider()
            }
            onRetry?.let {
                TextButton(onClick = it, modifier = Modifier.padding(horizontal = 4.dp).testTag("chat.retry")) { Text(retryLabel, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, color = TeemoonColors.tint) }
            }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp))
            Row(details.header.fillMaxWidth().clickable { details.toggle() }.padding(horizontal = 12.dp, vertical = 8.dp).testTag("chat.error.details"), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                DisclosureChevron(details.open); DebugRowLabel("details")
                Spacer(Modifier.weight(1f))
                // "copied" for 1.4 s, as a trust value's copy confirms, faded in place (no "✓": its fallback glyph is taller and moved the card)
                var copies by remember(error) { mutableIntStateOf(0) }
                var copied by remember(error) { mutableStateOf(false) }
                LaunchedEffect(copies) { if (copies > 0) { copied = true; delay(1_400); copied = false } }
                Crossfade(copied, Modifier.clickable { onCopy(ErrorCardText.debugText(error)); copies++ }.semantics { contentDescription = A11yLabels.COPY_DEBUG_INFO },
                    animationSpec = Motion.swap(), label = "copy") { done ->
                    Text(if (done) "copied" else "copy", style = MaterialTheme.typography.labelSmall, color = if (done) TeemoonColors.verified else TeemoonColors.tint)
                }
            }
            Disclosed(details) {
                InlineRow("from", ErrorCardText.sourceLabel(error) + (error.httpStatus?.let { " · http $it" } ?: ""))
                error.url?.let { InlineRow("url", it) }
                error.requestHeaders?.takeIf { it.isNotEmpty() }?.let { headers -> CollapsibleRow("headers (${headers.size})", headers.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}: ${DebugHeaderRedaction.value(it.value, it.key)}" }) }
                error.requestBodyJson?.let { CollapsibleRow("request body", it) }
                error.messageHistory?.let { val n = ErrorCardText.messageCount(error); CollapsibleRow("message history" + (if (n > 0) " ($n)" else ""), it) }
                error.responseBody?.takeIf { it.isNotEmpty() }?.let { CollapsibleRow("response", it) }
            }
        }
    }
}

/**
 * GenerationActivityChipView: "thinking… 4s" / "searching…" / "3 sources" while the reply has no text yet. It BREATHES —
 * opacity 1.0 ↔ 0.4, easeInOut 0.85 s, repeating — so a long reasoning phase reads as alive rather than stuck (iOS
 * `startBreathing`); the seconds tick once a second from the caller's clock (iOS `TimelineView(.periodic(by: 1))`).
 */
@Composable
fun ActivityChip(state: ActivityState, elapsedSeconds: Double?, modifier: Modifier = Modifier,
                 /** When this turn's breath began (uptime ms): a chip drawn in another place breathes on from there. Null: from here. */
                 breathSince: Long? = null) {
    val gone = remember(breathSince) { breathSince?.let { (android.os.SystemClock.uptimeMillis() - it).coerceAtLeast(0) % Int.MAX_VALUE }?.toInt() ?: 0 }
    val motion = Motion
    // rememberInfiniteTransition, the idiomatic form (the warm dot uses it too). Under the Compose test rule an
    // infinite animation runs only while the test drives the clock by hand from BEFORE it starts (the rule's
    // InfiniteAnimationPolicy cancels it under autoAdvance) — theActivityChipTicksAndBreathes does exactly that.
    val breath = rememberInfiniteTransition(label = "chip-breath")
    val breathed by breath.animateFloat(initialValue = 1f, targetValue = 0.4f, label = "chip-alpha",
    animationSpec = remember(motion, gone) { motion.breath(goneMs = gone) })
    // with animations off an infinite transition jumps to its target and stays: the chip stood at 40%. Still means whole.
    val alpha = if (motion.still) 1f else breathed
    // GenerationActivityChipView: `sparkles` while thinking, `brain` while thinking harder, `hourglass` while waiting, `globe`
    // for the search, on the `.fill` capsule.
    val fg = TeemoonColors.secondaryLabel
    TranscriptChip(activityLabel(state, elapsedSeconds), foreground = fg, background = TeemoonColors.fill, modifier = modifier.graphicsLayer { this.alpha = alpha }.testTag("chat.activityChip")) {
    // a new phase's glyph replaces the old one by fading through, not a cut (motion-pass item 6); the label beside
    // it ticks as it always has
    androidx.compose.animation.AnimatedContent(state, contentKey = { it::class }, label = "chip-glyph", transitionSpec = {
        androidx.compose.animation.fadeIn(motion.axisFadeIn()) togetherWith androidx.compose.animation.fadeOut(motion.axisFadeOut())
    }) { shown -> when (shown) {
        ActivityState.Thinking -> SparklesGlyph(fg)
        ActivityState.ThinkingHarder -> BrainGlyph(fg, 12.dp)
        is ActivityState.WaitingForProvider, ActivityState.Busy -> HourglassGlyph(fg)
        // GenerationActivityChipView: `cpu` while a model loads
        is ActivityState.LoadingModel -> CpuGlyph(fg, 12.dp)
        // iOS `lock.shield`: the checks, not the model
        ActivityState.WaitingForVerification -> LockGlyph(open = false, tint = fg, sizeDp = 12.dp)
        else -> GlobeGlyph(fg)
    } }
    }
}

/**
 * SourceStackChipView + GroundingSourcesView: the "n sources" chip and the sheet it opens — a navigation bar with the
 * inline title "sources" and an xmark close at the leading edge, an inset-grouped list of rows (favicon tile, domain ›
 * path, title, two lines of snippet), each opening its page.
 *
 * The sheet is an [IosSheet] presented from the root through [LocalSourcesPresenter], like every other sheet here.
 * Until 2026-10-02 it was a Material ModalBottomSheet drawn from inside the chip, the one sheet in the app that was:
 * Material chrome, half/full detents instead of iOS's three, no favicon tiles, and the type a size or two large
 * (17/16 against iOS's fixed 15.5/13.5). Nothing snapshotted the sheet, only the chip, so no round caught it.
 */
@Composable
fun SourcesChip(sources: List<GroundingSource>, modifier: Modifier = Modifier) {
    val present = LocalSourcesPresenter.current
    // The QUIET chip (1.2.0, pm 2026-11-29): the activity chips' style in both modes — the fill, the secondary ink for the
    // words, the ink for the globe — one capsule, no stack. It was iOS's SourceStackChipView: white on blue at 75% (3.72:1
    // in light) with peeks at 45% and 25% in dark; a count of sources is information, not an action or a link.
    TranscriptChip(sourcesChipLabel(sources.size), foreground = SourcesChipColours.text(TeemoonColors.palette), background = SourcesChipColours.fill(TeemoonColors.palette),
    onClick = { present(sources) }, modifier = modifier.testTag("chat.sourcesChip")) { GlobeGlyph(SourcesChipColours.glyph(TeemoonColors.palette)) }
}

/** The sources chip's colours: the activity chip's quiet style (TranscriptChip on the fill), the glyph in ink. */
object SourcesChipColours {
    fun fill(p: TeemoonPalette): Color = p.fill
    fun text(p: TeemoonPalette): Color = p.secondaryLabel
    fun glyph(p: TeemoonPalette): Color = p.label
}

/** Root's handle for presenting the sources sheet. Outside a root that provides it, a tap is a bug, and says so. */
val LocalSourcesPresenter = staticCompositionLocalOf<(List<GroundingSource>) -> Unit> {
    { error("SourcesChip outside a root that presents the sources sheet") }
}

/**
 * SourceStackChipView.detents(for:): a couple of sources sit at content height (73pt of header, 100pt a row) with
 * medium and large above it, three to six open at medium, seven or more open large. As [IosSheet] tops: fractions of
 * the screen from its top, the opening one first.
 */
fun sourcesSheetTops(count: Int, screenHeightDp: Float): List<Float> = when {
    count <= 2 -> listOf((1f - (73f + 100f * count) / screenHeightDp).coerceAtLeast(SheetDetents.MEDIUM), SheetDetents.MEDIUM, SheetDetents.LARGE)
    count >= 7 -> listOf(SheetDetents.LARGE)
    else -> listOf(SheetDetents.MEDIUM, SheetDetents.LARGE)
}

/** FaviconView's letter: the domain without `www.`/`en.`/`m.` (every occurrence, as `replacingOccurrences`), first character. */
fun faviconGlyph(domain: String): String = domain.replace("www.", "").replace("en.", "").replace("m.", "").take(1).uppercase()

/** FaviconView's tile hue: djb2 over the UTF-8 bytes in a wrapping 64-bit UInt (iOS's `UInt`), mod 360. */
fun faviconHueDegrees(domain: String): Int {
    var hash: ULong = 5381u
    for (b in domain.toByteArray(Charsets.UTF_8)) hash = (hash shl 5) + hash + b.toUByte().toULong()
    return (hash % 360u).toInt()
}

@Composable
private fun FaviconTile(domain: String) {
    val size = 16.dp
    Box(Modifier.size(size).clip(ContinuousCornerShape(4.dp))
        .background(Color.hsv(faviconHueDegrees(domain).toFloat(), 0.45f, 0.55f)), contentAlignment = Alignment.Center) {
        // a tile, not text: the domain beside it is what is read (TalkBack read "W, wikipedia.org"), so the letter is decorative
        Text(faviconGlyph(domain), color = Color.White, style = TextStyle(fontSize = (16 * 0.62).sp, fontWeight = FontWeight.ExtraBold, lineHeight = (16 * 0.62).sp),
            modifier = Modifier.clearAndSetSemantics {})
    }
}

/** GroundingSourcesView: the sheet's content. Fixed iOS sizes (`.system(size:)`): 12 domain and path, 15.5 title, 13.5 snippet. */
@Composable
fun GroundingSourcesView(sources: List<GroundingSource>, onClose: () -> Unit) {
    val uri = LocalUriHandler.current
    val base = MaterialTheme.typography.bodyMedium
    // every view is themed but trust surfaces (pm 2026-11-30): the sheet's tiled pattern behind the list, over the sheet's whole
    // frame; a theme without a pattern keeps the sheet sized to its list, as it was
    Box((if (LocalTheme.current.background.pattern != null) Modifier.fillMaxSize() else Modifier.fillMaxWidth()).themePattern(art = false)) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("chat.sourcesSheet")) {
        NavBar(title = "sources", leading = { CircleButton(Icons.Filled.Close, "close", onClose, tint = TeemoonColors.label) })
        InsetGroup(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), dividerInset = 18.dp) {
            sources.forEach { s ->
                Column(Modifier.fillMaxWidth().clickable { runCatching { uri.openUri(s.url) } }.padding(horizontal = 18.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        FaviconTile(s.domain)
                        Text(s.domain, style = base.copy(fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold), color = TeemoonColors.label.copy(alpha = 0.9f))
                        sourcePathCrumb(s.url)?.let {
                            Text("›", style = base.copy(fontSize = 12.sp, lineHeight = 15.sp), color = TeemoonColors.secondaryLabel.copy(alpha = 0.6f), modifier = Modifier.clearAndSetSemantics {})
                            Text(it, style = base.copy(fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium), color = TeemoonColors.secondaryLabel, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("sources.text"))
                        }
                    }
                    Text(s.title.ifEmpty { s.domain }, style = base.copy(fontSize = 15.5.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold), color = TeemoonColors.label, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("sources.text"))
                    if (s.displaySnippet.isNotEmpty()) Text(s.displaySnippet, style = base.copy(fontSize = 13.5.sp, lineHeight = 18.sp), color = TeemoonColors.secondaryLabel, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("sources.text"))
                }
            }
        }
        SheetScrollEnd()
    }
    }
}

/**
 * WebSearchChip: the "web" pill beside the composer. The word and the size are the same in every state, so ink and plate alone say which:
 * on, the primary ink on the lifted plate; off and unconfigured (which opens setup), the secondary ink on the panel's own. Never an
 * accent fill, and only DISABLED dims. TalkBack hears the name, then the state.
 */
@Composable
fun WebSearchChip(state: WebSearchChipState, onClick: () -> Unit, modifier: Modifier = Modifier, iconOnly: Boolean = false) {
    val on = state == WebSearchChipState.ON
    Capsule("web", onClick = onClick, enabled = state != WebSearchChipState.DISABLED, glyph = Icons.Filled.Search,
        tint = if (on) chromeTint() else webOffInk(TeemoonColors.palette),
        raised = on, panelToggle = true, labelShown = !iconOnly, height = ComposerSpacing.ROW_ITEM, sidePadding = ComposerSpacing.CHIP_SIDE,
        modifier = modifier.testTag("chat.webSearchChip").semantics(mergeDescendants = true) {
            contentDescription = "web search"; stateDescription = if (on) "on" else "off"
            if (state == WebSearchChipState.DISABLED) disabled()
        })
}

/**
 * The web chip's ink when it is not on. Light: the theme's secondary. Dark: iOS's own secondary label (#EBEBF5 at 60%) over the chip's plate,
 * which iOS draws in every dark theme (LiftInk). In teemoon dark that is the palette's secondary to the byte; the other dark
 * themes' secondary is a pale tint only 1.6:1 from their ink, too near to tell off from on.
 */
internal fun webOffInk(p: TeemoonPalette): Color = if (p.dark) Color(0xFFEBEBF5).copy(alpha = 0.6f).compositeOver(p.secondaryBackground) else p.secondaryLabel
