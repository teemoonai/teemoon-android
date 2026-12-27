// ports: teemoon/Views/Chat/MessageView.swift (iOS v1.3.0) — the assistant row (the thinking disclosure, the answer, the
//        sources rule, copy), the user bubble's geometry and retry, TimeInterval.formatted, DisclosureState
package ai.teemoon.app

import androidx.compose.ui.draw.drawBehind
import android.os.SystemClock
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.foundation.layout.PaddingValues
import ai.teemoon.inference.GroundingSource
import ai.teemoon.inference.ThinkingContentParser
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Canvas
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.withFrameNanos
import androidx.compose.animation.core.VectorConverter
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap

/** TimeInterval.formatted: "4s", "1m", "1m 5s". */
fun formattedDuration(seconds: Double): String {
    val total = seconds.toInt(); val minutes = total / 60; val secs = total % 60
    return if (minutes > 0) (if (secs > 0) "${minutes}m ${secs}s" else "${minutes}m") else "${secs}s"
}

/**
 * Whether the activity chip stands in for the reply: streaming, nothing of the answer shown yet, and no thinking block
 * — which already says what is happening, so the reveal's hold after `</think>` does not put "thinking... 4s" under
 * "thought for 3s" (ReplyPlaceholderTest).
 */
object ReplyPlaceholder {
    fun shown(streaming: Boolean, hasPlaceholder: Boolean, thinking: String?, shownAnswer: String?) =
        streaming && hasPlaceholder && thinking == null && shownAnswer.isNullOrEmpty()
    /** The answer's body, except while it is held after a thinking block: empty streaming markdown draws "…". */
    fun bodyShown(streaming: Boolean, thinking: String?, shownAnswer: String) = !(streaming && thinking != null && shownAnswer.isEmpty())
}

/**
 * The thinking disclosure's label, on ONE clock: while thinking, the activity chip's own words for the turn clock
 * ([activityLabel]: "thinking..." under a second, then "thinking... 4s"); once the answer begins, the thinking time the
 * view model stamped at `</think>` (ThinkingTimeTest).
 */
fun thinkingHeader(isThinking: Boolean, elapsedMs: Long?, thoughtMs: Long?): String =
    if (isThinking) activityLabel(ActivityState.Thinking, elapsedMs?.let { it / 1000.0 })
    else "thought for ${formattedDuration((thoughtMs ?: 0) / 1000.0)}"

/**
 * Disclosure state that survives leaving the viewport. A lazy list destroys a row's state when it scrolls out of
 * view: without this, expanding a reasoning block, scrolling down and back would find it collapsed again. Held
 * outside the row, keyed on message id, so the disclosure is a property of the MESSAGE rather than of the row that
 * happens to be showing it. Grows only by explicit taps, so it is bounded by what a person can do with a thumb.
 */
object DisclosureState {
    private val expanded = HashSet<String>()
    fun isExpanded(id: String) = id in expanded
    fun setExpanded(id: String, value: Boolean) { if (value) expanded.add(id) else expanded.remove(id) }
}

/**
 * MessageView, assistant role: the thinking disclosure (chevron + italic "thinking... 4s" / "thought for 4s", the
 * reasoning behind a 2pt rail once opened — open by default only for the turn in flight, remembered per message), the
 * answer as markdown, and the sources stack ONLY when there was no thinking. Selection is Android's long press (the
 * iOS "Copy" context menu, docs/ANDROID_NATIVE.md).
 */
