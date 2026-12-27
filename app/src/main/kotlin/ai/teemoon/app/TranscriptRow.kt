// android-only: one transcript row, read from its own message (the send glide, 2026-12-07; ChatScreen's list, StreamRowCompositionsTest).
package ai.teemoon.app

import ai.teemoon.inference.ReasoningEffort
import android.os.SystemClock
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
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
import ai.teemoon.providers.WhereLocality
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

/** The screen's actions a row calls, in one holder that keeps its identity: a row given it skips when nothing of its own changed. */
internal class TranscriptRowActions {
    var retry: () -> Unit = {}
    /** A not-sent phone-only question's own retry (ChatViewModel.retryQuestion). */
    var retryQuestion: (String) -> Unit = {}
    /** A not-sent question's "remove": the screen asks first, then ChatViewModel.removeQuestion (item 6). */
    var removeQuestion: (String) -> Unit = {}
    /** A bubble's copy menu opened or closed: it covers the chat (ChatViewModel.chatCovered). */
    var copyMenu: (Boolean) -> Unit = {}
    var thinkHarder: (String) -> Unit = {}
    /** Whether Think Harder can be asked of this reply now, read as its menu opens and as it is tapped. */
    var canThinkHarder: (String) -> Boolean = { false }
    var view: (List<ChatImage>, Int) -> Unit = { _, _ -> }
}

/** The turn's live values, for the streaming row only (the activity chip, the stall watch, the thinking clock). */
internal data class RowLive(val executingTools: Boolean, val awaitingModel: Boolean, val onDevice: Boolean, val turnStartedAtMs: Long?, val chipClockMs: Long,
                            val chip: @Composable () -> Unit, val chipSaysThinking: Boolean = false,
                            /** ChatUiState.isReplyFinished: nothing more is written, so no chip. */ val finished: Boolean = false)

/**
 * What the list derives once per change of the messages, not per row per partial: each row's key and the fresh-start rows.
 *
 * The key is the message id. Think Harder's swap (ReplySupersession.visible) puts the new reply in the old one's slot and
 * crossfades the slot (AnimatedContent in the row): the new reply takes the old reply's key for the screen's life
 * ([slotKeys]), so the slot is the same item across the swap and after the old row leaves. An empty or repeated id keys by
 * its place, as every row did before.
 */
internal class TranscriptRows(val keys: List<Any>, val freshStarts: Set<Int>, val lastUserIndex: Int) {
    companion object {
        fun of(shown: List<ChatMessage>, all: List<ChatMessage>, superseding: ReplySupersession, singleTurn: Boolean, slotKeys: MutableMap<String, String>): TranscriptRows {
            if (superseding.swapped) {
                val lastOld = all.indexOfLast { it.id in superseding.replyIDs }
                val successor = all.getOrNull(lastOld + 1)
                if (lastOld >= 0 && successor != null && successor.id.isNotEmpty() && successor.id !in slotKeys)
                    slotKeys[successor.id] = slotKeys[all[lastOld].id] ?: all[lastOld].id
            }
            val seen = HashSet<Any>()
            val keys = shown.mapIndexed { i, m ->
                val k: Any = if (m.id.isEmpty()) "row#$i" else slotKeys[m.id] ?: m.id
                if (seen.add(k)) k else "row#$i".also { seen.add(it) }
            }
            return TranscriptRows(keys, FreshStart.indices(shown.map { it.role }, singleTurn), shown.indexOfLast { it.role == "user" })
        }
    }
}