@Composable
fun AssistantMessageView(
    messageId: String, content: String, generatingTimeMs: Long?, isLLMRunning: Boolean, streaming: Boolean, sources: List<GroundingSource>,
    /** The row's activity chip while the reply has no text yet (StreamingMessageView). */
    placeholder: (@Composable () -> Unit)? = null,
    /** The trailing chip, drawn under text already on screen while [showTrailing] (TrailingActivityChip.visible). */
    trailing: (@Composable () -> Unit)? = null,
    showTrailing: Boolean = false,
    /** The trailing chip would say "thinking…": the words, on the same clock, of the open reasoning's own line (said twice, filmed 2026-12-26). */
    trailingSaysThinking: Boolean = false,
    /** The long-press menu's "copy" (iOS MessageView's context menu); null: no menu (a streaming reply). */
    onCopy: ((String) -> Unit)? = null,
    /** "think harder", only on the newest finished reply (ConversationView.thinkHarderAction); null elsewhere. */
    /** The long-press menu opened or closed (it covers the chat). */
    onMenu: (Boolean) -> Unit = {},
    onThinkHarder: (() -> Unit)? = null,
    /**
     * Whether the provider can be asked for more (ReasoningControl, iOS), asked when the menu OPENS: what it
     * depends on — the server kind a probe records, the saved /models row — is not Compose state, so a value read at
     * composition went stale (the AVD gate, 2026-10-22: an Ollama box learned on the Where sheet offered nothing until
     * a relaunch).
     */
    thinkHarderOffered: () -> Boolean = { true },
    /** While the reply thinks: the turn clock the activity chip counts on (ms since the turn began), so the two agree. */
    thinkingElapsedMs: Long? = null,
    /** StreamReveal on a streaming answer; off only where time does not run (a snapshot of text already on screen). */
    reveal: Boolean = true,
    /** The turn runs on the phone (ChatUiState.turnOnDevice): its first paragraph is not held (StreamReveal.Origin). */
    onDevice: Boolean = false,
) {
    // ONCE PER MESSAGE: the parse is remembered by id and content, never redone per appearance.
    val parse = remember(messageId, content) { ThinkingContentParser.parse(content) }
    val thinking = parse.thinking
    val answer = parse.answer ?: if (thinking == null) content else null
    val isThinking = thinking != null && !content.contains("</think>")
    // "WHOLE IF QUICK" (StreamReveal; the maintainer 2026-10-25): while streaming, the answer is shown as the reveal says — a
    // quick paragraph whole, with a fade; a slow one smoothly — not as its arrival bursts. Display only: arrivals still
    // drive the stall chip and everything else. Thinking is shown as it arrives. A finished reply shows everything.
    val pacer = remember(messageId) { StreamRevealFeed() }
    var revealed by remember(messageId) { mutableStateOf(StreamReveal.Shown(0)) }
    val revealing = reveal && streaming && answer != null
    if (revealing) {
        // Frames only while something is still to show or fading: caught up, the loop ends, and the next arrival
        // restarts it. A loop for the whole stream did work every frame between chunks, and kept Compose from ever
        // going idle — the test rule's idle waits then stalled (GroundedTurnTest on the Pixel, 2026-10-26).
        LaunchedEffect(messageId, answer) {
            pacer.arrive(answer, if (onDevice) StreamReveal.Origin.ON_DEVICE else StreamReveal.Origin.CLOUD, SystemClock.uptimeMillis())
            // and through a hold, a partial word's wait or a fade it sleeps until the next change (StreamReveal.waitMs)
            while (true) {
                withFrameMillis { revealed = pacer.frame(SystemClock.uptimeMillis()) }
                if (revealed.length >= answer.length && revealed.fadeFrom == null) break
                pacer.waitMs(SystemClock.uptimeMillis()).let { if (it > 0) delay(it) }
            }
        }
    }
    val shownAnswer = if (revealing) answer.take(revealed.length) else answer
    val fade = revealed.fadeFrom?.let { from -> revealed.fadeStartedAtMs?.let { RevealFade((shownAnswer.orEmpty().trimEnd().length - from).coerceAtLeast(0), it) } }
    var collapsed by remember(messageId) { mutableStateOf(!(DisclosureState.isExpanded(messageId) || isLLMRunning)) }
    // where the open block's body ends (root px) and how much the fold takes (the body and the gap above it): read by the
    // fold below, written by layout without a state write (a scroll re-lays the row every frame)
    val thinkGeometry = remember(messageId) { FloatArray(2) }
    val thinkFold = LocalThinkFold.current
    val bodyGap = with(LocalDensity.current) { 12.dp.roundToPx() }
    // iOS's persisted MessageView APPEARS after the hand-off, collapsed unless the reader opened it; this composable
    // lives across the hand-off, so the open-while-thinking state has to fold when the turn ends (2026-09-09).
    // The transcript hears of the fold first (#113, ThinkFoldAnchor): a block wholly above the reader folds without moving
    // the answer they are reading.
    LaunchedEffect(isLLMRunning) {
        if (!isLLMRunning && !DisclosureState.isExpanded(messageId)) {
            if (!collapsed && thinkGeometry[1] > 0f) thinkFold?.folding(messageId, thinkGeometry[0], thinkGeometry[1].toInt() + bodyGap)
            collapsed = true
        }
    }
    val disclosureTap = LocalDisclosureTap.current
    // The reader's own tap unfolds the block (Motion.disclosure) where the transcript holds still for it; the fold at the turn's
    // end stays a cut, in one measure pass (ThinkFoldAnchor). [folding]: closing, and still drawn.
    var unfold by remember(messageId) { mutableFloatStateOf(1f) }
    var moving by remember(messageId) { mutableStateOf(false) }
    var folding by remember(messageId) { mutableStateOf(false) }
    val unfoldSpec = Motion.disclosure<Float>()
    val unfoldScope = rememberCoroutineScope()
    val unfolded = remember(messageId) { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    val section = remember(messageId) { OpeningSection() }
    fun toggle() {
        val held = disclosureTap?.toggled(messageId, if (collapsed || thinkGeometry[1] == 0f) 0 else thinkGeometry[1].toInt() + bodyGap, section, collapsed) == true
        val opens = collapsed
        collapsed = !opens; DisclosureState.setExpanded(messageId, opens)
        moving = held; folding = held && !opens
        unfolded[0]?.cancel()
        unfolded[0] = unfoldScope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (!held) { unfold = 1f; return@launch }
            if (opens && unfold == 1f) unfold = 0f
            unfoldCalmly(unfold, if (opens) 1f else 0f, unfoldSpec) { unfold = it }
            folding = false; moving = false; unfold = 1f
        }
    }

    // THE LONG PRESS IS A MENU, as on iOS (the maintainer, 2026-10-19, for Think Harder): "think harder" on the newest finished
    // reply and "copy". A DOUBLE TAP selects the word under the finger, with Android's handles and copy toolbar (iOS
    // 8c19327, build 57: 56's "select text" item is gone on both). Until 1.0.6 a long press WAS the selection
    // (docs/ANDROID_NATIVE.md). A gesture, not clickable(): clickable merges the reply into one semantics node; the
    // actions ride as custom accessibility actions instead.
    var menu by remember(messageId) { mutableStateOf(false) }
    ReportMenu(menu, onMenu)
    var offered by remember(messageId) { mutableStateOf(false) }
    val menuOn = onCopy != null && !streaming
    val gestures = if (!menuOn) Modifier else Modifier
        .pointerInput(messageId, onThinkHarder != null) { detectTapGestures(onLongPress = { offered = onThinkHarder != null && thinkHarderOffered(); menu = true }) }
        .semantics {
            customActions = listOfNotNull(
                onThinkHarder?.takeIf { thinkHarderOffered() }?.let { CustomAccessibilityAction(ReplyMenu.THINK_HARDER) { if (thinkHarderOffered()) { it(); true } else false } },
                CustomAccessibilityAction(ReplyMenu.COPY) { onCopy(answer ?: content); true },
            )
        }
    Box {
    Column(Modifier.fillMaxWidth().then(gestures), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (thinking != null) Column(Modifier.clickable(onClick = ::toggle)) {
            Row(Modifier.onGloballyPositioned { section.header = it }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chevron(down = !collapsed, TeemoonColors.secondaryLabel)
                EllipsisText(thinkingHeader(isThinking, thinkingElapsedMs, generatingTimeMs), style = MaterialTheme.typography.bodyLarge.copy(fontStyle = FontStyle.Italic), color = TeemoonColors.secondaryLabel)
            }
            if ((!collapsed || folding) && thinking.isNotBlank()) Row(Modifier.onGloballyPositioned { section.part = it }.then(if (moving) Modifier.unfolding { unfold } else Modifier).onGloballyPositioned { section.full = it }.padding(start = 5.dp, top = 12.dp).onGloballyPositioned { c ->
                thinkGeometry[0] = c.positionInRoot().y + c.size.height; thinkGeometry[1] = c.size.height.toFloat() }, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.width(2.dp).fillMaxHeight().padding(vertical = 1.dp).clip(CircleShape).background(TeemoonColors.fill))
                CompositionLocalProvider(LocalContentColor provides TeemoonColors.secondaryLabel) { MarkdownBody(thinking, streaming = streaming) }
            }
        }
        // Every reply with sources shows its chip, a thinking block or not (pm sources-ui, the maintainer 2026-10-16; iOS):
        // the chip is that answer's receipt. Gating it on `thinking == null` hid the stored sources of a model that writes
        // <think> into its answer. Never while streaming, as before.
        val hasSources = sources.isNotEmpty()
        val placeholderShown = ReplyPlaceholder.shown(streaming, placeholder != null, thinking, shownAnswer)
        if (shownAnswer != null) {
            if (placeholderShown) placeholder?.invoke()
            // iOS: `.padding(.bottom, hasSources ? 12 : 0)` under a Text whose box ends at its last line. Compose's text box
            // carries the line-height slack (bodyLarge 24/16: 4dp under the descender) and the renderer its block
            // padding, so the same 12 measured 39dp to the chip against iOS's 28 (Pixel, 2026-09-17): 2 here lands at 28.
            else if (ReplyPlaceholder.bodyShown(streaming, thinking, shownAnswer)) ReplySelection(longPressSelects = !menuOn) { Box(Modifier.padding(bottom = if (hasSources) 2.dp else 0.dp).testTag("chat.turn.answer")) { MarkdownBody(shownAnswer, streaming = streaming, fade = fade) } }
        } else if (placeholderShown) placeholder?.invoke()
        if (streaming && showTrailing && trailing != null && !placeholderShown && !(isThinking && trailingSaysThinking)) Box(Modifier.padding(top = 8.dp)) { trailing() }
        // the sources chip arrives as the reply finishes: it fades and grows in, not a cut (motion-pass item 8)
        AppearFade(sources.takeIf { hasSources && !streaming }, "chat.sourcesFade", scaleFrom = 0.92f) { SourcesChip(it) }
    }
    if (menuOn) ReplyContextMenu(expanded = menu, onDismiss = { menu = false }, onThinkHarder = onThinkHarder?.takeIf { offered },
        onCopy = { onCopy(answer ?: content) })
    }
}

/**
 * The transcript's ear for a reasoning block folding at the turn's end (#113, ThinkFoldAnchor): the reply's id, where the
 * block's body ends (root px) and the height the fold takes away. Null outside a transcript (snapshots, the share card).
 */
fun interface ThinkFold { fun folding(messageId: String, blockBottomInRoot: Float, lostPx: Int) }
val LocalThinkFold = androidx.compose.runtime.staticCompositionLocalOf<ThinkFold?> { null }

/** Its content whole, [part] of its height shown from the top as it fades in. */
internal fun Modifier.unfolding(part: () -> Float): Modifier = graphicsLayer { alpha = part(); clip = true }.layout { measurable, constraints ->
    val p = measurable.measure(constraints)
    layout(p.width, (p.height * part()).roundToInt()) { p.place(0, 0) }
}

/**
 * A section's unfolding on the frames it gets, not on the time that passes: a frame that comes late counts as [LATE_FRAME_NANOS]. Laying out a
 * long request body can hold a frame for 0.2 s, longer than the whole motion, which then went by in one step (727 px, filmed 2026-12-26).
 */
internal suspend fun unfoldCalmly(from: Float, to: Float, spec: androidx.compose.animation.core.FiniteAnimationSpec<Float>, set: (Float) -> Unit) {
    val motion = androidx.compose.animation.core.TargetBasedAnimation(spec, Float.VectorConverter, from, to)
    val scale = kotlin.coroutines.coroutineContext[androidx.compose.ui.MotionDurationScale]?.scaleFactor ?: 1f
    if (scale > 0f && motion.durationNanos > 0) {
        var last = withFrameNanos { it }; var played = 0L
        // set in the frame's own callback, as an Animatable's: laid out in that frame, and the transcript's scroll goes with it
        while (played < motion.durationNanos) withFrameNanos { now ->
            played += ((now - last).coerceAtMost(LATE_FRAME_NANOS) / scale).toLong(); last = now
            set(motion.getValueFromNanos(played.coerceAtMost(motion.durationNanos)))
        }
    }
    set(to)
}
/** Two frames at 60 Hz. */
private const val LATE_FRAME_NANOS = 33_333_333L