@Composable
internal fun TranscriptRow(
    m: ChatMessage, actions: TranscriptRowActions, vm: ChatViewModel, onCopy: (String) -> Unit, imageActions: ImageActions, motion: MotionSpecs,
    freshStart: Boolean, developerMode: Boolean, lastQuestion: Boolean, userRetry: Boolean,
    /** A phone-only question not held and not running (ChatViewModel.notSent): its "not sent" note and "retry on <model>". */
    notSent: Boolean = false,
    /** A phone reply no cloud request carries (ChatViewModel.keptOnPhone): "kept on this phone" under it. */
    keptOnPhone: Boolean = false,
    swapActive: Boolean, dimmed: Boolean, live: RowLive?, offersThinkHarder: Boolean, offersMarkerRetry: Boolean,
    /** This reply failed and the error card under it says so, with the retry (ErrorCard): one failure block, so no "didn't finish" line here. */
    failedInCard: Boolean = false,
    divider: ai.teemoon.chat.ExposureFilter.Divider?, debug: Pair<LastRequestDebugInfo?, LastRequestDebugInfo?>?, offer: String?,
) {
    SideEffect { TranscriptRowCompositions.composed++ }   // a row composed (JumpSnapFrameTest, StreamRowCompositionsTest)
    // its parts are the item's own children, stacked as the list stacks them (no wrapper: the layout is as it was)
    if (freshStart) Text("— ${FreshStart.LABEL} —", style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
    when {
        // Tool traffic is DEVELOPER-MODE ONLY, as on iOS: the transcript shows the chip and the reply; the calls and
        // their raw results live in the developer card (RequestDebugView). A user saw Brave's whole XML context in the
        // thread (2026-09-08).
        m.toolCall != null && !developerMode -> Unit
        m.toolCall != null -> Panel {
            Text("tool · ${m.toolCall}", style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace), color = TeemoonColors.secondaryLabel, modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp))
            Text(m.text, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp))
        }
        // The user's bubble: right-aligned, secondary background, 48pt of leading air.
        // MessageView: the LAST USER message grows a retry glyph when its turn failed (ConversationView.volatileItems).
        // the newest question named for the motion check: the send's scroll is judged by where it travels
        m.role == "user" -> Box(Modifier.then(if (lastQuestion) Modifier.testTag("chat.lastQuestion") else Modifier).padding(top = 0.dp, bottom = 20.dp)) {
            // the bubble alone, for the sweep's turn gaps (the box above carries the tail — 20dp — and, the newest, the
            // motion check's tag)
            // a not-sent row only stacks its note under the bubble; every other row keeps its layout (and goldens)
            Column(if (notSent) Modifier.fillMaxWidth() else Modifier, horizontalAlignment = Alignment.End) {
            // item 6: a question whose phone model can never run here has no retry (it would only hold again): "remove" only
            val retryOnPhone = notSent && vm.canRetryOnPhone(m.id)
            Box(Modifier.testTag("chat.turn.user")) { UserBubble(m.text, onRetry = if (retryOnPhone) ({ actions.retryQuestion(m.id) }) else if (notSent) null else if (userRetry) ({ actions.retry() }) else null, onCopy = onCopy,
            // "retry on gemma" on a phone-only question: the retry goes to that phone model only (HeldSendMachine.Copy.retryOn)
            retryLabel = if (userRetry || notSent) vm.retryLabel(m.id) else "retry",
            images = m.images, onOpenImage = { i -> actions.view(m.images, i) }, imageActions = imageActions, onMenu = actions.copyMenu) }
            // M1: the not-sent note under the question (HeldSendMachine.Copy, PENDING the maintainer's wording), and its "remove"
            if (notSent) NotSentNote(vm.notSentLine(m.id), onRemove = if (vm.canRemove()) ({ actions.removeQuestion(m.id) }) else null)
            // a phone-only question a completed phone turn carried: kept on the phone, no retry (own-turn keeps the mark)
            else if (keptOnPhone) KeptOnPhoneNote()
            } }
        m.role == "system" -> Text(m.text, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel)
        // The reply: full width, no bubble, no label — the transcript IS the reply (MessageView, assistant role).
        else -> {
            // The stall watch (StallChip): every change of the text is an arrival, and a clock decides when a
            // pause has gone on long enough to say so and when the chip may go. A running tool resets it, since
            // the chip already shows for that.
            var stall by remember(m.id) { mutableStateOf(StallChip()) }
            var lastTextAt by remember(m.id) { mutableLongStateOf(SystemClock.uptimeMillis()) }
            // reveal lag, screen side (StreamLagMetric): this text is in the frame being built
            if (m.streaming) SideEffect { NavTrace.count("stream.shown", m.text.length.toLong()) }
            if (m.streaming) LaunchedEffect(m.id, m.text) {
                val now = SystemClock.uptimeMillis()
                lastTextAt = now; stall = stall.onText(now)
            }
            val executingTools = live?.executingTools == true
            val streamed by rememberUpdatedState(m.text)
            if (m.streaming) LaunchedEffect(m.id, executingTools) {
                if (executingTools) { stall = StallChip(); return@LaunchedEffect }
                lastTextAt = SystemClock.uptimeMillis()
                // a stall is a pause in text: the wait before the first word is the leading chip's
                while (true) { if (streamed.isNotEmpty()) stall = stall.tick(SystemClock.uptimeMillis(), lastTextAt); delay(StallChip.TICK_MS) }
            }
            val stalled = stall.visible
            // Think Harder's swap (TranscriptCollectionView): at the new reply's first text the old one leaves
            // and the new one takes its row, so this slot's message changes — a 150 ms crossfade, top edge
            // anchored, nothing below moving. Any other change of a slot's message snaps, as it always has.
            // With animations off (the system's duration scale, Android's Reduce Motion) both snap.
            AnimatedContent(targetState = m, contentKey = { it.id }, contentAlignment = Alignment.TopStart, label = "reply-swap",
                transitionSpec = {
                    if (swapActive) (fadeIn(motion.swap()) togetherWith fadeOut(motion.swap())).using(null)
                    else (EnterTransition.None togetherWith ExitTransition.None).using(null)
                }) { m ->
            // SupersededReplyDimming: the old reply at 45% while the new one has no text, 200 ms each way —
            // opacity only, so the row keeps its size and nothing below it moves.
            val dim by animateFloatAsState(if (dimmed) 0.45f else 1f, Motion.change(), label = "superseded-dim")
            // the reply and its marker lines in ONE column: AnimatedContent lays its content in a Box, and as siblings
            // here the marker drew over the reply's first line (the maintainer's Pixel, 2026-11-07)
            ReplyWithMarkers(reply = {
            Box(Modifier.graphicsLayer { alpha = dim }) { AssistantMessageView(messageId = m.id, content = m.text, generatingTimeMs = m.generatingTimeMs, isLLMRunning = m.streaming, streaming = m.streaming, sources = m.sources,
                thinkingElapsedMs = live?.takeIf { m.streaming }?.let { l -> l.turnStartedAtMs?.let { l.chipClockMs - it } },
                onDevice = m.streaming && live?.onDevice == true,
                // The activity chip stands in for a reply that has no text yet (StreamingMessageView).
                placeholder = live?.chip,
                trailing = live?.chip,
                showTrailing = live?.finished != true && TrailingActivityChip.visible(hasText = m.text.isNotEmpty(), stalled = stalled,
                    executingTools = executingTools, awaitingModel = live?.awaitingModel == true),
                trailingSaysThinking = live?.chipSaysThinking == true,
                onCopy = onCopy,
                onThinkHarder = if (offersThinkHarder) ({ actions.thinkHarder(m.id) }) else null, onMenu = actions.copyMenu,
                thinkHarderOffered = { actions.canThinkHarder(m.id) }) }
            },
                // sent while near.ai's hardware was still being checked: the mark until a pass clears it ([sentMarkOf])
                sentMark = if (m.streaming) null else sentMarkOf(m.sentBeforeConfirmed),
                // how the turn ended, when it didn't finish cleanly: one with no answer offers retry on the newest reply
                marker = m.marker.takeUnless { m.streaming || (failedInCard && ReplyMarkerCopy.offersRetry(it, m.text)) },
                onRetry = m.marker?.takeIf { ReplyMarkerCopy.offersRetry(it, m.text) && offersMarkerRetry }?.let { { actions.retry() } })
            }
            // pm's parity round (iOS has it): a phone reply withheld from cloud requests says so, under it
            if (keptOnPhone && !m.streaming) KeptOnPhoneNote()
        }
    }
    // D1: the dashed rule after the last message that may have been exposed; later turns sit below it
    if (divider != null) ExposureDividerView(divider)
    // The developer card is earned by the LAST reply only, never while an error stands (ConversationView.showsDebugCard).
    // The chat's title request rides in the same card, never in the turn's place (CHAT_TITLES.md "Honesty"): LastReplyDebugCards.
    // Only on the card of the turn that fired it (titleRequestFor): turn 1, or its leave-time title on-device; never a later turn.
    if (debug != null) LastReplyDebugCards(debug.first, debug.second, onCopy)
    // The answer stands; the card under it explains what the model wanted the web for — until a key exists,
    // whichever way it arrived (settings, the web chip, this card): then no offer survives (iOS).
    AppearFade(offer, "chat.offer") { query ->
        WebSearchOffer(query = query, onDismiss = vm::dismissOffer, run = vm.offerKey(m.id), onPaste = { vm.pasteSearchKey(m.id, it) }, modifier = Modifier.padding(top = 8.dp))
    }
}