/**
 * The transcript's ear for a section the reader opens or closes by hand (a card's "details" and its rows, "thought for 4s"),
 * told before the height changes: what they tapped stays where it is and the section unfolds below it. Growth at the end is
 * otherwise followed (TranscriptEndGrowth), which carried the whole screen up by the section's height (2026-12-26).
 * [toggled]: the message whose row it is in (null: the last row), and the height closing takes off (0 when it opens). True when the
 * transcript holds its place, so the section may take its time; false while a reply streams (the follow owns those frames).
 * [section]: the one tapped (null: a change inside an open one). On its way open, the transcript scrolls up to show it when it would end
 * behind the composer; closing, it scrolls back by as much, so the chat rests where it was before.
 */
fun interface DisclosureTap { fun toggled(messageId: String?, lostPx: Int, section: OpeningSection?, opens: Boolean): Boolean }

/** A section unfolding, read off its laid-out nodes: the line that was tapped, the part shown so far, and the whole it unfolds to. */
class OpeningSection {
    internal var header: LayoutCoordinates? = null; internal var part: LayoutCoordinates? = null; internal var full: LayoutCoordinates? = null
    /** The tapped line's top and foot in root px, or null while it is not laid out. */
    val line: Pair<Float, Float>? get() = header?.takeIf { it.isAttached }?.let { h -> h.positionInRoot().y.let { it to it + h.size.height } }
    val shown: Int get() = part?.takeIf { it.isAttached }?.size?.height ?: 0
    val whole: Int get() = full?.takeIf { it.isAttached }?.size?.height ?: 0
    /** What opening it scrolled the transcript by (px), where its line stood and the reserve under the reply before that, good while [place] is the transcript's. */
    internal var scrolled = 0f; internal var from: Float? = null; internal var reserve = 0; internal var place = -1
}

/**
 * How far the transcript scrolls up as a section opens (px): just enough to bring its foot into the band between the title and the
 * composer, and never so far that the tapped line leaves the band's top. 0 when it all fits.
 */
internal fun openingScroll(lineTop: Float, lineBottom: Float, whole: Int, bandTop: Float, bandBottom: Float): Float =
    minOf(lineBottom + whole - bandBottom, lineTop - bandTop).coerceAtLeast(0f)
val LocalDisclosureTap = androidx.compose.runtime.staticCompositionLocalOf<DisclosureTap?> { null }

/**
 * The answer's text selection (iOS `.textSelection(.enabled)` with the reply's long press waiting on the menu's,
 * 8c19327). SelectionContainer selects a word on a double tap and on a long press; under the menu ([longPressSelects]
 * false) its long press is moved out of reach by giving the container a long-press timeout no finger holds, so the
 * reply's own detector, outside it at the platform timeout, is the only long press. The double tap, the handles and
 * the toolbar are untouched, and links still open on a tap. The thinking block stays outside: not selectable.
 */
@Composable
private fun ReplySelection(longPressSelects: Boolean, content: @Composable () -> Unit) {
    val base = LocalViewConfiguration.current
    val config = remember(base, longPressSelects) {
        if (longPressSelects) base else object : ViewConfiguration by base { override val longPressTimeoutMillis = NO_LONG_PRESS_MS }
    }
    CompositionLocalProvider(LocalViewConfiguration provides config) { SelectionContainer { content() } }
}

/** An hour: past any press, short of withTimeout's overflow. */
private const val NO_LONG_PRESS_MS = 3_600_000L

/** SF chevron.right / chevron.down, 12pt medium. */
@Composable
private fun Chevron(down: Boolean, color: Color) = Canvas(Modifier.size(12.dp)) {
    val w = size.width; val h = size.height; val s = 1.8.dp.toPx(); val cap = StrokeCap.Round
    if (down) { drawLine(color, Offset(w * 0.2f, h * 0.38f), Offset(w * 0.5f, h * 0.68f), s, cap); drawLine(color, Offset(w * 0.5f, h * 0.68f), Offset(w * 0.8f, h * 0.38f), s, cap) }
    else { drawLine(color, Offset(w * 0.38f, h * 0.2f), Offset(w * 0.68f, h * 0.5f), s, cap); drawLine(color, Offset(w * 0.68f, h * 0.5f), Offset(w * 0.38f, h * 0.8f), s, cap) }
}

/** The failed turn's retry ring: 16 dp, its top [RETRY_GAP] under the bubble (so the ring's own bottom is [RETRY_DROP] below it). */
private val RETRY_RING = 16.dp
private val RETRY_GAP = 4.dp
private val RETRY_DROP = RETRY_RING + RETRY_GAP

/**
 * MessageView, user role: the bubble at 24pt radius on the secondary background, 16 × 12 inside, 48pt of leading air;
 * the retry — a 16pt ring at the bottom-trailing corner, under the bubble and clear of it, holding an 8pt arrow.clockwise — when the turn
 * failed; "copy" on a long press (the iOS context menu).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun UserBubble(text: String, modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null, onCopy: ((String) -> Unit)? = null,
               /** The retry control's words: "retry on gemma" on a phone-only question (#65 4a). */
               retryLabel: String = "retry",
               /** IMAGES.md §5: thumbnails above the text, up to 4 in a 2×2 grid and "+N" on the 4th; a tap opens the viewer. */
               images: List<ChatImage> = emptyList(), onOpenImage: (Int) -> Unit = {}, imageActions: ImageActions = ImageActions(),
               /** The copy menu opened or closed (it covers the chat). */
               onMenu: (Boolean) -> Unit = {}) {
    var menu by remember { mutableStateOf(false) }
    ReportMenu(menu, onMenu)
    // the retry ring hangs wholly under the bubble, RETRY_GAP clear of its outline (1.2.2 visual QA, the maintainer's call
    // 2026-12-19): centred on the bottom edge as it was (8 below, half its 16), it sat on the bubble's outline at the corner
    Column(modifier.fillMaxWidth().padding(start = 48.dp, bottom = if (onRetry != null) RETRY_DROP else 0.dp), horizontalAlignment = Alignment.End) {
        if (images.isNotEmpty()) ImageThumbRow(images, onOpenImage, Modifier.padding(bottom = if (text.isNotEmpty()) 6.dp else 0.dp), imageActions)
        if (text.isNotEmpty()) Box {
            val bubbleShape = ContinuousCornerShape(drawnShape().bubbleRadius)
            // light (Lift): the only bubble is a white object — the hairline edge and a 2dp shadow; dark as before
            // the theme's corner and, for an outlined bubble, its outline (ThemeShape); the default's are 24dp and none
            val ls = LocalLightStyle.current
            val outlined = LocalThemeAxes.current.shape.bubble == BubbleStyle.OUTLINE && LocalThemeAxes.current.shape.outlineWidth > 0.dp
            if (ls != null || outlined) Text(text, style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.label,
                modifier = (ls?.let { Modifier.shadow(it.bubbleElevation, bubbleShape, clip = false, ambientColor = it.shadowColor, spotColor = it.shadowColor)
                    .clip(bubbleShape).background(it.bubbleFill).border(it.hairlineWidth, it.bubbleEdge, bubbleShape) }
                    ?: Modifier.clip(bubbleShape).background(TeemoonColors.palette.bubble)).themeOutline(bubbleShape, outlined)
                    .combinedClickable(onClick = {}, onLongClick = { if (onCopy != null) menu = true }).padding(horizontal = 16.dp, vertical = 12.dp))
            else {
                // dark, no outline: the fill and the ink read in the draw phase (LocalThemeColors), so a colour preview
                // (the theme row's slide, iOS) redraws the bubble and never re-runs it
                val colours = LocalThemeColors.current
                androidx.compose.foundation.text.BasicText(text, style = MaterialTheme.typography.bodyLarge,   // as Text(style = ...): the style alone
                    color = { colours.palette.label },
                    modifier = Modifier.clip(bubbleShape).drawBehind { drawRect(colours.palette.bubble) }   // as background(colour) under the clip
                        .combinedClickable(onClick = {}, onLongClick = { if (onCopy != null) menu = true }).padding(horizontal = 16.dp, vertical = 12.dp))
            }
            CopyContextMenu(expanded = menu, onDismiss = { menu = false }, onCopy = { onCopy?.invoke(text) })
            AppearFade(onRetry, "chat.retryFade", Modifier.align(Alignment.BottomEnd)) {
                Box(Modifier.offset(x = (-10).dp, y = RETRY_DROP).size(RETRY_RING).clip(CircleShape).background(TeemoonColors.secondaryBackground)
                    .border(1.dp, TeemoonColors.secondaryLabel.copy(alpha = 0.4f), CircleShape).clickable(onClick = it).semantics { contentDescription = retryLabel }.testTag("chat.retry"), contentAlignment = Alignment.Center) {
                    RefreshGlyph(TeemoonColors.secondaryLabel, 8.dp)
                }
            }
        }
    }
}