/** Under a phone reply no cloud or home-server request carries (ChatViewModel.keptOnPhone). Words PENDING the maintainer. */
@Composable
internal fun KeptOnPhoneNote() {
    Text(ai.teemoon.chat.HeldSendMachine.Copy.KEPT_ON_PHONE, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel,
        modifier = Modifier.padding(top = 4.dp).testTag("chat.keptOnPhone"))
}

/**
 * Under a not-sent question (ChatViewModel.notSent): its line — "not sent", or that this phone can't run its model (item 6) —
 * and "remove" (the maintainer's call, 2026-12-18), which the screen confirms before the question and its own replies go.
 * Words PENDING the maintainer (HeldSendMachine.Copy).
 */
@Composable
internal fun NotSentNote(line: String, onRemove: (() -> Unit)?) {
    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        // the line wraps; "remove" never does (a long line on a narrow phone broke it letter by letter)
        Text(line, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel, textAlign = TextAlign.End,
            modifier = Modifier.weight(1f, fill = false).testTag("chat.notSent"))
        if (onRemove == null) return@Row   // the key is unreadable: the line alone
        Text(" · ", style = MaterialTheme.typography.bodySmall, color = TeemoonColors.secondaryLabel, softWrap = false)
        Text(ai.teemoon.chat.HeldSendMachine.Copy.REMOVE, style = MaterialTheme.typography.bodySmall, color = TeemoonColors.tint, softWrap = false, maxLines = 1,
            modifier = Modifier.clickable(onClick = onRemove).semantics { role = Role.Button }.testTag("chat.notSent.remove"))
    }
}