/**
 * iOS MessageImagesRow and ImageViewer (MessageImages.swift (iOS v1.3.0); the grid MessageImageGrid.swift (iOS v1.3.0)),
 * sized by IMAGES.md §4d (the 1.1.0 image flow, the maintainer 2026-11-14 for both apps): at most [SHOWN] tiles, [PER_ROW] to a
 * row; the last carries "+(count − 3)" when there are more and opens at its own index; each is "image n of count",
 * that one "images 4 to count of count". The viewer pages through every image of the message with page dots when
 * there is more than one — no "n / N" text.
 */
internal object ImageGrid {
    const val SHOWN = 4
    const val PER_ROW = 2
    data class Tile(val index: Int, val overlay: String?, val label: String)
    /** Past [SHOWN] the last tile stands for itself and the rest: "+N" counts it too, and so does its label. */
    fun tiles(count: Int): List<Tile> = (0 until minOf(count, SHOWN)).map { n ->
        if (n == SHOWN - 1 && count > SHOWN) Tile(n, "+${count - n}", "images ${n + 1} to $count of $count")
        else Tile(n, null, "image ${n + 1} of $count")
    }
    fun rows(count: Int): List<List<Tile>> = tiles(count).chunked(PER_ROW)
    /** Width to height in dp: one image 240 × 180, two as 136 squares, three or more as 100 squares. */
    fun tileSize(count: Int): Pair<Int, Int> = when {
        count <= 1 -> 240 to 180
        count == 2 -> 136 to 136
        else -> 100 to 100
    }
    fun viewerShowsDots(count: Int): Boolean = count > 1
    @Suppress("UNUSED_PARAMETER") fun viewerCounterText(page: Int, count: Int): String? = null
}

/**
 * A message's images as tiles (IMAGES.md §5, sized by §4d): up to four, two to a row and against the trailing edge as
 * the bubble is, 4dp apart with 16dp corners, the fourth showing "+N" over it when there are more. The thumbnails are JPEGs our own isolated decoder wrote — never
 * bytes a user or an export supplied.
 */
@Composable
fun ImageThumbRow(images: List<ChatImage>, onOpen: (Int) -> Unit, modifier: Modifier = Modifier, actions: ImageActions = ImageActions()) {
    var menuFor by remember { mutableStateOf<Int?>(null) }
    ReportMenu(menuFor != null, actions.menu)
    val (w, h) = ImageGrid.tileSize(images.size)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.End) { ImageGrid.rows(images.size).forEach { row -> Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        row.forEach { tile ->
            val img = images[tile.index]
            val bmp = remember(img.id, img.thumbnail.size) { android.graphics.BitmapFactory.decodeByteArray(img.thumbnail, 0, img.thumbnail.size)?.asImageBitmap() }
            // a tap opens the viewer; a long press opens the image's menu on the photo, with combinedClickable's long-press
            // haptic when the setting allows it, and never the viewer too (iOS S42; the maintainer 2026-11-12: a Material menu on every Android)
            val longPress: (() -> Unit)? = if (actions.any) ({ menuFor = tile.index }) else null
            Box(Modifier.size(w.dp, h.dp).clip(ContinuousCornerShape(16.dp)).background(TeemoonColors.secondaryBackground)
                .combinedClickable(onClick = { onOpen(tile.index) }, onLongClick = longPress, hapticFeedbackEnabled = actions.haptics)
                .semantics { contentDescription = tile.label }.testTag("chat.image"), contentAlignment = Alignment.Center) {
                ImageContextMenu(expanded = menuFor == tile.index, onDismiss = { menuFor = null }, image = img, actions = actions)
                if (bmp != null) androidx.compose.foundation.Image(bmp, null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize())
                // iOS's +N: black at 0.45 under white .headline (semibold 17)
                tile.overlay?.let { plus -> Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                    Text(plus, style = MaterialTheme.typography.titleMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, fontSize = 17.sp), color = Color.White)
                } }
            }
        }
    } } }
}

/**
 * The iOS context menu's one item, `Label("Copy", systemImage: "square.on.square")`: the title at the leading edge and
 * the glyph at the TRAILING edge, on a 250pt rounded menu. Material's bare DropdownMenuItem drew "copy" alone at the
 * left of its 112dp minimum, which read as a label with a wide empty right margin (user, 2026-10-02).
 */
@Composable
fun CopyContextMenu(expanded: Boolean, onDismiss: () -> Unit, onCopy: () -> Unit) {
    // composed from its first opening on: a closed menu that never opened reads no colour, so a re-theme re-runs it not at all
    if (!openedOnce(expanded)) return
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, shape = themeCorners(14.dp), containerColor = TeemoonColors.secondaryBackground,
    modifier = Modifier.width(250.dp).testTag("chat.copyMenu")) {
    DropdownMenuItem(text = { Text("copy", style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.label) },
        trailingIcon = { CopyGlyph(TeemoonColors.label) }, onClick = { onDismiss(); onCopy() },
        contentPadding = PaddingValues(horizontal = 16.dp))
    }
}

/** What an image's menu offers; a null action is left out (iOS S42: copy, save, share). */
data class ImageActions(val copy: ((ChatImage) -> Unit)? = null, val save: ((ChatImage) -> Unit)? = null, val share: ((ChatImage) -> Unit)? = null,
                        /** The long press's haptic, behind the chats setting as every other (ThreadsScreen). */
                        val haptics: Boolean = true,
                        /** An image's menu opened or closed: it covers the chat (ReportMenu). */
                        val menu: (Boolean) -> Unit = {}) {
    val any: Boolean get() = copy != null || save != null || share != null
}

/**
 * A menu covering the chat reports itself (ChatViewModel.chatCovered): true while [open] is shown, and false when it closes
 * OR leaves the composition — a row scrolled away or a chat left with its menu open (final lows, L2: a LaunchedEffect with no
 * dispose left it reported open). Balanced, so the screen can count menus open.
 */
@Composable
internal fun ReportMenu(open: Boolean, onMenu: (Boolean) -> Unit) {
    if (open) androidx.compose.runtime.DisposableEffect(Unit) { onMenu(true); onDispose { onMenu(false) } }
}

/**
 * A chat image's long-press menu rows, in iOS's order (S42): copy, save, share, each with its Material icon at the
 * leading edge (the maintainer 2026-11-12, "Material menu"). A null action is left out.
 */
object ImageMenu {
    data class Row(val title: String, val icon: String)
    const val ICON_COPY = "content_copy"
    const val ICON_SAVE = "download"
    const val ICON_SHARE = "share"
    fun rows(actions: ImageActions): List<Row> = listOfNotNull(
        Row(ReplyMenu.COPY, ICON_COPY).takeIf { actions.copy != null },
        Row(ai.teemoon.app.imaging.ImageCopy.SAVE, ICON_SAVE).takeIf { actions.save != null },
        Row(ai.teemoon.app.imaging.ImageCopy.SHARE, ICON_SHARE).takeIf { actions.share != null })
}

/**
 * [ImageMenu] drawn as Material 3's own menu (the maintainer 2026-11-12: "Material menu"; the platform way, listed in
 * ANDROID_NATIVE.md): the theme's surface container, 48dp rows, the icon leading. Copy puts the stored JPEG/PNG on the
 * clipboard as it is, save adds it to the gallery, share opens the plain system sheet.
 */
@Composable
fun ImageContextMenu(expanded: Boolean, onDismiss: () -> Unit, image: ChatImage, actions: ImageActions) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, modifier = Modifier.testTag("chat.imageMenu")) {
    ImageMenuItems(image, actions, onDismiss)
    }
}

/** The menu's rows, apart from its popup so the golden can draw them (Paparazzi does not render popups). */
@Composable
fun ImageMenuItems(image: ChatImage, actions: ImageActions, onDismiss: () -> Unit) {
    for (row in ImageMenu.rows(actions)) {
        val act = when (row.icon) { ImageMenu.ICON_COPY -> actions.copy; ImageMenu.ICON_SAVE -> actions.save; else -> actions.share } ?: continue
        DropdownMenuItem(text = { Text(row.title) }, onClick = { onDismiss(); act(image) },
            leadingIcon = { ImageMenuIcon(row.icon) }, modifier = Modifier.testTag("chat.imageMenu.${row.title}"))
    }
}

@Composable
private fun ImageMenuIcon(icon: String) = when (icon) {
    ImageMenu.ICON_SHARE -> androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Outlined.Share, contentDescription = null)
    else -> androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(
        if (icon == ImageMenu.ICON_COPY) R.drawable.ic_content_copy else R.drawable.ic_download), contentDescription = null)
}

object ReplyMenu {
    const val THINK_HARDER = "think harder"
    const val COPY = "copy"
}

/**
 * A reply's long-press menu (iOS MessageView's context menu): `Label("Think Harder", systemImage: "brain")` above
 * `Label("Copy", systemImage: "square.on.square")`; a double tap selects (iOS removed "select text" on both).
 * Lowercase, as every menu here. Same shape as [CopyContextMenu].
 */
@Composable
fun ReplyContextMenu(expanded: Boolean, onDismiss: () -> Unit, onThinkHarder: (() -> Unit)?, onCopy: () -> Unit) {
    if (!openedOnce(expanded)) return   // as CopyContextMenu
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, shape = themeCorners(14.dp), containerColor = TeemoonColors.secondaryBackground,
    modifier = Modifier.width(250.dp).testTag("chat.replyMenu")) {
    onThinkHarder?.let { act ->
        DropdownMenuItem(text = { Text(ReplyMenu.THINK_HARDER, style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.label) },
            trailingIcon = { BrainGlyph(TeemoonColors.label) }, onClick = { onDismiss(); act() },
            contentPadding = PaddingValues(horizontal = 16.dp), modifier = Modifier.testTag("chat.thinkHarder"))
    }
    DropdownMenuItem(text = { Text(ReplyMenu.COPY, style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.label) },
        trailingIcon = { CopyGlyph(TeemoonColors.label) }, onClick = { onDismiss(); onCopy() },
        contentPadding = PaddingValues(horizontal = 16.dp))
    }
}

/** The where chip's menu: "model info" (info.circle) and "copy model id" (square.on.square), title leading, glyph trailing. */
@Composable
fun ChipMenu(expanded: Boolean, onDismiss: () -> Unit, onModelInfo: () -> Unit, onCopyModelID: () -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, shape = themeCorners(14.dp), containerColor = TeemoonColors.secondaryBackground,
    modifier = Modifier.width(250.dp).testTag("chat.whereChipMenu")) {
    DropdownMenuItem(text = { Text("model info", style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.label) },
        trailingIcon = { FilledCircleGlyph("i", TeemoonColors.label, size = 18.dp) }, onClick = { onDismiss(); onModelInfo() },
        contentPadding = PaddingValues(horizontal = 16.dp))
    DropdownMenuItem(text = { Text(A11yLabels.COPY_MODEL_ID, style = MaterialTheme.typography.bodyLarge, color = TeemoonColors.label) },
        trailingIcon = { CopyGlyph(TeemoonColors.label) }, onClick = { onDismiss(); onCopyModelID() },
        contentPadding = PaddingValues(horizontal = 16.dp))
    }
}

/** A reply's marker (reply-markers): the approved line in the caption style, and "retry" when the reply didn't finish. */
/**
 * A reply and, under it, its sent-before-confirmed mark and how its turn ended (reply-markers), in one column. The
 * transcript draws this inside AnimatedContent, whose content is a Box: as siblings there the marker sat on the
 * reply's first line (the maintainer's Pixel, 2026-11-07: "you stopped this reply." over a story's title).
 */
@Composable
internal fun ReplyWithMarkers(reply: @Composable () -> Unit, sentMark: Pair<String, Boolean>?, marker: String?, onRetry: (() -> Unit)?) = Column(Modifier.testTag("chat.turn.reply")) {
    reply()
    sentMark?.let { (id, failed) -> ReplyMarkerLine(id, failed = failed) }
    marker?.let { id -> ReplyMarkerLine(id, onRetry = onRetry) }
}

@Composable
internal fun ReplyMarkerLine(markerId: String, onRetry: (() -> Unit)? = null, failed: Boolean = false) {
    val text = ReplyMarkerCopy.text(markerId) ?: return
    Row(Modifier.padding(top = 4.dp).testTag("chat.replyMarker"), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = if (failed) TeemoonColors.red else TeemoonColors.secondaryLabel, modifier = Modifier.weight(1f, fill = false))
        onRetry?.let { Text("retry", style = MaterialTheme.typography.bodySmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = TeemoonColors.tint,
            modifier = Modifier.clickable(onClick = it).semantics { contentDescription = "retry" }.testTag("chat.markerRetry")) }
    }
}

/**
 * Whether a menu has been [expanded] at least once: until then it is not composed (DropdownMenu shows nothing closed, and
 * composing it read the palette, so every closed menu in the transcript re-ran at each re-theme); from then on it stays
 * composed, so its close still animates.
 */
@Composable
internal fun openedOnce(expanded: Boolean): Boolean {
    var opened by remember { mutableStateOf(false) }
    if (expanded && !opened) opened = true
    return opened || expanded
}
